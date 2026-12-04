package com.wordway.shared.core.engine

import com.wordway.shared.core.ProcessingMode
import kotlinx.serialization.Serializable

@Serializable
enum class AskStatus {
    QUEUED,
    IN_FLIGHT,
    COMPLETED,
    FAILED,
    EXPIRED,
    CANCELLED,
}

@Serializable
data class AskRecord(
    val id: String,
    val trackId: String,
    val processingMode: ProcessingMode,
    val status: AskStatus,
    val questionText: String?,
    val audioUri: String?,
    val photoUri: String?,
    val scenarioId: String?,
    val idempotencyKey: String,
    val createdAtUtcMs: Long,
    val expiresAtUtcMs: Long?,
    val updatedAtUtcMs: Long,
)

@Serializable
data class QueuedAsk(
    val id: String,
    val trackId: String,
    val questionText: String?,
    val audioUri: String?,
    val photoUri: String?,
    val scenarioId: String?,
    val idempotencyKey: String,
    val createdAtUtcMs: Long,
    val expiresAtUtcMs: Long,
    val updatedAtUtcMs: Long,
)

data class StoredResponse(
    val id: String,
    val askId: String,
    val response: ResponseContract,
    val cardCandidates: List<CardCandidateContract>,
    val createdAtUtcMs: Long,
)

sealed interface AskSubmissionOutcome {
    data class Completed(
        val ask: AskRecord,
        val response: ResponseContract,
        val cardCandidates: List<CardCandidateContract>,
    ) : AskSubmissionOutcome

    data class Queued(
        val queuedAsk: QueuedAsk,
        val reason: EngineFailure? = null,
    ) : AskSubmissionOutcome
}

data class DrainQueuedAsksResult(
    val completed: List<AskSubmissionOutcome.Completed>,
    val expiredIds: List<String>,
    val failedIds: List<String>,
    val remainingQueuedCount: Int,
    val stoppedByTransientFailure: EngineFailure? = null,
    val haltedByConsentWithdrawal: Boolean = false,
)
