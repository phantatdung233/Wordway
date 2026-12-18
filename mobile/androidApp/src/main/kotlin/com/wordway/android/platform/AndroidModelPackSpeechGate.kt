package com.wordway.android.platform

import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPacksUiState
import com.wordway.shared.core.packs.PackStage

/**
 * Readiness gates ensuring mandatory AI models finish downloading and verifying before Ask camera
 * features execute (`ADR-0010`, `ADR-0016`). Neural Supertonic 3 TTS falls back cleanly to OS TTS
 * when uninstalled or evicted, so camera & Ask playback are never blocked on TTS installation.
 */
object AndroidModelReadinessPolicy {
    fun isCoreAiReady(
        processingMode: ProcessingMode,
        modelPacksState: ModelPacksUiState,
    ): Boolean = processingMode == ProcessingMode.CLOUD || modelPacksState.isOfflineCoreReady

    fun isAllRequiredModelsReady(
        processingMode: ProcessingMode,
        modelPacksState: ModelPacksUiState,
    ): Boolean = isCoreAiReady(processingMode, modelPacksState)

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
