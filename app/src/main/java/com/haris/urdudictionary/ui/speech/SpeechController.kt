package com.haris.urdudictionary.ui.speech

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import java.util.Locale

class SpeechController(
    context: Context,
    private val onStatusMessage: (String) -> Unit
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var isInitialized = false

    init {
        tts = runCatching { TextToSpeech(context.applicationContext, this) }.getOrNull()
    }

    override fun onInit(status: Int) {
        isInitialized = (status == TextToSpeech.SUCCESS)
    }

    fun speakEnglish(text: String) {
        speak(text, Locale.US, fallbackLocale = Locale.getDefault())
    }

    fun speakUrdu(text: String) {
        speak(text, Locale("ur", "PK"), fallbackLocale = Locale("ur"))
    }

    private fun speak(text: String, preferredLocale: Locale, fallbackLocale: Locale) {
        val engine = tts
        if (engine == null || !isInitialized) {
            onStatusMessage("Text-to-speech engine is not ready on this device.")
            return
        }

        val preferredResult = engine.setLanguage(preferredLocale)
        if (preferredResult == TextToSpeech.LANG_MISSING_DATA ||
            preferredResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            val fallbackResult = engine.setLanguage(fallbackLocale)
            if (fallbackResult == TextToSpeech.LANG_MISSING_DATA ||
                fallbackResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                onStatusMessage(
                    "Voice data for ${preferredLocale.displayLanguage} is not installed on this device."
                )
                return
            }
        }

        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "dict_utterance_${System.currentTimeMillis()}")
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        isInitialized = false
    }

    companion object {
        fun buildVoiceSearchIntent(prompt: String): Intent {
            return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.ENGLISH.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
        }

        fun isVoiceSearchAvailable(context: Context, prompt: String): Boolean {
            return buildVoiceSearchIntent(prompt).resolveActivity(context.packageManager) != null
        }
    }
}
