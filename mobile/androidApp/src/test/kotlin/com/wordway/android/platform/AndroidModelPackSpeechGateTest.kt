package com.wordway.android.platform

import com.wordway.shared.core.ModelPack
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPacksUiState
import com.wordway.shared.core.packs.PackStage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidModelPackSpeechGateTest {
    private fun makeUiItem(
        descriptor: ModelPackDescriptor,
        stage: PackStage,
    ): ModelPackItemUi {
        val status =
            when (stage) {
                is PackStage.Installed -> ModelPackStatus.INSTALLED
                is PackStage.Downloading,
                is PackStage.Verifying,
                -> ModelPackStatus.DOWNLOADING
                is PackStage.Paused -> ModelPackStatus.PAUSED
                is PackStage.Failed -> ModelPackStatus.FAILED
                PackStage.NotDownloaded,
                is PackStage.MirrorUnavailable,
                -> ModelPackStatus.NOT_DOWNLOADED
            }
        val pct =
            when (stage) {
                is PackStage.Installed -> 100
                is PackStage.Downloading ->
                    if (stage.totalBytes > 0L) {
                        ((stage.downloadedBytes * 100L) / stage.totalBytes).toInt().coerceIn(0, 99)
                    } else {
                        0
                    }
                else -> 0
            }
        return ModelPackItemUi(
            descriptor = descriptor,
            stage = stage,
            status = status,
            downloadedBytes = 0L,
            totalBytes = descriptor.sizeBytes,
            progressFraction = pct / 100f,
            percent = pct,
        )
    }

    private fun speechUiState(
        ttsStage: PackStage = PackStage.NotDownloaded,
        coreStage: PackStage = PackStage.NotDownloaded,
    ): ModelPacksUiState {
        val coreDesc = ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID)!!
        val ttsDesc = ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID)!!

        val coreItem = makeUiItem(coreDesc, coreStage)
        val ttsItem = makeUiItem(ttsDesc, ttsStage)

        val persistedPacks =
            if (coreStage is PackStage.Installed) {
                listOf(
                    ModelPack(
                        id = coreDesc.id,
                        tier = ModelPackTier.CORE_OFFLINE,
                        targetLanguage = null,
                        version = coreDesc.version,
                        sizeBytes = coreDesc.sizeBytes,
                        downloadedBytes = coreDesc.sizeBytes,
                        checksumSha256 = coreDesc.checksumSha256,
                        status = ModelPackStatus.INSTALLED,
                        updatedAtUtcMs = 0L,
                    ),
                )
            } else {
                emptyList()
            }
        return ModelPacksUiState(
            items = listOf(coreItem, ttsItem),
            visibleV1Items = listOf(coreItem),
            speechPackItems = listOf(ttsItem),
            packs = persistedPacks,
        )
    }

    @Test
    fun `AndroidModelReadinessPolicy gates Ask on Core AI while allowing OS TTS fallback`() {
        val none = speechUiState()
        assertFalse(AndroidModelReadinessPolicy.isCoreAiReady(ProcessingMode.OFFLINE, none))
        assertTrue(AndroidModelReadinessPolicy.isCoreAiReady(ProcessingMode.CLOUD, none))
        assertTrue(
            AndroidModelReadinessPolicy.isAllRequiredModelsReady(ProcessingMode.CLOUD, none),
            "Cloud mode must never block Ask camera on Supertonic 3 TTS download",
        )
        assertEquals("", AndroidModelReadinessPolicy.askBlockedMessageVi(ProcessingMode.CLOUD, none))

        val coreDownloading =
            speechUiState(
                coreStage =
                    PackStage.Downloading(
                        downloadedBytes = 42,
                        totalBytes = 100,
                        speedBytesPerSec = 10,
                        etaSeconds = 5,
                    ),
            )
        assertFalse(AndroidModelReadinessPolicy.isAllRequiredModelsReady(ProcessingMode.OFFLINE, coreDownloading))
        val blockedMsg = AndroidModelReadinessPolicy.askBlockedMessageVi(ProcessingMode.OFFLINE, coreDownloading)
        assertTrue(blockedMsg.contains("42%"))

        val readyCoreWithoutTts =
            speechUiState(
                ttsStage =
                    PackStage.Downloading(
                        downloadedBytes = 35,
                        totalBytes = 100,
                        speedBytesPerSec = 50,
                        etaSeconds = 2,
                    ),
                coreStage = PackStage.Installed(totalBytes = 100, isActiveCore = true),
            )
        assertTrue(
            AndroidModelReadinessPolicy.isAllRequiredModelsReady(ProcessingMode.OFFLINE, readyCoreWithoutTts),
            "Installed Core AI stays unblocked while Supertonic 3 downloads in background",
        )
        assertEquals("", AndroidModelReadinessPolicy.askBlockedMessageVi(ProcessingMode.OFFLINE, readyCoreWithoutTts))
    }
}
