package com.haebi.fitpartner.session

import android.content.Context
import android.os.SystemClock
import com.haebi.fitpartner.storage.DemoRecordDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** Debug fixture only. Open DB on IO per operation; no real health data. */
internal class PersistentWorkout(private val context:Context,private val dbName:String="fp-demo-records-v1.db",private val owner:String="fixture-workout-ui"){
    private val boot=UUID.randomUUID().toString()
    fun now()=ClockReading(SystemClock.elapsedRealtime(),boot)
    private suspend fun <T> use(block:(RoomSessionStore)->T):T=withContext(Dispatchers.IO){
        val db=DemoRecordDb.open(context,dbName)
        try{block(RoomSessionStore(db,owner))}finally{db.close()}
    }
    suspend fun open():SessionState=use { store->
        val existing=store.history().firstOrNull{!it.terminal}
        if(existing!=null){
            if(existing.phase==Phase.IDLE)existing
            else SessionController(store).dispatch(existing.sessionId,existing.revision,SessionAction.Recover,now()).state
        }else{
            val initial=SessionState.create("fixture-${UUID.randomUUID()}",SessionPlan("fixture-plan","fixture-only",listOf(PlannedExercise("fixture-a",2,30),PlannedExercise("fixture-b",1,30))))
            check(store.create(initial));initial
        }
    }
    suspend fun dispatch(state:SessionState,action:SessionAction):Transition=use {store->
        SessionController(store).dispatch(state.sessionId,state.revision,action,now())
    }
    suspend fun history():List<SessionState> = use {it.history()}
    suspend fun deleteTerminal(id:String,revision:Long):Boolean = use {it.deleteTerminal(id,revision)}
}
