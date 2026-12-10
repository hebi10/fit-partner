package com.haebi.fitpartner.session

import android.content.Context

/** Foreground coach for a validated plan. Caller owns lifecycle and session persistence.
 * No model-generated text, microphone, cloud TTS, background playback or automatic workout start.
 */
internal class VerifiedSessionCoach(
    context: Context,
    private val verified: VerifiedWorkoutDay,
    onAvailability: (Boolean) -> Unit,
    onInterrupted: () -> Unit
) : AutoCloseable {
    private val coach = LocalCoach(context, onAvailability, onInterrupted)

    fun announce(transition: Transition, voiceEnabled: Boolean): String? {
        if (transition.rejection != null) return null
        val cue = transition.cue ?: return null
        val message = verified.message(cue, transition.state)
        if (cue in setOf(Cue.STOP, Cue.PAUSED, Cue.RECOVERY_REQUIRED, Cue.ABORTED)) {
            coach.stop()
            // Safety and pause immediately cancel any previous instruction, even with voice disabled.
            if (voiceEnabled && cue == Cue.STOP) coach.speak(message)
        } else if (voiceEnabled) {
            coach.speak(message)
        } else {
            coach.stop()
        }
        return message
    }

    fun stop() = coach.stop()
    override fun close() = coach.close()
}
