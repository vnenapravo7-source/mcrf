package org.mcrf.client

import android.Manifest
import android.annotation.TargetApi
import android.app.Dialog
import android.app.DialogFragment
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.EditText
import java.util.Locale

/** A single, temporary on-device session owned by the search field that opened it. */
@Suppress("DEPRECATION")
class LocalVoiceSearch : DialogFragment() {
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { fail("Время распознавания истекло. Используйте текстовый поиск.") }
    private var query: EditText? = null
    private var recognizer: SpeechRecognizer? = null
    private var languages = emptyList<String>()
    private var languageIndex = 0
    private var permissionRequested = false
    private var closed = false

    override fun onCreateDialog(state: Bundle?): Dialog = ThemedDialogBuilder(requireNotNull(activity))
        .setTitle("Голосовой поиск без сети")
        .setMessage("Скажите, что ищете. Запись обрабатывается на устройстве.")
        .setNegativeButton("Отмена") { _, _ -> close() }
        .create()

    override fun onResume() {
        super.onResume()
        val host = activity as? MainActivity ?: return
        if (closed) return
        // FragmentManager can restore the dialog, but the old search field is gone.
        if (query?.isAttachedToWindow != true) {
            close()
            return
        }
        startIfReady(host)
    }

    private fun startIfReady(host: MainActivity) {
        if (closed || !isResumed || recognizer != null) return
        if (Build.VERSION.SDK_INT < 31 || !onDeviceAvailable(host)) {
            fail("На устройстве недоступно голосовое распознавание без сети. Используйте текстовый поиск.")
            return
        }
        if (host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!permissionRequested) {
                permissionRequested = true
                try {
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
                } catch (error: RuntimeException) {
                    Log.w(TAG, "Microphone permission request failed: " + error.javaClass.simpleName)
                    fail(MICROPHONE_UNAVAILABLE)
                }
            }
            return
        }
        languages = localVoiceLanguages(host.resources.configuration.locales[0])
        listen()
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(request, permissions, grants)
        if (request != REQUEST_MICROPHONE || closed || !isAdded) return
        if (grants.firstOrNull() != PackageManager.PERMISSION_GRANTED) fail(MICROPHONE_UNAVAILABLE)
        else if (isResumed) (activity as? MainActivity)?.let(::startIfReady)
    }

    @TargetApi(31)
    private fun onDeviceAvailable(host: MainActivity): Boolean = try {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(host)
    } catch (error: RuntimeException) {
        Log.w(TAG, "On-device recognizer lookup failed: " + error.javaClass.simpleName)
        false
    }

    private fun listen() {
        val host = activity as? MainActivity ?: return
        if (Build.VERSION.SDK_INT < 31 || !isResumed || closed) return
        if (query?.isAttachedToWindow != true) {
            close()
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, languages[languageIndex])
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            val session = SpeechRecognizer.createOnDeviceSpeechRecognizer(host)
            recognizer = session
            session.setRecognitionListener(Listener(session))
            session.startListening(intent)
            handler.postDelayed(timeout, 20_000L)
        } catch (error: RuntimeException) {
            Log.w(TAG, "On-device recognizer start failed: " + error.javaClass.simpleName)
            fail(if (error is SecurityException) MICROPHONE_UNAVAILABLE else RECOGNITION_FAILED)
        }
    }

    private inner class Listener(private val session: SpeechRecognizer) : RecognitionListener {
        private fun isCurrent() = !closed && isResumed && recognizer === session
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rms: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partial: Bundle?) = Unit
        override fun onEvent(type: Int, params: Bundle?) = Unit

        override fun onError(error: Int) {
            if (!isCurrent()) return
            when (error) {
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    if (languageIndex + 1 < languages.size) {
                        releaseRecognizer()
                        languageIndex++
                        listen()
                    } else fail("Язык недоступен для распознавания без сети. Проверьте языковые пакеты Android или используйте текстовый поиск.")
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fail(MICROPHONE_UNAVAILABLE)
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    fail("Речь не распознана. Попробуйте ещё раз или используйте текстовый поиск.")
                else -> fail(RECOGNITION_FAILED)
            }
        }

        override fun onResults(results: Bundle?) {
            if (!isCurrent()) return
            val text = try {
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.take(256)
            } catch (error: RuntimeException) {
                Log.w(TAG, "On-device recognizer result could not be read: " + error.javaClass.simpleName)
                null
            }
            if (text.isNullOrBlank()) {
                fail("Речь не распознана. Используйте текстовый поиск.")
                return
            }
            val field = query
            close()
            if (field?.isAttachedToWindow == true) {
                field.setText(text)
                field.setSelection(field.length())
            }
        }
    }

    private fun fail(message: String) {
        if (closed) return
        (activity as? MainActivity)?.takeUnless { it.isFinishing || it.isDestroyed }?.toast(message)
        close()
    }

    private fun close() {
        if (closed) return
        closed = true
        query = null
        releaseRecognizer()
        if (isAdded) dismissAllowingStateLoss()
    }

    private fun releaseRecognizer() {
        handler.removeCallbacks(timeout)
        val session = recognizer ?: return
        recognizer = null
        try {
            session.cancel()
        } catch (error: RuntimeException) {
            Log.w(TAG, "On-device recognizer cancel failed: " + error.javaClass.simpleName)
        }
        try {
            session.destroy()
        } catch (error: RuntimeException) {
            Log.w(TAG, "On-device recognizer cleanup failed: " + error.javaClass.simpleName)
        }
    }

    override fun onPause() {
        if (recognizer != null) close()
        super.onPause()
    }

    override fun onDismiss(dialog: android.content.DialogInterface) {
        closed = true
        query = null
        releaseRecognizer()
        super.onDismiss(dialog)
    }

    override fun onDestroy() {
        query = null
        releaseRecognizer()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "local-voice-search"
        private const val REQUEST_MICROPHONE = 193
        private const val MICROPHONE_UNAVAILABLE = "Разрешите доступ к микрофону в Android или используйте текстовый поиск."
        private const val RECOGNITION_FAILED = "Голосовой поиск без сети недоступен. Используйте текстовый поиск."

        fun show(activity: MainActivity, query: EditText) {
            if (activity.isFinishing || activity.isDestroyed || !query.isAttachedToWindow) return
            val manager = activity.fragmentManager
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            try {
                val voice = LocalVoiceSearch().apply { this.query = query }
                manager.beginTransaction().add(voice, TAG).commitNow()
            } catch (error: RuntimeException) {
                Log.w(TAG, "Voice dialog could not open: " + error.javaClass.simpleName)
                activity.toast(RECOGNITION_FAILED)
            }
        }
    }
}

/** Prefer the Russian model for the Russian help catalogue, then the device locale if available. */
internal fun localVoiceLanguages(deviceLocale: Locale?): List<String> {
    val russian = if (deviceLocale?.language == "ru" && deviceLocale.country.isNotEmpty()) {
        deviceLocale.toLanguageTag()
    } else "ru-RU"
    val deviceLanguage = deviceLocale?.takeIf { it.language.isNotBlank() }?.toLanguageTag()
    return listOfNotNull(russian, deviceLanguage?.takeUnless { it == "ru" || it == russian })
}
