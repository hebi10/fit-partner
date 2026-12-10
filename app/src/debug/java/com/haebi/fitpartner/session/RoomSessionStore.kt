package com.haebi.fitpartner.session

import com.haebi.fitpartner.storage.DemoRecordDb
import com.haebi.fitpartner.storage.DemoRows
import java.time.LocalDate
import java.time.ZoneId

/** Debug-only Room adapter; call on an IO dispatcher, using synthetic plans. */
class RoomSessionStore(db:DemoRecordDb,owner:String):SessionStore {
    private val rows=DemoRows(db.rows(),owner,"session")
    private fun requireFixture(s:SessionState) {
        require(s.sessionId.startsWith("fixture-")&&s.plan.id.startsWith("fixture-")&&
            s.plan.exercises.all{it.id.startsWith("fixture-")})
    }
    fun create(state:SessionState, date:LocalDate=LocalDate.now(ZoneId.of("Asia/Seoul"))):Boolean {
        requireFixture(state)
        require(state.revision==0L&&state.phase==Phase.IDLE)
        return rows.insert(state.sessionId,0,date.toString(),SessionSnapshot.encode(state))
    }
    override fun load(sessionId:String):SessionState? {
        val row=rows.find(sessionId)?:return null
        return row.payload?.let{SessionSnapshot.decode(it).also{s->requireFixture(s);check(s.sessionId==sessionId&&s.revision==row.revision)}}
    }
    override fun compareAndSet(sessionId:String,expectedRevision:Long,state:SessionState):Boolean {
        requireFixture(state)
        require(state.sessionId==sessionId&&expectedRevision in 0 until Long.MAX_VALUE&&state.revision==expectedRevision+1)
        val row=rows.find(sessionId)?:return false
        val old=row.payload?.let(SessionSnapshot::decode)?:return false
        requireFixture(old)
        check(old.sessionId==sessionId&&old.revision==row.revision)
        if(old.revision!=expectedRevision)return false
        require(state.plan==old.plan)
        return rows.replace(sessionId,expectedRevision,row.dateKey,SessionSnapshot.encode(state))
    }
    fun history():List<SessionState> = rows.all().asReversed().mapNotNull{if(it.payload==null)null else load(it.recordId)}
    /** Old snapshots had an empty dateKey. Never infer a workout date from last modified time. */
    data class DatedSession(val state:SessionState,val startedOn:LocalDate?)
    fun datedHistory():List<DatedSession> = rows.all().asReversed().mapNotNull { row ->
        val raw=row.payload?:return@mapNotNull null
        val state=SessionSnapshot.decode(raw)
        requireFixture(state)
        check(state.sessionId==row.recordId&&state.revision==row.revision)
        val date=row.dateKey.takeIf{it.isNotBlank()}?.let(LocalDate::parse)
        DatedSession(state,date)
    }
    fun deleteTerminal(sessionId:String,expectedRevision:Long):Boolean{
        val row=rows.find(sessionId)?:return false
        val state=load(sessionId)?:return false
        return state.terminal&&state.revision==expectedRevision&&rows.replace(sessionId,expectedRevision,row.dateKey,null)
    }
}

