package com.haebi.fitpartner.community

import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import com.haebi.fitpartner.runtime.RuntimeRoute
import com.haebi.fitpartner.runtime.RuntimeTransport
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate

internal const val ATTENDANCE_SUMMARY="운동 계획 완료 · 6세트 (사용자 입력 기반 앱 진행 기록)"
internal fun canTrackChallenge(account:RuntimeAccountStatus)=account.registered&&account.communityConsent&&account.challengeConsent&&
    "workoutChallenge" in account.features&&"mediaPublication" in account.features&&"planGeneration" in account.features
internal enum class AttendanceStage(val wire:String){
    WARMUP("warmup"),READY("ready"),ACTIVE("active"),COOLDOWN("cooldown"),COMPLETE("complete"),CANCELED("canceled")
}
internal enum class AttendanceEvent(val wire:String){
    WARMUP("warmup"),BEGIN("begin"),FINISH("finish"),PAUSE("pause"),COMPLETE("complete"),CANCEL("cancel")
}
internal data class AttendanceAttempt(val id:String,val revision:Long,val state:AttendanceStage,val sets:Int,val date:LocalDate){
    init{
        require(id.matches(Regex("[a-f0-9]{64}"))&&revision in 1..200&&sets in 0..6)
        require(state!=AttendanceStage.COMPLETE||sets==6)
        require(state!=AttendanceStage.COOLDOWN||sets==6)
        require(state !in setOf(AttendanceStage.WARMUP,AttendanceStage.READY,AttendanceStage.ACTIVE)||sets<6)
        require(state!=AttendanceStage.WARMUP||sets==0)
    }
    override fun toString()="AttendanceAttempt(redacted)"
}
internal data class AttendanceDay(val date:LocalDate,val credited:Boolean)
internal data class ChallengeWeek(val consent:Boolean,val accountRevision:Long,val today:LocalDate,val weekStart:LocalDate,
    val goal:Int?,val days:List<AttendanceDay>){
    init{
        require(accountRevision in 1..1_000_000_000_000L&&weekStart.dayOfWeek==DayOfWeek.MONDAY&&today in weekStart..weekStart.plusDays(6))
        require(days.map{it.date}==(0L..6L).map{weekStart.plusDays(it)})
        require(days.none{it.credited&&it.date>today})
        require(if(consent)goal in setOf(3,4)else goal==null&&days.none{it.credited})
    }
    val count get()=days.count{it.credited}
}
internal class ChallengeConsent(val accepted:Boolean,val revision:Long)
internal class RuntimeChallengeClient(private val transport:RuntimeTransport){
    private fun JSONObject.keysAre(vararg fields:String)=require(keys().asSequence().toSet()==fields.toSet())
    private fun JSONObject.text(k:String)=get(k) as? String?:error("Invalid attendance field")
    private fun JSONObject.flag(k:String)=get(k) as? Boolean?:error("Invalid attendance flag")
    private fun JSONObject.long(k:String):Long=when(val n=get(k)){is Int->n.toLong();is Long->n;else->error("Invalid attendance number")}
    private fun JSONObject.date(k:String)=LocalDate.parse(text(k)).also{require(it.toString()==text(k))}
    private fun attempt(j:JSONObject):AttendanceAttempt{
        j.keysAre("attemptId","revision","state","completedSets","date")
        return AttendanceAttempt(j.text("attemptId"),j.long("revision"),AttendanceStage.entries.single{it.wire==j.text("state")},
            j.long("completedSets").also{require(it in 0..6)}.toInt(),j.date("date"))
    }
    suspend fun week(uid:String):ChallengeWeek{
        val j=transport.call(uid,RuntimeRoute.CHALLENGE_WEEK,JSONObject())
        j.keysAre("consent","accountRevision","today","weekStart","goal","days")
        val days=j.getJSONArray("days");require(days.length()==7)
        return ChallengeWeek(j.flag("consent"),j.long("accountRevision"),j.date("today"),j.date("weekStart"),
            if(j.isNull("goal"))null else j.long("goal").also{require(it in 3..4)}.toInt(),
            (0 until 7).map{i->days.getJSONObject(i).let{it.keysAre("date","credited");AttendanceDay(it.date("date"),it.flag("credited"))}})
    }
    suspend fun consent(uid:String,expected:Long,accepted:Boolean):ChallengeConsent{
        require(expected in 1 until 1_000_000_000_000L)
        val j=transport.call(uid,RuntimeRoute.CHALLENGE_CONSENT,JSONObject().put("version","v1").put("accepted",accepted).put("expectedRevision",expected))
        j.keysAre("consent","accountRevision")
        require(j.flag("consent")==accepted&&j.long("accountRevision")==expected+1)
        return ChallengeConsent(accepted,expected+1)
    }
    suspend fun start(uid:String,sessionId:String,planId:String,date:LocalDate):AttendanceAttempt{
        require(listOf(sessionId,planId).all{it.matches(Regex("[A-Za-z0-9_-]{8,80}"))})
        val a=attempt(transport.call(uid,RuntimeRoute.CHALLENGE_START,JSONObject().put("sessionId",sessionId).put("planId",planId)
            .put("planDate",date.toString()).put("participationConfirmed",true)))
        require(a.revision==1L&&a.state==AttendanceStage.WARMUP&&a.sets==0)
        return a
    }
    suspend fun event(uid:String,prior:AttendanceAttempt,event:AttendanceEvent):AttendanceAttempt{
        val a=attempt(transport.call(uid,RuntimeRoute.CHALLENGE_EVENT,JSONObject().put("attemptId",prior.id)
            .put("expectedRevision",prior.revision).put("event",event.wire)))
        require(a.id==prior.id&&a.date==prior.date&&a.revision==prior.revision+1)
        val sets=prior.sets+if(event==AttendanceEvent.FINISH)1 else 0
        require(a.sets==sets)
        val stage=when(event){
            AttendanceEvent.WARMUP,AttendanceEvent.PAUSE->if(event==AttendanceEvent.WARMUP||prior.state==AttendanceStage.ACTIVE)AttendanceStage.READY else prior.state
            AttendanceEvent.BEGIN->AttendanceStage.ACTIVE
            AttendanceEvent.FINISH->if(sets==6)AttendanceStage.COOLDOWN else AttendanceStage.READY
            AttendanceEvent.COMPLETE->AttendanceStage.COMPLETE
            AttendanceEvent.CANCEL->AttendanceStage.CANCELED
        }
        require(a.state==stage)
        return a
    }
}
