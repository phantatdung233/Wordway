package com.wordway.android.platform

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.TextToSpeechPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

private const val SYSTEM_TTS_LOG_TAG = "WordwaySystemTts"

private fun logSystemTtsWarning(
    message: String,
    error: Throwable? = null,
) {
    runCatching {
        if (error != null) {
            Log.w(SYSTEM_TTS_LOG_TAG, message, error)
        } else {
            Log.w(SYSTEM_TTS_LOG_TAG, message)
        }
    }
}

internal interface SystemTtsEngine {
    val isReady: Boolean

    fun hasFailedInit(): Boolean

    suspend fun awaitReady(timeoutMs: Long = 3_000L): Boolean

    fun isLanguageAvailable(locale: Locale): Boolean

    suspend fun speakAndAwait(
        text: String,
        locale: Locale,
        speechRate: Float,
        utteranceId: String,
    )

    fun stop()

    fun shutdown()
}

private class AndroidTextToSpeechEngine(
    context: Context,
) : SystemTtsEngine {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val initStarted = AtomicBoolean(false)
    private val readyDeferred = CompletableDeferred<Boolean>()
    private var engine: TextToSpeech? = null

    @Volatile
    private var initSucceeded = false

    @Volatile
    private var initFailed = false

    override val isReady: Boolean
        get() = initSucceeded && engine != null

    override fun hasFailedInit(): Boolean = initFailed

    private fun startInitIfNeeded() {
        if (!initStarted.compareAndSet(false, true)) return
        try {
            val instance =
                TextToSpeech(appContext) { status ->
                    val ok = status == TextToSpeech.SUCCESS
                    initSucceeded = ok
                    initFailed = !ok
                    if (!ok) {
                        logSystemTtsWarning("Android TextToSpeech init thất bại (status=$status)")
                    }
                    readyDeferred.complete(ok)
                }
            synchronized(lock) {
                engine = instance
            }
        } catch (err: Throwable) {
            initFailed = true
            logSystemTtsWarning("Không khởi tạo được Android TextToSpeech: ${err.message}", err)
            readyDeferred.complete(false)
        }
    }

    override suspend fun awaitReady(timeoutMs: Long): Boolean {
        startInitIfNeeded()
        return withTimeoutOrNull(timeoutMs) { readyDeferred.await() } == true && engine != null
    }

    override fun isLanguageAvailable(locale: Locale): Boolean {
        startInitIfNeeded()
        val tts = synchronized(lock) { engine }
        if (!initSucceeded || tts == null) {
            return false
        }
        val status = runCatching { tts.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return status >= TextToSpeech.LANG_AVAILABLE
    }

    override suspend fun speakAndAwait(
        text: String,
        locale: Locale,
        speechRate: Float,
        utteranceId: String,
    ) {
        val tts = synchronized(lock) { engine }
        if (!initSucceeded || tts == null) {
            logSystemTtsWarning("Giọng đọc hệ thống Android chưa sẵn sàng.")
            return
        }
        val langResult = tts.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            logSystemTtsWarning("Giọng đọc hệ thống chưa hỗ trợ ngôn ngữ '${locale.toLanguageTag()}'.")
            return
        }
        tts.setSpeechRate(speechRate.coerceIn(0.5f, 2.0f))

        suspendCancellableCoroutine<Unit> { cont ->
            tts.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit

                    override fun onDone(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }

                    @Deprecated("Deprecated in Android API 21")
                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            logSystemTtsWarning("Android TextToSpeech phát lỗi cho utterance '$id'.")
                            cont.resume(Unit)
                        }
                    }

                    override fun onError(
                        id: String?,
                        errorCode: Int,
                    ) {
                        if (id == utteranceId && cont.isActive) {
                            logSystemTtsWarning("Android TextToSpeech phát lỗi (errorCode=$errorCode).")
                            cont.resume(Unit)
                        }
                    }

                    override fun onStop(
                        id: String?,
                        interrupted: Boolean,
                    ) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }
                },
            )
            cont.invokeOnCancellation {
                runCatching { tts.stop() }
            }
            val queued = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (queued != TextToSpeech.SUCCESS && cont.isActive) {
                logSystemTtsWarning("Android TextToSpeech.speak trả về mã lỗi ($queued).")
                cont.resume(Unit)
            }
        }
    }

    override fun stop() {
        val tts = synchronized(lock) { engine }
        if (tts != null) {
            runCatching { tts.stop() }
        }
    }

    override fun shutdown() {
        val tts =
            synchronized(lock) {
                val cur = engine
                engine = null
                cur
            }
        initSucceeded = false
        if (tts != null) {
            runCatching { tts.stop() }
            runCatching { tts.shutdown() }
        }
    }
}

/**
 * Android OS `TextToSpeech` fallback behind [TextToSpeechPort] for Mandarin (`zh`) and runtime
 * fallback when LiteRT Supertonic 3 is evicted, missing, or fails (ADR-0016).
 */
class AndroidSystemTextToSpeechAdapter internal constructor(
    private val engine: SystemTtsEngine,
) : TextToSpeechPort {
    constructor(context: Context) : this(AndroidTextToSpeechEngine(context))

    private val utteranceCounter = AtomicLong(0L)

    override fun hasVoiceFor(language: LanguageCode): Boolean {
        if (engine.hasFailedInit()) return false
        if (!engine.isReady) {
            // Trigger lazy OS TTS bind without prematurely disabling ZH voice buttons on frame 1.
            engine.isLanguageAvailable(localeFor(language))
            return true
        }
        return engine.isLanguageAvailable(localeFor(language))
    }

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val ready = engine.awaitReady()
        if (!ready) {
            logSystemTtsWarning("Không thể khởi tạo giọng đọc hệ thống Android.")
            return
        }
        val utteranceId = "wordway_sys_${utteranceCounter.incrementAndGet()}"
        try {
            engine.speakAndAwait(
                text = cleaned,
                locale = localeFor(language),
                speechRate = speechRate,
                utteranceId = utteranceId,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            logSystemTtsWarning("Android TextToSpeech phát lỗi: ${err.message}", err)
        }
    }

    override fun stop() {
        engine.stop()
    }

    fun shutdown() {
        engine.shutdown()
    }

    companion object {
        fun localeFor(language: LanguageCode): Locale =
            when (language) {
                LanguageCode.VI -> Locale.forLanguageTag("vi-VN")
                LanguageCode.EN -> Locale.US
                LanguageCode.JA -> Locale.JAPANESE
                LanguageCode.KO -> Locale.KOREAN
                LanguageCode.FR -> Locale.FRENCH
                LanguageCode.ZH -> Locale.SIMPLIFIED_CHINESE
            }
    }
}
