package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed class VoiceCaptureStatus {
    data object Idle : VoiceCaptureStatus()
    data object Listening : VoiceCaptureStatus()
    data object Reviewing : VoiceCaptureStatus()
    data class Error(val messageAr: String, val offlinePackHint: Boolean = false) : VoiceCaptureStatus()
}

/**
 * Local-only Android SpeechRecognizer controller configured with EXTRA_PREFER_OFFLINE.
 * Never transmits audio or voice recordings to Firebase or remote servers.
 */
class OfflineSpeechController(private val appContext: Context) {

    private var recognizer: SpeechRecognizer? = null

    private val _status = MutableStateFlow<VoiceCaptureStatus>(VoiceCaptureStatus.Idle)
    val status: StateFlow<VoiceCaptureStatus> = _status.asStateFlow()

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript.asStateFlow()

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    val isAvailableOnDevice: Boolean
        get() = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun setManualTranscript(newText: String) {
        _transcript.value = newText
        if (_status.value is VoiceCaptureStatus.Idle || _status.value is VoiceCaptureStatus.Error) {
            _status.value = VoiceCaptureStatus.Reviewing
        }
    }

    fun startListening(languageTag: String = "ar-SY") {
        if (!isAvailableOnDevice) {
            _status.value = VoiceCaptureStatus.Error(
                messageAr = "خدمة التعرف الصوتي غير مفعّلة على هذا الجهاز — يمكنك كتابة النص أو لصقه مباشرة أدناه للمعالجة الذكية محلياً.",
                offlinePackHint = true
            )
            return
        }

        destroyRecognizer()
        _transcript.value = ""
        _amplitude.value = 0.1f

        val sr = SpeechRecognizer.createSpeechRecognizer(appContext)
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                _status.value = VoiceCaptureStatus.Listening
            }

            override fun onBeginningOfSpeech() {
                _status.value = VoiceCaptureStatus.Listening
            }

            override fun onRmsChanged(rmsdB: Float) {
                // Convert typical SpeechRecognizer -2..10 dB range to normalized 0.1..1.0 waveform amplitude
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1f)
                _amplitude.value = normalized
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                _amplitude.value = 0f
                _status.value = VoiceCaptureStatus.Reviewing
            }

            override fun onError(error: Int) {
                _amplitude.value = 0f
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "لم يتم التقاط كلام واضح — أعد المحاولة أو اكتب النص يدوياً"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "انتهت مهلة الانتظار دون صوت — اضغط إعادة المحاولة"
                    SpeechRecognizer.ERROR_AUDIO -> "تعذّر الوصول إلى الميكروفون"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "يرجى منح صلاحية الميكروفون للاستماع الصوتي"
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "حزمة اللغة العربية أوفلاين غير مثبتة على النظام — يمكنك تعديل/كتابة الأمر أدناه محلياً"
                    else -> "تعذّر الإدخال الصوتي — عدّل النص يدوياً أو أعد المحاولة"
                }
                _status.value = VoiceCaptureStatus.Error(
                    messageAr = msg,
                    offlinePackHint = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                        error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                        error == SpeechRecognizer.ERROR_NETWORK ||
                        error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                )
            }

            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull().orEmpty().trim()
                if (best.isNotEmpty()) {
                    _transcript.value = best
                }
                _amplitude.value = 0f
                _status.value = VoiceCaptureStatus.Reviewing
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val partial = matches?.firstOrNull().orEmpty().trim()
                if (partial.isNotEmpty()) {
                    _transcript.value = partial
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }
        _status.value = VoiceCaptureStatus.Listening
        sr.startListening(intent)
    }

    fun stopListening() {
        recognizer?.stopListening()
        _amplitude.value = 0f
        _status.value = VoiceCaptureStatus.Reviewing
    }

    fun destroyRecognizer() {
        runCatching { recognizer?.destroy() }
        recognizer = null
        _amplitude.value = 0f
    }
}
