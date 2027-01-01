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
            pendingUseBengali = false
            return
        }
        applyLanguage(engine, useBengali = false)
        speakInternal(engine, text)
    }

    fun speakBengali(text: String) {
        if (isShutdown || text.isBlank()) return
        val engine = tts ?: return
        if (!isReady) {
            pendingPhrase = text
            pendingUseBengali = true
            return
        }
        applyLanguage(engine, useBengali = true)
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
            applyLanguage(engine, useBengali = pendingUseBengali)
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

    private fun applyLanguage(engine: TextToSpeech, useBengali: Boolean) {
        try {
            if (useBengali) {
                val bnBd = Locale("bn", "BD")
                val resBd = engine.setLanguage(bnBd)
                if (resBd == TextToSpeech.LANG_MISSING_DATA ||
                    resBd == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    val resBn = engine.setLanguage(Locale("bn"))
                    if (resBn == TextToSpeech.LANG_MISSING_DATA ||
                        resBn == TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        val resEn = engine.setLanguage(Locale.US)
                        if (resEn == TextToSpeech.LANG_MISSING_DATA ||
                            resEn == TextToSpeech.LANG_NOT_SUPPORTED
                        ) {
                            engine.language = Locale.getDefault()
                        }
                    }
                }
            } else {
                val langResult = engine.setLanguage(Locale.US)
                if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                    langResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    engine.language = Locale.getDefault()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun speakInternal(engine: TextToSpeech, text: String) {
        try {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        } catch (_: Exception) {
        }
    }

    private var pendingUseBengali = false

    private companion object {
        const val UTTERANCE_ID = "qx_signal_announcement"
    }
}
