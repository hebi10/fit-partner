package com.haebi.fitpartner.community

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.haebi.fitpartner.photos.RemotePhoto
import com.haebi.fitpartner.photos.PhotoPurpose
import com.haebi.fitpartner.photos.MAX_PRIVATE_PNG
import com.haebi.fitpartner.runtime.RuntimeRoute
import com.haebi.fitpartner.runtime.RuntimeTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class PublicationState(val wire:String){
    PENDING("pending_review"),PUBLISHED("published"),REPORTED("reported"),HIDDEN("hidden"),WITHDRAWN("withdrawn")
}
internal enum class ReportReason(val wire:String,val label:String){
    PRIVACY("privacy","개인정보·사진 침해"),HARASSMENT("harassment","괴롭힘·혐오"),UNSAFE("unsafe_advice","위험한 건강·운동 조언"),
    SPAM("spam","스팸·광고"),OTHER("other","기타")
}
internal fun validCaption(caption:String,hasImage:Boolean):Boolean=
    caption.length<=300&&(hasImage||caption.isNotBlank())&&caption.none{
        it.isISOControl()||it in '\u202a'..'\u202e'||it in '\u2066'..'\u2069'
    }
private fun validId(value:String)=value.matches(Regex("[a-f0-9]{64}"))
private fun validRevision(value:Long)=value in 1..1_000_000_000_000L
internal data class PublicationCursor(val at:Long,val id:String){
    init{require(at in 0..9_007_199_254_740_991L&&validId(id))}
}
internal data class CommunityPage<T>(val items:List<T>,val cursor:PublicationCursor?)
internal data class BlockedAuthor(val id:String,val revision:Long,val at:Long){
    init{require(validId(id)&&validRevision(revision)&&at in 0..9_007_199_254_740_991L)}
    val label get()="작성자 "+id.take(10).uppercase(java.util.Locale.ROOT)
    override fun toString()="BlockedAuthor(redacted)"
}
internal data class BlockedPage(val items:List<BlockedAuthor>,val cursor:String?){
    init{require(items.map{it.id}.distinct().size==items.size&&items.size<=30&&(cursor==null||validId(cursor)))}
}
internal data class CommunityPost(val id:String,val caption:String,val revision:Long,val createdAt:Long,
    val hasImage:Boolean,val mine:Boolean,val cheers:Int,val cheered:Boolean,val attendanceSummary:Boolean=false){
    init{require(validId(id)&&validRevision(revision)&&createdAt in 0..9_007_199_254_740_991L&&
        validCaption(caption,hasImage)&&cheers in 0..1_000_000_000&&(!cheered||cheers>0)&&(!attendanceSummary||!hasImage&&caption==ATTENDANCE_SUMMARY))}
    override fun toString()="CommunityPost(redacted)"
}
internal data class MyPublication(val id:String,val revision:Long,val state:PublicationState,val createdAt:Long,
    val caption:String,val hasImage:Boolean,val sourceReady:Boolean,val attendanceSummary:Boolean=false){
    init{require(validId(id)&&validRevision(revision)&&createdAt in 0..9_007_199_254_740_991L)
        require(if(sourceReady)validCaption(caption,hasImage)else caption.isEmpty()&&!hasImage)
        require(!attendanceSummary||sourceReady&&!hasImage&&caption==ATTENDANCE_SUMMARY)}
    override fun toString()="MyPublication(redacted)"
}
internal data class ReviewItem(val id:String,val revision:Long,val state:PublicationState,val createdAt:Long){
    init{require(validId(id)&&validRevision(revision)&&createdAt in 0..9_007_199_254_740_991L&&state in setOf(PublicationState.PENDING,PublicationState.REPORTED))}
}
internal class PublicationChange(val id:String,val state:PublicationState,val revision:Long,val replay:Boolean)
internal class CommunityConsentChange(val revision:Long,val accepted:Boolean)
internal class ReactionResult(val active:Boolean,val count:Int)
internal class PublicationImage(val post:CommunityPost,val bitmap:Bitmap?)
internal class ReviewContent(val id:String,val revision:Long,val caption:String,val reasons:List<ReportReason>,val image:Bitmap?,val attendanceSummary:Boolean=false)

class RuntimeCommunityClient(private val transport:RuntimeTransport){
    internal val challenges=RuntimeChallengeClient(transport)
    private fun JSONObject.attendance():Boolean=if(has("attendanceSummary"))flag("attendanceSummary").also{require(it)}else false
    private fun JSONObject.keysAre(vararg names:String)=require(keys().asSequence().toSet()==names.toSet())
    private fun JSONObject.text(key:String)=get(key) as? String?:error("Invalid community field")
    private fun JSONObject.flag(key:String)=get(key) as? Boolean?:error("Invalid community flag")
    private fun JSONObject.long(key:String):Long=when(val n=get(key)){is Int->n.toLong();is Long->n;else->error("Invalid community number")}
    private fun JSONObject.id(key:String)=text(key).also{require(validId(it))}
    private fun JSONObject.rev()=long("revision").also{require(validRevision(it))}
    private fun JSONObject.time()=long("createdAt").also{require(it in 0..9_007_199_254_740_991L)}
    private fun JSONObject.count()=long("cheers").also{require(it in 0..1_000_000_000L)}.toInt()
    private fun JSONObject.state()=PublicationState.entries.single{it.wire==text("state")}
    private fun postBody(id:String)=JSONObject().put("postId",id.also{require(validId(it))})
    private fun pageBody(cursor:PublicationCursor?,limit:Int):JSONObject{
        require(limit in 1..30)
        return JSONObject().put("cursor",cursor?.let{JSONObject().put("at",it.at).put("id",it.id)}?:JSONObject.NULL).put("limit",limit)
    }
    private fun <T> page(j:JSONObject,limit:Int,parse:(JSONObject)->T):CommunityPage<T>{
        j.keysAre("items","cursor")
        val rows=j.getJSONArray("items");require(rows.length()<=limit)
        val next=if(j.isNull("cursor"))null else j.getJSONObject("cursor").let{
            it.keysAre("at","id");PublicationCursor(it.long("at"),it.id("id"))
        }
        return CommunityPage((0 until rows.length()).map{parse(rows.getJSONObject(it))},next)
    }
    private fun parsePost(j:JSONObject,withBytes:Boolean=false):CommunityPost{
        val fields=setOf("id","caption","revision","createdAt","hasImage","mine","cheers","cheered")
        val expected=if(withBytes)fields+"imageBase64" else fields
        require(j.keys().asSequence().toSet() in setOf(expected,expected+"attendanceSummary"))
        return CommunityPost(j.id("id"),j.text("caption"),j.rev(),j.time(),j.flag("hasImage"),j.flag("mine"),j.count(),j.flag("cheered"),j.attendance())
    }
    private fun change(j:JSONObject):PublicationChange{
        val keys=j.keys().asSequence().toSet();val expected=setOf("id","state","revision")
        require(keys==expected||keys==expected+"replay")
        return PublicationChange(j.id("id"),j.state(),j.rev(),if(j.has("replay"))j.flag("replay")else false)
    }
    internal suspend fun consent(uid:String,revision:Long,accepted:Boolean):CommunityConsentChange{
        require(validRevision(revision))
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_CONSENT,JSONObject().put("version","v1").put("accepted",accepted).put("expectedRevision",revision))
        j.keysAre("revision","communityConsent")
        require(j.rev()==revision+1&&j.flag("communityConsent")==accepted)
        return CommunityConsentChange(revision+1,accepted)
    }
    internal suspend fun submit(uid:String,key:String,caption:String,photo:RemotePhoto?):PublicationChange{
        require(key.matches(Regex("[A-Za-z0-9_-]{12,80}"))&&validCaption(caption,photo!=null))
        require(photo==null||(photo.purpose==PhotoPurpose.PROGRESS&&photo.state=="ready"))
        val r=change(transport.call(uid,RuntimeRoute.COMMUNITY_SUBMIT,JSONObject().put("requestKey",key)
            .put("caption",caption).put("publicConsent",true).put("photoId",photo?.id?:JSONObject.NULL).put("photoRevision",photo?.revision?:JSONObject.NULL)))
        require(r.replay||r.state==PublicationState.PENDING&&r.revision==1L)
        return r
    }
    internal suspend fun submitSummary(uid:String,key:String,date:java.time.LocalDate):PublicationChange{
        require(key.matches(Regex("[A-Za-z0-9_-]{12,80}")))
        val r=change(transport.call(uid,RuntimeRoute.COMMUNITY_SUBMIT_SUMMARY,JSONObject().put("requestKey",key).put("date",date.toString()).put("publicConsent",true)))
        require(r.replay||r.state==PublicationState.PENDING&&r.revision==1L)
        return r
    }
    internal suspend fun feed(uid:String,cursor:PublicationCursor?=null,limit:Int=10):CommunityPage<CommunityPost>{
        return page(transport.call(uid,RuntimeRoute.COMMUNITY_FEED,pageBody(cursor,limit)),limit){parsePost(it)}
            .also{require(it.items.map(CommunityPost::id).distinct().size==it.items.size);require(it.cursor==null||it.cursor!=cursor)}
    }
    internal suspend fun mine(uid:String,cursor:PublicationCursor?=null,limit:Int=10):CommunityPage<MyPublication>{
        return page(transport.call(uid,RuntimeRoute.COMMUNITY_MINE,pageBody(cursor,limit)),limit){j->
            val fields=setOf("id","revision","state","createdAt","caption","hasImage","sourceReady")
            require(j.keys().asSequence().toSet() in setOf(fields,fields+"attendanceSummary"))
            MyPublication(j.id("id"),j.rev(),j.state(),j.time(),j.text("caption"),j.flag("hasImage"),j.flag("sourceReady"),j.attendance())
        }.also{require(it.items.map(MyPublication::id).distinct().size==it.items.size);require(it.cursor==null||it.cursor!=cursor)}
    }
    private suspend fun image(j:JSONObject):Bitmap=withContext(Dispatchers.IO){
        val raw=j.text("imageBase64")
        require(raw.length in 1..((MAX_PRIVATE_PNG+2)/3)*4&&raw.length%4==0)
        val bytes=Base64.decode(raw,Base64.NO_WRAP)
        try{
            require(bytes.size in 45..MAX_PRIVATE_PNG&&Base64.encodeToString(bytes,Base64.NO_WRAP)==raw)
            require(bytes.copyOfRange(0,8).contentEquals(byteArrayOf(137.toByte(),80,78,71,13,10,26,10)))
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            require(bounds.outMimeType=="image/png"&&bounds.outWidth in 1..1600&&bounds.outHeight in 1..1600)
            requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
        }finally{bytes.fill(0)}
    }
    internal suspend fun read(uid:String,post:CommunityPost):PublicationImage{
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_READ,postBody(post.id).put("includeImage",post.hasImage))
        val actual=parsePost(j,post.hasImage)
        require(actual.id==post.id&&actual.revision==post.revision&&actual.hasImage==post.hasImage&&actual.caption==post.caption&&actual.attendanceSummary==post.attendanceSummary)
        return PublicationImage(actual,if(actual.hasImage)image(j)else null)
    }
    internal suspend fun withdraw(uid:String,post:MyPublication):PublicationChange{
        val r=change(transport.call(uid,RuntimeRoute.COMMUNITY_WITHDRAW,postBody(post.id).put("expectedRevision",post.revision)))
        require(r.id==post.id&&r.state==PublicationState.WITHDRAWN&&r.revision>=post.revision)
        return r
    }
    internal suspend fun report(uid:String,id:String,reason:ReportReason){
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_REPORT,postBody(id).put("reason",reason.wire))
        require(j.keys().asSequence().toSet() in setOf(setOf("reported"),setOf("reported","replay"))&&j.flag("reported"))
        if(j.has("replay"))require(j.flag("replay"))
    }
    private fun parseBlock(j:JSONObject):BlockedAuthor{
        j.keysAre("id","revision","at")
        return BlockedAuthor(j.id("id"),j.rev(),j.long("at"))
    }
    internal suspend fun block(uid:String,id:String):BlockedAuthor?{
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_BLOCK,postBody(id).put("includeBlock",true))
        require(j.keys().asSequence().toSet() in setOf(setOf("blocked"),setOf("blocked","block"))&&j.flag("blocked"))
        return if(j.has("block"))parseBlock(j.getJSONObject("block"))else null
    }
    internal suspend fun blocked(uid:String,cursor:String?=null,limit:Int=15):BlockedPage{
        require(limit in 1..30&&(cursor==null||validId(cursor)))
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_BLOCKED,JSONObject().put("cursor",cursor?:JSONObject.NULL).put("limit",limit))
        j.keysAre("items","cursor")
        val raw=j.getJSONArray("items");require(raw.length()<=limit)
        val next=if(j.isNull("cursor"))null else j.id("cursor")
        require(next==null||next!=cursor)
        val items=(0 until raw.length()).map{parseBlock(raw.getJSONObject(it))}
        require(items.zipWithNext().all{(a,b)->a.id<b.id}&&items.all{cursor==null||it.id>cursor}&&items.all{next==null||it.id<=next})
        return BlockedPage(items,next)
    }
    internal suspend fun unblock(uid:String,entry:BlockedAuthor){
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_UNBLOCK,JSONObject().put("blockId",entry.id).put("expectedRevision",entry.revision))
        j.keysAre("id","revision","active")
        require(j.id("id")==entry.id&&j.rev()==entry.revision+1&&!j.flag("active"))
    }
    internal suspend fun react(uid:String,id:String,active:Boolean):ReactionResult{
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_REACT,postBody(id).put("active",active))
        j.keysAre("cheered","cheers");require(j.flag("cheered")==active)
        return ReactionResult(active,j.count())
    }
    internal suspend fun role(uid:String):Boolean{
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_ROLE,JSONObject())
        j.keysAre("moderator");return j.flag("moderator")
    }
    internal suspend fun queue(uid:String,cursor:PublicationCursor?=null,limit:Int=10):CommunityPage<ReviewItem>{
        return page(transport.call(uid,RuntimeRoute.COMMUNITY_QUEUE,pageBody(cursor,limit)),limit){j->
            j.keysAre("id","revision","state","createdAt")
            ReviewItem(j.id("id"),j.rev(),j.state(),j.time())
        }.also{require(it.items.map(ReviewItem::id).distinct().size==it.items.size);require(it.cursor==null||it.cursor!=cursor)}
    }
    internal suspend fun reviewRead(uid:String,item:ReviewItem):ReviewContent{
        val j=transport.call(uid,RuntimeRoute.COMMUNITY_REVIEW_READ,postBody(item.id))
        val hasImage=j.flag("hasImage")
        val fields=setOf("id","caption","revision","hasImage","reportReasons")
        val expected=if(hasImage)fields+"imageBase64" else fields
        require(j.keys().asSequence().toSet() in setOf(expected,expected+"attendanceSummary"))
        val id=j.id("id");val rev=j.rev();val caption=j.text("caption");require(id==item.id&&rev==item.revision&&validCaption(caption,hasImage))
        val raw=j.getJSONArray("reportReasons");require(raw.length()<=ReportReason.entries.size)
        val reasons=(0 until raw.length()).map{i->ReportReason.entries.single{it.wire==raw.get(i)}}
        require(reasons.distinct().size==reasons.size)
        val summary=j.attendance();require(!summary||!hasImage&&caption==ATTENDANCE_SUMMARY)
        return ReviewContent(id,rev,caption,reasons,if(hasImage)image(j)else null,summary)
    }
    internal suspend fun review(uid:String,item:ReviewItem,approve:Boolean):PublicationChange{
        val r=change(transport.call(uid,RuntimeRoute.COMMUNITY_REVIEW,postBody(item.id).put("expectedRevision",item.revision)
            .put("decision",if(approve)"approve" else "hide")))
        require(r.id==item.id&&r.revision==item.revision+1&&r.state==(if(approve)PublicationState.PUBLISHED else PublicationState.HIDDEN))
        return r
    }
}
