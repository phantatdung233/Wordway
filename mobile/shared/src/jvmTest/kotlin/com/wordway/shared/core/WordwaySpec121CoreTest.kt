package com.wordway.shared.core

import com.wordway.shared.core.ask.AskDirectSubmissionOutcome
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.engine.NativeBenchmarkSample
import com.wordway.shared.core.engine.NativeLiteRtRuntimePort
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.packs.InMemoryModelPackStoragePort
import com.wordway.shared.core.packs.MobileSpeechTarget
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackRemoteFile
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackPrompt
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.packs.VERIFIED_ARCHIVE_MARKER_FILE
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.DiagnosticSpeechRecognizerPort
import com.wordway.shared.core.speech.NeuralTtsRunner
import com.wordway.shared.core.speech.ResolvedSpeechPack
import com.wordway.shared.core.speech.SpeechEngineIds
import com.wordway.shared.core.speech.SpeechMemoryGate
import com.wordway.shared.core.speech.SpeechPackManifest
import com.wordway.shared.core.speech.SpeechPackRouter
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwaySpec121CoreTest {
    private val baseUtcMs = 1_797_900_000_000L

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.US, b) }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun speechZipDescriptor(
        id: String,
        role: ModelPackRole,
        payload: ByteArray,
        extractedSizeBytes: Long = (payload.size * 2).toLong(),
        supportedLanguages: Set<LanguageCode> = LanguageCode.entries.toSet(),
        licenseSpdx: String = "OpenRAIL-M",
    ): ModelPackDescriptor =
        ModelPackDescriptor(
            id = id,
            tier = ModelPackTier.TARGET_LANGUAGE,
            targetLanguage = null,
            displayName = "Test Speech Pack $id",
            version = "2.0.0",
            sizeBytes = payload.size.toLong(),
            checksumSha256 = sha256Hex(payload),
            fileName = "$id.zip",
            localFileName = id,
            downloadUrl = "https://github.com/phantatdung233/Wordway/releases/download/models-supertonic3-v1/$id.zip",
            licenseSpdx = licenseSpdx,
            requiresCustomMirror = false,
            packRole = role,
            archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
            extractedSizeBytes = extractedSizeBytes,
            supportedLanguages = supportedLanguages,
        )

    private fun multiFileTtsDescriptor(
        id: String,
        filesByPath: Map<String, ByteArray>,
        baseUrl: String = ModelPackCatalog.SUPERTONIC3_RELEASE_BASE,
        manifest: SpeechPackManifest? =
            SpeechPackManifest(
                packId = id,
                runtime = SpeechPackManifest.RUNTIME_LITERT,
                modelFiles = filesByPath.keys.filter { it.endsWith(".tflite") },
                sampleRateHz = 44_100,
                buckets = listOf(32, 64, 96, 160),
                tokensFile = filesByPath.keys.firstOrNull { it.endsWith("unicode_indexer.json") },
                entryModel = filesByPath.keys.firstOrNull { it.endsWith(".tflite") },
            ),
    ): ModelPackDescriptor {
        val remoteFiles =
            filesByPath.map { (path, bytes) ->
                ModelPackRemoteFile(
                    relativePath = path,
                    downloadUrl = "$baseUrl/$path",
                    sizeBytes = bytes.size.toLong(),
                    checksumSha256 = sha256Hex(bytes),
                )
            }
        val totalBytes = remoteFiles.sumOf { it.sizeBytes }
        val bundleDigestInput =
            remoteFiles
                .sortedBy { it.relativePath }
                .joinToString("\n") { "${it.relativePath}:${it.checksumSha256}" }
                .encodeToByteArray()
        return ModelPackDescriptor(
            id = id,
            tier = ModelPackTier.TARGET_LANGUAGE,
            targetLanguage = null,
            displayName = "Giọng đọc ngoại tuyến",
            version = "2.0.0-litert",
            sizeBytes = totalBytes,
            checksumSha256 = sha256Hex(bundleDigestInput),
            fileName = id,
            localFileName = id,
            downloadUrl = remoteFiles.firstOrNull()?.downloadUrl.orEmpty(),
            licenseSpdx = "OpenRAIL-M",
            requiresCustomMirror = false,
            packRole = ModelPackRole.SPEECH_TTS,
            archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
            extractedSizeBytes = totalBytes,
            supportedLanguages =
                setOf(LanguageCode.VI, LanguageCode.EN, LanguageCode.JA, LanguageCode.KO, LanguageCode.FR),
            remoteFiles = remoteFiles,
            speechManifest = manifest,
        )
    }

    private fun staticTransferPort(payloadsByUrlSuffix: Map<String, ByteArray>): ModelPackTransferPort =
        object : ModelPackTransferPort {
            override fun isOnWifi(): Boolean = true

            override suspend fun executeSingleHop(
                request: SingleHopRequest,
                cancellation: TransferCancellationToken,
                onHeaders: (SingleHopHeaders) -> Boolean,
                onChunk: (buffer: ByteArray, length: Int) -> Unit,
            ): SingleHopOutcome {
                val payload =
                    payloadsByUrlSuffix.entries.firstOrNull { (suffix, _) -> request.url.endsWith(suffix) }?.value
                        ?: return SingleHopOutcome.TransportError("Missing fixture for ${request.url}")
                val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                if (onHeaders(headers)) {
                    onChunk(payload, payload.size)
                }
                return SingleHopOutcome.Completed(headers = headers, bytesStreamed = payload.size.toLong())
            }
        }

    @Test
    fun `catalog contains only supported mobile packs across Android LiteRT and iOS CoreML targets`() {
        val sha256HexRegex = Regex("^[0-9a-f]{64}$")

        // Verify both Android LiteRT and iOS CoreML target catalogs contain only 4 packs
        listOf(MobileSpeechTarget.ANDROID_LITERT, MobileSpeechTarget.IOS_COREML).forEach { target ->
            val targetEntries = ModelPackCatalog.entriesFor(target)
            assertEquals(
                listOf(
                    ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                    ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID,
                    ModelPackCatalog.PRONUNCIATION_PAM_EN_PACK_ID,
                    ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ),
                targetEntries.map { it.id },
            )
            assertEquals(targetEntries.size, targetEntries.map { it.localFileName }.toSet().size)
            targetEntries.forEach { desc ->
                assertFalse(desc.displayName.contains("espeak", ignoreCase = true))
                assertFalse(desc.downloadUrl.contains("pocket_tts", ignoreCase = true))
                assertFalse(desc.downloadUrl.contains("kokoro", ignoreCase = true))
                assertFalse(desc.downloadUrl.contains("zipformer", ignoreCase = true))
                assertFalse(desc.downloadUrl.contains("whisper", ignoreCase = true))
            }
        }

        // Android LiteRT Supertonic 3 descriptor (MULTI_FILE_MANIFEST, 4 buckets, .tflite)
        val androidTts =
            ModelPackCatalog
                .entriesFor(MobileSpeechTarget.ANDROID_LITERT)
                .first { it.id == ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID }
        assertEquals(ModelPackRole.SPEECH_TTS, androidTts.packRole)
        assertEquals(ModelPackArchiveFormat.MULTI_FILE_MANIFEST, androidTts.archiveFormat)
        assertEquals(146_081_787L, androidTts.sizeBytes)
        assertEquals(8, androidTts.remoteFiles.size)
        assertEquals(androidTts.sizeBytes, androidTts.remoteFiles.sumOf { it.sizeBytes })
        assertTrue(androidTts.downloadUrl.startsWith(ModelPackCatalog.SUPERTONIC3_RELEASE_BASE))
        assertTrue(sha256HexRegex.matches(androidTts.checksumSha256))
        val androidManifest = assertNotNull(androidTts.speechManifest)
        assertEquals(SpeechPackManifest.RUNTIME_LITERT, androidManifest.runtime)
        assertEquals(listOf(32, 64, 96, 160), androidManifest.buckets)
        assertEquals(44_100, androidManifest.sampleRateHz)
        assertTrue(androidManifest.modelFiles.all { it.endsWith(".tflite") })
        assertEquals(
            androidManifest,
            SpeechPackManifest.parseJson(androidManifest.toJson(), expectedPackId = androidTts.id),
        )

        // iOS CoreML FP16 Supertonic 3 descriptor (ZIP_ARCHIVE, bucket 160, .mlmodelc)
        val iosTts =
            ModelPackCatalog
                .entriesFor(MobileSpeechTarget.IOS_COREML)
                .first { it.id == ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID }
        assertEquals(ModelPackRole.SPEECH_TTS, iosTts.packRole)
        assertEquals(ModelPackArchiveFormat.ZIP_ARCHIVE, iosTts.archiveFormat)
        assertEquals(185_115_397L, iosTts.sizeBytes)
        assertEquals(202_039_287L, iosTts.extractedSizeBytes)
        assertTrue(iosTts.downloadUrl.startsWith(ModelPackCatalog.SUPERTONIC3_RELEASE_BASE))
        assertTrue(iosTts.downloadUrl.endsWith(".zip"))
        assertTrue(sha256HexRegex.matches(iosTts.checksumSha256))
        val iosManifest = assertNotNull(iosTts.speechManifest)
        assertEquals(SpeechPackManifest.RUNTIME_COREML, iosManifest.runtime)
        assertEquals(listOf(160), iosManifest.buckets)
        assertEquals(44_100, iosManifest.sampleRateHz)
        assertTrue(iosManifest.modelFiles.all { it.endsWith(".mlmodelc") })
        assertEquals(
            iosManifest,
            SpeechPackManifest.parseJson(iosManifest.toJson(), expectedPackId = iosTts.id),
        )

        // Only 1 speech pack descriptor exists, and ZH is excluded from onboarding recommendations
        val speechDescriptors = ModelPackCatalog.speechPackDescriptors()
        assertEquals(listOf(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID), speechDescriptors.map { it.id })
        listOf(TargetLanguage.EN, TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.FR).forEach { lang ->
            assertEquals(
                listOf(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID),
                ModelPackCatalog.onboardingSpeechPackIds(lang),
            )
        }
        assertTrue(ModelPackCatalog.onboardingSpeechPackIds(TargetLanguage.ZH).isEmpty())
    }

    @Test
    fun `startup reconcile purges obsolete ONNX packs legacy Supertonic3 installs and heals preferredTtsPackId`() =
        runTest(StandardTestDispatcher()) {
            val ttsFiles =
                linkedMapOf(
                    "litert/text_encoder.tflite" to ByteArray(512) { 11 },
                    "unicode_indexer.json" to "{}".encodeToByteArray(),
                )
            val newSupertonic =
                multiFileTtsDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    filesByPath = ttsFiles,
                )
            val catalogWithTtsOnly =
                ModelPackCatalog
                    .entriesFor(MobileSpeechTarget.ANDROID_LITERT)
                    .filter { it.id != newSupertonic.id } + newSupertonic
            val storage = InMemoryModelPackStoragePort()
            val transfer = staticTransferPort(ttsFiles)

            createInMemorySqlDriver().use { driver ->
                // Initialize default learner row, then simulate an earlier build containing legacy ONNX packs & rows.
                val learnerId =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        sessionScope = this,
                    ).use { initial -> initial.learner.current().id }
                val legacySeedStatements =
                    listOf(
                        "UPDATE learner_profile SET preferred_tts_pack_id = 'tts-vieneu-v3-nano-vi-v1';",
                        """
                        INSERT INTO model_packs(
                            id, learner_id, tier, target_language, version, size_bytes,
                            downloaded_bytes, checksum_sha256, status, updated_at_utc_ms
                        ) VALUES (
                            'asr-zipformer-vi-30m-v1', '$learnerId', 'TARGET_LANGUAGE',
                            NULL, '1.0.0', 77371172, 77371172, '${"1".repeat(64)}',
                            'INSTALLED', $baseUtcMs
                        );
                        """.trimIndent(),
                        """
                        INSERT INTO model_packs(
                            id, learner_id, tier, target_language, version, size_bytes,
                            downloaded_bytes, checksum_sha256, status, updated_at_utc_ms
                        ) VALUES (
                            'asr-whisper-base-multilang-v1', '$learnerId', 'TARGET_LANGUAGE',
                            NULL, '1.0.0', 160609290, 160609290, '${"2".repeat(64)}',
                            'INSTALLED', $baseUtcMs
                        );
                        """.trimIndent(),
                        """
                        INSERT INTO model_packs(
                            id, learner_id, tier, target_language, version, size_bytes,
                            downloaded_bytes, checksum_sha256, status, updated_at_utc_ms
                        ) VALUES (
                            'lang-ja-v1', '$learnerId', 'TARGET_LANGUAGE', 'ja',
                            '1.0.0', 294783298, 294783298, '${"3".repeat(64)}',
                            'INSTALLED', $baseUtcMs
                        );
                        """.trimIndent(),
                        """
                        INSERT INTO model_packs(
                            id, learner_id, tier, target_language, version, size_bytes,
                            downloaded_bytes, checksum_sha256, status, updated_at_utc_ms
                        ) VALUES (
                            '${ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID}', '$learnerId',
                            'TARGET_LANGUAGE', NULL, '1.0.0', 398944996, 398944996,
                            '005fca38c92c25b22678a3ad2ddd8228596c0c0d39490d1df97317f3bb9812f4',
                            'INSTALLED', $baseUtcMs
                        );
                        """.trimIndent(),
                    )
                for (sql in legacySeedStatements) {
                    driver.execute(null, sql, 0)
                }

                // Seed obsolete directories/files + old ONNX Supertonic 3 directory + stale staging bytes on disk
                storage.installedDirectories["asr-zipformer-vi-30m-v1"] =
                    mapOf("encoder.onnx" to ByteArray(64) { 1 })
                storage.installedDirectories["asr-whisper-base-multilang-v1"] =
                    mapOf("base-encoder.int8.onnx" to ByteArray(64) { 2 })
                storage.installedFiles["lang-ja-v1.litertlm"] = ByteArray(64) { 3 }
                storage.installedDirectories[newSupertonic.localFileName] =
                    mapOf(
                        "onnx/text_encoder.onnx" to ByteArray(64) { 4 },
                        VERIFIED_ARCHIVE_MARKER_FILE to
                            "005fca38c92c25b22678a3ad2ddd8228596c0c0d39490d1df97317f3bb9812f4".encodeToByteArray(),
                    )
                storage.stagedFiles[newSupertonic.localFileName] =
                    mutableMapOf("onnx/vocoder.onnx" to ByteArray(128) { 5 })

                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs + 10_000L),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = catalogWithTtsOnly,
                    sessionScope = this,
                ).use { core ->
                    core.modelPacks.reconcileOnStartup()

                    // 1. All obsolete pack directories, .litertlm files, and DB rows purged cleanly
                    assertNull(storage.installedDirectories["asr-zipformer-vi-30m-v1"])
                    assertNull(storage.installedDirectories["asr-whisper-base-multilang-v1"])
                    assertNull(storage.installedFiles["lang-ja-v1.litertlm"])
                    val persistedIds =
                        core.modelPacks
                            .packs()
                            .map { it.id }
                            .toSet()
                    assertFalse("asr-zipformer-vi-30m-v1" in persistedIds)
                    assertFalse("asr-whisper-base-multilang-v1" in persistedIds)
                    assertFalse("lang-ja-v1" in persistedIds)

                    // 2. Old ONNX Supertonic 3 + stale staging cleared and reset to NOT_DOWNLOADED (0 bytes)
                    assertNull(storage.installedDirectories[newSupertonic.localFileName])
                    assertNull(storage.stagedFiles[newSupertonic.localFileName])
                    val ttsItem =
                        core.modelPacks.state.value.speechPackItems
                            .single { it.descriptor.id == newSupertonic.id }
                    assertEquals(ModelPackStatus.NOT_DOWNLOADED, ttsItem.status)
                    assertEquals(0L, ttsItem.downloadedBytes)

                    // 3. Stale preferredTtsPackId healed cleanly to null when no valid TTS pack remains
                    assertNull(core.learner.current().preferredTtsPackId)

                    // 4. Re-download new LiteRT Supertonic 3, then simulate stale Whisper preferredTtsPackId on restart
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(newSupertonic.id))
                    advanceUntilIdle()
                    assertEquals(newSupertonic.id, core.learner.current().preferredTtsPackId)
                }

                driver.execute(
                    null,
                    "UPDATE learner_profile SET preferred_tts_pack_id = 'asr-whisper-base-multilang-v1';",
                    0,
                )

                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs + 30_000L),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = catalogWithTtsOnly,
                    sessionScope = this,
                ).use { restarted ->
                    restarted.modelPacks.reconcileOnStartup()
                    assertNotNull(restarted.modelPacks.installedDirectoryPath(newSupertonic.id))
                    assertEquals(newSupertonic.id, restarted.learner.current().preferredTtsPackId)
                }
            }
        }

    @Test
    fun `SpeechPackManifest parses shared fixture and CoreML bundle while rejecting traversal or invalid entries`() {
        var current: Path? = Path.of("").toAbsolutePath()
        while (current != null && !current.resolve("contracts/fixtures/speech-pack-manifest.json").exists()) {
            current = current.parent
        }
        val repoRoot = current ?: error("Could not locate contracts/fixtures/speech-pack-manifest.json")
        val fixtureJson = repoRoot.resolve("contracts/fixtures/speech-pack-manifest.json").readText()
        val parsedLiteRt =
            assertNotNull(
                SpeechPackManifest.parseJson(
                    fixtureJson,
                    expectedPackId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ),
            )
        assertEquals(SpeechPackManifest.RUNTIME_LITERT, parsedLiteRt.runtime)
        assertEquals(44_100, parsedLiteRt.sampleRateHz)
        assertEquals(listOf(32, 64, 96, 160), parsedLiteRt.buckets)
        assertEquals("litert/text_encoder.tflite", parsedLiteRt.entryModel)
        assertEquals("unicode_indexer.json", parsedLiteRt.tokensFile)
        assertEquals(parsedLiteRt, SpeechPackManifest.parseJson(parsedLiteRt.toJson()))

        val coreMlJson =
            """
            {
              "pack_id": "tts-supertonic3-multilang-v1",
              "runtime": "coreml",
              "model_files": ["coreml/duration_predictor.mlmodelc", "coreml/vocoder.mlmodelc"],
              "sample_rate_hz": 44100,
              "buckets": [160],
              "tokens_file": "unicode_indexer.json",
              "entry_model": "coreml/text_encoder.mlmodelc"
            }
            """.trimIndent()
        val parsedCoreMl = assertNotNull(SpeechPackManifest.parseJson(coreMlJson))
        assertEquals(SpeechPackManifest.RUNTIME_COREML, parsedCoreMl.runtime)
        assertEquals(
            listOf(
                "coreml/text_encoder.mlmodelc",
                "coreml/duration_predictor.mlmodelc",
                "coreml/vocoder.mlmodelc",
            ),
            parsedCoreMl.orderedModelFiles,
        )

        // Fail-closed rejections: traversal, marker smuggle, wrong extension for runtime, bad buckets/rate, camelCase
        val invalidPayloads =
            listOf(
                "",
                """{"packId":"tts-supertonic3-multilang-v1","runtime":"litert","modelFiles":["a.tflite"],"sampleRateHz":44100}""",
                """{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["../escape.tflite"],"sample_rate_hz":44100}""",
                """{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a\\b.tflite"],"sample_rate_hz":44100}""",
                """{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a.tflite"],"tokens_file":".wordway-verified-sha256","sample_rate_hz":44100}""",
                """{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["model.onnx"],"sample_rate_hz":44100}""",
                """{"pack_id":"tts-supertonic3-multilang-v1","runtime":"coreml","model_files":["model.tflite"],"sample_rate_hz":44100}""",
                """{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a.tflite"],"buckets":[64,32],"sample_rate_hz":44100}""",
                """{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a.tflite"],"sample_rate_hz":4000}""",
                """{"pack_id":"wrong-pack","runtime":"litert","model_files":["a.tflite"],"sample_rate_hz":44100}""",
            )
        invalidPayloads.forEach { badJson ->
            assertNull(
                SpeechPackManifest.parseJson(
                    badJson,
                    expectedPackId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ),
                "Expected rejection for: $badJson",
            )
        }
        assertNull(SpeechPackManifest.parseJson(fixtureJson, expectedPackId = "different-pack-id"))
    }

    @Test
    fun `CompositeNeuralTts routes 5 languages sends ZH to OS TTS respects Gate and logs diagnostics`() =
        runTest(StandardTestDispatcher()) {
            val supertonicZip = buildZipBytes(mapOf("litert/text_encoder.tflite" to ByteArray(512) { 1 }))
            val supertonicSupported =
                setOf(LanguageCode.VI, LanguageCode.EN, LanguageCode.JA, LanguageCode.KO, LanguageCode.FR)
            val supertonicDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = supertonicZip,
                    supportedLanguages = supertonicSupported,
                )
            val storage = InMemoryModelPackStoragePort()
            val transfer = staticTransferPort(mapOf(supertonicDesc.fileName to supertonicZip))

            val neuralCalls = mutableListOf<Pair<ResolvedSpeechPack, LanguageCode>>()
            val fallbackCalls = mutableListOf<Pair<String, LanguageCode>>()
            val diagnostics = mutableListOf<String>()
            var evictCount = 0
            var throwOnNeuralSpeak = false
            var preferredPackId: String? = null

            val neuralRunner =
                object : NeuralTtsRunner {
                    override suspend fun speak(
                        pack: ResolvedSpeechPack,
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        if (throwOnNeuralSpeak) {
                            throw IllegalStateException("LiteRT session execution failed")
                        }
                        neuralCalls.add(pack to language)
                    }

                    override fun stop() = Unit

                    override fun evictSessions() {
                        evictCount++
                    }
                }
            val osFallbackTts =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = language == LanguageCode.EN

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        fallbackCalls.add(text to language)
                    }

                    override fun stop() = Unit
                }

            val gate = SpeechMemoryGate(isLowRamConstrained = { true })
            var coreRef: WordwayCore? = null
            val compositeTts =
                CompositeNeuralTextToSpeechPort(
                    neuralRunner = neuralRunner,
                    fallbackPort = osFallbackTts,
                    directoryLookup = { packId -> coreRef?.modelPacks?.installedDirectoryPath(packId) },
                    speechMemoryGate = gate,
                    preferredPackIdProvider = { preferredPackId },
                    onFallbackDiagnostic = { diagnostics.add(it) },
                )

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    textToSpeechPort = compositeTts,
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = listOf(supertonicDesc),
                    sessionScope = this,
                    speechMemoryGate = gate,
                ).use { core ->
                    coreRef = core
                    val tts = assertNotNull(core.ttsOrchestrator)

                    // 1. Uninstalled -> OS TTS fallback with null error diagnostic
                    tts.speakText("Xin chào", LanguageCode.VI)
                    assertEquals(listOf("Xin chào" to LanguageCode.VI), fallbackCalls)
                    assertTrue(neuralCalls.isEmpty())
                    assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, core.lastTtsEngineUsed.value)
                    assertNull(core.lastNeuralTtsFallbackReason.value)

                    // 2. Install Supertonic 3 -> routes VI/EN/JA/KO/FR to neural, ZH to OS TTS
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(supertonicDesc.id))
                    advanceUntilIdle()
                    assertEquals(supertonicDesc.id, core.learner.current().preferredTtsPackId)
                    fallbackCalls.clear()
                    supertonicSupported.forEach { lang ->
                        assertTrue(compositeTts.hasVoiceFor(lang))
                        tts.speakText("hello-$lang", lang)
                    }
                    assertEquals(5, neuralCalls.size)
                    assertEquals(supertonicDesc.id, core.lastTtsEngineUsed.value)
                    assertNull(core.lastNeuralTtsFallbackReason.value)

                    assertFalse(compositeTts.hasVoiceFor(LanguageCode.ZH))
                    assertNull(
                        SpeechPackRouter.resolveTtsPack(
                            language = LanguageCode.ZH,
                            preferredPackId = supertonicDesc.id,
                            directoryLookup = { core.modelPacks.installedDirectoryPath(it) },
                        ),
                    )
                    tts.speakText("你好", LanguageCode.ZH)
                    assertEquals(listOf("你好" to LanguageCode.ZH), fallbackCalls)
                    assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, core.lastTtsEngineUsed.value)

                    // 3. Stale legacy preferred pack ID resolves cleanly to installed Supertonic 3
                    preferredPackId = "tts-legacy-removed-pack-v1"
                    neuralCalls.clear()
                    tts.speakText("Chào buổi sáng", LanguageCode.VI)
                    assertEquals(supertonicDesc.id, neuralCalls.single().first.packId)
                    preferredPackId = null

                    // 4. Low-RAM SpeechMemoryGate evicts sessions during Gemma 4, falls back with diagnostic, then resumes
                    neuralCalls.clear()
                    fallbackCalls.clear()
                    val evictsBefore = evictCount
                    gate.onBeforeCoreInference()
                    assertEquals(evictsBefore + 1, evictCount)
                    assertFalse(gate.canLoadNeuralSpeech())
                    tts.speakText("Đang stream Gemma 4", LanguageCode.VI)
                    assertEquals(listOf("Đang stream Gemma 4" to LanguageCode.VI), fallbackCalls)
                    assertEquals(
                        CompositeNeuralTextToSpeechPort.LOW_RAM_TTS_FALLBACK_REASON_VI,
                        core.lastNeuralTtsFallbackReason.value,
                    )

                    gate.onAfterCoreInference()
                    assertTrue(gate.canLoadNeuralSpeech())
                    fallbackCalls.clear()
                    tts.speakText("Hoàn tất Gemma 4", LanguageCode.VI)
                    assertEquals(supertonicDesc.id, neuralCalls.single().first.packId)
                    assertNull(core.lastNeuralTtsFallbackReason.value)

                    // 5. High-RAM (> 6 GB) retains sessions on Core inference until explicit evictAll()
                    val highRamGate = SpeechMemoryGate(isLowRamConstrained = { false })
                    var highEvictions = 0
                    highRamGate.registerEvictionListener { highEvictions++ }
                    highRamGate.onBeforeCoreInference()
                    assertEquals(0, highEvictions)
                    assertTrue(highRamGate.canLoadNeuralSpeech())
                    highRamGate.onAfterCoreInference()
                    highRamGate.evictAll()
                    assertEquals(1, highEvictions)

                    // 6. Neural exception evicts, captures explicit diagnostic, and falls back to OS TTS
                    throwOnNeuralSpeak = true
                    tts.speakText("Fallback sau lỗi", LanguageCode.EN)
                    assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, core.lastTtsEngineUsed.value)
                    val errReason = assertNotNull(core.lastNeuralTtsFallbackReason.value)
                    assertTrue(errReason.contains("LiteRT session execution failed"))
                    assertTrue(diagnostics.any { it.contains("LiteRT session execution failed") })
                }
            }
        }

    @Test
    fun `TtsOrchestrator and CompositeNeuralTextToSpeechPort survive failing OS fallback`() =
        runTest(StandardTestDispatcher()) {
            val storage = InMemoryModelPackStoragePort()
            val transfer = staticTransferPort(emptyMap())
            val gate = SpeechMemoryGate(isLowRamConstrained = { false })
            val neuralRunner =
                object : NeuralTtsRunner {
                    override suspend fun speak(
                        pack: ResolvedSpeechPack,
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) = Unit

                    override fun stop() = Unit

                    override fun evictSessions() = Unit
                }
            val compositeTts =
                CompositeNeuralTextToSpeechPort(
                    neuralRunner = neuralRunner,
                    fallbackPort =
                        object : TextToSpeechPort {
                            override fun hasVoiceFor(language: LanguageCode): Boolean = false

                            override suspend fun speak(
                                text: String,
                                language: LanguageCode,
                                speechRate: Float,
                                voiceId: String?,
                            ): Unit = throw IllegalStateException("Không thể khởi tạo giọng đọc hệ thống Android.")

                            override fun stop() = Unit
                        },
                    directoryLookup = { null },
                    speechMemoryGate = gate,
                )

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = 1_770_000_000_000L),
                    textToSpeechPort = compositeTts,
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = emptyList(),
                    sessionScope = this,
                    speechMemoryGate = gate,
                ).use { core ->
                    val tts = assertNotNull(core.ttsOrchestrator)
                    val events =
                        kotlinx.coroutines.flow.flowOf(
                            com.wordway.shared.core.engine.AskStreamEvent.Segment(
                                askId = "ask-cloud-1",
                                responseId = "resp-cloud-1",
                                segment =
                                    com.wordway.shared.contracts.ResponseSegment(
                                        seq = 1,
                                        lang = LanguageCode.EN,
                                        text = "Coffee cup",
                                    ),
                            ),
                        )
                    val collected = tts.streamAndSpeakAsync(events = events, playbackScope = this).toList()
                    advanceUntilIdle()

                    assertEquals(1, collected.size)
                    assertFalse(tts.state.value.isSpeaking)
                    val warnings = tts.state.value.warnings
                    assertTrue(warnings.any { it.language == LanguageCode.EN })
                    val fallbackReason = assertNotNull(core.lastNeuralTtsFallbackReason.value)
                    assertTrue(fallbackReason.contains("Không thể khởi tạo giọng đọc hệ thống Android."))
                }
            }
        }

    @Test
    fun `MULTI_FILE_MANIFEST and ZIP_ARCHIVE transfers validate checksums mirrors zip-slip and space`() =
        runTest(StandardTestDispatcher()) {
            // 1. MULTI_FILE_MANIFEST download + mirror + SHA-256 verification + commit
            val modelBytes = ByteArray(1024) { (it % 251).toByte() }
            val indexBytes = """{"vocab": 42}""".encodeToByteArray()
            val files =
                linkedMapOf(
                    "litert/text_encoder.tflite" to modelBytes,
                    "unicode_indexer.json" to indexBytes,
                )
            val desc =
                multiFileTtsDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    filesByPath = files,
                )
            val mirrorUrls = mutableListOf<String>()
            val storage = InMemoryModelPackStoragePort()
            val mirrorTransfer =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome {
                        mirrorUrls.add(request.url)
                        val payload =
                            when {
                                request.url.endsWith("/litert/text_encoder.tflite") -> modelBytes
                                request.url.endsWith("/unicode_indexer.json") -> indexBytes
                                else -> return SingleHopOutcome.TransportError("Unexpected URL: ${request.url}")
                            }
                        val h = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                        if (onHeaders(h)) onChunk(payload, payload.size)
                        return SingleHopOutcome.Completed(h, payload.size.toLong())
                    }
                }
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = mirrorTransfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/litert/",
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { core ->
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()
                    assertNotNull(core.modelPacks.installedDirectoryPath(desc.id))
                    assertEquals(
                        listOf(
                            "https://mirror.wordway.test/litert/${desc.id}/litert/text_encoder.tflite",
                            "https://mirror.wordway.test/litert/${desc.id}/unicode_indexer.json",
                        ),
                        mirrorUrls,
                    )
                }
            }

            // 2. ZIP_ARCHIVE zip-slip rollback + compressed+extracted storage guard
            val zipSlip = buildZipBytes(mapOf("../escape.mlmodelc/model.mil" to ByteArray(512) { 3 }))
            val zipDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = zipSlip,
                    extractedSizeBytes = 2048L,
                )
            val totalRequired = zipDesc.sizeBytes + 2048L
            val zipStorage = InMemoryModelPackStoragePort(freeBytes = totalRequired - 1L)
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = staticTransferPort(mapOf(zipDesc.fileName to zipSlip)),
                    modelPackStoragePort = zipStorage,
                    modelPackCatalogDescriptors = listOf(zipDesc),
                    sessionScope = this,
                ).use { core ->
                    val prompt = assertIs<PackDownloadOutcome.PromptRequired>(core.modelPacks.downloadPack(zipDesc.id))
                    assertIs<PackPrompt.InsufficientStorage>(prompt.prompt)

                    zipStorage.freeBytes = totalRequired
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(zipDesc.id))
                    advanceUntilIdle()
                    assertNull(core.modelPacks.installedDirectoryPath(zipDesc.id))
                    assertNull(zipStorage.partFiles[zipDesc.localFileName])
                    val stage =
                        assertIs<PackStage.Failed>(
                            core.modelPacks.state.value.speechPackItems
                                .single()
                                .stage,
                        )
                    assertTrue(stage.messageVi.contains("giải nén"))
                }
            }
        }

    @Test
    fun `AskSession VOICE preserves ADR-0007 Gemma 4 AudioBytes fallback and ASR diagnostics`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val capturedAudioBytes = mutableListOf<ByteArray?>()
            val engineFlow = MutableStateFlow<String?>(null)
            val reasonFlow = MutableStateFlow<String?>(null)
            val diagnosticAsrPort =
                object : DiagnosticSpeechRecognizerPort {
                    override val lastEngineUsed: StateFlow<String?> = engineFlow.asStateFlow()
                    override val lastFallbackReason: StateFlow<String?> = reasonFlow.asStateFlow()

                    override fun isAvailable(language: LanguageCode): Boolean = true

                    override suspend fun listenOnce(
                        languageTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                    ): SpeechRecognitionResult {
                        engineFlow.value = SpeechEngineIds.ENGINE_SYSTEM_ASR
                        reasonFlow.value = "ML Kit GenAI không khả dụng — dùng SpeechRecognizer hệ thống."
                        return SpeechRecognitionResult.Failed(
                            reason = "ASR unavailable",
                            shouldFallbackToAudio = true,
                        )
                    }

                    override fun stopListening() = Unit

                    override fun cancel() = Unit
                }

            val audioPayload = byteArrayOf(0x52, 0x49, 0x46, 0x46, 1, 2, 3, 4)
            val runtime =
                object : NativeLiteRtRuntimePort {
                    override suspend fun prewarm(modelPath: String) = Unit

                    override suspend fun generateStreaming(
                        modelPath: String,
                        prompt: String,
                        photoBytes: ByteArray?,
                        audioBytes: ByteArray?,
                        askId: String,
                        onChunk: (String) -> Unit,
                    ): String {
                        capturedAudioBytes.add(audioBytes)
                        val reply = "OBJ: cup | cốc | /kʌp/\nVI: Đây là cốc.\nEN: This is a cup.\n"
                        onChunk(reply)
                        return reply
                    }

                    override suspend fun runBenchmark(
                        modelPath: String,
                        prompt: String,
                        askId: String,
                    ): NativeBenchmarkSample = NativeBenchmarkSample("ok", 10L, 100)

                    override fun cancel(askId: String) = Unit

                    override fun close() = Unit
                }
            val inferencePort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/core-offline-v1.litertlm" },
                    nativeRuntime = runtime,
                    localMediaLoader = { uri -> if (uri == "file:///voice/ask.wav") audioPayload else null },
                    ioDispatcher = dispatcher,
                )

            createInMemorySqlDriver().use { driver ->
                val coreDesc =
                    requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
                val coreReadyDeferred = CompletableDeferred<Unit>()
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine =
                        LocalEngine(
                            inferencePort = inferencePort,
                            isCorePackReady = { coreReadyDeferred.isCompleted },
                            allowDemoFallback = false,
                        ),
                    speechRecognizerPort = diagnosticAsrPort,
                    sessionScope = this,
                ).use { core ->
                    core.learner.completeOnboarding(TargetLanguage.EN, Level.A1, Persona.BUDDY)
                    core.learner.setProcessingMode(ProcessingMode.OFFLINE)
                    core.modelPacks.startDownload(coreDesc.id, 10L * 1024L * 1024L * 1024L)
                    core.modelPacks.completeDownload(coreDesc.id, coreDesc.checksumSha256)
                    coreReadyDeferred.complete(Unit)

                    val asrResult = core.speechRecognizer.listenOnce("en-US")
                    assertIs<SpeechRecognitionResult.Failed>(asrResult)
                    assertTrue(asrResult.shouldFallbackToAudio)
                    assertEquals(SpeechEngineIds.ENGINE_SYSTEM_ASR, core.lastAsrEngineUsed.value)
                    assertNotNull(core.lastAsrFallbackReason.value)

                    val outcome =
                        core.ask.submitDirectAsk(
                            questionText = null,
                            audioUri = "file:///voice/ask.wav",
                            processingMode = ProcessingMode.OFFLINE,
                        )
                    assertIs<AskDirectSubmissionOutcome.Succeeded>(outcome)
                }
            }
            assertEquals(1, capturedAudioBytes.size)
            assertTrue(audioPayload.contentEquals(capturedAudioBytes.single()))

            // Also verify direct Gemma 4 AudioBytes loading cleanly when invoked through LocalEngine
            val streamed =
                inferencePort
                    .streamInference(
                        OnDeviceInferenceInput(
                            request =
                                EngineAskRequest(
                                    askId = "ask-audio-fallback",
                                    idempotencyKey = "idem-audio-fallback",
                                    trackId = "track-en",
                                    processingMode = ProcessingMode.OFFLINE,
                                    nativeLanguage = LanguageCode.VI,
                                    targetLanguage = TargetLanguage.EN,
                                    level = Level.A1,
                                    questionText = null,
                                    audioUri = "file:///voice/ask.wav",
                                ),
                            effectivePhotoUri = null,
                            followUpHistory = emptyList(),
                        ),
                    ).toList()
            assertTrue(streamed.any { it is EngineAskEvent.ResponseCompleted })
            assertEquals(2, capturedAudioBytes.size)
            assertTrue(audioPayload.contentEquals(capturedAudioBytes.last()))
        }
}
