package com.wordway.shared.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared KMP ViewModel exposing SKIE-friendly StateFlow<WordwayUiState>
 * for Jetpack Compose (Android) and SwiftUI (iOS).
 */
class WordwayViewModel(
    private val core: WordwayCore,
) : AutoCloseable {
    private val _uiState = MutableStateFlow(core.state.value)
    val uiState: StateFlow<WordwayUiState> = _uiState.asStateFlow()

    private val unsubscribe: () -> Unit = core.addStateListener { updatedCoreState ->
        _uiState.value = updatedCoreState.copy(lastError = null)
    }

    fun createTrack(
        targetLanguage: TargetLanguage,
        level: Level,
        dailyReviewCap: Int = WordwayCore.DEFAULT_DAILY_REVIEW_CAP,
        activate: Boolean = true,
    ) {
        applyResult(
            core.createTrack(
                targetLanguage = targetLanguage,
                level = level,
                dailyReviewCap = dailyReviewCap,
                activate = activate,
            ),
        )
    }

    fun switchActiveTrack(trackId: String) {
        applyResult(core.switchActiveTrack(trackId))
    }

    fun updateTrackLevel(trackId: String, level: Level) {
        applyResult(core.updateTrackLevel(trackId, level))
    }

    fun updateTrackDailyReviewCap(trackId: String, dailyReviewCap: Int) {
        applyResult(core.updateTrackDailyReviewCap(trackId, dailyReviewCap))
    }

    fun recordDeviceTier(
        tier: DeviceTier,
        offlineBenchmarkPassed: Boolean? = null,
    ) {
        core.recordDeviceTier(tier = tier, offlineBenchmarkPassed = offlineBenchmarkPassed)
    }

    fun selectProcessingMode(mode: ProcessingMode) {
        applyResult(core.setProcessingMode(mode))
    }

    fun recordConsent(
        type: ConsentType,
        decision: ConsentDecision,
        policyVersion: String = WordwayCore.DEFAULT_CONSENT_POLICY_VERSION,
    ) {
        core.recordConsent(
            type = type,
            decision = decision,
            policyVersion = policyVersion,
        )
    }

    fun updateSettings(
        autoSave: Boolean? = null,
        batterySaver: Boolean? = null,
        handsFree: Boolean? = null,
    ) {
        core.updateSettings(
            autoSave = autoSave,
            batterySaver = batterySaver,
            handsFree = handsFree,
        )
    }

    fun dismissError() {
        _uiState.value = _uiState.value.copy(lastError = null)
    }

    override fun close() {
        unsubscribe()
    }

    private fun <T> applyResult(result: CoreResult<T>) {
        when (result) {
            is CoreResult.Success -> {
                _uiState.value = core.state.value.copy(lastError = null)
            }
            is CoreResult.Failure -> {
                _uiState.value = core.state.value.copy(lastError = result.error)
            }
        }
    }
}
