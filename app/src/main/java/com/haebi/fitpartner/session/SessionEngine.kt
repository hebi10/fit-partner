package com.haebi.fitpartner.session

/** Platform-neutral state machine. No sensor inference, audio, storage or network calls. */
enum class Phase { IDLE, WARMUP, INTRO, SET_ACTIVE, REST, PAUSED, INTERRUPTED, COOLDOWN, COMPLETE, SAFETY_STOP, ABORTED }
enum class Cue { WARMUP, EXERCISE_INTRO, SET_START, REST_START, REST_FINISHED, PAUSED, RECOVERY_REQUIRED, COOLDOWN, COMPLETE, STOP, ABORTED }

data class PlannedExercise(val id: String, val sets: Int, val restSeconds: Int) {
    init {
        require(id.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")))
        require(sets in 1..4 && restSeconds in 30..300)
    }
}
data class SessionPlan(val id: String, val catalogVersion: String, val exercises: List<PlannedExercise>) {
    init {
        require(id.isNotBlank() && catalogVersion.isNotBlank())
        require(exercises.size in 1..8 && exercises.map { it.id }.distinct().size == exercises.size)
    }
}
data class ClockReading(val elapsedMs: Long, val bootId: String) {
    init { require(elapsedMs in 0..Long.MAX_VALUE-600_000 && bootId.isNotBlank()) }
}
data class SetResult(val reps: Int, val weightDeciKg: Int?, val rpe: Int?) {
    init {
        require(reps in 1..100)
        require(weightDeciKg == null || weightDeciKg in 0..5000)
        require(rpe == null || rpe in 1..10)
    }
}
data class CompletedSet(val id: String, val exerciseId: String, val setNumber: Int, val result: SetResult)
data class SessionState internal constructor(
    val sessionId: String,
    val plan: SessionPlan,
    val phase: Phase = Phase.IDLE,
    val exerciseIndex: Int = 0,
    val setNumber: Int = 1,
    val completed: List<CompletedSet> = emptyList(),
    val skipped: Set<String> = emptySet(),
    val revision: Long = 0,
    val restDeadlineMs: Long? = null,
    val restRemainingMs: Long = 0,
    val restBootId: String? = null,
    val resumePhase: Phase? = null
) {
    val exercise: PlannedExercise? get() = plan.exercises.getOrNull(exerciseIndex)
    val expectedSetId: String? get() = exercise?.let { "${sessionId}:${exerciseIndex}:${setNumber}" }
    val terminal: Boolean get() = phase in setOf(Phase.COMPLETE, Phase.SAFETY_STOP, Phase.ABORTED)
    companion object {
        fun create(sessionId: String, plan: SessionPlan): SessionState {
            require(sessionId.matches(Regex("[a-zA-Z0-9_-]{8,80}")))
            return SessionState(sessionId, plan.copy(exercises = plan.exercises.toList()))
        }
    }
}

sealed interface SessionAction {
    data class Start(val symptomsPresent: Boolean?) : SessionAction
    data object WarmupDone : SessionAction
    data class BeginSet(val symptomsPresent: Boolean?) : SessionAction
    data class FinishSet(val setId: String, val result: SetResult) : SessionAction
    data object RestTick : SessionAction
    data class ExtendRest(val seconds: Int) : SessionAction
    data object Pause : SessionAction
    data class Resume(val symptomsPresent: Boolean?) : SessionAction
    data object Recover : SessionAction
    data object SkipExercise : SessionAction
    data object CooldownDone : SessionAction
    data object SafetyStop : SessionAction
    data object Abort : SessionAction
}
data class Transition(val state: SessionState, val cue: Cue? = null, val rejection: String? = null) {
    val changed get() = rejection == null && cue != null
}

object SessionEngine {
    fun remainingRest(state: SessionState, now: ClockReading): Long {
        if (state.phase != Phase.REST || state.restBootId != now.bootId) return state.restRemainingMs.coerceAtLeast(0)
        return ((state.restDeadlineMs ?: now.elapsedMs) - now.elapsedMs).coerceIn(0, state.restRemainingMs)
    }

    fun reduce(state: SessionState, action: SessionAction, expectedRevision: Long, now: ClockReading): Transition {
        fun reject(reason: String) = Transition(state, rejection=reason)
        fun change(next: SessionState, cue: Cue? = null) = Transition(next.copy(revision=state.revision+1),cue)
        fun clearRest(next: SessionState) = next.copy(restDeadlineMs=null,restRemainingMs=0,restBootId=null,resumePhase=null)
        fun stop() = change(clearRest(state.copy(phase=Phase.SAFETY_STOP)),Cue.STOP)
        fun ready(next: SessionState) = change(clearRest(next.copy(phase=Phase.INTRO)),Cue.EXERCISE_INTRO)
        fun cooldown(next: SessionState) = change(clearRest(next.copy(phase=Phase.COOLDOWN)),Cue.COOLDOWN)

        // Safety stop is never delayed by stale UI revisions. Terminal states cannot restart.
        if(state.terminal) return reject("terminal")
        if(action == SessionAction.SafetyStop) return stop()
        if(expectedRevision != state.revision) return reject("stale_revision")
        if(action == SessionAction.Abort) return change(clearRest(state.copy(phase=Phase.ABORTED)),Cue.ABORTED)
        return when(action) {
            is SessionAction.Start -> {
                if(state.phase != Phase.IDLE) reject("invalid_phase")
                else if(action.symptomsPresent == true) stop()
                else if(action.symptomsPresent != false) reject("safety_check_required")
                else change(state.copy(phase=Phase.WARMUP),Cue.WARMUP)
            }
            SessionAction.WarmupDone -> if(state.phase == Phase.WARMUP) ready(state) else reject("invalid_phase")
            is SessionAction.BeginSet -> {
                if(state.phase != Phase.INTRO || state.exercise == null) reject("invalid_phase")
                else if(action.symptomsPresent == true) stop()
                else if(action.symptomsPresent != false) reject("safety_check_required")
                else change(state.copy(phase=Phase.SET_ACTIVE),Cue.SET_START)
            }
            is SessionAction.FinishSet -> {
                val e=state.exercise
                if(state.phase != Phase.SET_ACTIVE || e==null) reject("invalid_phase")
                else if(action.setId!=state.expectedSetId || state.completed.any{it.id==action.setId}) reject("set_mismatch")
                else {
                    val record=CompletedSet(action.setId,e.id,state.setNumber,action.result)
                    val last=state.setNumber==e.sets
                    val next=state.copy(completed=state.completed+record,
                        exerciseIndex=if(last)state.exerciseIndex+1 else state.exerciseIndex,
                        setNumber=if(last)1 else state.setNumber+1)
                    if(next.exercise==null)cooldown(next)
                    else {
                        val duration=e.restSeconds*1000L
                        change(next.copy(phase=Phase.REST,restDeadlineMs=now.elapsedMs+duration,
                            restRemainingMs=duration,restBootId=now.bootId,resumePhase=null),Cue.REST_START)
                    }
                }
            }
            SessionAction.RestTick -> {
                if(state.phase!=Phase.REST) reject("invalid_phase")
                else if(state.restBootId!=now.bootId)change(state.copy(phase=Phase.INTERRUPTED,restDeadlineMs=null,
                    resumePhase=Phase.REST),Cue.RECOVERY_REQUIRED)
                else if(remainingRest(state,now)==0L)change(clearRest(state.copy(phase=Phase.INTRO)),Cue.REST_FINISHED)
                else Transition(state)
            }
            is SessionAction.ExtendRest -> {
                if(state.phase!=Phase.REST || state.restBootId!=now.bootId)reject("invalid_phase")
                else if(action.seconds !in 1..60)reject("invalid_extension")
                else {
                    val remaining=remainingRest(state,now)
                    val extended=remaining+action.seconds*1000L
                    if(remaining==0L||extended>300_000L)reject("invalid_extension")
                    else change(state.copy(restDeadlineMs=now.elapsedMs+extended,restRemainingMs=extended))
                }
            }
            SessionAction.Pause, SessionAction.Recover -> {
                if(action==SessionAction.Recover && state.phase==Phase.IDLE)Transition(state)
                else if(state.phase in setOf(Phase.PAUSED,Phase.INTERRUPTED) && action==SessionAction.Recover)
                    change(state.copy(phase=Phase.INTERRUPTED),Cue.RECOVERY_REQUIRED)
                else if(state.phase !in setOf(Phase.WARMUP,Phase.INTRO,Phase.SET_ACTIVE,Phase.REST,Phase.COOLDOWN))reject("invalid_phase")
                else {
                    val remaining=if(state.phase==Phase.REST)remainingRest(state,now) else 0L
                    // An interrupted active set is never counted as completed and requires a new start.
                    val target=if(state.phase==Phase.SET_ACTIVE)Phase.INTRO else state.phase
                    val recovery=action==SessionAction.Recover
                    change(state.copy(phase=if(recovery)Phase.INTERRUPTED else Phase.PAUSED,
                        resumePhase=target,restDeadlineMs=null,restRemainingMs=remaining,restBootId=null),
                        if(recovery)Cue.RECOVERY_REQUIRED else Cue.PAUSED)
                }
            }
            is SessionAction.Resume -> {
                if(state.phase !in setOf(Phase.PAUSED,Phase.INTERRUPTED))reject("invalid_phase")
                else if(action.symptomsPresent==true)stop()
                else if(action.symptomsPresent!=false)reject("safety_check_required")
                else when(state.resumePhase){
                    Phase.REST -> if(state.restRemainingMs==0L) ready(state)
                        else change(state.copy(phase=Phase.REST,restDeadlineMs=now.elapsedMs+state.restRemainingMs,restBootId=now.bootId,resumePhase=null),Cue.REST_START)
                    Phase.WARMUP -> change(clearRest(state.copy(phase=Phase.WARMUP)),Cue.WARMUP)
                    Phase.INTRO -> ready(state)
                    Phase.COOLDOWN -> cooldown(state)
                    else -> reject("invalid_resume")
                }
            }
            SessionAction.SkipExercise -> {
                val e=state.exercise
                if(state.phase!=Phase.INTRO||e==null)reject("invalid_phase")
                else {
                    val next=state.copy(skipped=state.skipped+e.id,exerciseIndex=state.exerciseIndex+1,setNumber=1)
                    if(next.exercise==null)cooldown(next)else ready(next)
                }
            }
            SessionAction.CooldownDone -> if(state.phase==Phase.COOLDOWN)change(clearRest(state.copy(phase=Phase.COMPLETE)),Cue.COMPLETE) else reject("invalid_phase")
            SessionAction.SafetyStop, SessionAction.Abort -> reject("invalid_phase")
        }
    }
}

/** Durable adapter must atomically compare revision and save all session/record fields. */
interface SessionStore {
    fun load(sessionId: String): SessionState?
    fun compareAndSet(sessionId: String, expectedRevision: Long, state: SessionState): Boolean
}

/** Persist the transition before a caller may emit an audio cue or acknowledge a set. */
class SessionController(private val store: SessionStore) {
    @Synchronized
    fun dispatch(sessionId: String, expectedRevision: Long, action: SessionAction, now: ClockReading): Transition {
        val current=requireNotNull(store.load(sessionId))
        val result=SessionEngine.reduce(current,action,expectedRevision,now)
        if(result.state.revision==current.revision)return result
        if(!store.compareAndSet(sessionId,current.revision,result.state))
            throw IllegalStateException("Session persistence conflict")
        return result
    }
}
