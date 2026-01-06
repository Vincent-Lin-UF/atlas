package com.atlas.app.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class TtsManager(
    context: Context,
    private val locale: Locale = Locale.US,
    private val onSpeechDone: (() -> Unit)? = null
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready: Boolean = false

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            return
        }

        val engine = tts ?: return
        val result = engine.setLanguage(locale)
        ready =
            (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED)

        if (ready) {
            engine.setSpeechRate(2.0f)
            engine.setPitch(1.0f)

            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    onSpeechDone?.invoke()
                }

                override fun onError(utteranceId: String?) {}
            })
        }
    }

    fun isReady(): Boolean = ready

    fun speak(text: String) {
        val engine = tts ?: return
        if (!ready || text.isBlank()) return

        val params = android.os.Bundle()
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "atlas-tts")

        engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, "atlas-tts")
    }

    fun pause() {
        tts?.stop()
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }
}