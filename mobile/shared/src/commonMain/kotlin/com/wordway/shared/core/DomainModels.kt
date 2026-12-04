package com.wordway.shared.core

import com.wordway.shared.contracts.TargetLanguageCode
import com.wordway.shared.core.cards.Trip
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.QueuedAsk
import com.wordway.shared.core.streak.StreakState
import kotlinx.serialization.Serializable

@Serializable
enum class LanguageCode(val isoCode: String) {
    VI("vi"),
    EN("en"),
    JA("ja"),
    KO("ko"),
    ZH("zh"),
    FR("fr"),
    ;

    companion object {
        fun fromIsoCode(isoCode: String): LanguageCode =
            entries.firstOrNull { it.isoCode == isoCode }
                ?: throw IllegalArgumentException("Unsupported language code: $isoCode")
    }
}

@Serializable
enum class TargetLanguage(val languageCode: LanguageCode) {
    EN(LanguageCode.EN),
    JA(LanguageCode.JA),
    KO(LanguageCode.KO),
    ZH(LanguageCode.ZH),
    FR(LanguageCode.FR),
    ;

    val isoCode: String
        get() = languageCode.isoCode

    companion object {
        fun fromIsoCode(isoCode: String): TargetLanguage =
            entries.firstOrNull { it.isoCode == isoCode }
                ?: throw IllegalArgumentException("Unsupported target language: $isoCode")
    }
}

@Serializable
enum class Level {
    A1,
    A2,
    B1,
    B2,
    C1,
}

@Serializable
enum class ProcessingMode {
    OFFLINE,
    CLOUD,
}

@Serializable
enum class DeviceTier {
    A,
    B,
    C,
}

@Serializable
enum class ConsentType {
    CLOUD_PROCESSING,
    ANONYMOUS_ANALYTICS,
    PRONUNCIATION_AUDIO_RETENTION,
    ERROR_REPORT_ATTACHMENT,
}

@Serializable
enum class ConsentDecision {
    GRANTED,
    WITHDRAWN,
}

@Serializable
enum class ModelPackTier {
    CORE_OFFLINE,
    TARGET_LANGUAGE,
    PRONUNCIATION_PAM,
}

@Serializable
enum class ModelPackStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    PAUSED,
    INSTALLED,
    FAILED,
}

@Serializable
data class Learner(
    val id: String,
    val nativeLanguage: LanguageCode,
    val activeTrackId: String?,
    val processingMode: ProcessingMode,
    val deviceTier: DeviceTier?,
    val offlineBenchmarkPassed: Boolean?,
    val autoSave: Boolean,
    val batterySaver: Boolean,
    val handsFree: Boolean,
    val createdAtUtcMs: Long,
    val updatedAtUtcMs: Long,
) {
    val recommendedProcessingMode: ProcessingMode
        get() = recommendProcessingMode(deviceTier, offlineBenchmarkPassed)

    companion object {
        fun recommendProcessingMode(
            deviceTier: DeviceTier?,
            offlineBenchmarkPassed: Boolean? = null,
        ): ProcessingMode = when (deviceTier) {
            DeviceTier.A -> ProcessingMode.OFFLINE
            DeviceTier.B -> when (offlineBenchmarkPassed) {
                false -> ProcessingMode.CLOUD
                true, null -> ProcessingMode.OFFLINE
            }
            DeviceTier.C -> ProcessingMode.CLOUD
            null -> ProcessingMode.OFFLINE
        }
    }
}

@Serializable
data class Track(
    val id: String,
    val learnerId: String,
    val nativeLanguage: LanguageCode,
    val targetLanguage: TargetLanguage,
    val level: Level,
    val dailyReviewCap: Int,
    val createdAtUtcMs: Long,
    val updatedAtUtcMs: Long,
)

@Serializable
data class ConsentRecord(
    val id: String,
    val type: ConsentType,
    val decision: ConsentDecision,
    val policyVersion: String,
    val recordedAtUtcMs: Long,
    val recordedTzOffsetMinutes: Int,
)

@Serializable
data class ModelPack(
    val id: String,
    val tier: ModelPackTier,
    val targetLanguage: TargetLanguage?,
    val version: String,
    val sizeBytes: Long,
    val downloadedBytes: Long,
    val checksumSha256: String,
    val status: ModelPackStatus,
    val updatedAtUtcMs: Long,
)

sealed interface CoreError {
    data object CloudConsentRequired : CoreError
    data class TrackAlreadyExists(val targetLanguage: TargetLanguage) : CoreError
    data class TrackNotFound(val trackId: String) : CoreError
    data class InvalidDailyReviewCap(val dailyReviewCap: Int) : CoreError
    data class InvalidModelPack(val reason: String) : CoreError
    data object NoActiveTrack : CoreError
    data object EngineNotConfigured : CoreError
    data class InvalidAsk(val reason: String) : CoreError
    data class InvalidPronunciationAttempt(val reason: String) : CoreError
    data class QueuedAskLimitReached(val maxQueuedAsks: Int = 10) : CoreError
    data class QueuedAskNotFound(val askId: String) : CoreError
    data class AskNotFound(val askId: String) : CoreError
    data class EngineRequestFailed(val failure: EngineFailure) : CoreError
    data class TrackLanguageMismatch(
        val activeTrackLanguage: TargetLanguage,
        val candidateLanguage: TargetLanguageCode,
    ) : CoreError
    data class CardNotFound(val cardId: String) : CoreError
    data class PhotoNotFound(val cardId: String, val photoId: String) : CoreError
    data class TripNotFound(val tripId: String) : CoreError
    data class InvalidCardInput(val reason: String) : CoreError
    data class InvalidTrip(val reason: String) : CoreError
    data class InvalidTopic(val reason: String) : CoreError
    data class IncompleteCardNotEligible(val cardId: String) : CoreError
    data class InvalidRecall(val reason: String) : CoreError
    data class ClockRollbackDetected(
        val observedUtcMs: Long,
        val highWaterUtcMs: Long,
    ) : CoreError
}

sealed interface CoreResult<out T> {
    data class Success<T>(val value: T) : CoreResult<T>
    data class Failure(val error: CoreError) : CoreResult<Nothing>
}

fun <T> CoreResult<T>.getOrThrow(): T = when (this) {
    is CoreResult.Success -> value
    is CoreResult.Failure -> throw IllegalStateException("CoreResult failed with error: $error")
}

data class WordwayUiState(
    val learner: Learner,
    val tracks: List<Track>,
    val activeTrack: Track?,
    val activeConsents: Set<ConsentType>,
    val recommendedProcessingMode: ProcessingMode,
    val modelPacks: List<ModelPack> = emptyList(),
    val queuedAsks: List<QueuedAsk> = emptyList(),
    val lastError: CoreError? = null,
    val activeTrip: Trip? = null,
    val savedCardCount: Int = 0,
    val masteredCardCount: Int = 0,
    val dueReviewCount: Int = 0,
    val streak: StreakState = StreakState(),
) {
    val isCloudConsentActive: Boolean
        get() = ConsentType.CLOUD_PROCESSING in activeConsents

    val processingMode: ProcessingMode
        get() = learner.processingMode

    val deviceTier: DeviceTier?
        get() = learner.deviceTier

    val queuedAskCount: Int
        get() = queuedAsks.size

    val streakCount: Int
        get() = streak.currentCount

    val longestStreakCount: Int
        get() = streak.longestCount

    val lastLearningDay: String?
        get() = streak.lastLearningDay

    val clockRollbackDetected: Boolean
        get() = streak.clockRollbackDetected
}
