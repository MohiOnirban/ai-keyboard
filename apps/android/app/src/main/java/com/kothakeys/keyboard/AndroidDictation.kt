package com.kothakeys.keyboard

import android.Manifest
import android.annotation.TargetApi
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/** Only the system permission request runs in this activity. Recording always needs a separate keyboard tap. */
class VoicePermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) finish()
        else if (savedInstanceState == null) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        finish()
    }
}

internal enum class DictationLanguage(val label: String, val tag: String) {
    English("English", "en-US"),
    Bangla("বাংলা", "bn-BD"),
    Mixed("Mixed", "en-US");

    val requiredTags: List<String>
        get() = if (this == Mixed) listOf(English.tag, Bangla.tag) else listOf(tag)
}

internal enum class DictationProvider { OnDevice, AndroidService }

internal fun dictationIntent(language: DictationLanguage): Intent {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.tag)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
    if (Build.VERSION.SDK_INT >= 33) {
        intent.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_LATENCY)
        intent.putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true)
    }
    if (Build.VERSION.SDK_INT >= 34 && language == DictationLanguage.Mixed) {
        intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
        intent.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, ArrayList(language.requiredTags))
    }
    return intent
}

internal class AndroidDictation(
    private val context: Context,
    private val changed: () -> Unit,
    private val insert: (String) -> Boolean,
    private val previewChanged: (String) -> Unit,
) {
    private class Session(
        val recognizer: SpeechRecognizer,
        val provider: DictationProvider,
        val language: DictationLanguage,
        val intent: Intent,
        initialPhase: DictationPhase,
    ) {
        val progress = DictationProgress(initialPhase, SystemClock.uptimeMillis())
        val phase get() = progress.deadline.phase
        var timeout: Runnable? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var resultStatus = ""

    val active get() = session != null
    val mayStop get() = session?.phase == DictationPhase.Listening
    val status get() = session?.phase?.status ?: resultStatus
    var partial = ""
        private set

    val permitted get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val onDeviceAvailable get() = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    val androidServiceAvailable get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(language: DictationLanguage, provider: DictationProvider) {
        cancel()
        if (!permitted) return interrupt("Allow microphone access to dictate.")
        if (language == DictationLanguage.Mixed && Build.VERSION.SDK_INT < 34) {
            return interrupt("Mixed dictation needs Android 14 or newer. Choose English or বাংলা.")
        }
        val service = try {
            when (provider) {
                DictationProvider.OnDevice -> {
                    if (Build.VERSION.SDK_INT < 31 || !onDeviceAvailable) {
                        return interrupt("On-device speech recognition is unavailable.")
                    }
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                }
                DictationProvider.AndroidService -> {
                    if (!androidServiceAvailable) return interrupt("No Android speech service is available.")
                    SpeechRecognizer.createSpeechRecognizer(context)
                }
            }
        } catch (_: RuntimeException) {
            return interrupt("Android could not open its speech service.")
        }

        val verifyLanguage = Build.VERSION.SDK_INT >= 33 && provider == DictationProvider.OnDevice
        val initialPhase = if (verifyLanguage) DictationPhase.Checking else DictationPhase.Starting
        val current = Session(service, provider, language, dictationIntent(language), initialPhase)
        session = current
        scheduleDeadline(current)
        try {
            service.setRecognitionListener(listener(current))
        } catch (_: RuntimeException) {
            fail(current, "Android could not open its speech service.", "listener_failed")
            return
        }

        if (Build.VERSION.SDK_INT >= 33 && verifyLanguage) checkLanguage(current) else startListening(current)
    }

    @TargetApi(33)
    private fun checkLanguage(current: Session) {
        fun checking() = session === current && current.phase == DictationPhase.Checking
        try {
            current.recognizer.checkRecognitionSupport(current.intent, context.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) {
                    if (!checking()) return
                    fun hasAll(tags: List<String>) = current.language.requiredTags.all { lang ->
                        tags.any { it.equals(lang, ignoreCase = true) || it.equals(lang.substringBefore('-'), ignoreCase = true) }
                    }
                    val installed = support.installedOnDeviceLanguages
                    val downloadable = support.supportedOnDeviceLanguages + support.pendingOnDeviceLanguages
                    when {
                        hasAll(installed) -> startListening(current)
                        hasAll(installed + downloadable) -> fail(current, modelMissing(current), "model_missing")
                        // Some services expose no model information. Let recognition report actual support.
                        installed.isEmpty() && downloadable.isEmpty() -> startListening(current)
                        else -> fail(current, unsupportedLanguage(current), "language_unsupported")
                    }
                }

                override fun onError(error: Int) {
                    if (!checking()) return
                    trace(current, "support_error_$error")
                    when (error) {
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> fail(current, unsupportedLanguage(current), "language_unsupported")
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> fail(current, modelMissing(current), "model_missing")
                        else -> startListening(current)
                    }
                }
            })
        } catch (_: RuntimeException) {
            trace(current, "support_check_failed")
            if (checking()) startListening(current)
        }
    }

    private fun startListening(current: Session) {
        if (session !== current) return
        if (!permitted) return fail(current, "Allow microphone access to dictate.", "permission_changed")
        if (current.phase == DictationPhase.Checking) advance(current, DictationPhase.Starting)
        try {
            current.recognizer.startListening(current.intent)
        } catch (_: RuntimeException) {
            fail(current, "Android could not start listening.", "start_failed")
        }
    }

    private fun listener(current: Session) = object : RecognitionListener {
        private fun ownsRecognition() = session === current && current.phase != DictationPhase.Checking

        override fun onReadyForSpeech(params: Bundle?) {
            advance(current, DictationPhase.Listening)
        }

        override fun onBeginningOfSpeech() {
            advance(current, DictationPhase.Listening)
        }

        override fun onEndOfSpeech() {
            advance(current, DictationPhase.Finishing)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!ownsRecognition()) return
            val preview = transcript(partialResults).orEmpty()
            if (preview == partial) return
            partial = preview
            if (!advance(current, DictationPhase.Listening)) previewChanged(preview)
        }

        override fun onResults(results: Bundle?) {
            if (!ownsRecognition()) return
            val text = transcript(results)
            trace(current, if (text == null) "empty_result" else "final_result")
            clearSession(cancelRecognition = false)
            resultStatus = when {
                text == null -> "No words were recognized. Try again."
                insert(text) -> ""
                else -> "The editor changed or rejected the text. Dictate again at the new cursor."
            }
            changed()
        }

        override fun onError(error: Int) {
            if (!ownsRecognition()) return
            fail(current, when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_AUDIO ->
                    "Android could not use the microphone. Check its permission and privacy switch."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "The Android speech service could not connect. Try again or choose on-device speech."
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH ->
                    "No speech recognized. Try again."
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> unsupportedLanguage(current)
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> modelMissing(current)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The speech service is busy. Wait a moment and try again."
                SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "The speech service is receiving too many requests. Try again later."
                else -> "The Android speech service stopped. Try again or choose another available speech option."
            }, "recognition_error_$error", cancelRecognition = false)
        }

        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun transcript(bundle: Bundle?): String? = bestTranscript(
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION),
    )

    fun stop() {
        val current = session ?: return
        if (current.phase != DictationPhase.Listening || !advance(current, DictationPhase.Finishing)) return
        try {
            current.recognizer.stopListening()
        } catch (_: RuntimeException) {
            fail(current, "Android could not finish this transcription. Try again.", "stop_failed")
        }
    }

    fun cancel() {
        session?.let { trace(it, "cancelled") }
        clearSession(cancelRecognition = true)
        resultStatus = ""
    }

    fun interrupt(message: String) {
        cancel()
        resultStatus = message
        changed()
    }

    private fun advance(current: Session, phase: DictationPhase): Boolean {
        if (session !== current || !current.progress.advance(phase, SystemClock.uptimeMillis())) return false
        scheduleDeadline(current)
        return true
    }

    private fun scheduleDeadline(current: Session) {
        current.timeout?.let(handler::removeCallbacks)
        val deadline = current.progress.deadline
        val warning = Runnable {
            if (session !== current || current.progress.deadline !== deadline) return@Runnable
            trace(current, "deadline")
            when (deadline.phase) {
                DictationPhase.Checking -> startListening(current)
                DictationPhase.Starting -> fail(current, "The speech service did not start. Try again or choose another speech option.", "start_timeout")
                DictationPhase.Listening -> stop()
                DictationPhase.Finishing -> fail(current, "The speech service did not return a transcript. Try again or choose another speech option.", "final_timeout")
            }
        }
        current.timeout = warning
        handler.postAtTime(warning, deadline.uptimeMillis)
        trace(current, "phase_entered")
        changed()
    }

    private fun fail(current: Session, message: String, event: String, cancelRecognition: Boolean = true) {
        if (session !== current) return
        trace(current, event)
        clearSession(cancelRecognition)
        resultStatus = message
        changed()
    }

    private fun clearSession(cancelRecognition: Boolean) {
        val current = session
        session = null
        partial = ""
        if (current == null) return
        current.timeout?.let(handler::removeCallbacks)
        if (cancelRecognition) runCatching { current.recognizer.cancel() }
        runCatching { current.recognizer.destroy() }
    }

    private fun unsupportedLanguage(current: Session): String = when (current.language) {
        DictationLanguage.Mixed -> "Mixed English and Bangla is unavailable with this speech service. Choose English or বাংলা."
        else -> "${current.language.label} is unavailable with this speech service. Choose another language or speech option."
    }

    private fun modelMissing(current: Session): String = when (current.language) {
        DictationLanguage.Mixed -> "Mixed dictation needs English and Bangla speech models. Install them in Android or choose one language."
        else -> "${current.language.label} speech is unavailable right now. Check Android's speech language settings or choose another option."
    }

    private fun trace(current: Session, event: String) {
        if (BuildConfig.DEBUG) {
            Log.d("KothaDictation", "provider=${current.provider} language=${current.language} phase=${current.phase} event=$event")
        }
    }
}
