package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPacksUiState
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.speech.OnnxSpeechPackRouter
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TextToSpeechPort
import java.util.concurrent.atomic.AtomicLong

/**
 * Strict readiness gates ensuring mandatory AI, TTS, and ASR models finish downloading and
 * verifying before features that rely on them can execute (`ADR-0010`).
 */
object AndroidModelReadinessPolicy {
    fun isTtsReady(modelPacksState: ModelPacksUiState): Boolean =
        modelPacksState.speechPackItems.any {
            it.descriptor.packRole == ModelPackRole.SPEECH_TTS && it.stage is PackStage.Installed
        }

    fun isAnyAsrReady(modelPacksState: ModelPacksUiState): Boolean =
        modelPacksState.speechPackItems.any {
            it.descriptor.packRole == ModelPackRole.SPEECH_ASR && it.stage is PackStage.Installed
        }

    fun isAsrReadyFor(
        language: LanguageCode,
        modelPacksState: ModelPacksUiState,
    ): Boolean {
        val installedIds =
            modelPacksState.speechPackItems
                .asSequence()
                .filter { it.descriptor.packRole == ModelPackRole.SPEECH_ASR && it.stage is PackStage.Installed }
                .map { it.descriptor.id }
                .toSet()
        return when (language) {
            LanguageCode.VI ->
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID in installedIds ||
                    ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID in installedIds
            LanguageCode.EN,
            LanguageCode.JA,
            LanguageCode.KO,
            LanguageCode.ZH,
            LanguageCode.FR,
            -> ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID in installedIds
        }
    }

    fun isCoreAiReady(
        processingMode: ProcessingMode,
        modelPacksState: ModelPacksUiState,
    ): Boolean = processingMode == ProcessingMode.CLOUD || modelPacksState.isOfflineCoreReady

    fun isAllRequiredModelsReady(
        processingMode: ProcessingMode,
        modelPacksState: ModelPacksUiState,
    ): Boolean =
        isCoreAiReady(processingMode, modelPacksState) &&
            isTtsReady(modelPacksState) &&
            isAnyAsrReady(modelPacksState)

    fun ttsBlockedMessageVi(modelPacksState: ModelPacksUiState): String {
        val ttsItems =
            modelPacksState.speechPackItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_TTS }
        return formatPackWaitingMessageVi(
            items = ttsItems,
            fallbackLabel = "Giọng đọc (TTS)",
            actionTail = "để phát âm",
        )
    }

    fun asrBlockedMessageVi(
        language: LanguageCode,
        modelPacksState: ModelPacksUiState,
    ): String {
        val candidateIds =
            when (language) {
                LanguageCode.VI ->
                    setOf(
                        ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                        ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                    )
                else -> setOf(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID)
            }
        val items =
            modelPacksState.speechPackItems.filter { it.descriptor.id in candidateIds }
        val activeProgress = findActiveTransferMessage(items, "Nhận diện giọng nói", "để dùng micro")
        if (activeProgress != null) return activeProgress
        if (language != LanguageCode.VI && isAnyAsrReady(modelPacksState)) {
            return "Cần tải gói Nghe đa ngôn ngữ để nhận diện ${WordwayDisplayLabels.languageNameVi(language)}."
        }
        return "Cần tải xong gói Nhận diện giọng nói (ASR) trong Cài đặt để dùng micro."
    }

    fun askBlockedMessageVi(
        processingMode: ProcessingMode,
        modelPacksState: ModelPacksUiState,
    ): String {
        if (!isCoreAiReady(processingMode, modelPacksState)) {
            val activeCore =
                modelPacksState.visibleV1Items.filter { it.descriptor.id == modelPacksState.activeCorePackId }
            val candidates = activeCore.ifEmpty { modelPacksState.visibleV1Items }
            return formatPackWaitingMessageVi(
                items = candidates,
                fallbackLabel = "Trợ lý AI ngoại tuyến",
                actionTail = "hoặc chuyển sang AI đám mây",
            )
        }
        if (!isTtsReady(modelPacksState)) {
            return ttsBlockedMessageVi(modelPacksState)
        }
        if (!isAnyAsrReady(modelPacksState)) {
            val asrItems =
                modelPacksState.speechPackItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_ASR }
            return formatPackWaitingMessageVi(
                items = asrItems,
                fallbackLabel = "Nhận diện giọng nói (ASR)",
                actionTail = "để hỏi và học từ",
            )
        }
        return ""
    }

    private fun formatPackWaitingMessageVi(
        items: List<ModelPackItemUi>,
        fallbackLabel: String,
        actionTail: String,
    ): String {
        findActiveTransferMessage(items, fallbackLabel, actionTail)?.let { return it }
        return "Cần tải xong gói $fallbackLabel trong Cài đặt $actionTail."
    }

    private fun findActiveTransferMessage(
        items: List<ModelPackItemUi>,
        fallbackLabel: String,
        actionTail: String,
    ): String? {
        val downloading = items.firstOrNull { it.stage is PackStage.Downloading }
        if (downloading != null) {
            val title = WordwayDisplayLabels.offlinePackFriendlyTitleVi(downloading.descriptor.id)
            return "Đang tải $title (${downloading.percent}%). Chờ tải xong $actionTail."
        }
        val verifying = items.firstOrNull { it.stage is PackStage.Verifying }
        if (verifying != null) {
            val title = WordwayDisplayLabels.offlinePackFriendlyTitleVi(verifying.descriptor.id)
            return "Đang hoàn tất $title. Chờ giây lát $actionTail."
        }
        if (items.isEmpty()) {
            return "Cần tải xong gói $fallbackLabel trong Cài đặt $actionTail."
        }
        return null
    }
}

/**
 * Enforces full TTS ModelPack installation before allowing speech playback so background-downloading
 * or uninstalled packs never silently fall back to system speech.
 */
class StrictModelPackTtsPort(
    private val delegate: TextToSpeechPort,
    private val modelPacksStateProvider: () -> ModelPacksUiState,
    private val onBlocked: (String) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val noticeCooldownMs: Long = DEFAULT_NOTICE_COOLDOWN_MS,
) : TextToSpeechPort {
    private val lastNoticeAtMs = AtomicLong(Long.MIN_VALUE / 2L)

    override fun hasVoiceFor(language: LanguageCode): Boolean {
        val state = modelPacksStateProvider()
        return AndroidModelReadinessPolicy.isTtsReady(state) && delegate.hasVoiceFor(language)
    }

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        if (text.isBlank()) return
        val state = modelPacksStateProvider()
        if (!AndroidModelReadinessPolicy.isTtsReady(state)) {
            emitNoticeIfAllowed(AndroidModelReadinessPolicy.ttsBlockedMessageVi(state))
            return
        }
        delegate.speak(
            text = text,
            language = language,
            speechRate = speechRate,
            voiceId = voiceId,
        )
    }

    override suspend fun prefetch(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        if (text.isBlank()) return
        if (!AndroidModelReadinessPolicy.isTtsReady(modelPacksStateProvider())) return
        delegate.prefetch(
            text = text,
            language = language,
            speechRate = speechRate,
            voiceId = voiceId,
        )
    }

    override fun stop() {
        delegate.stop()
    }

    private fun emitNoticeIfAllowed(message: String) {
        val now = nowMs()
        val prev = lastNoticeAtMs.get()
        if (now - prev >= noticeCooldownMs && lastNoticeAtMs.compareAndSet(prev, now)) {
            onBlocked(message)
        }
    }

    companion object {
        private const val DEFAULT_NOTICE_COOLDOWN_MS = 1_500L
    }
}

/**
 * Enforces full ASR ModelPack installation before opening microphone recognition so partial or
 * background-downloading ASR packs never run unready or fall back to unintended modes.
 */
class StrictModelPackAsrPort(
    private val delegate: SpeechRecognizerPort,
    private val modelPacksStateProvider: () -> ModelPacksUiState,
    private val onBlocked: (String) -> Unit,
) : SpeechRecognizerPort {
    override fun isAvailable(language: LanguageCode): Boolean {
        val state = modelPacksStateProvider()
        return AndroidModelReadinessPolicy.isAsrReadyFor(language, state) && delegate.isAvailable(language)
    }

    override suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult {
        val language = OnnxSpeechPackRouter.parseLanguageTag(languageTag) ?: LanguageCode.VI
        val state = modelPacksStateProvider()
        if (!AndroidModelReadinessPolicy.isAsrReadyFor(language, state)) {
            val message = AndroidModelReadinessPolicy.asrBlockedMessageVi(language, state)
            onBlocked(message)
            return SpeechRecognitionResult.Failed(
                reason = message,
                shouldFallbackToAudio = false,
            )
        }
        return delegate.listenOnce(
            languageTag = languageTag,
            onPartial = onPartial,
            onRmsChanged = onRmsChanged,
        )
    }

    override fun stopListening() {
        delegate.stopListening()
    }

    override fun cancel() {
        delegate.cancel()
    }
}
