package com.example.service

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import java.util.Locale

class SignalVoiceSpeaker(context: Context) {

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var isReady = false
    private var isShutdown = false
    private var pendingPhrase: String? = null

    init {
        try {
            tts = TextToSpeech(appContext) { status ->
                if (isShutdown) return@TextToSpeech
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts ?: return@TextToSpeech
                    configureEngine(engine)
                    isReady = true
                    val queued = pendingPhrase
                    pendingPhrase = null
                    if (!queued.isNullOrBlank()) {
                        speakInternal(engine, queued)
                    }
                } else {
                    isReady = false
                }
            }
        } catch (_: Exception) {
            tts = null
            isReady = false
        }
    }

    fun speak(text: String) {
        if (isShutdown || text.isBlank()) return
        val engine = tts ?: return
        if (!isReady) {
            pendingPhrase = text
            return
        }
        speakInternal(engine, text)
    }

    fun stop() {
        pendingPhrase = null
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        isShutdown = true
        pendingPhrase = null
        isReady = false
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
    }

    private fun configureEngine(engine: TextToSpeech) {
        try {
            val langResult = engine.setLanguage(Locale.US)
            if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                langResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                engine.language = Locale.getDefault()
            }
            engine.setSpeechRate(1.0f)
            engine.setPitch(1.0f)
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
        } catch (_: Exception) {
        }
    }

    private fun speakInternal(engine: TextToSpeech, text: String) {
        try {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val UTTERANCE_ID = "qx_signal_announcement"
    }
}
