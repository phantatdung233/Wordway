package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ModelPack
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPacksUiState
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TextToSpeechPort
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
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
        zipformerStage: PackStage = PackStage.NotDownloaded,
        whisperStage: PackStage = PackStage.NotDownloaded,
        coreStage: PackStage = PackStage.NotDownloaded,
    ): ModelPacksUiState {
        val coreDesc = ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID)!!
        val ttsDesc = ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID)!!
        val zipDesc = ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID)!!
        val whisperDesc = ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID)!!

        val coreItem = makeUiItem(coreDesc, coreStage)
        val ttsItem = makeUiItem(ttsDesc, ttsStage)
        val zipItem = makeUiItem(zipDesc, zipformerStage)
        val whisperItem = makeUiItem(whisperDesc, whisperStage)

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
            items = listOf(coreItem, ttsItem, zipItem, whisperItem),
            visibleV1Items = listOf(coreItem),
            speechPackItems = listOf(ttsItem, zipItem, whisperItem),
            packs = persistedPacks,
        )
    }

    @Test
    fun `AndroidModelReadinessPolicy enforces full installation across Offline and Cloud`() {
        val none = speechUiState()
        assertFalse(AndroidModelReadinessPolicy.isTtsReady(none))
        assertFalse(AndroidModelReadinessPolicy.isAnyAsrReady(none))
        assertFalse(AndroidModelReadinessPolicy.isCoreAiReady(ProcessingMode.OFFLINE, none))
        assertTrue(AndroidModelReadinessPolicy.isCoreAiReady(ProcessingMode.CLOUD, none))
        assertFalse(AndroidModelReadinessPolicy.isAllRequiredModelsReady(ProcessingMode.CLOUD, none))

        val partialDownloading =
            speechUiState(
                ttsStage =
                    PackStage.Downloading(
                        downloadedBytes = 42,
                        totalBytes = 100,
                        speedBytesPerSec = 10,
                        etaSeconds = 5,
                    ),
                zipformerStage = PackStage.Installed(totalBytes = 100, isActiveCore = false),
                coreStage = PackStage.Installed(totalBytes = 100, isActiveCore = true),
            )
        assertFalse(AndroidModelReadinessPolicy.isTtsReady(partialDownloading))
        assertTrue(AndroidModelReadinessPolicy.isAnyAsrReady(partialDownloading))
        assertTrue(AndroidModelReadinessPolicy.isAsrReadyFor(LanguageCode.VI, partialDownloading))
        assertFalse(AndroidModelReadinessPolicy.isAsrReadyFor(LanguageCode.EN, partialDownloading))
        assertFalse(AndroidModelReadinessPolicy.isAllRequiredModelsReady(ProcessingMode.OFFLINE, partialDownloading))
        val blockedMsg = AndroidModelReadinessPolicy.askBlockedMessageVi(ProcessingMode.OFFLINE, partialDownloading)
        assertTrue(blockedMsg.contains("42%"))

        val readyWithZipformer =
            speechUiState(
                ttsStage = PackStage.Installed(totalBytes = 100, isActiveCore = false),
                zipformerStage = PackStage.Installed(totalBytes = 100, isActiveCore = false),
                coreStage = PackStage.Installed(totalBytes = 100, isActiveCore = true),
            )
        assertTrue(AndroidModelReadinessPolicy.isAllRequiredModelsReady(ProcessingMode.OFFLINE, readyWithZipformer))
        assertTrue(AndroidModelReadinessPolicy.isAsrReadyFor(LanguageCode.VI, readyWithZipformer))
        assertFalse(AndroidModelReadinessPolicy.isAsrReadyFor(LanguageCode.JA, readyWithZipformer))
    }

    @Test
    fun `StrictModelPackTtsPort blocks speak and reports progress until TTS pack is installed`() =
        runBlocking {
            var currentState =
                speechUiState(
                    ttsStage =
                        PackStage.Downloading(
                            downloadedBytes = 35,
                            totalBytes = 100,
                            speedBytesPerSec = 50,
                            etaSeconds = 2,
                        ),
                )
            val delegateCalls = mutableListOf<String>()
            val blockedNotices = mutableListOf<String>()
            var fakeNowMs = 10_000L

            val delegate =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        delegateCalls.add(text)
                    }

                    override suspend fun prefetch(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        delegateCalls.add("prefetch:$text")
                    }

                    override fun stop() = Unit
                }

            val gatedTts =
                StrictModelPackTtsPort(
                    delegate = delegate,
                    modelPacksStateProvider = { currentState },
                    onBlocked = { blockedNotices.add(it) },
                    nowMs = { fakeNowMs },
                )

            assertFalse(gatedTts.hasVoiceFor(LanguageCode.EN))
            gatedTts.prefetch("hello", LanguageCode.EN, 1.0f)
            gatedTts.speak("hello", LanguageCode.EN, 1.0f)
            assertTrue(delegateCalls.isEmpty())
            assertEquals(1, blockedNotices.size)
            assertTrue(blockedNotices.single().contains("35%"))

            // Rapid second tap inside cooldown does not spam notices
            fakeNowMs += 200L
            gatedTts.speak("world", LanguageCode.EN, 1.0f)
            assertEquals(1, blockedNotices.size)

            // Once installed, speak & prefetch delegate cleanly
            currentState = speechUiState(ttsStage = PackStage.Installed(totalBytes = 100, isActiveCore = false))
            assertTrue(gatedTts.hasVoiceFor(LanguageCode.EN))
            gatedTts.prefetch("hello", LanguageCode.EN, 1.0f)
            gatedTts.speak("hello", LanguageCode.EN, 1.0f)
            assertEquals(listOf("prefetch:hello", "hello"), delegateCalls)
        }

    @Test
    fun `StrictModelPackAsrPort blocks listenOnce with shouldFallbackToAudio=false until matching ASR pack installs`() =
        runBlocking {
            var currentState = speechUiState(zipformerStage = PackStage.NotDownloaded)
            var delegateListenCount = 0
            val blockedNotices = mutableListOf<String>()

            val delegate =
                object : SpeechRecognizerPort {
                    override fun isAvailable(language: LanguageCode): Boolean = true

                    override suspend fun listenOnce(
                        languageTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                    ): SpeechRecognitionResult {
                        delegateListenCount++
                        return SpeechRecognitionResult.Transcript("ok")
                    }

                    override fun stopListening() = Unit

                    override fun cancel() = Unit
                }

            val gatedAsr =
                StrictModelPackAsrPort(
                    delegate = delegate,
                    modelPacksStateProvider = { currentState },
                    onBlocked = { blockedNotices.add(it) },
                )

            assertFalse(gatedAsr.isAvailable(LanguageCode.VI))
            val blockedVi = assertIs<SpeechRecognitionResult.Failed>(gatedAsr.listenOnce("vi-VN"))
            assertFalse(blockedVi.shouldFallbackToAudio)
            assertEquals(0, delegateListenCount)
            assertEquals(1, blockedNotices.size)

            // Install Zipformer-vi: VI succeeds while EN (Whisper-only) still stays blocked!
            currentState = speechUiState(zipformerStage = PackStage.Installed(totalBytes = 100, isActiveCore = false))
            assertTrue(gatedAsr.isAvailable(LanguageCode.VI))
            assertFalse(gatedAsr.isAvailable(LanguageCode.EN))

            val viTranscript = assertIs<SpeechRecognitionResult.Transcript>(gatedAsr.listenOnce("vi-VN"))
            assertEquals("ok", viTranscript.text)
            assertEquals(1, delegateListenCount)

            val blockedEn = assertIs<SpeechRecognitionResult.Failed>(gatedAsr.listenOnce("en-US"))
            assertFalse(blockedEn.shouldFallbackToAudio)
            assertTrue(blockedEn.reason.contains("Nghe đa ngôn ngữ"))
            assertEquals(1, delegateListenCount)

            // Install Whisper-base: EN succeeds
            currentState =
                speechUiState(
                    zipformerStage = PackStage.Installed(totalBytes = 100, isActiveCore = false),
                    whisperStage = PackStage.Installed(totalBytes = 100, isActiveCore = false),
                )
            assertTrue(gatedAsr.isAvailable(LanguageCode.EN))
            assertIs<SpeechRecognitionResult.Transcript>(gatedAsr.listenOnce("en-US"))
            assertEquals(2, delegateListenCount)
        }
}
