// Development-only reference state machine. No public endpoint, real users or media URLs.
import {createHash} from 'node:crypto';
import {PolicyError} from './policy.mjs';
import {assertDemoEnvironment} from './firebase-demo-ledger.mjs';
const reject=(status,code)=>{throw new PolicyError(status,code)};
const fixtureId=x=>typeof x==='string'&&/^fixture-[a-zA-Z0-9_-]{1,100}$/.test(x);
const hash=x=>createHash('sha256').update(x).digest('hex');
const reportReasons=new Set(['harassment','unsafe_advice','privacy','spam','other']);
const validKey=x=>typeof x==='string'&&/^[a-zA-Z0-9_-]{12,80}$/.test(x);
const visibleStates=new Set(['published']);
const day=x=>typeof x==='string'&&/^\d{4}-\d{2}-\d{2}$/.test(x)&&Number.isFinite(Date.parse(x+'T00:00:00Z'))&&new Date(Date.parse(x+'T00:00:00Z')).toISOString().slice(0,10)===x;

export class FixtureCommunityStore{
    #users=new Map();#posts=new Map();#keys=new Map();#reports=new Map();#blocks=new Map();#reactions=new Map();#audit=[];#attendance=new Map();#seq=0;#clock;
    constructor({env=process.env,clock=()=>Date.now()}={}){
        assertDemoEnvironment(env);
        if(typeof clock!=='function')throw Error('Clock required');
        this.#clock=clock;
    }
    // Trusted adapter/test seeding only. A client cannot assign these fields.
    seedUserForTest(uid,{adult=false,termsAccepted=false,active=true,moderator=false}={}){
        if(!fixtureId(uid)||[adult,termsAccepted,active,moderator].some(v=>typeof v!=='boolean'))throw Error('Fixture identity required');
        this.#users.set(uid,{adult,termsAccepted,active,moderator});
    }
    // These operations are invoked by the authenticated demo server, never as arbitrary client methods.
    enroll(uid,{adult,termsAccepted,moderator}){
        if(!fixtureId(uid)||adult!==true||termsAccepted!==true||typeof moderator!=='boolean')reject(403,'explicit_community_consent_required');
        const previous=this.#users.get(uid);
        if(previous&&!previous.active)reject(403,'account_deactivated');
        this.#users.set(uid,{adult:true,termsAccepted:true,active:true,moderator});
        return {enrolled:true};
    }
    syncTrustedRole(uid,moderator){
        const previous=this.#users.get(uid);
        if(previous&&typeof moderator==='boolean')this.#users.set(uid,{...previous,moderator});
    }
    exportSnapshot(){
        const sets=map=>[...map].map(([k,v])=>[k,[...v]]);
        return structuredClone({schema:1,users:[...this.#users],posts:[...this.#posts],keys:[...this.#keys],reports:[...this.#reports],
            blocks:sets(this.#blocks),reactions:sets(this.#reactions),attendance:sets(this.#attendance),audit:this.#audit,seq:this.#seq});
    }
    static restoreSnapshot(snapshot,options){
        const s=new FixtureCommunityStore(options);
        if(snapshot===null)return s;
        if(snapshot?.schema!==1||!Number.isSafeInteger(snapshot.seq)||snapshot.seq<0||
          !['users','posts','keys','reports','blocks','reactions','attendance','audit'].every(k=>Array.isArray(snapshot[k])))
            throw Error('Invalid trusted community snapshot');
        const data=structuredClone(snapshot);
        const sets=rows=>new Map(rows.map(([k,v])=>[k,new Set(v)]));
        s.#users=new Map(data.users);s.#posts=new Map(data.posts);s.#keys=new Map(data.keys);s.#reports=new Map(data.reports);
        s.#blocks=sets(data.blocks);s.#reactions=sets(data.reactions);s.#attendance=sets(data.attendance);s.#audit=data.audit;s.#seq=data.seq;
        return s;
    }
    #member(uid){
        const u=this.#users.get(uid);
        if(!fixtureId(uid)||!u||!u.active||!u.adult||!u.termsAccepted)reject(403,'community_access_denied');
        return u;
    }
    #owner(uid){
        const u=this.#users.get(uid);
        if(!fixtureId(uid)||!u||!u.active)reject(403,'account_required');
        return u;
    }
    #moderator(uid){if(!this.#member(uid).moderator)reject(403,'moderator_required')}
    #now(){const t=this.#clock();if(!Number.isSafeInteger(t)||t<0)throw Error('Invalid clock');return t}
    #log(actor,action,target){this.#audit.push({seq:++this.#seq,actor,action,target,at:this.#now()})}
    #blocked(a,b){return this.#blocks.get(a)?.has(b)===true||this.#blocks.get(b)?.has(a)===true}
    #visible(post,viewer){
        const author=this.#users.get(post.author);
        return visibleStates.has(post.state)&&author?.active===true&&author.adult&&author.termsAccepted&&!this.#blocked(viewer,post.author);
    }
    #public(post,viewer){return {id:post.id,authorAlias:'테스트 회원 '+hash(post.author).slice(0,6),text:post.text,createdAt:post.createdAt,
        reactionCount:[...(this.#reactions.get(post.id)??[])].filter(u=>this.#users.get(u)?.active===true&&!this.#blocked(viewer,u)).length,
        reacted:this.#reactions.get(post.id)?.has(viewer)===true};}
    submit(uid,key,input){
        this.#member(uid);
        if(!validKey(key)||!input||Array.isArray(input)||Object.keys(input).sort().join(',')!=='publicConsent,text')reject(400,'invalid_post');
        if(input.publicConsent!==true)reject(403,'explicit_public_consent_required');
        const body=typeof input.text==='string'?input.text.trim():'';
        // This fixture API never accepts arbitrary real user text, medical records, photos, contact fields or URLs.
        if(!/^테스트 게시물 [가-힣a-zA-Z0-9 _-]{1,100}$/.test(body))reject(400,'synthetic_text_required');
        const id=hash(JSON.stringify([uid,key]));
        const fingerprint=hash(body);
        const old=this.#keys.get(id);
        if(old){
            if(old.fingerprint!==fingerprint)reject(409,'idempotency_conflict');
            const found=this.#posts.get(id);
            if(!found)reject(409,'post_unavailable');
            return {id,state:found.state,replay:true};
        }
        if([...this.#posts.values()].filter(p=>p.author===uid&&p.state!=='deleted').length>=20)reject(429,'fixture_post_limit');
        if(this.#posts.size>=500)reject(429,'fixture_store_limit');
        this.#posts.set(id,{id,author:uid,text:body,state:'pending_review',createdAt:this.#now(),seq:++this.#seq,revision:1});
        this.#keys.set(id,{fingerprint});
        return {id,state:'pending_review',replay:false};
    }
    ownPosts(uid){
        this.#owner(uid);
        return [...this.#posts.values()].filter(p=>p.author===uid&&p.state!=='deleted').map(p=>({id:p.id,state:p.state,text:p.text,revision:p.revision,createdAt:p.createdAt}));
    }
    review(uid,id,expectedRevision,decision){
        this.#moderator(uid);
        const p=this.#posts.get(id);
        if(!p||p.revision!==expectedRevision||!['pending_review','reported'].includes(p.state))reject(409,'review_conflict');
        if(!['approve','hide','delete'].includes(decision))reject(400,'invalid_review_decision');
        if(p.author===uid)reject(403,'self_review_forbidden');
        const author=this.#users.get(p.author);
        if(decision==='approve'&&(!author?.active||!author.adult||!author.termsAccepted))reject(403,'author_unavailable');
        const state=decision==='approve'?'published':decision==='hide'?'hidden':'deleted';
        const next={...p,state,revision:p.revision+1,text:state==='deleted'?'':p.text};
        this.#posts.set(id,next);
        if(state==='deleted')this.#reactions.delete(id);
        this.#log(uid,'review_'+decision,id);
        return {id,state,revision:next.revision};
    }
    withdraw(uid,id,expectedRevision){
        this.#owner(uid);
        const p=this.#posts.get(id);
        if(!p||p.author!==uid)reject(404,'post_not_found');
        if(p.revision!==expectedRevision||p.state==='deleted')reject(409,'post_conflict');
        const next={...p,state:'deleted',text:'',revision:p.revision+1};
        this.#posts.set(id,next);this.#reactions.delete(id);
        this.#log(uid,'withdraw',id);
        return {id,state:'deleted',revision:next.revision};
    }
    feed(uid,{after=null,limit=20}={}){
        this.#member(uid);
        if(!Number.isInteger(limit)||limit<1||limit>50||!(after===null||Number.isSafeInteger(after)&&after>0))reject(400,'invalid_page');
        const rows=[...this.#posts.values()].filter(p=>(after===null||p.seq<after)&&this.#visible(p,uid)).sort((a,b)=>b.seq-a.seq);
        const chosen=rows.slice(0,limit);
        return {items:chosen.map(p=>this.#public(p,uid)),next:rows.length>limit?chosen.at(-1).seq:null};
    }
    react(uid,id,value){
        this.#member(uid);
        if(typeof value!=='boolean')reject(400,'invalid_reaction');
        const p=this.#posts.get(id);
        if(!p||!this.#visible(p,uid))reject(404,'post_not_found');
        const set=this.#reactions.get(id)??new Set();
        if(value)set.add(uid);else set.delete(uid);
        this.#reactions.set(id,set);
        return this.#public(p,uid);
    }
    report(uid,id,reason){
        this.#member(uid);
        if(!reportReasons.has(reason))reject(400,'invalid_report_reason');
        const p=this.#posts.get(id);
        if(!p||p.author===uid)reject(404,'post_not_found');
        const key=hash(JSON.stringify([uid,id]));
        const old=this.#reports.get(key);
        if(old)return {receipt:key,replay:true};
        // Once reported, suspend the post from the feed until a moderator reviews.
        if(!this.#visible(p,uid))reject(404,'post_not_found');
        if([...this.#reports.values()].filter(r=>r.reporter===uid).length>=50)reject(429,'fixture_report_limit');
        this.#reports.set(key,{id:key,postId:id,reporter:uid,reason,createdAt:this.#now()});
        this.#posts.set(id,{...p,state:'reported',revision:p.revision+1});
        this.#log(uid,'report_received',id);
        return {receipt:key,replay:false};
    }
    block(uid,other,blocked){
        this.#member(uid);
        if(uid===other||!this.#users.has(other)||typeof blocked!=='boolean')reject(400,'invalid_block');
        const set=this.#blocks.get(uid)??new Set();
        if(blocked){
            if(set.size>=100&&!set.has(other))reject(429,'fixture_block_limit');
            set.add(other);
        }else set.delete(other);
        this.#blocks.set(uid,set);
        return {blocked};
    }
    blockPostAuthor(uid,id){
        this.#member(uid);
        const p=this.#posts.get(id);
        if(!p||p.author===uid||!this.#visible(p,uid))reject(404,'post_not_found');
        return this.block(uid,p.author,true);
    }
    blockedAliases(uid){
        this.#member(uid);
        return [...(this.#blocks.get(uid)??[])].map(id=>({key:hash(id),alias:'테스트 회원 '+hash(id).slice(0,6)}));
    }
    unblockAlias(uid,key){
        this.#member(uid);
        const target=[...(this.#blocks.get(uid)??[])].find(id=>hash(id)===key);
        if(!target)reject(404,'block_not_found');
        return this.block(uid,target,false);
    }
    queue(uid){
        this.#moderator(uid);
        return [...this.#posts.values()].filter(p=>['pending_review','reported'].includes(p.state)).map(p=>({
            id:p.id,text:p.text,state:p.state,revision:p.revision,
            reportReasons:[...this.#reports.values()].filter(r=>r.postId===p.id).map(r=>r.reason)
        }));
    }
    audit(uid){this.#moderator(uid);return this.#audit.map(v=>({...v}));}
    // Trusted completion adapter only. No client-supplied step counts or health details.
    recordAttendanceForTest(uid,date,verifiedCompleted){
        this.#member(uid);
        if(!day(date)||verifiedCompleted!==true)reject(400,'verified_completion_required');
        const set=this.#attendance.get(uid)??new Set();
        if(set.size>=366&&!set.has(date))reject(429,'fixture_attendance_limit');
        set.add(date);this.#attendance.set(uid,set);
    }
    weeklyAttendance(uid,start){
        this.#member(uid);
        if(!day(start)||new Date(start+'T00:00:00Z').getUTCDay()!==1)reject(400,'monday_required');
        const dates=Array.from({length:7},(_,i)=>new Date(Date.parse(start+'T00:00:00Z')+i*86400000).toISOString().slice(0,10));
        const recorded=this.#attendance.get(uid)??new Set();
        return {start,end:dates[6],days:dates.filter(d=>recorded.has(d)),count:dates.filter(d=>recorded.has(d)).length};
    }
    deactivateForTest(uid){
        const user=this.#owner(uid);this.#users.set(uid,{...user,active:false});
        for(const [id,p] of this.#posts)if(p.author===uid){this.#posts.set(id,{...p,text:'',state:'deleted',revision:p.revision+1});this.#reactions.delete(id)}
        for(const set of this.#reactions.values())set.delete(uid);
        this.#blocks.delete(uid);for(const set of this.#blocks.values())set.delete(uid);
        this.#attendance.delete(uid);
        this.#log(uid,'account_deactivated','fixture_account');
    }
}
