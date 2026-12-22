package ru.dmitryai.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.*
import java.util.Locale

class VoiceCallController(
    context: Context,
    private val apiKey: () -> String,
    private val model: () -> String,
    private val allowProfanity: () -> Boolean,
    private val onStatus: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onUserText: (String) -> Unit,
    private val onAssistantText: (String) -> Unit,
    private val onFinished: () -> Unit
) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val history = mutableListOf<ChatMessage>()
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var active = false
    private var ready = false
    private var retries = 0
    private var requesting = false

    private val restart = Runnable {
        if (active && !requesting && tts?.isSpeaking != true) startListening()
    }

    fun start() {
        if (active) return
        if (!SpeechRecognizer.isRecognitionAvailable(app)) {
            onError("Распознавание речи недоступно. Установи или включи службу голосового ввода Google.")
            onFinished()
            return
        }
        active = true
        onStatus("Подготовка…")
        try {
            tts = TextToSpeech(app) { status ->
                if (!active) return@TextToSpeech
                if (status != TextToSpeech.SUCCESS) {
                    fail("Не удалось запустить Android TextToSpeech. Проверь службу синтеза речи.")
                    return@TextToSpeech
                }
                val engine = tts ?: return@TextToSpeech fail("TextToSpeech не инициализирован.")
                val language = engine.setLanguage(Locale("ru", "RU"))
                if (language == TextToSpeech.LANG_MISSING_DATA ||
                    language == TextToSpeech.LANG_NOT_SUPPORTED) {
                    fail("Русские голосовые данные TextToSpeech не установлены или не поддерживаются. Установи русский голос в настройках Android.")
                    return@TextToSpeech
                }
                ready = true
                engine.setPitch(0.7f)
                engine.setSpeechRate(0.9f)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {
                        handler.post { if (active) onStatus("Говорит…") }
                    }
                    override fun onDone(id: String?) {
                        handler.post {
                            if (active) {
                                onStatus("Слушаю…")
                                schedule(350L)
                            }
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        handler.post { if (active) fail("Android TextToSpeech не смог произнести ответ.") }
                    }
                    override fun onError(id: String?, code: Int) {
                        handler.post { if (active) fail("Ошибка озвучивания (код $code).") }
                    }
                })
                initRecognizer()
            }
        } catch (e: Exception) {
            fail("Не удалось запустить TextToSpeech: ${e.message}")
        }
    }

    private fun initRecognizer() {
        if (!active) return
        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(app)
            recognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { if (active) onStatus("Слушаю…") }
                override fun onBeginningOfSpeech() { if (active) onStatus("Слушаю…") }
                override fun onRmsChanged(value: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { if (active) onStatus("Думает…") }
                override fun onError(error: Int) {
                    if (!active) return
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> retry()
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
                            fail("Служба распознавания не поддерживает русский язык.")
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            fail("Русский языковой пакет распознавания недоступен.")
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            fail("Нет разрешения на микрофон.")
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            fail("Ошибка сети службы распознавания речи.")
                        SpeechRecognizer.ERROR_AUDIO ->
                            fail("Не удалось получить звук с микрофона.")
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                            fail("Служба распознавания занята. Заверши звонок и попробуй снова.")
                        else -> fail("Ошибка распознавания речи (код $error).")
                    }
                }
                override fun onResults(results: Bundle?) {
                    if (!active) return
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (phrase.isBlank()) retry() else {
                        retries = 0
                        ask(phrase)
                    }
                }
                override fun onPartialResults(results: Bundle?) = Unit
                override fun onEvent(type: Int, params: Bundle?) = Unit
            })
            startListening()
        } catch (e: Exception) {
            fail("Не удалось запустить распознавание речи: ${e.message}")
        }
    }

    private fun startListening() {
        if (!active || requesting || tts?.isSpeaking == true) return
        val engine = recognizer ?: return fail("Служба распознавания речи не создана.")
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            onStatus("Слушаю…")
            engine.startListening(intent)
        } catch (e: Exception) {
            fail("Не удалось включить микрофон: ${e.message}")
        }
    }

    private fun retry() {
        if (!active) return
        retries++
        if (retries > 3) fail("Не удалось расслышать речь после трёх попыток. Проверь микрофон.")
        else {
            onStatus("Не расслышал. Повторяю…")
            schedule(1000L)
        }
    }

    private fun schedule(delay: Long) {
        handler.removeCallbacks(restart)
        handler.postDelayed(restart, delay)
    }

    private fun ask(phrase: String) {
        if (!active || requesting) return
        requesting = true
        handler.removeCallbacks(restart)
        try { recognizer?.cancel() } catch (_: Exception) {}
        history.add(ChatMessage(true, phrase))
        trimHistory()
        onUserText(phrase)
        onStatus("Думает…")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                askGemini(apiKey().trim(), model(), allowProfanity(), history.toList())
            }
            if (!active) return@launch
            requesting = false
            if (result.error != null) return@launch fail(result.error)
            val answer = result.text.trim()
            if (answer.isBlank()) return@launch fail("Gemini вернул пустой ответ.")
            history.add(ChatMessage(false, answer))
            trimHistory()
            onAssistantText(answer)
            if (!ready || tts == null) return@launch fail("Русский TextToSpeech не готов.")
            onStatus("Говорит…")
            if (tts?.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "dmitry-${System.currentTimeMillis()}") == TextToSpeech.ERROR) {
                fail("Не удалось произнести ответ.")
            }
        }
    }

    private fun trimHistory() {
        while (history.size > 15) history.removeAt(0)
        if (history.firstOrNull()?.fromUser == false) history.removeAt(0)
    }

    private fun fail(message: String) {
        if (!active) return
        onError(message)
        stop()
    }

    fun stop() {
        if (!active) return
        active = false
        requesting = false
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
        ready = false
        scope.cancel()
        onFinished()
    }
}
