package com.haebi.fitpartner.session

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/** Foreground demo only. Never selects a network-required voice or sends health records to TTS. */
internal class LocalCoach(
    context: Context,
    private val onAvailability: (Boolean) -> Unit,
    private val onInterrupted: () -> Unit
) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var closed = false
    private var utterance: String? = null
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            if (change < 0 && !closed) { stop(); onInterrupted() }
        }, handler).build()

    init {
        tts = TextToSpeech(context.applicationContext) { result ->
            handler.post {
                if (!closed) {
                    val engine = tts
                    val voice = if (result == TextToSpeech.SUCCESS) engine?.voices?.firstOrNull {
                        it.locale.language == Locale.KOREAN.language && !it.isNetworkConnectionRequired &&
                            !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                    } else null
                    ready = voice != null && engine?.setVoice(voice) == TextToSpeech.SUCCESS
                    if (ready) engine?.setAudioAttributes(attributes)
                    onAvailability(ready)
                }
            }
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { finished(utteranceId, false) }
            @Deprecated("Required platform callback")
            override fun onError(utteranceId: String?) { finished(utteranceId, true) }
        })
    }

    private fun finished(id: String?, error: Boolean) {
        handler.post {
            if (!closed && id != null && id == utterance) {
                stop()
                if (error) { ready = false; onAvailability(false) }
            }
        }
    }

    fun speak(message: String): Boolean {
        if (closed || !ready || message.isBlank()) return false
        stop()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        val id = UUID.randomUUID().toString()
        utterance = id
        if (tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            stop()
            return false
        }
        return true
    }

    fun stop() {
        utterance = null
        tts?.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    override fun close() {
        if (closed) return
        closed = true
        stop()
        tts?.shutdown()
        tts = null
    }
}
