package com.wordway.android.platform

import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.DiagnosticSpeechRecognizerPort
import com.wordway.shared.core.speech.SpeechEngineIds
import com.wordway.shared.core.speech.SpeechPackRouter
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val MLKIT_ASR_LOG_TAG = "WordwayMlKitAsr"
private const val DEFAULT_DOWNLOAD_WAIT_MS = 1_500L

private fun logMlKitAsrWarning(
    message: String,
    error: Throwable? = null,
) {
    runCatching {
        if (error != null) {
            Log.w(MLKIT_ASR_LOG_TAG, message, error)
        } else {
            Log.w(MLKIT_ASR_LOG_TAG, message)
        }
    }
}

internal sealed interface MlKitDownloadOutcome {
    data object Completed : MlKitDownloadOutcome

    data object InProgress : MlKitDownloadOutcome

    data class Failed(
        val reason: String,
    ) : MlKitDownloadOutcome
}

internal sealed interface MlKitRecognitionEvent {
    data class Partial(
        val text: String,
    ) : MlKitRecognitionEvent

    data class Final(
        val text: String,
    ) : MlKitRecognitionEvent

    data class AudioLevel(
        val normalizedLevel: Float,
    ) : MlKitRecognitionEvent

    data object Completed : MlKitRecognitionEvent

    data class Failed(
        val reason: String,
    ) : MlKitRecognitionEvent
}

internal interface MlKitGenAiSpeechClient : AutoCloseable {
    suspend fun checkStatus(locale: Locale): Int

    suspend fun downloadModel(locale: Locale): MlKitDownloadOutcome

    fun startRecognition(locale: Locale): Flow<MlKitRecognitionEvent>

    suspend fun stopRecognition(locale: Locale)
}

internal class AndroidMlKitGenAiSpeechClient : MlKitGenAiSpeechClient {
    private val clientsLock = Any()
    private val clientsByTag = mutableMapOf<String, SpeechRecognizer>()
    private val activeDownloads = ConcurrentHashMap<String, Boolean>()
    private val mlKitExecutor: Executor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "WordwayMlKitAsr").apply { isDaemon = true }
        }
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun getOrCreateClient(locale: Locale): SpeechRecognizer {
        val tag = locale.toLanguageTag()
        synchronized(clientsLock) {
            clientsByTag[tag]?.let { return it }
            val created =
                SpeechRecognition.getClient(
                    speechRecognizerOptions {
                        this.locale = locale
                        this.executor = mlKitExecutor
                    },
                )
            clientsByTag[tag] = created
            return created
        }
    }

    override suspend fun checkStatus(locale: Locale): Int = getOrCreateClient(locale).checkStatus()

    override suspend fun downloadModel(locale: Locale): MlKitDownloadOutcome {
        val tag = locale.toLanguageTag()
        val client = getOrCreateClient(locale)
        val outcome =
            withTimeoutOrNull(DEFAULT_DOWNLOAD_WAIT_MS) {
                runDownloadCollection(client)
            }
        if (outcome != null) {
            return outcome
        }
        if (activeDownloads.putIfAbsent(tag, true) == null) {
            downloadScope.launch {
                try {
                    runDownloadCollection(client)
                } finally {
                    activeDownloads.remove(tag)
                }
            }
        }
        return MlKitDownloadOutcome.InProgress
    }

    private suspend fun runDownloadCollection(client: SpeechRecognizer): MlKitDownloadOutcome {
        var result: MlKitDownloadOutcome = MlKitDownloadOutcome.Completed
        try {
            client.download().collect { status ->
                when (status) {
                    is DownloadStatus.DownloadFailed -> {
                        val err = status.e
                        result =
                            MlKitDownloadOutcome.Failed(
                                "ML Kit tải mô hình thất bại (${err.errorCode}): ${err.message ?: "lỗi tải"}",
                            )
                    }
                    else -> Unit
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: GenAiException) {
            result =
                MlKitDownloadOutcome.Failed(
                    "ML Kit tải mô hình thất bại (${err.errorCode}): ${err.message ?: "lỗi GenAI"}",
                )
        } catch (err: Throwable) {
            result =
                MlKitDownloadOutcome.Failed(
                    "ML Kit tải mô hình thất bại (${err.javaClass.simpleName}): ${err.message ?: "lỗi"}",
                )
        }
        return result
    }

    override fun startRecognition(locale: Locale): Flow<MlKitRecognitionEvent> =
        flow {
            val client = getOrCreateClient(locale)
            val audioSource = AudioSource.fromMic()
            try {
                val request =
                    speechRecognizerRequest {
                        this.audioSource = audioSource
                    }
                client
                    .startRecognition(request)
                    .catch { err ->
                        emit(
                            MlKitRecognitionEvent.Failed(
                                formatGenAiError(err, "ML Kit nhận diện thất bại"),
                            ),
                        )
                    }.collect { response ->
                        when (response) {
                            is SpeechRecognizerResponse.PartialTextResponse ->
                                emit(MlKitRecognitionEvent.Partial(response.text))
                            is SpeechRecognizerResponse.FinalTextResponse ->
                                emit(MlKitRecognitionEvent.Final(response.text))
                            is SpeechRecognizerResponse.AudioLevelResponse ->
                                emit(
                                    MlKitRecognitionEvent.AudioLevel(
                                        (response.audioLevel.coerceIn(0, 100)) / 100f,
                                    ),
                                )
                            is SpeechRecognizerResponse.ErrorResponse ->
                                emit(
                                    MlKitRecognitionEvent.Failed(
                                        formatGenAiError(response.e, "ML Kit nhận diện lỗi"),
                                    ),
                                )
                            SpeechRecognizerResponse.CompletedResponse ->
                                emit(MlKitRecognitionEvent.Completed)
                        }
                    }
            } finally {
                runCatching { audioSource.close() }
            }
        }

    override suspend fun stopRecognition(locale: Locale) {
        val tag = locale.toLanguageTag()
        val client = synchronized(clientsLock) { clientsByTag[tag] } ?: return
        client.stopRecognition()
    }

    override fun close() {
        downloadScope.cancel()
        val snapshot =
            synchronized(clientsLock) {
                val list = clientsByTag.values.toList()
                clientsByTag.clear()
                list
            }
        snapshot.forEach { client -> runCatching { client.close() } }
    }

    private fun formatGenAiError(
        err: Throwable,
        prefix: String,
    ): String =
        if (err is GenAiException) {
            "$prefix (${err.errorCode}): ${err.message ?: "lỗi GenAI"}"
        } else {
            "$prefix (${err.javaClass.simpleName}): ${err.message ?: "không rõ"}"
        }
}

/**
 * Diagnostic Android ASR cascade (`ADR-0016`):
 * 1. ML Kit GenAI `SpeechRecognition` (`FeatureStatus.AVAILABLE` / on-demand `DOWNLOADABLE`).
 * 2. Android OS [AndroidSpeechRecognizerPortAdapter] (`SpeechRecognizer`).
 * 3. `SpeechRecognitionResult.Failed(..., shouldFallbackToAudio = true)` so Ask mode triggers
 *    Gemma 4 direct multimodal audio understanding (`ADR-0007`).
 */
class AndroidMlKitSpeechRecognizerAdapter internal constructor(
    private val mlKitClient: MlKitGenAiSpeechClient,
    private val fallbackSystemPort: SpeechRecognizerPort,
    private val hasRecordPermission: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DiagnosticSpeechRecognizerPort {
    constructor(
        speechAdapter: AndroidSpeechRecognizerAdapter,
        fallbackSystemPort: SpeechRecognizerPort,
    ) : this(
        mlKitClient = AndroidMlKitGenAiSpeechClient(),
        fallbackSystemPort = fallbackSystemPort,
        hasRecordPermission = { speechAdapter.hasRecordAudioPermission() },
    )

    private val _lastEngineUsed = MutableStateFlow<String?>(null)
    override val lastEngineUsed: StateFlow<String?> = _lastEngineUsed.asStateFlow()

    private val _lastFallbackReason = MutableStateFlow<String?>(null)
    override val lastFallbackReason: StateFlow<String?> = _lastFallbackReason.asStateFlow()

    private val cachedMlKitStatus = ConcurrentHashMap<LanguageCode, Int>()
    private val probeScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val activeLock = Any()
    private var activeLocale: Locale? = null
    private var activeMlKitJob: Job? = null
    private val cancelRequested = AtomicBoolean(false)

    override fun isAvailable(language: LanguageCode): Boolean {
        if (!hasRecordPermission()) {
            return false
        }
        val mlKitStatus = cachedMlKitStatus[language]
        if (mlKitStatus == FeatureStatus.AVAILABLE) {
            return true
        }
        if (mlKitStatus == null) {
            probeLanguageAsync(language)
        }
        return fallbackSystemPort.isAvailable(language)
    }

    fun probeLanguageAsync(language: LanguageCode) {
        if (!hasRecordPermission()) return
        probeScope.launch {
            try {
                refreshAvailability(language)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                logMlKitAsrWarning("ML Kit probeLanguageAsync lỗi (${language.isoCode}): ${err.message}", err)
            }
        }
    }

    suspend fun refreshAvailability(language: LanguageCode): Int {
        val locale = localeForLanguage(language)
        return try {
            val status = withContext(ioDispatcher) { mlKitClient.checkStatus(locale) }
            cachedMlKitStatus[language] = status
            status
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            logMlKitAsrWarning("ML Kit checkStatus lỗi (${language.isoCode}): ${err.message}", err)
            cachedMlKitStatus[language] = FeatureStatus.UNAVAILABLE
            FeatureStatus.UNAVAILABLE
        }
    }

    override suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult {
        if (!hasRecordPermission()) {
            return SpeechRecognitionResult.Unavailable("Cần cấp quyền Micro để nhận diện giọng nói.")
        }
        cancelRequested.set(false)
        val language = SpeechPackRouter.parseLanguageTag(languageTag) ?: LanguageCode.VI
        val locale = localeForTag(languageTag, language)

        var mlKitFailureReason: String? = null
        val initialStatus =
            try {
                withContext(ioDispatcher) { mlKitClient.checkStatus(locale) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                mlKitFailureReason =
                    "ML Kit checkStatus lỗi (${err.javaClass.simpleName}): ${err.message ?: "không rõ"}"
                logMlKitAsrWarning(mlKitFailureReason, err)
                FeatureStatus.UNAVAILABLE
            }
        cachedMlKitStatus[language] = initialStatus

        val effectiveStatus =
            when (initialStatus) {
                FeatureStatus.AVAILABLE -> FeatureStatus.AVAILABLE
                FeatureStatus.DOWNLOADABLE -> {
                    when (val dl = withContext(ioDispatcher) { mlKitClient.downloadModel(locale) }) {
                        MlKitDownloadOutcome.Completed -> {
                            cachedMlKitStatus[language] = FeatureStatus.AVAILABLE
                            FeatureStatus.AVAILABLE
                        }
                        MlKitDownloadOutcome.InProgress -> {
                            mlKitFailureReason =
                                "ML Kit GenAI đang tải gói ngôn ngữ (${language.isoCode}) — chuyển sang hệ thống."
                            FeatureStatus.DOWNLOADING
                        }
                        is MlKitDownloadOutcome.Failed -> {
                            mlKitFailureReason = dl.reason
                            FeatureStatus.UNAVAILABLE
                        }
                    }
                }
                FeatureStatus.DOWNLOADING -> {
                    mlKitFailureReason = "ML Kit GenAI đang tải gói ngôn ngữ (${language.isoCode})."
                    FeatureStatus.DOWNLOADING
                }
                else -> {
                    if (mlKitFailureReason == null) {
                        mlKitFailureReason =
                            "ML Kit GenAI chưa hỗ trợ ngoại tuyến cho '${language.isoCode}' (status=$initialStatus)."
                    }
                    FeatureStatus.UNAVAILABLE
                }
            }

        if (cancelRequested.get()) {
            return SpeechRecognitionResult.Cancelled
        }

        if (effectiveStatus == FeatureStatus.AVAILABLE) {
            when (
                val mlKitOutcome =
                    runMlKitRecognition(
                        locale = locale,
                        onPartial = onPartial,
                        onRmsChanged = onRmsChanged,
                    )
            ) {
                is MlKitRunOutcome.Success -> {
                    _lastEngineUsed.value = SpeechEngineIds.ENGINE_MLKIT_GENAI_ASR
                    _lastFallbackReason.value = null
                    return SpeechRecognitionResult.Transcript(mlKitOutcome.text)
                }
                MlKitRunOutcome.EmptyNoError -> {
                    _lastEngineUsed.value = SpeechEngineIds.ENGINE_MLKIT_GENAI_ASR
                    _lastFallbackReason.value = null
                    return SpeechRecognitionResult.Failed(
                        reason = "Chưa nghe rõ lời nói — thử nói lại nhé.",
                        shouldFallbackToAudio = false,
                    )
                }
                MlKitRunOutcome.Cancelled -> return SpeechRecognitionResult.Cancelled
                is MlKitRunOutcome.Error -> {
                    mlKitFailureReason = mlKitOutcome.reason
                    logMlKitAsrWarning("ML Kit ASR fallback -> OS: ${mlKitOutcome.reason}")
                }
            }
        }

        if (cancelRequested.get()) {
            return SpeechRecognitionResult.Cancelled
        }

        val systemResult = fallbackSystemPort.listenOnce(languageTag, onPartial, onRmsChanged)
        return when (systemResult) {
            is SpeechRecognitionResult.Transcript -> {
                _lastEngineUsed.value = SpeechEngineIds.ENGINE_SYSTEM_ASR
                _lastFallbackReason.value = mlKitFailureReason
                systemResult
            }
            SpeechRecognitionResult.Cancelled -> SpeechRecognitionResult.Cancelled
            is SpeechRecognitionResult.Unavailable -> {
                val combinedReason =
                    listOfNotNull(mlKitFailureReason, systemResult.reason).joinToString(" -> ")
                _lastEngineUsed.value = SpeechEngineIds.ENGINE_SYSTEM_ASR
                _lastFallbackReason.value = combinedReason
                SpeechRecognitionResult.Failed(
                    reason = combinedReason,
                    shouldFallbackToAudio = hasRecordPermission(),
                )
            }
            is SpeechRecognitionResult.Failed -> {
                val combinedReason =
                    listOfNotNull(mlKitFailureReason, systemResult.reason).joinToString(" -> ")
                _lastEngineUsed.value = SpeechEngineIds.ENGINE_SYSTEM_ASR
                _lastFallbackReason.value = combinedReason
                SpeechRecognitionResult.Failed(
                    reason = systemResult.reason,
                    shouldFallbackToAudio = systemResult.shouldFallbackToAudio,
                )
            }
        }
    }

    private sealed interface MlKitRunOutcome {
        data class Success(
            val text: String,
        ) : MlKitRunOutcome

        data object EmptyNoError : MlKitRunOutcome

        data object Cancelled : MlKitRunOutcome

        data class Error(
            val reason: String,
        ) : MlKitRunOutcome
    }

    private suspend fun runMlKitRecognition(
        locale: Locale,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): MlKitRunOutcome {
        var finalText: String? = null
        var lastPartial = ""
        var errorMessage: String? = null
        try {
            withContext(ioDispatcher) {
                val currentJob = coroutineContext[Job]
                synchronized(activeLock) {
                    activeLocale = locale
                    activeMlKitJob = currentJob
                }
                mlKitClient.startRecognition(locale).collect { event ->
                    when (event) {
                        is MlKitRecognitionEvent.Partial -> {
                            lastPartial = event.text
                            onPartial(event.text)
                        }
                        is MlKitRecognitionEvent.Final -> {
                            finalText = event.text
                        }
                        is MlKitRecognitionEvent.AudioLevel -> {
                            onRmsChanged(event.normalizedLevel)
                        }
                        is MlKitRecognitionEvent.Failed -> {
                            errorMessage = event.reason
                        }
                        MlKitRecognitionEvent.Completed -> Unit
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            if (cancelRequested.get()) {
                return MlKitRunOutcome.Cancelled
            }
            throw cancelled
        } catch (err: Throwable) {
            return MlKitRunOutcome.Error(
                "ML Kit nhận diện lỗi (${err.javaClass.simpleName}): ${err.message ?: "không rõ"}",
            )
        } finally {
            synchronized(activeLock) {
                activeLocale = null
                activeMlKitJob = null
            }
        }

        if (cancelRequested.get()) {
            return MlKitRunOutcome.Cancelled
        }
        errorMessage?.let { reason ->
            return MlKitRunOutcome.Error(reason)
        }
        val transcript = (finalText ?: lastPartial).trim()
        return if (transcript.isNotEmpty()) {
            MlKitRunOutcome.Success(transcript)
        } else {
            MlKitRunOutcome.EmptyNoError
        }
    }

    override fun stopListening() {
        val localeSnapshot = synchronized(activeLock) { activeLocale }
        if (localeSnapshot != null) {
            probeScope.launch {
                try {
                    mlKitClient.stopRecognition(localeSnapshot)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Throwable) {
                    logMlKitAsrWarning("ML Kit stopRecognition lỗi: ${err.message}", err)
                }
            }
        }
        fallbackSystemPort.stopListening()
    }

    override fun cancel() {
        cancelRequested.set(true)
        val jobToCancel =
            synchronized(activeLock) {
                val job = activeMlKitJob
                activeMlKitJob = null
                activeLocale = null
                job
            }
        jobToCancel?.cancel()
        fallbackSystemPort.cancel()
    }

    fun shutdown() {
        cancel()
        probeScope.cancel()
        runCatching { mlKitClient.close() }
    }

    private fun localeForLanguage(language: LanguageCode): Locale =
        when (language) {
            LanguageCode.VI -> Locale.forLanguageTag("vi-VN")
            LanguageCode.EN -> Locale.US
            LanguageCode.JA -> Locale.JAPANESE
            LanguageCode.KO -> Locale.KOREAN
            LanguageCode.FR -> Locale.FRENCH
            LanguageCode.ZH -> Locale.SIMPLIFIED_CHINESE
        }

    private fun localeForTag(
        rawTag: String,
        fallbackLanguage: LanguageCode,
    ): Locale {
        val trimmed = rawTag.trim()
        if (trimmed.isEmpty()) return localeForLanguage(fallbackLanguage)
        val parsed = Locale.forLanguageTag(trimmed)
        return if (parsed.language.isNullOrBlank()) localeForLanguage(fallbackLanguage) else parsed
    }
}
