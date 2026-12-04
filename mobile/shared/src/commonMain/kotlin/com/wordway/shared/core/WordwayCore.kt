package com.wordway.shared.core

import app.cash.sqldelight.db.SqlDriver
import com.wordway.shared.core.engine.AskEngineCoordinator
import com.wordway.shared.core.engine.AskRecord
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.DrainQueuedAsksResult
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.engine.PronunciationAssessmentContract
import com.wordway.shared.core.engine.QueuedAsk
import com.wordway.shared.core.engine.StoredResponse
import com.wordway.shared.db.Consents
import com.wordway.shared.db.Learner_profile
import com.wordway.shared.db.Model_packs
import com.wordway.shared.db.Tracks
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.createWordwayDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Seam 1: Application Façade for Wordway's shared KMP core learning engine.
 */
class WordwayCore(
    internal val database: WordwayDatabase,
    private val clock: Clock = systemClock(),
    private val idGenerator: IdGenerator = RandomUuidGenerator,
    private val engine: Engine? = null,
) {
    constructor(
        driver: SqlDriver,
        clock: Clock = systemClock(),
        idGenerator: IdGenerator = RandomUuidGenerator,
        engine: Engine? = null,
    ) : this(
        database = createWordwayDatabase(driver),
        clock = clock,
        idGenerator = idGenerator,
        engine = engine,
    )

    private val learnerId: String
    private val askCoordinator: AskEngineCoordinator
    private val stateListeners = mutableListOf<(WordwayUiState) -> Unit>()
    private val _state: MutableStateFlow<WordwayUiState>
    val state: StateFlow<WordwayUiState>
        get() = _state.asStateFlow()

    init {
        learnerId = ensureLearnerInitialized()
        askCoordinator = AskEngineCoordinator(
            database = database,
            learnerId = learnerId,
            clock = clock,
            idGenerator = idGenerator,
            engine = engine,
            currentLearner = { learner() },
            resolveTrack = ::resolveTrackForEngine,
            hasActiveConsent = ::hasActiveConsent,
            refreshState = { refreshState() },
        )
        _state = MutableStateFlow(loadUiState())
    }

    fun learner(): Learner = _state.value.learner

    fun tracks(): List<Track> = _state.value.tracks

    fun activeTrack(): Track? = _state.value.activeTrack

    fun createTrack(
        targetLanguage: TargetLanguage,
        level: Level,
        dailyReviewCap: Int = DEFAULT_DAILY_REVIEW_CAP,
        activate: Boolean = true,
    ): CoreResult<Track> {
        if (dailyReviewCap <= 0) {
            return CoreResult.Failure(CoreError.InvalidDailyReviewCap(dailyReviewCap))
        }

        val nativeLanguage = _state.value.learner.nativeLanguage
        val existing = database.tracksQueries
            .selectTrackByLanguagePair(
                learner_id = learnerId,
                native_language = nativeLanguage.isoCode,
                target_language = targetLanguage.isoCode,
            )
            .executeAsOneOrNull()
        if (existing != null) {
            return CoreResult.Failure(CoreError.TrackAlreadyExists(targetLanguage))
        }

        val now = clock.utcMs
        val trackId = idGenerator.nextId()
        val shouldActivate = activate || _state.value.learner.activeTrackId == null

        database.transaction {
            database.tracksQueries.insertTrack(
                id = trackId,
                learner_id = learnerId,
                native_language = nativeLanguage.isoCode,
                target_language = targetLanguage.isoCode,
                level = level.name,
                daily_review_cap = dailyReviewCap.toLong(),
                created_at_utc_ms = now,
                updated_at_utc_ms = now,
            )
            if (shouldActivate) {
                database.learnerProfileQueries.updateActiveTrack(
                    active_track_id = trackId,
                    updated_at_utc_ms = now,
                    id = learnerId,
                )
            }
        }

        val updatedState = refreshState()
        val created = requireNotNull(updatedState.tracks.firstOrNull { it.id == trackId })
        return CoreResult.Success(created)
    }

    fun switchActiveTrack(trackId: String): CoreResult<Track> {
        val existing = database.tracksQueries
            .selectTrackById(id = trackId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.TrackNotFound(trackId))

        database.learnerProfileQueries.updateActiveTrack(
            active_track_id = existing.id,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )

        val updatedState = refreshState()
        val active = requireNotNull(updatedState.activeTrack)
        return CoreResult.Success(active)
    }

    fun updateTrackLevel(trackId: String, level: Level): CoreResult<Track> {
        database.tracksQueries
            .selectTrackById(id = trackId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.TrackNotFound(trackId))

        database.tracksQueries.updateTrackLevel(
            level = level.name,
            updated_at_utc_ms = clock.utcMs,
            id = trackId,
            learner_id = learnerId,
        )

        val updatedState = refreshState()
        val updated = requireNotNull(updatedState.tracks.firstOrNull { it.id == trackId })
        return CoreResult.Success(updated)
    }

    fun updateTrackDailyReviewCap(trackId: String, dailyReviewCap: Int): CoreResult<Track> {
        if (dailyReviewCap <= 0) {
            return CoreResult.Failure(CoreError.InvalidDailyReviewCap(dailyReviewCap))
        }
        database.tracksQueries
            .selectTrackById(id = trackId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.TrackNotFound(trackId))

        database.tracksQueries.updateTrackDailyReviewCap(
            daily_review_cap = dailyReviewCap.toLong(),
            updated_at_utc_ms = clock.utcMs,
            id = trackId,
            learner_id = learnerId,
        )

        val updatedState = refreshState()
        val updated = requireNotNull(updatedState.tracks.firstOrNull { it.id == trackId })
        return CoreResult.Success(updated)
    }

    fun recordDeviceTier(
        tier: DeviceTier,
        offlineBenchmarkPassed: Boolean? = null,
    ): Learner {
        database.learnerProfileQueries.updateDeviceTier(
            device_tier = tier.name,
            offline_benchmark_passed = offlineBenchmarkPassed?.let { if (it) 1L else 0L },
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return refreshState().learner
    }

    fun hasActiveConsent(type: ConsentType): Boolean =
        type in _state.value.activeConsents

    fun consentHistory(type: ConsentType? = null): List<ConsentRecord> =
        if (type == null) {
            database.consentsQueries
                .selectConsentsByLearner(learnerId)
                .executeAsList()
                .map { it.toDomain() }
        } else {
            database.consentsQueries
                .selectConsentsByLearnerAndType(learner_id = learnerId, consent_type = type.name)
                .executeAsList()
                .map { it.toDomain() }
        }

    fun recordConsent(
        type: ConsentType,
        decision: ConsentDecision,
        policyVersion: String = DEFAULT_CONSENT_POLICY_VERSION,
    ): ConsentRecord = recordConsentInternal(
        type = type,
        decision = decision,
        policyVersion = policyVersion,
    ).first

    private fun recordConsentInternal(
        type: ConsentType,
        decision: ConsentDecision,
        policyVersion: String,
    ): Pair<ConsentRecord, List<AskEngineCoordinator.InFlightAskHandle>> {
        val normalizedPolicyVersion = policyVersion.trim()
        require(normalizedPolicyVersion.isNotEmpty()) { "policyVersion must not be blank" }

        val now = clock.utcMs
        val tzOffset = clock.tzOffsetMinutes
        val recordId = idGenerator.nextId()
        val isCloudWithdrawal =
            type == ConsentType.CLOUD_PROCESSING && decision == ConsentDecision.WITHDRAWN

        database.transaction {
            database.consentsQueries.insertConsent(
                id = recordId,
                learner_id = learnerId,
                consent_type = type.name,
                decision = decision.name,
                policy_version = normalizedPolicyVersion,
                recorded_at_utc_ms = now,
                recorded_tz_offset_minutes = tzOffset.toLong(),
            )
            if (isCloudWithdrawal) {
                if (_state.value.learner.processingMode == ProcessingMode.CLOUD) {
                    database.learnerProfileQueries.updateProcessingMode(
                        processing_mode = ProcessingMode.OFFLINE.name,
                        updated_at_utc_ms = now,
                        id = learnerId,
                    )
                }
                askCoordinator.markInFlightCloudAsksCancelledInDb(now)
            }
        }

        val cancelledHandles = if (isCloudWithdrawal) {
            askCoordinator.cancelInFlightCloudHandlesSync()
        } else {
            emptyList()
        }

        refreshState()
        val record = ConsentRecord(
            id = recordId,
            type = type,
            decision = decision,
            policyVersion = normalizedPolicyVersion,
            recordedAtUtcMs = now,
            recordedTzOffsetMinutes = tzOffset,
        )
        return record to cancelledHandles
    }

    fun setProcessingMode(mode: ProcessingMode): CoreResult<Learner> {
        if (mode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
            return CoreResult.Failure(CoreError.CloudConsentRequired)
        }

        database.learnerProfileQueries.updateProcessingMode(
            processing_mode = mode.name,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return CoreResult.Success(refreshState().learner)
    }

    fun updateSettings(
        autoSave: Boolean? = null,
        batterySaver: Boolean? = null,
        handsFree: Boolean? = null,
    ): Learner {
        val current = _state.value.learner
        database.learnerProfileQueries.updateSettings(
            auto_save_enabled = if (autoSave ?: current.autoSave) 1L else 0L,
            battery_saver_enabled = if (batterySaver ?: current.batterySaver) 1L else 0L,
            hands_free_enabled = if (handsFree ?: current.handsFree) 1L else 0L,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return refreshState().learner
    }

    fun modelPacks(): List<ModelPack> = _state.value.modelPacks

    fun upsertModelPack(
        id: String,
        tier: ModelPackTier,
        targetLanguage: TargetLanguage?,
        version: String,
        sizeBytes: Long,
        downloadedBytes: Long,
        checksumSha256: String,
        status: ModelPackStatus,
    ): CoreResult<ModelPack> {
        val normalizedId = id.trim()
        val normalizedVersion = version.trim()
        if (normalizedId.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidModelPack("ModelPack id must not be blank"))
        }
        if (normalizedVersion.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidModelPack("ModelPack version must not be blank"))
        }
        if (sizeBytes < 0L || downloadedBytes < 0L || downloadedBytes > sizeBytes) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack("Invalid byte range: downloaded=$downloadedBytes, size=$sizeBytes"),
            )
        }
        if (tier == ModelPackTier.TARGET_LANGUAGE && targetLanguage == null) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack("TARGET_LANGUAGE pack requires a targetLanguage"),
            )
        }

        database.modelPacksQueries.upsertModelPack(
            id = normalizedId,
            learner_id = learnerId,
            tier = tier.name,
            target_language = targetLanguage?.isoCode,
            version = normalizedVersion,
            size_bytes = sizeBytes,
            downloaded_bytes = downloadedBytes,
            checksum_sha256 = checksumSha256,
            status = status.name,
            updated_at_utc_ms = clock.utcMs,
        )

        val updatedState = refreshState()
        val saved = requireNotNull(updatedState.modelPacks.firstOrNull { it.id == normalizedId })
        return CoreResult.Success(saved)
    }

    fun deleteModelPack(id: String) {
        database.modelPacksQueries.deleteModelPackById(
            id = id,
            learner_id = learnerId,
        )
        refreshState()
    }

    suspend fun submitAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        scenarioId: String? = null,
        trackId: String? = null,
        processingMode: ProcessingMode = learner().processingMode,
        isOffline: Boolean = false,
    ): CoreResult<AskSubmissionOutcome> = askCoordinator.submitAsk(
        questionText = questionText,
        audioUri = audioUri,
        photoUri = photoUri,
        scenarioId = scenarioId,
        trackId = trackId,
        processingMode = processingMode,
        isOffline = isOffline,
    )

    suspend fun assessPronunciation(
        referenceTerm: String,
        audioUri: String,
        trackId: String? = null,
        processingMode: ProcessingMode = learner().processingMode,
    ): CoreResult<PronunciationAssessmentContract> = askCoordinator.assessPronunciation(
        referenceTerm = referenceTerm,
        audioUri = audioUri,
        trackId = trackId,
        processingMode = processingMode,
    )

    fun askById(askId: String): AskRecord? = askCoordinator.askById(askId)

    fun responseForAsk(askId: String): StoredResponse? = askCoordinator.responseForAsk(askId)

    fun queuedAsks(trackId: String? = null): List<QueuedAsk> = askCoordinator.queuedAsks(trackId)

    fun deleteQueuedAsk(askId: String): CoreResult<Unit> = askCoordinator.deleteQueuedAsk(askId)

    suspend fun drainQueuedAsks(): CoreResult<DrainQueuedAsksResult> = askCoordinator.drainQueuedAsks()

    suspend fun cancelAsk(askId: String): CoreResult<AskRecord> = askCoordinator.cancelAsk(askId)

    suspend fun withdrawCloudConsent(
        policyVersion: String = DEFAULT_CONSENT_POLICY_VERSION,
    ): ConsentRecord {
        val (record, cancelledHandles) = recordConsentInternal(
            type = ConsentType.CLOUD_PROCESSING,
            decision = ConsentDecision.WITHDRAWN,
            policyVersion = policyVersion,
        )
        askCoordinator.awaitEngineCancellations(cancelledHandles)
        return record
    }

    internal fun addStateListener(listener: (WordwayUiState) -> Unit): () -> Unit {
        stateListeners.add(listener)
        return { stateListeners.remove(listener) }
    }

    private fun refreshState(): WordwayUiState {
        val next = loadUiState()
        _state.value = next
        stateListeners.toList().forEach { listener -> listener(next) }
        return next
    }

    private fun ensureLearnerInitialized(): String {
        val existing = database.learnerProfileQueries.selectLearnerProfile().executeAsOneOrNull()
        if (existing != null) {
            return existing.id
        }
        val now = clock.utcMs
        val newId = idGenerator.nextId()
        database.learnerProfileQueries.insertLearnerProfile(
            id = newId,
            native_language = LanguageCode.VI.isoCode,
            active_track_id = null,
            processing_mode = ProcessingMode.OFFLINE.name,
            device_tier = null,
            offline_benchmark_passed = null,
            auto_save_enabled = 0L,
            battery_saver_enabled = 0L,
            hands_free_enabled = 0L,
            created_at_utc_ms = now,
            updated_at_utc_ms = now,
        )
        return newId
    }

    private fun loadUiState(): WordwayUiState {
        val profileRow = requireNotNull(
            database.learnerProfileQueries.selectLearnerProfile().executeAsOneOrNull(),
        ) { "Learner profile missing after initialization" }
        val learner = profileRow.toDomain()
        val tracks = database.tracksQueries
            .selectTracksByLearner(learner.id)
            .executeAsList()
            .map { it.toDomain() }
        val activeTrack = learner.activeTrackId?.let { activeId ->
            tracks.firstOrNull { it.id == activeId }
        }
        val activeConsents = ConsentType.entries
            .filter { type ->
                database.consentsQueries
                    .selectLatestConsentByType(learner.id, type.name)
                    .executeAsOneOrNull()
                    ?.decision == ConsentDecision.GRANTED.name
            }
            .toSet()
        val modelPacks = database.modelPacksQueries
            .selectModelPacksByLearner(learner.id)
            .executeAsList()
            .map { it.toDomain() }
        val queuedAsks = askCoordinator.loadActiveQueuedAsks()

        return WordwayUiState(
            learner = learner,
            tracks = tracks,
            activeTrack = activeTrack,
            activeConsents = activeConsents,
            recommendedProcessingMode = learner.recommendedProcessingMode,
            modelPacks = modelPacks,
            queuedAsks = queuedAsks,
        )
    }

    private fun resolveTrackForEngine(trackId: String?): CoreResult<Track> {
        if (trackId == null) {
            val active = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
            return CoreResult.Success(active)
        }
        val row = database.tracksQueries
            .selectTrackById(id = trackId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.TrackNotFound(trackId))
        return CoreResult.Success(row.toDomain())
    }

    companion object {
        const val DEFAULT_DAILY_REVIEW_CAP: Int = 20
        const val DEFAULT_CONSENT_POLICY_VERSION: String = "v1.0"
        const val MAX_QUEUED_ASKS: Int = AskEngineCoordinator.MAX_QUEUED_ASKS
        const val QUEUED_ASK_TTL_MS: Long = AskEngineCoordinator.QUEUED_ASK_TTL_MS
    }
}

private fun Learner_profile.toDomain(): Learner = Learner(
    id = id,
    nativeLanguage = LanguageCode.fromIsoCode(native_language),
    activeTrackId = active_track_id,
    processingMode = ProcessingMode.valueOf(processing_mode),
    deviceTier = device_tier?.let { DeviceTier.valueOf(it) },
    offlineBenchmarkPassed = offline_benchmark_passed?.let { it != 0L },
    autoSave = auto_save_enabled != 0L,
    batterySaver = battery_saver_enabled != 0L,
    handsFree = hands_free_enabled != 0L,
    createdAtUtcMs = created_at_utc_ms,
    updatedAtUtcMs = updated_at_utc_ms,
)

private fun Tracks.toDomain(): Track = Track(
    id = id,
    learnerId = learner_id,
    nativeLanguage = LanguageCode.fromIsoCode(native_language),
    targetLanguage = TargetLanguage.fromIsoCode(target_language),
    level = Level.valueOf(level),
    dailyReviewCap = daily_review_cap.toInt(),
    createdAtUtcMs = created_at_utc_ms,
    updatedAtUtcMs = updated_at_utc_ms,
)

private fun Model_packs.toDomain(): ModelPack = ModelPack(
    id = id,
    tier = ModelPackTier.valueOf(tier),
    targetLanguage = target_language?.let { TargetLanguage.fromIsoCode(it) },
    version = version,
    sizeBytes = size_bytes,
    downloadedBytes = downloaded_bytes,
    checksumSha256 = checksum_sha256,
    status = ModelPackStatus.valueOf(status),
    updatedAtUtcMs = updated_at_utc_ms,
)

private fun Consents.toDomain(): ConsentRecord = ConsentRecord(
    id = id,
    type = ConsentType.valueOf(consent_type),
    decision = ConsentDecision.valueOf(decision),
    policyVersion = policy_version,
    recordedAtUtcMs = recorded_at_utc_ms,
    recordedTzOffsetMinutes = recorded_tz_offset_minutes.toInt(),
)
