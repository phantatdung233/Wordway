package com.wordway.shared.core

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.engine.AskRecord
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.DrainQueuedAsksResult
import com.wordway.shared.core.engine.PronunciationAssessmentContract
import com.wordway.shared.core.review.PronunciationAttemptOutcome
import com.wordway.shared.core.review.PronunciationAttemptRecord
import com.wordway.shared.core.review.RecallOutcome
import com.wordway.shared.core.review.RecallRecord
import com.wordway.shared.core.streak.LearningDay
import com.wordway.shared.core.streak.StreakState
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

    fun reviewQueue(limit: Int? = null): List<Card> = core.reviewQueue(limit)

    fun recordRecall(
        cardId: String,
        source: RecallSource,
        passed: Boolean,
    ): CoreResult<RecallOutcome> = core.recordRecall(
        cardId = cardId,
        source = source,
        passed = passed,
    ).also { result -> applyResult(result) }

    fun recordPronunciationAttempt(
        cardId: String,
        band: Band,
        assessment: PronunciationAssessment? = null,
        audioUri: String? = null,
    ): CoreResult<PronunciationAttemptOutcome> = core.recordPronunciationAttempt(
        cardId = cardId,
        band = band,
        assessment = assessment,
        audioUri = audioUri,
    ).also { result -> applyResult(result) }

    fun recallsForCard(cardId: String): List<RecallRecord> = core.recallsForCard(cardId)

    fun pronunciationHistoryForCard(cardId: String): List<PronunciationAttemptRecord> =
        core.pronunciationHistoryForCard(cardId)

    fun streak(): StreakState = core.streak()

    fun learningDays(): List<LearningDay> = core.learningDays()

    suspend fun submitAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        scenarioId: String? = null,
        trackId: String? = null,
        processingMode: ProcessingMode = core.learner().processingMode,
        isOffline: Boolean = false,
    ): CoreResult<AskSubmissionOutcome> = core.submitAsk(
        questionText = questionText,
        audioUri = audioUri,
        photoUri = photoUri,
        scenarioId = scenarioId,
        trackId = trackId,
        processingMode = processingMode,
        isOffline = isOffline,
    ).also { result -> applyResult(result) }

    suspend fun assessPronunciation(
        referenceTerm: String,
        audioUri: String,
        trackId: String? = null,
        processingMode: ProcessingMode = core.learner().processingMode,
    ): CoreResult<PronunciationAssessmentContract> = core.assessPronunciation(
        referenceTerm = referenceTerm,
        audioUri = audioUri,
        trackId = trackId,
        processingMode = processingMode,
    ).also { result -> applyResult(result) }

    fun deleteQueuedAsk(askId: String) {
        applyResult(core.deleteQueuedAsk(askId))
    }

    suspend fun drainQueuedAsks(): CoreResult<DrainQueuedAsksResult> =
        core.drainQueuedAsks().also { result -> applyResult(result) }

    suspend fun cancelAsk(askId: String): CoreResult<AskRecord> =
        core.cancelAsk(askId).also { result -> applyResult(result) }

    suspend fun withdrawCloudConsent(
        policyVersion: String = WordwayCore.DEFAULT_CONSENT_POLICY_VERSION,
    ): ConsentRecord = core.withdrawCloudConsent(policyVersion = policyVersion)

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
