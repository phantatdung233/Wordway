package com.wordway.shared.core.packs

import com.wordway.shared.core.Clock
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ModelPack
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayEndpointConfig
import com.wordway.shared.core.speech.SpeechPackManifest
import com.wordway.shared.db.WordwayDatabase
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

@Serializable
enum class ModelPackRole {
    CORE_LLM,
    SPEECH_TTS,
    SPEECH_ASR,
    PRONUNCIATION_PAM,
}

@Serializable
enum class ModelPackArchiveFormat {
    SINGLE_FILE,
    ZIP_ARCHIVE,
    MULTI_FILE_MANIFEST,
    ;

    val isDirectoryPack: Boolean
        get() = this == ZIP_ARCHIVE || this == MULTI_FILE_MANIFEST
}

@Serializable
data class ModelPackRemoteFile(
    val relativePath: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val checksumSha256: String,
)

@Serializable
data class ModelPackDescriptor(
    val id: String,
    val tier: ModelPackTier,
    val targetLanguage: TargetLanguage?,
    val displayName: String,
    val version: String,
    val sizeBytes: Long,
    val checksumSha256: String,
    val fileName: String = "$id.litertlm",
    val localFileName: String = "$id.litertlm",
    val downloadUrl: String = "",
    val licenseSpdx: String = "Apache-2.0",
    val requiresCustomMirror: Boolean = false,
    val customMirrorNoticeVi: String? = null,
    val recommendedMinRamMb: Int? = null,
    val packRole: ModelPackRole =
        when (tier) {
            ModelPackTier.CORE_OFFLINE -> ModelPackRole.CORE_LLM
            ModelPackTier.PRONUNCIATION_PAM -> ModelPackRole.PRONUNCIATION_PAM
            ModelPackTier.TARGET_LANGUAGE -> ModelPackRole.SPEECH_TTS
        },
    val archiveFormat: ModelPackArchiveFormat = ModelPackArchiveFormat.SINGLE_FILE,
    val extractedSizeBytes: Long? = null,
    val supportedLanguages: Set<LanguageCode> = emptySet(),
    val remoteFiles: List<ModelPackRemoteFile> = emptyList(),
    val speechManifest: SpeechPackManifest? = null,
) {
    val isDirectoryPack: Boolean
        get() = archiveFormat.isDirectoryPack

    val requiredFreeBytesForInstall: Long
        get() =
            when (archiveFormat) {
                ModelPackArchiveFormat.SINGLE_FILE -> sizeBytes
                ModelPackArchiveFormat.ZIP_ARCHIVE -> sizeBytes + (extractedSizeBytes ?: 0L)
                ModelPackArchiveFormat.MULTI_FILE_MANIFEST -> sizeBytes + MULTI_FILE_HEADROOM_BYTES
            }

    fun requiredFreeBytesForResume(alreadyDownloadedBytes: Long): Long =
        (requiredFreeBytesForInstall - alreadyDownloadedBytes.coerceIn(0L, sizeBytes)).coerceAtLeast(0L)

    /**
     * Resolves the effective download URL for this pack.
     * When a valid HTTP(S) [mirrorBaseUrl] is configured, overrides the default URL with
     * `<mirrorBaseUrl>/<fileName>` (or `<mirrorBaseUrl>/<id>/<firstRemotePath>` for
     * `MULTI_FILE_MANIFEST`); otherwise returns [downloadUrl] (or `null` if blank).
     */
    fun resolveDownloadUrl(mirrorBaseUrl: String?): String? {
        val normalizedMirror = WordwayEndpointConfig.normalizeModelPackBaseUrl(mirrorBaseUrl)
        if (normalizedMirror.isNotEmpty()) {
            if (archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST && remoteFiles.isNotEmpty()) {
                val firstPath = remoteFiles.first().relativePath.trimStart('/')
                return "$normalizedMirror/$id/$firstPath"
            }
            return "$normalizedMirror/$fileName"
        }
        return downloadUrl.trim().ifEmpty { null }
    }

    /**
     * Resolves the effective URL for a single [remoteFile] inside a `MULTI_FILE_MANIFEST` pack.
     * Rewrites to `<mirrorBaseUrl>/<id>/<relativePath>` when a valid custom mirror is configured.
     */
    fun resolveRemoteFileUrl(
        remoteFile: ModelPackRemoteFile,
        mirrorBaseUrl: String?,
    ): String? {
        val normalizedMirror = WordwayEndpointConfig.normalizeModelPackBaseUrl(mirrorBaseUrl)
        if (normalizedMirror.isNotEmpty()) {
            val cleanPath = remoteFile.relativePath.trimStart('/')
            return "$normalizedMirror/$id/$cleanPath"
        }
        return remoteFile.downloadUrl.trim().ifEmpty { null }
    }

    companion object {
        const val MULTI_FILE_HEADROOM_BYTES: Long = 64L * 1024L
    }
}

@Serializable
data class ModelPackEntry(
    val descriptor: ModelPackDescriptor,
    val installedState: ModelPack?,
    val lastErrorReason: String? = null,
) {
    val status: ModelPackStatus
        get() = installedState?.status ?: ModelPackStatus.NOT_DOWNLOADED

    val downloadedBytes: Long
        get() = installedState?.downloadedBytes ?: 0L

    val progressFraction: Float
        get() = downloadProgressFraction(downloadedBytes, descriptor.sizeBytes)
}

@Serializable
data class NetworkPolicy(
    val isOnWifi: Boolean,
    val allowCellularDownload: Boolean = false,
)

@Serializable
data class OfflineBenchmarkMetrics(
    val packId: String,
    val initTimeMs: Long,
    val ttftMs: Long,
    val prefillTokensPerSec: Double,
    val decodeTokensPerSec: Double,
    val ramUsedMb: Int,
    val recordedAtUtcMs: Long,
) {
    fun passedLatencyThreshold(
        maxAcceptableTtftMs: Long = DeviceTierThresholds.DEFAULT.maxAcceptableBenchmarkLatencyMs,
    ): Boolean = ttftMs in 1L..maxAcceptableTtftMs
}

/**
 * Canonical 3-tier offline ModelPack catalog per PRD F-27 and ADR-0002.
 */
object ModelPackCatalog {
    const val CORE_OFFLINE_PACK_ID = "core-offline-v1"
    const val CORE_OFFLINE_E4B_PACK_ID = "core-offline-e4b-v1"
    const val PRONUNCIATION_PAM_EN_PACK_ID = "pam-en-v1"
    const val SPEECH_TTS_SUPERTONIC3_PACK_ID = "tts-supertonic3-multilang-v1"
    const val PAM_CUSTOM_MIRROR_NOTICE_VI =
        "Gói chấm phát âm ngoại tuyến chưa khả dụng; bạn có thể bật AI đám mây."
    const val SPEECH_CUSTOM_MIRROR_NOTICE_VI =
        "Gói giọng nói ngoại tuyến cần máy chủ mirror để tải; ứng dụng tự dùng giọng hệ thống khi chưa tải."

    val OBSOLETE_PACK_IDS: Set<String> =
        setOf(
            "asr-zipformer-vi-30m-v1",
            "asr-zipformer-vi-v1",
            "asr-whisper-base-multilang-v1",
            "tts-vieneu-v3-nano-vi-v1",
            "lang-en-v1",
            "lang-ja-v1",
            "lang-ko-v1",
            "lang-zh-v1",
            "lang-fr-v1",
        )

    private const val MEGABYTE = 1024L * 1024L

    const val SUPERTONIC3_RELEASE_BASE =
        "https://github.com/phantatdung233/Wordway/releases/download/models-supertonic3-v1"

    private const val ANDROID_SUPERTONIC3_BUNDLE_SHA256 =
        "69763505d247cd38e11f5ea8c2a7efdd8c863d4fa6882dd76287ffc7c9ced0ff"
    private const val ANDROID_SUPERTONIC3_TOTAL_SIZE_BYTES = 146_081_787L

    private const val IOS_SUPERTONIC3_ZIP_ASSET = "supertonic3-ios-coreml-fp16-v1.zip"
    private const val IOS_SUPERTONIC3_ZIP_SIZE_BYTES = 185_115_397L
    private const val IOS_SUPERTONIC3_EXTRACTED_SIZE_BYTES = 202_039_287L
    private const val IOS_SUPERTONIC3_ZIP_SHA256 =
        "af63cbb1e343556e3c7094993f287dddad439c2ad21e05b44b524f79e3127ad0"

    private val SUPERTONIC3_SUPPORTED_LANGUAGES: Set<LanguageCode> =
        setOf(
            LanguageCode.VI,
            LanguageCode.EN,
            LanguageCode.JA,
            LanguageCode.KO,
            LanguageCode.FR,
        )

    private val androidSupertonic3RemoteFiles: List<ModelPackRemoteFile> =
        listOf(
            ModelPackRemoteFile(
                relativePath = "litert/duration_predictor.tflite",
                downloadUrl = "$SUPERTONIC3_RELEASE_BASE/supertonic3-android-duration_predictor-int8.tflite",
                sizeBytes = 3_507_184L,
                checksumSha256 = "c3aed054723cbb65964310705cc6caee3aca6a9b969d2b51fe369c49545bcad2",
            ),
            ModelPackRemoteFile(
                relativePath = "litert/text_encoder.tflite",
                downloadUrl = "$SUPERTONIC3_RELEASE_BASE/supertonic3-android-text_encoder-int8.tflite",
                sizeBytes = 17_709_264L,
                checksumSha256 = "03ccf969d2e8c76361aa01929db5abb79125733083a04debb45acb90682ebd89",
            ),
            ModelPackRemoteFile(
                relativePath = "litert/vector_estimator.tflite",
                downloadUrl = "$SUPERTONIC3_RELEASE_BASE/supertonic3-android-vector_estimator-int8.tflite",
                sizeBytes = 72_536_592L,
                checksumSha256 = "72e35feb5ede15485e5fcd90c7047c83964eafa90783f03c4b2fc0f37e8d7bf7",
            ),
            ModelPackRemoteFile(
                relativePath = "litert/vocoder.tflite",
                downloadUrl = "$SUPERTONIC3_RELEASE_BASE/supertonic3-android-vocoder-fp16.tflite",
                sizeBytes = 51_459_024L,
                checksumSha256 = "6e644c67b1dce658eb81d406d1c135b5feada2e64bc92282c2a19fca4d82f385",
            ),
            ModelPackRemoteFile(
                relativePath = "tts.json",
                downloadUrl = "$SUPERTONIC3_RELEASE_BASE/supertonic3-tts.json",
                sizeBytes = 8_253L,
                checksumSha256 = "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09",
            ),
            ModelPackRemoteFile(
                relativePath = "unicode_indexer.json",
                downloadUrl = "$SUPERTONIC3_RELEASE_BASE/supertonic3-unicode_indexer.json",
                sizeBytes = 277_676L,
                checksumSha256 = "9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f",
            ),
            ModelPackRemoteFile(
                relativePath = "voice_styles/F1.json",
                downloadUrl = "$SUPERTONIC3_RELEASE_BASE/supertonic3-voice-F1.json",
                sizeBytes = 292_046L,
                checksumSha256 = "bbdec6ee00231c2c742ad05483df5334cab3b52fda3ba38e6a07059c4563dbc2",
            ),
            ModelPackRemoteFile(
                relativePath = "voice_styles/M1.json",
                downloadUrl = "$SUPERTONIC3_RELEASE_BASE/supertonic3-voice-M1.json",
                sizeBytes = 291_748L,
                checksumSha256 = "e35604687f5d23694b8e91593a93eec0e4eca6c0b02bb8ed69139ab2ea6b0a5b",
            ),
        )

    fun supertonic3Descriptor(target: MobileSpeechTarget = currentMobileSpeechTarget): ModelPackDescriptor =
        when (target) {
            MobileSpeechTarget.ANDROID_LITERT ->
                ModelPackDescriptor(
                    id = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    tier = ModelPackTier.TARGET_LANGUAGE,
                    targetLanguage = null,
                    displayName = "Giọng đọc ngoại tuyến",
                    version = "2.0.0-litert",
                    sizeBytes = ANDROID_SUPERTONIC3_TOTAL_SIZE_BYTES,
                    checksumSha256 = ANDROID_SUPERTONIC3_BUNDLE_SHA256,
                    fileName = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    localFileName = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    downloadUrl = androidSupertonic3RemoteFiles.first().downloadUrl,
                    licenseSpdx = "OpenRAIL-M",
                    requiresCustomMirror = false,
                    customMirrorNoticeVi = null,
                    packRole = ModelPackRole.SPEECH_TTS,
                    archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
                    extractedSizeBytes = ANDROID_SUPERTONIC3_TOTAL_SIZE_BYTES,
                    supportedLanguages = SUPERTONIC3_SUPPORTED_LANGUAGES,
                    remoteFiles = androidSupertonic3RemoteFiles,
                    speechManifest =
                        SpeechPackManifest(
                            packId = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                            runtime = SpeechPackManifest.RUNTIME_LITERT,
                            modelFiles =
                                listOf(
                                    "litert/duration_predictor.tflite",
                                    "litert/text_encoder.tflite",
                                    "litert/vector_estimator.tflite",
                                    "litert/vocoder.tflite",
                                ),
                            sampleRateHz = 44_100,
                            buckets = listOf(32, 64, 96, 160),
                            tokensFile = "unicode_indexer.json",
                            entryModel = "litert/text_encoder.tflite",
                        ),
                )
            MobileSpeechTarget.IOS_COREML ->
                ModelPackDescriptor(
                    id = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    tier = ModelPackTier.TARGET_LANGUAGE,
                    targetLanguage = null,
                    displayName = "Giọng đọc ngoại tuyến",
                    version = "2.0.0-coreml",
                    sizeBytes = IOS_SUPERTONIC3_ZIP_SIZE_BYTES,
                    checksumSha256 = IOS_SUPERTONIC3_ZIP_SHA256,
                    fileName = IOS_SUPERTONIC3_ZIP_ASSET,
                    localFileName = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    downloadUrl = "$SUPERTONIC3_RELEASE_BASE/$IOS_SUPERTONIC3_ZIP_ASSET",
                    licenseSpdx = "OpenRAIL-M",
                    requiresCustomMirror = false,
                    customMirrorNoticeVi = null,
                    packRole = ModelPackRole.SPEECH_TTS,
                    archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
                    extractedSizeBytes = IOS_SUPERTONIC3_EXTRACTED_SIZE_BYTES,
                    supportedLanguages = SUPERTONIC3_SUPPORTED_LANGUAGES,
                    speechManifest =
                        SpeechPackManifest(
                            packId = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                            runtime = SpeechPackManifest.RUNTIME_COREML,
                            modelFiles =
                                listOf(
                                    "coreml/duration_predictor.mlmodelc",
                                    "coreml/text_encoder.mlmodelc",
                                    "coreml/vector_estimator.mlmodelc",
                                    "coreml/vocoder.mlmodelc",
                                ),
                            sampleRateHz = 44_100,
                            buckets = listOf(160),
                            tokensFile = "unicode_indexer.json",
                            entryModel = "coreml/text_encoder.mlmodelc",
                        ),
                )
        }

    fun entriesFor(target: MobileSpeechTarget = currentMobileSpeechTarget): List<ModelPackDescriptor> =
        listOf(
            ModelPackDescriptor(
                id = CORE_OFFLINE_PACK_ID,
                tier = ModelPackTier.CORE_OFFLINE,
                targetLanguage = null,
                displayName = "AI Tiêu chuẩn",
                version = "1.0.0",
                sizeBytes = 2_588_147_712L,
                checksumSha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
                fileName = "gemma-4-E2B-it.litertlm",
                localFileName = "$CORE_OFFLINE_PACK_ID.litertlm",
                downloadUrl =
                    "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
                recommendedMinRamMb = 6144,
            ),
            ModelPackDescriptor(
                id = CORE_OFFLINE_E4B_PACK_ID,
                tier = ModelPackTier.CORE_OFFLINE,
                targetLanguage = null,
                displayName = "AI Cao cấp",
                version = "1.0.0",
                sizeBytes = 3_659_530_240L,
                checksumSha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
                fileName = "gemma-4-E4B-it.litertlm",
                localFileName = "$CORE_OFFLINE_E4B_PACK_ID.litertlm",
                downloadUrl =
                    "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
                recommendedMinRamMb = 8192,
            ),
            ModelPackDescriptor(
                id = PRONUNCIATION_PAM_EN_PACK_ID,
                tier = ModelPackTier.PRONUNCIATION_PAM,
                targetLanguage = TargetLanguage.EN,
                displayName = "Gói chấm phát âm Tiếng Anh (PAM Offline)",
                version = "1.0.0",
                sizeBytes = 180L * MEGABYTE,
                checksumSha256 = "pending-pam-mirror-v1",
                fileName = "pam-en-v1.litertlm",
                localFileName = "$PRONUNCIATION_PAM_EN_PACK_ID.litertlm",
                downloadUrl = "",
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = true,
                customMirrorNoticeVi = PAM_CUSTOM_MIRROR_NOTICE_VI,
            ),
            supertonic3Descriptor(target),
        )

    val entries: List<ModelPackDescriptor> = entriesFor()

    fun descriptorFor(packId: String): ModelPackDescriptor? = entries.firstOrNull { it.id == packId }

    /**
     * Production v1.0 catalog filter (M10-T1 / Q5): expose only model packs backed by an active
     * native runtime (Gemma 4 E2B & E4B) so learners never download unused language/PAM packs.
     */
    fun isVisibleInV1Release(descriptor: ModelPackDescriptor): Boolean = descriptor.tier == ModelPackTier.CORE_OFFLINE

    fun v1ProductionDescriptors(): List<ModelPackDescriptor> = entries.filter(::isVisibleInV1Release)

    fun isSpeechPack(descriptor: ModelPackDescriptor): Boolean = descriptor.packRole == ModelPackRole.SPEECH_TTS

    fun speechPackDescriptors(): List<ModelPackDescriptor> = entries.filter { isSpeechPack(it) && it.isDirectoryPack }

    /**
     * Ordered offline speech pack IDs surfaced in Onboarding `AI_SETUP` (ADR-0016):
     * - `EN, JA, KO, FR`: `Supertonic 3` neural TTS (`LiteRT` on Android, `CoreML` on iOS).
     * - `ZH`: empty (omitted by `Supertonic 3`; routes cleanly to OS TTS).
     */
    fun onboardingSpeechPackIds(targetLanguage: TargetLanguage): List<String> =
        when (targetLanguage) {
            TargetLanguage.EN,
            TargetLanguage.JA,
            TargetLanguage.KO,
            TargetLanguage.FR,
            -> listOf(SPEECH_TTS_SUPERTONIC3_PACK_ID)
            TargetLanguage.ZH -> emptyList()
        }
}

/**
 * Manages resumable 3-tier ModelPack downloads, Wi-Fi and storage guards,
 * checksum verification, and offline readiness checks (F-27, F-28, EC-17..EC-20).
 */
internal class ModelPackManager(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val currentPacks: () -> List<ModelPack>,
    private val refreshState: () -> Unit,
    private val refreshProgressOnly: () -> Unit = refreshState,
    private val catalogDescriptors: List<ModelPackDescriptor> = ModelPackCatalog.entries,
) {
    @Volatile
    private var failureReasonsByPackId: Map<String, String> = emptyMap()

    private fun descriptorFor(packId: String): ModelPackDescriptor? = catalogDescriptors.firstOrNull { it.id == packId }

    fun catalog(persistedPacks: List<ModelPack>): List<ModelPackEntry> {
        val persistedById = persistedPacks.associateBy { it.id }
        val reasonsSnapshot = failureReasonsByPackId
        return catalogDescriptors.map { descriptor ->
            val state = persistedById[descriptor.id]
            val errorReason =
                if (state?.status == ModelPackStatus.FAILED) {
                    reasonsSnapshot[descriptor.id]
                } else {
                    null
                }
            ModelPackEntry(
                descriptor = descriptor,
                installedState = state,
                lastErrorReason = errorReason,
            )
        }
    }

    fun startDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy = NetworkPolicy(isOnWifi = true),
        diskResumeBytes: Long = 0L,
    ): CoreResult<ModelPack> {
        val descriptor =
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        if (!networkPolicy.isOnWifi && !networkPolicy.allowCellularDownload) {
            return CoreResult.Failure(CoreError.WifiRequiredForModelPack(packId))
        }

        val existing = currentPacks().firstOrNull { it.id == packId }
        if (existing != null && existing.status == ModelPackStatus.INSTALLED) {
            return CoreResult.Success(existing)
        }

        val persistedResumedBytes =
            if (existing != null &&
                existing.version == descriptor.version &&
                existing.checksumSha256.equals(descriptor.checksumSha256, ignoreCase = true) &&
                existing.downloadedBytes in 0L..descriptor.sizeBytes
            ) {
                existing.downloadedBytes
            } else {
                0L
            }
        val resumedBytes = maxOf(persistedResumedBytes, diskResumeBytes.coerceIn(0L, descriptor.sizeBytes))

        val requiredFreeBytes = descriptor.requiredFreeBytesForResume(resumedBytes)
        if (freeStorageBytes < requiredFreeBytes) {
            return CoreResult.Failure(
                CoreError.InsufficientStorageForModelPack(
                    packId = packId,
                    requiredBytes = requiredFreeBytes,
                    availableBytes = freeStorageBytes,
                ),
            )
        }

        clearFailureReason(packId)
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = resumedBytes,
                status = ModelPackStatus.DOWNLOADING,
            )
        return CoreResult.Success(pack)
    }

    fun updateDownloadProgress(
        packId: String,
        downloadedBytes: Long,
    ): CoreResult<ModelPack> {
        val descriptor =
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        if (downloadedBytes !in 0L..descriptor.sizeBytes) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack(
                    "Progress $downloadedBytes out of range 0..${descriptor.sizeBytes}",
                ),
            )
        }

        clearFailureReason(packId)
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = downloadedBytes,
                status = ModelPackStatus.DOWNLOADING,
                progressOnly = true,
            )
        return CoreResult.Success(pack)
    }

    fun pauseDownload(packId: String): CoreResult<ModelPack> {
        val descriptor =
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        val existing =
            currentPacks().firstOrNull { it.id == packId }
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        if (existing.status == ModelPackStatus.INSTALLED) {
            return CoreResult.Success(existing)
        }

        clearFailureReason(packId)
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = existing.downloadedBytes.coerceIn(0L, descriptor.sizeBytes),
                status = ModelPackStatus.PAUSED,
            )
        return CoreResult.Success(pack)
    }

    fun completeDownload(
        packId: String,
        actualChecksumSha256: String,
    ): CoreResult<ModelPack> {
        val descriptor =
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        val matches = actualChecksumSha256.trim().equals(descriptor.checksumSha256, ignoreCase = true)
        if (!matches) {
            setFailureReason(packId, "Checksum SHA-256 không khớp")
            persistPack(
                descriptor = descriptor,
                downloadedBytes = 0L,
                status = ModelPackStatus.FAILED,
            )
            return CoreResult.Failure(CoreError.ModelPackChecksumMismatch(packId))
        }

        clearFailureReason(packId)
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = descriptor.sizeBytes,
                status = ModelPackStatus.INSTALLED,
            )
        return CoreResult.Success(pack)
    }

    fun failModelPackDownload(
        packId: String,
        reason: String = "",
    ): CoreResult<ModelPack> {
        val descriptor =
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        val existing = currentPacks().firstOrNull { it.id == packId }
        val normalizedReason = reason.trim()
        if (normalizedReason.isNotEmpty()) {
            setFailureReason(packId, normalizedReason)
        } else {
            clearFailureReason(packId)
        }
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = existing?.downloadedBytes?.coerceIn(0L, descriptor.sizeBytes) ?: 0L,
                status = ModelPackStatus.FAILED,
            )
        return CoreResult.Success(pack)
    }

    fun reconcileModelPackStorage(
        installedPackIdsOnDisk: Set<String>,
        partialBytesByPackId: Map<String, Long> = emptyMap(),
    ) {
        val persisted = currentPacks()
        if (persisted.isEmpty()) return
        var changed = false
        database.transaction {
            for (pack in persisted) {
                val descriptor = descriptorFor(pack.id)
                val sizeBytes = descriptor?.sizeBytes ?: pack.sizeBytes
                val checksum = descriptor?.checksumSha256 ?: pack.checksumSha256
                val version = descriptor?.version ?: pack.version
                val tier = descriptor?.tier ?: pack.tier
                val targetLang = descriptor?.targetLanguage ?: pack.targetLanguage

                when (pack.status) {
                    ModelPackStatus.INSTALLED -> {
                        if (pack.id !in installedPackIdsOnDisk) {
                            clearFailureReason(pack.id)
                            upsertPackRow(
                                id = pack.id,
                                tier = tier,
                                targetLanguage = targetLang,
                                version = version,
                                sizeBytes = sizeBytes,
                                downloadedBytes = 0L,
                                checksumSha256 = checksum,
                                status = ModelPackStatus.NOT_DOWNLOADED,
                            )
                            changed = true
                        }
                    }
                    ModelPackStatus.DOWNLOADING -> {
                        val partialBytes = (partialBytesByPackId[pack.id] ?: 0L).coerceIn(0L, sizeBytes)
                        clearFailureReason(pack.id)
                        upsertPackRow(
                            id = pack.id,
                            tier = tier,
                            targetLanguage = targetLang,
                            version = version,
                            sizeBytes = sizeBytes,
                            downloadedBytes = partialBytes,
                            checksumSha256 = checksum,
                            status = ModelPackStatus.PAUSED,
                        )
                        changed = true
                    }
                    ModelPackStatus.PAUSED, ModelPackStatus.FAILED -> {
                        val diskBytes = partialBytesByPackId[pack.id]
                        val checksumMatches =
                            descriptor == null ||
                                pack.checksumSha256.equals(
                                    other = descriptor.checksumSha256,
                                    ignoreCase = true,
                                )
                        if (diskBytes == null || !checksumMatches) {
                            clearFailureReason(pack.id)
                            upsertPackRow(
                                id = pack.id,
                                tier = tier,
                                targetLanguage = targetLang,
                                version = version,
                                sizeBytes = sizeBytes,
                                downloadedBytes = 0L,
                                checksumSha256 = checksum,
                                status = ModelPackStatus.NOT_DOWNLOADED,
                            )
                            changed = true
                        } else {
                            val clamped = diskBytes.coerceIn(0L, sizeBytes)
                            if (clamped != pack.downloadedBytes || sizeBytes != pack.sizeBytes) {
                                upsertPackRow(
                                    id = pack.id,
                                    tier = tier,
                                    targetLanguage = targetLang,
                                    version = version,
                                    sizeBytes = sizeBytes,
                                    downloadedBytes = clamped,
                                    checksumSha256 = checksum,
                                    status = pack.status,
                                )
                                changed = true
                            }
                        }
                    }
                    ModelPackStatus.NOT_DOWNLOADED -> Unit
                }
            }
        }
        if (changed) {
            refreshState()
        }
    }

    fun removeObsoletePersistedPacks(validCatalogIds: Set<String>): List<String> {
        val obsoleteIds = currentPacks().map { it.id }.filter { it !in validCatalogIds }
        if (obsoleteIds.isEmpty()) return emptyList()
        database.transaction {
            for (obsoleteId in obsoleteIds) {
                clearFailureReason(obsoleteId)
                database.modelPacksQueries.deleteModelPackById(id = obsoleteId, learner_id = learnerId)
            }
        }
        return obsoleteIds
    }

    fun removePack(packId: String): CoreResult<Unit> {
        if (descriptorFor(packId) == null &&
            currentPacks().none { it.id == packId }
        ) {
            return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        }
        clearFailureReason(packId)
        database.modelPacksQueries.deleteModelPackById(id = packId, learner_id = learnerId)
        refreshState()
        return CoreResult.Success(Unit)
    }

    private fun setFailureReason(
        packId: String,
        reason: String,
    ) {
        failureReasonsByPackId = failureReasonsByPackId + (packId to reason)
    }

    private fun clearFailureReason(packId: String) {
        if (packId in failureReasonsByPackId) {
            failureReasonsByPackId = failureReasonsByPackId - packId
        }
    }

    private fun upsertPackRow(
        id: String,
        tier: ModelPackTier,
        targetLanguage: TargetLanguage?,
        version: String,
        sizeBytes: Long,
        downloadedBytes: Long,
        checksumSha256: String,
        status: ModelPackStatus,
    ) {
        database.modelPacksQueries.upsertModelPack(
            id = id,
            learner_id = learnerId,
            tier = tier.name,
            target_language = targetLanguage?.isoCode,
            version = version,
            size_bytes = sizeBytes,
            downloaded_bytes = downloadedBytes,
            checksum_sha256 = checksumSha256,
            status = status.name,
            updated_at_utc_ms = clock.utcMs,
        )
    }

    private fun persistPack(
        descriptor: ModelPackDescriptor,
        downloadedBytes: Long,
        status: ModelPackStatus,
        progressOnly: Boolean = false,
    ): ModelPack {
        upsertPackRow(
            id = descriptor.id,
            tier = descriptor.tier,
            targetLanguage = descriptor.targetLanguage,
            version = descriptor.version,
            sizeBytes = descriptor.sizeBytes,
            downloadedBytes = downloadedBytes,
            checksumSha256 = descriptor.checksumSha256,
            status = status,
        )
        if (progressOnly) {
            refreshProgressOnly()
        } else {
            refreshState()
        }
        return requireNotNull(currentPacks().firstOrNull { it.id == descriptor.id })
    }
}
