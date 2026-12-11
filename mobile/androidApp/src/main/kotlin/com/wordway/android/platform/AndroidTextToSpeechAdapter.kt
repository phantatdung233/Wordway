package com.wordway.android.platform

import android.content.Context
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.speech.TextToSpeechPort
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Thread-safe continuation tracker bridging [UtteranceProgressListener] callbacks (`onDone`,
 * `onError`, and `onStop` for `QUEUE_FLUSH` interruptions) back to suspending callers cleanly.
 */
internal class TtsUtteranceContinuationRegistry {
    private val pending = ConcurrentHashMap<String, CancellableContinuation<Unit>>()

    fun register(
        utteranceId: String,
        continuation: CancellableContinuation<Unit>,
    ) {
        pending[utteranceId] = continuation
    }

    fun remove(utteranceId: String) {
        pending.remove(utteranceId)
    }

    fun onDone(utteranceId: String?) {
        complete(utteranceId)
    }

    fun onError(utteranceId: String?) {
        complete(utteranceId)
    }

    fun onStop(utteranceId: String?) {
        complete(utteranceId)
    }

    fun clearAndCompleteAll() {
        val keys = pending.keys.toList()
        keys.forEach { key -> complete(key) }
    }

    fun pendingCount(): Int = pending.size

    private fun complete(utteranceId: String?) {
        val id = utteranceId ?: return
        val cont = pending.remove(id) ?: return
        if (cont.isActive) {
            cont.resume(Unit)
        }
    }
}

/**
 * Native Android TextToSpeech adapter satisfying KMP TextToSpeechPort (F-16..F-20, EC-09).
 *
 * Keeps all blocking Binder IPC (`isLanguageAvailable`, `setLanguage`, `speak`, `stop`) off the
 * Android main thread and caches per-locale availability and active locale to eliminate UI and
 * audio stutters when switching languages.
 */
class AndroidTextToSpeechAdapter(
    context: Context,
    private val onMissingLocaleMessage: ((String) -> Unit)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TextToSpeechPort {
    private val registry = TtsUtteranceContinuationRegistry()
    private val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val localeAvailabilityCache = ConcurrentHashMap<LanguageCode, Int>()
    private val localeLock = Any()
    private var activeLocale: Locale? = null
    private var activeVoiceId: String? = null
    private var activeSpeechRate: Float? = null

    private val _lastErrorMessageVi = MutableStateFlow<String?>(null)
    val lastErrorMessageVi: StateFlow<String?> = _lastErrorMessageVi.asStateFlow()

    @Volatile
    private var ready: Boolean = false

    private val engine: TextToSpeech =
        TextToSpeech(context.applicationContext) { status ->
            val initialized = status == TextToSpeech.SUCCESS
            ready = initialized
            if (initialized) {
                ioScope.launch { warmLocaleAvailabilityCache() }
            }
        }.apply {
            setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        registry.onDone(utteranceId)
                    }

                    override fun onStop(
                        utteranceId: String?,
                        interrupted: Boolean,
                    ) {
                        registry.onStop(utteranceId)
                    }

                    // Required abstract method on Android UtteranceProgressListener despite API 21 deprecation.
                    @Deprecated("Deprecated in Android SDK", ReplaceWith("onError(utteranceId, errorCode)"))
                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        registry.onError(utteranceId)
                    }

                    override fun onError(
                        utteranceId: String?,
                        errorCode: Int,
                    ) {
                        registry.onError(utteranceId)
                    }
                },
            )
        }

    override fun hasVoiceFor(language: LanguageCode): Boolean {
        if (!ready) return false
        localeAvailabilityCache[language]?.let { cached ->
            return isLocaleReady(cached)
        }
        if (isOnMainThread()) {
            ioScope.launch { queryAndCacheAvailability(language) }
            return true
        }
        return isLocaleReady(queryAndCacheAvailability(language))
    }

    override suspend fun prefetch(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        if (!ready || text.isBlank()) return
        withContext(ioDispatcher) {
            val availability = queryAndCacheAvailability(language)
            if (!isLocaleReady(availability) || registry.pendingCount() > 0) {
                return@withContext
            }
            val locale = language.toAndroidLocale()
            synchronized(localeLock) {
                if (registry.pendingCount() == 0 && activeLocale != locale) {
                    runCatching { engine.language = locale }
                    activeLocale = locale
                    activeVoiceId = null
                }
            }
        }
    }

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        if (!ready || text.isBlank()) return

        val locale = language.toAndroidLocale()
        val localeReady =
            withContext(ioDispatcher) {
                val localeAvailability = queryAndCacheAvailability(language)
                if (!isLocaleReady(localeAvailability)) {
                    false
                } else {
                    synchronized(localeLock) {
                        if (activeLocale != locale) {
                            engine.language = locale
                            activeLocale = locale
                            activeVoiceId = null
                        }
                        val normalizedVoice = voiceId?.trim()?.takeIf { it.isNotEmpty() }
                        if (normalizedVoice != activeVoiceId) {
                            if (normalizedVoice != null) {
                                engine.voices?.firstOrNull { it.name == normalizedVoice }?.let { engine.voice = it }
                            }
                            activeVoiceId = normalizedVoice
                        }
                        if (activeSpeechRate != speechRate) {
                            engine.setSpeechRate(speechRate)
                            activeSpeechRate = speechRate
                        }
                    }
                    true
                }
            }
        if (!localeReady) {
            val message = missingLocaleMessageVi(language)
            _lastErrorMessageVi.value = message
            runCatching { Log.w(TTS_LOG_TAG, message) }
            runCatching { onMissingLocaleMessage?.invoke(message) }
            return
        }
        _lastErrorMessageVi.value = null

        val utteranceId = UUID.randomUUID().toString()
        withContext(ioDispatcher) {
            suspendCancellableCoroutine { cont ->
                registry.register(utteranceId, cont)
                cont.invokeOnCancellation {
                    registry.remove(utteranceId)
                    stopEngineOffMain()
                }
                val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                if (queued != TextToSpeech.SUCCESS) {
                    registry.onError(utteranceId)
                }
            }
        }
    }

    override fun stop() {
        registry.clearAndCompleteAll()
        stopEngineOffMain()
    }

    fun shutdown() {
        ioScope.cancel()
        registry.clearAndCompleteAll()
        runCatching { engine.stop() }
        runCatching { engine.shutdown() }
        localeAvailabilityCache.clear()
        synchronized(localeLock) {
            activeLocale = null
            activeVoiceId = null
            activeSpeechRate = null
        }
        ready = false
    }

    private fun stopEngineOffMain() {
        if (isOnMainThread()) {
            ioScope.launch { runCatching { engine.stop() } }
        } else {
            runCatching { engine.stop() }
        }
    }

    private fun warmLocaleAvailabilityCache() {
        LanguageCode.entries.forEach { lang ->
            if (ready) {
                queryAndCacheAvailability(lang)
            }
        }
    }

    private fun queryAndCacheAvailability(language: LanguageCode): Int {
        localeAvailabilityCache[language]?.let { return it }
        val availability =
            runCatching {
                engine.isLanguageAvailable(language.toAndroidLocale())
            }.getOrDefault(TextToSpeech.LANG_MISSING_DATA)
        localeAvailabilityCache[language] = availability
        return availability
    }

    private fun isOnMainThread(): Boolean =
        runCatching {
            Looper.getMainLooper()?.thread === Thread.currentThread()
        }.getOrDefault(false)

    private fun LanguageCode.toAndroidLocale(): Locale =
        when (this) {
            LanguageCode.VI -> Locale.forLanguageTag("vi-VN")
            LanguageCode.EN -> Locale.US
            LanguageCode.JA -> Locale.JAPAN
            LanguageCode.KO -> Locale.KOREA
            LanguageCode.ZH -> Locale.SIMPLIFIED_CHINESE
            LanguageCode.FR -> Locale.FRANCE
        }

    companion object {
        private const val TTS_LOG_TAG = "WordwayAndroidTts"

        internal fun isLocaleReady(availabilityCode: Int): Boolean = availabilityCode >= TextToSpeech.LANG_AVAILABLE

        internal fun missingLocaleMessageVi(language: LanguageCode): String =
            "Máy chưa có giọng hệ thống cho ${WordwayDisplayLabels.languageNameVi(language)}. " +
                "Hãy tải gói Giọng đọc ngoại tuyến trong Cài đặt."
    }
}
