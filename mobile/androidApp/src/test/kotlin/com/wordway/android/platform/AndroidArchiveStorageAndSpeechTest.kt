package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackRemoteFile
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.ResolvedSpeechPack
import com.wordway.shared.core.speech.SpeechMemoryGate
import com.wordway.shared.core.speech.SpeechPackManifest
import com.wordway.shared.core.speech.TextToSpeechPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun computeSha256(bytes: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { b -> "%02x".format(Locale.US, b) }

private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
        for ((name, data) in entries) {
            zos.putNextEntry(ZipEntry(name))
            if (!name.endsWith("/")) {
                zos.write(data)
            }
            zos.closeEntry()
        }
    }
    return baos.toByteArray()
}

private fun archiveSpeechDescriptor(
    id: String = "tts-supertonic3-multilang-v1",
    checksumSha256: String,
    sizeBytes: Long,
    role: ModelPackRole = ModelPackRole.SPEECH_TTS,
): ModelPackDescriptor =
    ModelPackDescriptor(
        id = id,
        tier = ModelPackTier.TARGET_LANGUAGE,
        targetLanguage = null,
        displayName = "Speech Pack $id",
        version = "1.0.0",
        sizeBytes = sizeBytes,
        checksumSha256 = checksumSha256,
        fileName = "$id.zip",
        localFileName = id,
        licenseSpdx = "OpenRAIL-M",
        packRole = role,
        archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
        extractedSizeBytes = sizeBytes * 2L,
        supportedLanguages = setOf(LanguageCode.VI, LanguageCode.EN),
    )

class AndroidArchiveStorageAndSpeechTest {
    @Test
    fun `valid ZIP archive commits atomically with verified marker, scans cleanly, and deletes recursively`() {
        val tempDir = Files.createTempDirectory("wordway-zip-valid").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val manifestBytes =
                """{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["litert/vocoder.tflite"],"sample_rate_hz":44100}"""
                    .toByteArray()
            val modelBytes = byteArrayOf(0x08, 0x09, 0x10, 0x11, 0x12, 0x13)
            val zipBytes =
                buildZipBytes(
                    linkedMapOf(
                        "manifest.json" to manifestBytes,
                        "litert/vocoder.tflite" to modelBytes,
                    ),
                )
            val expectedSha = computeSha256(zipBytes)
            val desc = archiveSpeechDescriptor(checksumSha256 = expectedSha, sizeBytes = zipBytes.size.toLong())

            storage.openPartWriter(desc, startOffset = 0L).use { writer ->
                writer.write(zipBytes, 0, zipBytes.size)
                writer.sync()
            }
            assertEquals(expectedSha, storage.computeSha256Hex(desc, fromPartFile = true))

            val committedPath = storage.atomicCommitPart(desc)
            val expectedDir = File(tempDir, desc.localFileName)

            assertEquals(expectedDir.absolutePath, committedPath)
            assertEquals(expectedDir.absolutePath, storage.installedDirectoryPath(desc))
            assertEquals(expectedDir.absolutePath, storage.installedFilePath(desc))
            assertTrue(expectedDir.isDirectory)
            assertFalse(File(tempDir, "${desc.localFileName}.part").exists())
            assertFalse(File(tempDir, "${desc.localFileName}.extracting").exists())

            assertContentEquals(manifestBytes, File(expectedDir, "manifest.json").readBytes())
            assertContentEquals(modelBytes, File(expectedDir, "litert/vocoder.tflite").readBytes())

            val marker = File(expectedDir, ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE)
            assertTrue(marker.isFile)
            assertEquals(expectedSha, marker.readText().trim())

            val scan = storage.scanFiles(listOf(desc))
            assertEquals(setOf(desc.id), scan.installedPackIds)
            assertTrue(scan.partialBytesByPackId.isEmpty())
            assertEquals(expectedSha, storage.computeSha256Hex(desc, fromPartFile = false))

            // Corrupt/remove marker -> fails closed so startup reconciliation drops incomplete extractions
            assertTrue(marker.delete())
            assertNull(storage.installedDirectoryPath(desc))
            assertNull(storage.installedFilePath(desc))
            assertNull(storage.computeSha256Hex(desc, fromPartFile = false))
            assertTrue(storage.scanFiles(listOf(desc)).installedPackIds.isEmpty())

            // Recursive deletion cleans entire extracted directory tree
            storage.deletePackFiles(desc, deleteInstalled = true, deletePart = true)
            assertFalse(expectedDir.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `zip-slip malicious entry fails closed without escaping storage dir and cleans staging`() {
        val outerDir = Files.createTempDirectory("wordway-zip-slip-root").toFile()
        val storageDir = File(outerDir, "packs").apply { mkdirs() }
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = storageDir)
            val maliciousZip =
                buildZipBytes(
                    linkedMapOf(
                        "manifest.json" to """{"model_files":["ok.tflite"]}""".toByteArray(),
                        "../../evil.txt" to "pwned".toByteArray(),
                    ),
                )
            val desc =
                archiveSpeechDescriptor(
                    id = "evil-pack",
                    checksumSha256 = computeSha256(maliciousZip),
                    sizeBytes = maliciousZip.size.toLong(),
                )

            storage.openPartWriter(desc, startOffset = 0L).use { writer ->
                writer.write(maliciousZip, 0, maliciousZip.size)
                writer.sync()
            }

            assertFailsWith<SecurityException> {
                storage.atomicCommitPart(desc)
            }

            assertFalse(File(outerDir, "evil.txt").exists(), "Zip-slip must never write outside target dir")
            assertFalse(File(storageDir, "evil.txt").exists(), "Zip-slip must never escape into storageDir")
            assertFalse(File(storageDir, desc.localFileName).exists(), "Failed commit must not publish target dir")
            assertFalse(
                File(storageDir, "${desc.localFileName}.extracting").exists(),
                "Staging dir must be cleaned up on zip-slip rejection",
            )
            assertNull(storage.installedDirectoryPath(desc))
        } finally {
            outerDir.deleteRecursively()
        }
    }

    @Test
    fun `corrupt and truncated ZIP archives fail closed and clean staging directory`() {
        val tempDir = Files.createTempDirectory("wordway-zip-corrupt").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)

            // 1. Non-ZIP garbage bytes
            val garbage = "not-a-valid-zip-archive-payload".toByteArray()
            val garbageDesc =
                archiveSpeechDescriptor(
                    id = "corrupt-garbage-pack",
                    checksumSha256 = computeSha256(garbage),
                    sizeBytes = garbage.size.toLong(),
                )
            storage.openPartWriter(garbageDesc, startOffset = 0L).use { it.write(garbage, 0, garbage.size) }

            assertFailsWith<Exception> {
                storage.atomicCommitPart(garbageDesc)
            }
            assertFalse(File(tempDir, "${garbageDesc.localFileName}.extracting").exists())
            assertFalse(File(tempDir, garbageDesc.localFileName).exists())

            // 2. Truncated ZIP bytes (cut off Central Directory & tail)
            val validZip =
                buildZipBytes(
                    linkedMapOf(
                        "manifest.json" to """{"model_files":["m.tflite"]}""".toByteArray(),
                        "m.tflite" to ByteArray(2048) { idx -> (idx % 251).toByte() },
                    ),
                )
            val truncated = validZip.copyOf(validZip.size / 2)
            val truncatedDesc =
                archiveSpeechDescriptor(
                    id = "corrupt-truncated-pack",
                    checksumSha256 = computeSha256(truncated),
                    sizeBytes = truncated.size.toLong(),
                )
            storage.openPartWriter(truncatedDesc, startOffset = 0L).use { it.write(truncated, 0, truncated.size) }

            assertFailsWith<Exception> {
                storage.atomicCommitPart(truncatedDesc)
            }
            assertFalse(File(tempDir, "${truncatedDesc.localFileName}.extracting").exists())
            assertFalse(File(tempDir, truncatedDesc.localFileName).exists())
            assertNull(storage.installedDirectoryPath(truncatedDesc))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `atomicCommitPart replaces existing extracted ZIP directory cleanly without leftovers`() {
        val tempDir = Files.createTempDirectory("wordway-zip-replace").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val v1Zip = buildZipBytes(mapOf("manifest.json" to "v1".toByteArray(), "old.tflite" to byteArrayOf(1)))
            val v1Desc =
                archiveSpeechDescriptor(
                    id = "upgrade-pack",
                    checksumSha256 = computeSha256(v1Zip),
                    sizeBytes = v1Zip.size.toLong(),
                )
            storage.openPartWriter(v1Desc, 0L).use { it.write(v1Zip, 0, v1Zip.size) }
            storage.atomicCommitPart(v1Desc)
            assertNotNull(storage.installedDirectoryPath(v1Desc))

            val v2Zip = buildZipBytes(mapOf("manifest.json" to "v2".toByteArray(), "new.tflite" to byteArrayOf(2, 3)))
            val v2Sha = computeSha256(v2Zip)
            val v2Desc =
                archiveSpeechDescriptor(
                    id = "upgrade-pack",
                    checksumSha256 = v2Sha,
                    sizeBytes = v2Zip.size.toLong(),
                )
            storage.openPartWriter(v2Desc, 0L).use { it.write(v2Zip, 0, v2Zip.size) }
            val committed = storage.atomicCommitPart(v2Desc)

            val dir = File(committed)
            assertTrue(File(dir, "new.tflite").isFile)
            assertFalse(File(dir, "old.tflite").exists())
            assertEquals("v2", File(dir, "manifest.json").readText())
            assertEquals(v2Sha, storage.computeSha256Hex(v2Desc, fromPartFile = false))
            assertFalse(File(tempDir, "${v2Desc.localFileName}.replacing").exists())
            assertFalse(File(tempDir, "${v2Desc.localFileName}.extracting").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `LiteRT TTS runner caches 4 Supertonic sessions, runs adaptive steps, plays 44kHz PCM, and evicts`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-litert-tts-pack").toFile()
            try {
                createFakeLiteRtPackDir(packDir)

                val vectorStepCalls = AtomicInteger(0)
                val fakeLoader =
                    ScriptedLiteRtModelLoader { modelFile ->
                        when (modelFile.name) {
                            "duration_predictor.tflite" -> { _, _, _ -> floatArrayOf(0.1f) }
                            "text_encoder.tflite" -> { sig, _, _ ->
                                val bucket = sig.removePrefix("b").toInt()
                                FloatArray(256 * bucket) { 0.25f }
                            }
                            "vector_estimator.tflite" -> { _, floatInputs, _ ->
                                vectorStepCalls.incrementAndGet()
                                requireNotNull(floatInputs["noisy_latent"]).copyOf()
                            }
                            "vocoder.tflite" -> { sig, _, _ ->
                                val bucket = sig.removePrefix("b").toInt()
                                FloatArray(bucket * 3072) { idx -> if (idx % 2 == 0) 0.2f else -0.2f }
                            }
                            else -> error("Unexpected TTS model file ${modelFile.name}")
                        }
                    }
                val fakePlayer = FakePcmAudioPlayer()
                val osFallback = FakeOsTtsPort()
                val gate = SpeechMemoryGate(isLowRamConstrained = { true })

                val ttsRunner =
                    AndroidLiteRtTtsRunner(
                        modelLoader = fakeLoader,
                        audioPlayer = fakePlayer,
                    )
                assertTrue(
                    ttsRunner.supportsPack(
                        ResolvedSpeechPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, packDir.absolutePath),
                    ),
                )

                val composite =
                    CompositeNeuralTextToSpeechPort(
                        neuralRunner = ttsRunner,
                        fallbackPort = osFallback,
                        directoryLookup = { packId ->
                            if (packId == ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID) {
                                packDir.absolutePath
                            } else {
                                null
                            }
                        },
                        speechMemoryGate = gate,
                    )

                composite.speak("Xin chao", LanguageCode.VI, 1.0f, null)
                composite.speak("Hello world", LanguageCode.EN, 1.25f, null)

                assertEquals(
                    4,
                    fakeLoader.createdCount.get(),
                    "4 Supertonic LiteRT models should be cached across TTS calls",
                )
                assertEquals(
                    8,
                    vectorStepCalls.get(),
                    "Short utterances (<= 25 chars) use 4 adaptive diffusion steps each (2 x 4 = 8)",
                )
                assertEquals(2, fakePlayer.playedClips.size)
                assertEquals(44_100, fakePlayer.playedClips[0].second)
                assertEquals(4_410, fakePlayer.playedClips[0].first.size, "0.1s at 44.1kHz trimmed cleanly")
                assertEquals(3_528, fakePlayer.playedClips[1].first.size, "0.1s / 1.25x speed trimmed cleanly")
                assertEquals(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, composite.lastTtsEngineUsed.value)
                assertNull(composite.lastNeuralTtsFallbackReason.value)
                assertEquals(0, osFallback.spokenTexts.size)
                assertEquals(0, fakeLoader.closedCount.get())

                // Repeat tap on identical phrase hits PCM LRU cache -> 0 extra LiteRT inference steps!
                val stepsBeforeCacheHit = vectorStepCalls.get()
                composite.speak("Xin chao", LanguageCode.VI, 1.0f, null)
                assertEquals(
                    stepsBeforeCacheHit,
                    vectorStepCalls.get(),
                    "Repeated utterance must hit PCM LRU cache without running LiteRT synthesis",
                )
                assertEquals(3, fakePlayer.playedClips.size)

                // Longer sentence (> 25 chars) runs 3 diffusion steps
                composite.speak("This is a longer example sentence for full synthesis.", LanguageCode.EN, 1.0f, null)
                assertEquals(
                    stepsBeforeCacheHit + 3,
                    vectorStepCalls.get(),
                    "Longer sentences (> 25 chars) must execute 3 diffusion steps",
                )

                // Chinese (ZH) is excluded from Supertonic 3 -> routes cleanly to OS TTS without invoking LiteRT
                val callsBeforeZh = vectorStepCalls.get()
                composite.speak("你好", LanguageCode.ZH, 1.0f, null)
                assertEquals(listOf("你好"), osFallback.spokenTexts)
                assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, composite.lastTtsEngineUsed.value)
                assertNull(composite.lastNeuralTtsFallbackReason.value)
                assertEquals(callsBeforeZh, vectorStepCalls.get())
                assertFailsWith<LiteRtSpeechFallbackException> {
                    ttsRunner.speak(
                        pack =
                            ResolvedSpeechPack(
                                packId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                                directoryPath = packDir.absolutePath,
                            ),
                        text = "你好",
                        language = LanguageCode.ZH,
                        speechRate = 1.0f,
                        voiceId = null,
                    )
                }

                // Gemma 4 inference begins on <= 6 GB RAM device -> evict all 4 native LiteRT sessions immediately
                gate.onBeforeCoreInference()
                assertEquals(4, fakeLoader.closedCount.get(), "Gemma 4 gate must close all cached LiteRT TTS models")

                // Mid-inference TTS routes directly to OS fallback without reopening LiteRT sessions
                composite.speak("Tra da", LanguageCode.VI, 1.0f, null)
                assertEquals(listOf("你好", "Tra da"), osFallback.spokenTexts)
                assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, composite.lastTtsEngineUsed.value)
                assertNotNull(composite.lastNeuralTtsFallbackReason.value)
                assertEquals(4, fakeLoader.createdCount.get())

                // After Gemma 4 finishes -> LiteRT reloads all 4 sessions cleanly
                gate.onAfterCoreInference()
                composite.speak("Banh mi", LanguageCode.VI, 1.0f, null)
                assertEquals(8, fakeLoader.createdCount.get())
                assertEquals(5, fakePlayer.playedClips.size)
                assertEquals(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, composite.lastTtsEngineUsed.value)
                assertNull(composite.lastNeuralTtsFallbackReason.value)
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `AndroidSystemTextToSpeechAdapter returns cleanly without throwing when OS TTS fails init or speak`() =
        runBlocking {
            val unreadyEngine =
                object : SystemTtsEngine {
                    override val isReady: Boolean = false

                    override fun hasFailedInit(): Boolean = true

                    override suspend fun awaitReady(timeoutMs: Long): Boolean = false

                    override fun isLanguageAvailable(locale: Locale): Boolean = false

                    override suspend fun speakAndAwait(
                        text: String,
                        locale: Locale,
                        speechRate: Float,
                        utteranceId: String,
                    ) {
                        error("must not call speakAndAwait when unready")
                    }

                    override fun stop() = Unit

                    override fun shutdown() = Unit
                }
            val unreadyAdapter = AndroidSystemTextToSpeechAdapter(unreadyEngine)
            assertFalse(unreadyAdapter.hasVoiceFor(LanguageCode.EN))
            unreadyAdapter.speak("Hello", LanguageCode.EN, 1.0f)

            val failingSpeakEngine =
                object : SystemTtsEngine {
                    override val isReady: Boolean = true

                    override fun hasFailedInit(): Boolean = false

                    override suspend fun awaitReady(timeoutMs: Long): Boolean = true

                    override fun isLanguageAvailable(locale: Locale): Boolean = true

                    override suspend fun speakAndAwait(
                        text: String,
                        locale: Locale,
                        speechRate: Float,
                        utteranceId: String,
                    ): Unit = throw LiteRtSpeechFallbackException("OS TTS error")

                    override fun stop() = Unit

                    override fun shutdown() = Unit
                }
            val failingAdapter = AndroidSystemTextToSpeechAdapter(failingSpeakEngine)
            failingAdapter.speak("Hello", LanguageCode.EN, 1.0f)
        }

    @Test
    fun `LiteRT TTS runner propagates explicit fallback diagnostic when assets missing or CompiledModel throws`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-litert-tts-fallback").toFile()
            try {
                // Missing required Supertonic 3 LiteRT multi-model assets
                File(packDir, "manifest.json").writeText(
                    """{"pack_id":"${ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID}","runtime":"litert","model_files":["litert/vocoder.tflite"],"sample_rate_hz":44100}""",
                )
                val fakeLoader = ScriptedLiteRtModelLoader(shouldThrowOnCreate = true)
                val fakePlayer = FakePcmAudioPlayer()
                val osFallback = FakeOsTtsPort()
                val diagnostics = mutableListOf<String>()
                val gate = SpeechMemoryGate(isLowRamConstrained = { false })

                val ttsRunner = AndroidLiteRtTtsRunner(modelLoader = fakeLoader, audioPlayer = fakePlayer)
                assertFalse(
                    ttsRunner.supportsPack(
                        ResolvedSpeechPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, packDir.absolutePath),
                    ),
                )

                val composite =
                    CompositeNeuralTextToSpeechPort(
                        neuralRunner = ttsRunner,
                        fallbackPort = osFallback,
                        directoryLookup = { packId ->
                            if (packId == ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID) {
                                packDir.absolutePath
                            } else {
                                null
                            }
                        },
                        speechMemoryGate = gate,
                        onFallbackDiagnostic = { diagnostics += it },
                    )

                composite.speak("Bonjour", LanguageCode.FR, 1.0f, null)
                assertEquals(listOf("Bonjour"), osFallback.spokenTexts)
                assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, composite.lastTtsEngineUsed.value)
                assertNotNull(composite.lastNeuralTtsFallbackReason.value)
                assertEquals(
                    0,
                    fakeLoader.createdCount.get(),
                    "Missing Supertonic 3 files must fail fast before LiteRT CompiledModel load",
                )

                // Complete 4-model pack present, but CompiledModel throws -> explicit error captured & falls back
                createFakeLiteRtPackDir(packDir)
                assertTrue(
                    ttsRunner.supportsPack(
                        ResolvedSpeechPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, packDir.absolutePath),
                    ),
                )
                composite.speak("Merci", LanguageCode.FR, 1.0f, null)
                assertEquals(listOf("Bonjour", "Merci"), osFallback.spokenTexts)
                assertEquals(0, fakePlayer.playedClips.size)
                assertTrue(
                    composite.lastNeuralTtsFallbackReason.value
                        .orEmpty()
                        .contains("Simulated LiteRT load failure"),
                    "Exact LiteRT failure diagnostic must propagate without silent swallow",
                )
                assertTrue(diagnostics.isNotEmpty())
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `speech packs stay separate from onboarding core packs and notice has zero banned strings`() {
        val coreIds = ModelPackCatalog.v1ProductionDescriptors().map { it.id }.toSet()
        val speechIds = ModelPackCatalog.speechPackDescriptors().map { it.id }.toSet()
        assertEquals(setOf(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID), speechIds)
        assertTrue(coreIds.intersect(speechIds).isEmpty(), "Onboarding core packs must never mix speech packs")

        val noticeFile = File("src/main/assets/THIRD_PARTY_NOTICE.txt")
        assertTrue(noticeFile.isFile, "Expected Android THIRD_PARTY_NOTICE.txt at ${noticeFile.absolutePath}")
        val noticeText = noticeFile.readText(Charsets.UTF_8)
        assertTrue(noticeText.contains("com.google.ai.edge.litert:litert"))
        assertTrue(noticeText.contains("com.google.mlkit:genai-speech-recognition"))
        assertTrue(noticeText.contains("Supertone/supertonic-3"))
        assertTrue(noticeText.contains("Only Apache-2.0 neural runtime binaries"))
        assertFalse(noticeText.contains("onnx runtime", ignoreCase = true))
        assertFalse(noticeText.contains("onnxruntime-android", ignoreCase = true))
        assertFalse(noticeText.contains("sherpa-onnx", ignoreCase = true))
        assertFalse(noticeText.contains("Whisper-base", ignoreCase = true))
        val retiredTtsName = listOf("Vie", "Neu").joinToString("")
        assertFalse(noticeText.contains(retiredTtsName), "Retired TTS pack must not appear in Android notice")
        val bannedGplFrontend = listOf("es", "peak").joinToString("")
        assertFalse(noticeText.lowercase(Locale.US).contains(bannedGplFrontend))
    }

    @Test
    fun `Android manifest loader parses shared canonical snake_case fixture and rejects camelCase`() {
        var current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize()
        while (!current.resolve("contracts/fixtures/speech-pack-manifest.json").exists()) {
            current = current.parent
                ?: error("Could not locate contracts/fixtures/speech-pack-manifest.json")
        }
        val fixtureJson = current.resolve("contracts/fixtures/speech-pack-manifest.json").readText()
        val packDir = Files.createTempDirectory("wordway-shared-manifest").toFile()
        try {
            File(packDir, "litert").mkdirs()
            File(packDir, "litert/duration_predictor.tflite").writeBytes(byteArrayOf(1, 2, 3))
            File(packDir, "litert/text_encoder.tflite").writeBytes(byteArrayOf(4, 5, 6))
            File(packDir, "litert/vector_estimator.tflite").writeBytes(byteArrayOf(7, 8, 9))
            File(packDir, "litert/vocoder.tflite").writeBytes(byteArrayOf(10, 11, 12))
            File(packDir, "unicode_indexer.json").writeText("[0, 1, 2]")
            File(packDir, "manifest.json").writeText(fixtureJson)

            val resolved =
                assertNotNull(
                    SpeechManifestLoader.loadAndValidate(
                        packDirectory = packDir,
                        expectedPackId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    ),
                )
            assertEquals(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, resolved.manifest.packId)
            assertEquals(SpeechPackManifest.RUNTIME_LITERT, resolved.manifest.runtime)
            assertEquals(44_100, resolved.manifest.sampleRateHz)
            assertEquals(listOf(32, 64, 96, 160), resolved.manifest.buckets)
            assertEquals(4, resolved.modelFiles.size)
            assertEquals("unicode_indexer.json", resolved.tokensFile?.name)

            // Rejects mismatched expectedPackId and legacy camelCase manifest
            assertNull(
                SpeechManifestLoader.loadAndValidate(
                    packDirectory = packDir,
                    expectedPackId = "other-pack-id",
                ),
            )
            File(packDir, "manifest.json").writeText(
                """{"packId":"tts-supertonic3-multilang-v1","modelFiles":["litert/vocoder.tflite"],"sampleRateHz":44100}""",
            )
            assertNull(
                SpeechManifestLoader.loadAndValidate(
                    packDirectory = packDir,
                    expectedPackId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ),
            )
        } finally {
            packDir.deleteRecursively()
        }
    }

    @Test
    fun `dot-prefixed marker smuggle and ZIP-bomb overflow fail closed and clean staging dir`() {
        val tempDir = Files.createTempDirectory("wordway-zip-security").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)

            // 1. "./.wordway-verified-sha256" marker smuggle rejected by canonical name check
            val smuggleZip =
                buildZipBytes(
                    linkedMapOf(
                        "./${ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE}" to "a".repeat(64).toByteArray(),
                        "model.tflite" to byteArrayOf(1, 2, 3),
                    ),
                )
            val smuggleDesc =
                archiveSpeechDescriptor(
                    id = "marker-smuggle-pack",
                    checksumSha256 = computeSha256(smuggleZip),
                    sizeBytes = smuggleZip.size.toLong(),
                )
            storage.openPartWriter(smuggleDesc, 0L).use { it.write(smuggleZip, 0, smuggleZip.size) }
            assertFailsWith<SecurityException> {
                storage.atomicCommitPart(smuggleDesc)
            }
            assertFalse(File(tempDir, smuggleDesc.localFileName).exists())
            assertFalse(File(tempDir, "${smuggleDesc.localFileName}.extracting").exists())

            // 2. ZIP-bomb exceeding 64 MiB default safety limit fails closed incrementally
            val bombBytes =
                ByteArrayOutputStream()
                    .also { baos ->
                        ZipOutputStream(baos).use { zos ->
                            zos.putNextEntry(ZipEntry("bomb.tflite"))
                            val zeroChunk = ByteArray(1024 * 1024)
                            // 66 MiB uncompressed zeros (~66 KiB compressed) exceeds 64 MiB limit
                            repeat(66) { zos.write(zeroChunk) }
                            zos.closeEntry()
                        }
                    }.toByteArray()
            val bombDesc =
                archiveSpeechDescriptor(
                    id = "zip-bomb-pack",
                    checksumSha256 = computeSha256(bombBytes),
                    sizeBytes = bombBytes.size.toLong(),
                )
            storage.openPartWriter(bombDesc, 0L).use { it.write(bombBytes, 0, bombBytes.size) }
            assertFailsWith<SecurityException> {
                storage.atomicCommitPart(bombDesc)
            }
            assertFalse(File(tempDir, bombDesc.localFileName).exists())
            assertFalse(File(tempDir, "${bombDesc.localFileName}.extracting").exists())

            // 3. Entry-count bomb (> 512 entries) fails closed before extraction
            val manyEntries = LinkedHashMap<String, ByteArray>(520)
            for (idx in 0 until 515) {
                manyEntries["entry_$idx.txt"] = byteArrayOf(1)
            }
            val manyEntriesZip = buildZipBytes(manyEntries)
            val manyDesc =
                archiveSpeechDescriptor(
                    id = "zip-entries-pack",
                    checksumSha256 = computeSha256(manyEntriesZip),
                    sizeBytes = manyEntriesZip.size.toLong(),
                )
            storage.openPartWriter(manyDesc, 0L).use { it.write(manyEntriesZip, 0, manyEntriesZip.size) }
            assertFailsWith<SecurityException> {
                storage.atomicCommitPart(manyDesc)
            }
            assertFalse(File(tempDir, manyDesc.localFileName).exists())
            assertFalse(File(tempDir, "${manyDesc.localFileName}.extracting").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `concurrent LiteRT session run vs evict never overlaps close with active inference`() {
        val packDir = Files.createTempDirectory("wordway-litert-concurrency").toFile()
        try {
            val modelFile = File(packDir, "vocoder.tflite").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val runEntered = CountDownLatch(1)
            val allowRunFinish = CountDownLatch(1)
            val inRun = AtomicBoolean(false)
            val closed = AtomicBoolean(false)
            val overlapDetected = AtomicBoolean(false)
            val runAfterCloseDetected = AtomicBoolean(false)

            val racingLoader =
                object : LiteRtModelLoader {
                    override fun loadModel(modelFile: File): LiteRtModelSession =
                        object : LiteRtModelSession {
                            override val modelPath: String = modelFile.absolutePath

                            override fun run(
                                signature: String,
                                floatInputs: Map<String, FloatArray>,
                                intInputs: Map<String, IntArray>,
                                outputName: String,
                            ): FloatArray {
                                if (closed.get()) {
                                    runAfterCloseDetected.set(true)
                                }
                                inRun.set(true)
                                runEntered.countDown()
                                try {
                                    allowRunFinish.await(2, TimeUnit.SECONDS)
                                } finally {
                                    inRun.set(false)
                                }
                                return floatArrayOf(0.1f)
                            }

                            override fun close() {
                                if (inRun.get()) {
                                    overlapDetected.set(true)
                                }
                                closed.set(true)
                            }
                        }

                    override fun close() = Unit
                }

            val cache = LiteRtModelCache(racingLoader)
            val handle = cache.getOrLoad(modelFile)

            val runDone = CountDownLatch(1)
            val runThread =
                Thread {
                    handle.run(signature = "b32", floatInputs = mapOf("latent" to floatArrayOf(0.1f)))
                    runDone.countDown()
                }
            runThread.start()
            assertTrue(runEntered.await(2, TimeUnit.SECONDS))

            val evictDone = CountDownLatch(1)
            val evictThread =
                Thread {
                    cache.evictAll()
                    evictDone.countDown()
                }
            evictThread.start()

            // Give evict thread time to reach the handle lock — it MUST block until run finishes!
            Thread.sleep(40)
            assertFalse(closed.get(), "Session close must wait for active run() to finish")
            allowRunFinish.countDown()

            assertTrue(runDone.await(2, TimeUnit.SECONDS))
            assertTrue(evictDone.await(2, TimeUnit.SECONDS))
            assertTrue(closed.get())
            assertFalse(overlapDetected.get(), "close() must never overlap run()")
            assertFalse(runAfterCloseDetected.get(), "run() must never execute after close()")

            // Subsequent run on evicted handle fails closed without touching delegate
            assertFailsWith<IllegalStateException> {
                handle.run(signature = "b32", floatInputs = mapOf("latent" to floatArrayOf(0.1f)))
            }
            assertFalse(runAfterCloseDetected.get())
        } finally {
            packDir.deleteRecursively()
        }
    }

    @Test
    fun `awaitAudioTrackPlaybackDrain waits for full frame playback respects stop and enforces bounded timeout`() {
        var clockMs = 1_000L
        val headSequence = ArrayDeque(listOf(0, 800, 1_600, 2_400))
        val sleptSteps = mutableListOf<Long>()
        val drained =
            awaitAudioTrackPlaybackDrain(
                totalFrames = 2_400,
                sampleRateHz = 24_000,
                isStopped = { false },
                readPlaybackHeadFrames = { headSequence.removeFirstOrNull() ?: 2_400 },
                nowMs = { clockMs },
                sleepMs = { step ->
                    sleptSteps.add(step)
                    clockMs += step
                },
            )
        assertTrue(drained)
        assertEquals(listOf(15L, 15L, 15L), sleptSteps)

        var stopRequested = false
        var stopPolls = 0
        val stoppedEarly =
            awaitAudioTrackPlaybackDrain(
                totalFrames = 4_800,
                sampleRateHz = 24_000,
                isStopped = { stopRequested },
                readPlaybackHeadFrames = {
                    stopPolls += 1
                    if (stopPolls >= 2) stopRequested = true
                    100
                },
                nowMs = { clockMs },
                sleepMs = { step -> clockMs += step },
            )
        assertFalse(stoppedEarly)
        assertEquals(2, stopPolls)

        var stalledClockMs = 10_000L
        val timedOut =
            awaitAudioTrackPlaybackDrain(
                totalFrames = 2_400,
                sampleRateHz = 24_000,
                isStopped = { false },
                readPlaybackHeadFrames = { 0 },
                nowMs = { stalledClockMs },
                sleepMs = { step -> stalledClockMs += step },
            )
        assertFalse(timedOut)
        assertEquals(10_600L, stalledClockMs)
    }

    @Test
    fun `multi-file manifest handles staged resume, SHA-256, scan sum, commit, and path defense`() {
        val tempDir = Files.createTempDirectory("wordway-multifile-storage").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val vocoderBytes = "vocoder-tflite-weights-0123456789".toByteArray()
            val indexerBytes = "[0, 1, 2]".toByteArray()
            val vocoderSha = computeSha256(vocoderBytes)
            val indexerSha = computeSha256(indexerBytes)
            val bundleSha = computeSha256(vocoderBytes + indexerBytes)
            val totalBytes = (vocoderBytes.size + indexerBytes.size).toLong()

            val manifest =
                SpeechPackManifest(
                    packId = "tts-multifile-test-v1",
                    runtime = SpeechPackManifest.RUNTIME_LITERT,
                    modelFiles = listOf("litert/vocoder.tflite"),
                    sampleRateHz = 44_100,
                    tokensFile = "unicode_indexer.json",
                    entryModel = "litert/vocoder.tflite",
                )
            val descriptor =
                ModelPackDescriptor(
                    id = "tts-multifile-test-v1",
                    tier = ModelPackTier.TARGET_LANGUAGE,
                    targetLanguage = null,
                    displayName = "Multi-file TTS Test",
                    version = "1.0.0",
                    sizeBytes = totalBytes,
                    checksumSha256 = bundleSha,
                    fileName = "tts-multifile-test-v1",
                    localFileName = "tts-multifile-test-v1",
                    downloadUrl = "https://huggingface.co/example/resolve/main/litert/vocoder.tflite",
                    licenseSpdx = "OpenRAIL-M",
                    requiresCustomMirror = false,
                    packRole = ModelPackRole.SPEECH_TTS,
                    archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
                    extractedSizeBytes = totalBytes,
                    supportedLanguages = setOf(LanguageCode.VI, LanguageCode.EN),
                    remoteFiles =
                        listOf(
                            ModelPackRemoteFile(
                                relativePath = "litert/vocoder.tflite",
                                downloadUrl = "https://huggingface.co/example/resolve/main/litert/vocoder.tflite",
                                sizeBytes = vocoderBytes.size.toLong(),
                                checksumSha256 = vocoderSha,
                            ),
                            ModelPackRemoteFile(
                                relativePath = "unicode_indexer.json",
                                downloadUrl = "https://huggingface.co/example/resolve/main/unicode_indexer.json",
                                sizeBytes = indexerBytes.size.toLong(),
                                checksumSha256 = indexerSha,
                            ),
                        ),
                    speechManifest = manifest,
                )

            // 1. Path-traversal & reserved-file rejections fail closed
            val unsafePaths =
                listOf(
                    "",
                    "   ",
                    "/etc/passwd",
                    "../evil.tflite",
                    "litert/../../evil.tflite",
                    "litert\\vocoder.tflite",
                    "C:vocoder.tflite",
                    "litert/./vocoder.tflite",
                    "litert/\u0000bad.tflite",
                    ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE,
                    "litert/${ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE}",
                    SpeechPackManifest.MANIFEST_FILE_NAME,
                    "sub/${SpeechPackManifest.MANIFEST_FILE_NAME}",
                )
            for (badPath in unsafePaths) {
                assertFailsWith<SecurityException>("Expected SecurityException for '$badPath'") {
                    storage.openStagedFileWriter(descriptor, badPath, 0L)
                }
                assertFailsWith<SecurityException>("Expected SecurityException on stagedFileSize('$badPath')") {
                    storage.stagedFileSize(descriptor, badPath)
                }
                assertFailsWith<SecurityException>(
                    "Expected SecurityException on computeStagedFileSha256Hex('$badPath')",
                ) {
                    storage.computeStagedFileSha256Hex(descriptor, badPath)
                }
            }

            // 2. Partial write + Range resume at startOffset + scanFiles summation
            val half = vocoderBytes.size / 2
            storage.openStagedFileWriter(descriptor, "litert/vocoder.tflite", startOffset = 0L).use { writer ->
                writer.write(vocoderBytes, 0, half)
                writer.sync()
            }
            assertEquals(half.toLong(), storage.stagedFileSize(descriptor, "litert/vocoder.tflite"))
            assertEquals(half.toLong(), storage.partFileSize(descriptor))
            val partialScan = storage.scanFiles(listOf(descriptor))
            assertTrue(partialScan.installedPackIds.isEmpty())
            assertEquals(mapOf(descriptor.id to half.toLong()), partialScan.partialBytesByPackId)

            storage
                .openStagedFileWriter(
                    descriptor = descriptor,
                    relativePath = "litert/vocoder.tflite",
                    startOffset = half.toLong(),
                ).use { writer ->
                    writer.write(vocoderBytes, half, vocoderBytes.size - half)
                    writer.sync()
                }
            assertEquals(vocoderBytes.size.toLong(), storage.stagedFileSize(descriptor, "litert/vocoder.tflite"))
            assertEquals(vocoderSha, storage.computeStagedFileSha256Hex(descriptor, "litert/vocoder.tflite"))

            val cancelled = TransferCancellationToken().apply { cancel() }
            assertNull(storage.computeStagedFileSha256Hex(descriptor, "litert/vocoder.tflite", cancelled))

            assertFailsWith<Exception> {
                storage.atomicCommitStagedDirectory(
                    descriptor = descriptor,
                    manifestJson = manifest.toJson(),
                    verifiedBundleSha256 = bundleSha,
                )
            }
            assertNull(storage.installedDirectoryPath(descriptor))
            assertFalse(File(tempDir, "${descriptor.localFileName}.staging/manifest.json").exists())

            storage.openStagedFileWriter(descriptor, "unicode_indexer.json", startOffset = 0L).use { writer ->
                writer.write(indexerBytes, 0, indexerBytes.size)
                writer.sync()
            }
            assertEquals(indexerSha, storage.computeStagedFileSha256Hex(descriptor, "unicode_indexer.json"))
            assertEquals(totalBytes, storage.partFileSize(descriptor))
            assertEquals(mapOf(descriptor.id to totalBytes), storage.scanFiles(listOf(descriptor)).partialBytesByPackId)

            // 3. Atomic commit publishes directory with manifest.json + .wordway-verified-sha256
            val committedPath =
                storage.atomicCommitStagedDirectory(
                    descriptor = descriptor,
                    manifestJson = manifest.toJson(),
                    verifiedBundleSha256 = bundleSha,
                )
            val installedDir = File(tempDir, descriptor.localFileName)
            assertEquals(installedDir.absolutePath, committedPath)
            assertEquals(installedDir.absolutePath, storage.installedDirectoryPath(descriptor))
            assertEquals(installedDir.absolutePath, storage.installedFilePath(descriptor))
            assertFalse(File(tempDir, "${descriptor.localFileName}.staging").exists())
            assertContentEquals(vocoderBytes, File(installedDir, "litert/vocoder.tflite").readBytes())
            assertContentEquals(indexerBytes, File(installedDir, "unicode_indexer.json").readBytes())
            assertEquals(bundleSha, storage.computeSha256Hex(descriptor, fromPartFile = false))

            val installedScan = storage.scanFiles(listOf(descriptor))
            assertEquals(setOf(descriptor.id), installedScan.installedPackIds)
            assertTrue(installedScan.partialBytesByPackId.isEmpty())

            val parsedManifest =
                assertNotNull(
                    SpeechManifestLoader.loadAndValidate(
                        packDirectory = installedDir,
                        expectedPackId = descriptor.id,
                    ),
                )
            assertEquals(44_100, parsedManifest.manifest.sampleRateHz)

            // 3b. Failed commit during upgrade preserves previously installed v1 directory intact
            val v2VocoderBytes = "vocoder-tflite-weights-v2-upgraded".toByteArray()
            val v2IndexerBytes = "[0, 1, 2, 3]".toByteArray()
            val v2BundleSha = computeSha256(v2VocoderBytes + v2IndexerBytes)
            val v2Descriptor =
                descriptor.copy(
                    version = "2.0.0",
                    sizeBytes = (v2VocoderBytes.size + v2IndexerBytes.size).toLong(),
                    checksumSha256 = v2BundleSha,
                    remoteFiles =
                        listOf(
                            ModelPackRemoteFile(
                                relativePath = "litert/vocoder.tflite",
                                downloadUrl = "https://huggingface.co/example/resolve/main/litert/vocoder.tflite",
                                sizeBytes = v2VocoderBytes.size.toLong(),
                                checksumSha256 = computeSha256(v2VocoderBytes),
                            ),
                            ModelPackRemoteFile(
                                relativePath = "unicode_indexer.json",
                                downloadUrl = "https://huggingface.co/example/resolve/main/unicode_indexer.json",
                                sizeBytes = v2IndexerBytes.size.toLong(),
                                checksumSha256 = computeSha256(v2IndexerBytes),
                            ),
                        ),
                )
            storage.openStagedFileWriter(v2Descriptor, "litert/vocoder.tflite", 0L).use { writer ->
                writer.write(v2VocoderBytes, 0, v2VocoderBytes.size)
            }
            assertFailsWith<Exception> {
                storage.atomicCommitStagedDirectory(
                    descriptor = v2Descriptor,
                    manifestJson = manifest.toJson(),
                    verifiedBundleSha256 = v2BundleSha,
                )
            }
            assertEquals(installedDir.absolutePath, storage.installedDirectoryPath(descriptor))
            assertContentEquals(vocoderBytes, File(installedDir, "litert/vocoder.tflite").readBytes())

            storage.openStagedFileWriter(v2Descriptor, "unicode_indexer.json", 0L).use { writer ->
                writer.write(v2IndexerBytes, 0, v2IndexerBytes.size)
            }
            val upgradedPath =
                storage.atomicCommitStagedDirectory(
                    descriptor = v2Descriptor,
                    manifestJson = manifest.toJson(),
                    verifiedBundleSha256 = v2BundleSha,
                )
            assertEquals(installedDir.absolutePath, upgradedPath)
            assertEquals(installedDir.absolutePath, storage.installedDirectoryPath(v2Descriptor))
            assertContentEquals(v2VocoderBytes, File(installedDir, "litert/vocoder.tflite").readBytes())
            assertFalse(File(tempDir, "${v2Descriptor.localFileName}.replacing").exists())
            assertFalse(File(tempDir, "${v2Descriptor.localFileName}.staging").exists())

            // 4. Missing manifest.json fails closed on installedDirectoryPath
            val manifestFile = File(installedDir, SpeechPackManifest.MANIFEST_FILE_NAME)
            assertTrue(manifestFile.delete())
            assertNull(storage.installedDirectoryPath(v2Descriptor))
            assertNull(storage.installedFilePath(v2Descriptor))

            // 5. deletePackFiles(deletePart = true) cleans .staging directory cleanly
            storage.openStagedFileWriter(descriptor, "unicode_indexer.json", 0L).use { writer ->
                writer.write(indexerBytes, 0, indexerBytes.size)
            }
            assertTrue(File(tempDir, "${descriptor.localFileName}.staging").isDirectory)
            storage.deletePackFiles(descriptor, deleteInstalled = false, deletePart = true)
            assertFalse(File(tempDir, "${descriptor.localFileName}.staging").exists())
            assertTrue(installedDir.isDirectory)

            storage.deletePackFiles(descriptor, deleteInstalled = true, deletePart = true)
            assertFalse(installedDir.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `AndroidLiteRtTtsRunner enforces latest-wins generation cancellation and prewarm cache`(): Unit =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-supertonic3-gen-cache-test").toFile()
            try {
                createFakeLiteRtPackDir(packDir)
                val pack =
                    ResolvedSpeechPack(
                        packId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                        directoryPath = packDir.absolutePath,
                    )
                val firstSynthesisEntered = CountDownLatch(1)
                val releaseFirstSynthesis = CountDownLatch(1)
                val stopTargetEntered = CountDownLatch(1)
                val releaseStopTarget = CountDownLatch(1)
                val pauseNextVectorCall = AtomicBoolean(false)
                val vectorCalls = AtomicInteger(0)
                val fakeLoader =
                    ScriptedLiteRtModelLoader { modelFile ->
                        when (modelFile.name) {
                            "duration_predictor.tflite" -> { _, _, intInputs ->
                                val tokens = requireNotNull(intInputs["text_ids"]).count { it > 0 }
                                val durationSec = if (tokens > 15) 0.12f else 0.08f
                                floatArrayOf(durationSec)
                            }
                            "text_encoder.tflite" -> { sig, _, _ ->
                                val bucket = sig.removePrefix("b").toInt()
                                FloatArray(256 * bucket) { 0.2f }
                            }
                            "vector_estimator.tflite" -> { _, floatInputs, _ ->
                                val callIndex = vectorCalls.incrementAndGet()
                                if (callIndex == 1) {
                                    firstSynthesisEntered.countDown()
                                    releaseFirstSynthesis.await(5, TimeUnit.SECONDS)
                                } else if (pauseNextVectorCall.compareAndSet(true, false)) {
                                    stopTargetEntered.countDown()
                                    releaseStopTarget.await(5, TimeUnit.SECONDS)
                                }
                                requireNotNull(floatInputs["noisy_latent"]).copyOf()
                            }
                            "vocoder.tflite" -> { sig, _, _ ->
                                val bucket = sig.removePrefix("b").toInt()
                                FloatArray(bucket * 3072) { 0.15f }
                            }
                            else -> error("Unexpected model ${modelFile.name}")
                        }
                    }

                val fakePlayer = FakePcmAudioPlayer()
                val runner =
                    AndroidLiteRtTtsRunner(
                        modelLoader = fakeLoader,
                        audioPlayer = fakePlayer,
                    )

                // 1. Rapid 2nd speak supersedes 1st in-flight synthesis -> ONLY 2nd utterance plays
                val firstJob =
                    async(Dispatchers.Default) {
                        runner.speak(pack, "First long phrase", LanguageCode.EN, 1.0f, null)
                    }
                assertTrue(firstSynthesisEntered.await(5, TimeUnit.SECONDS))
                val secondJob =
                    async(Dispatchers.Default) {
                        runner.speak(pack, "Cat", LanguageCode.EN, 1.0f, null)
                    }
                delay(40)
                releaseFirstSynthesis.countDown()
                firstJob.await()
                secondJob.await()

                assertEquals(1, fakePlayer.playedClips.size, "Superseded 1st utterance must NOT play after 2nd speak")
                assertEquals((0.08f * 44_100f).toInt(), fakePlayer.playedClips[0].first.size)
                assertTrue(fakePlayer.stopCount.get() >= 2)

                // 2. Explicit stop() during synthesis prevents stale speak from resurrecting playback
                pauseNextVectorCall.set(true)
                val stoppedJob =
                    async(Dispatchers.Default) {
                        runner.speak(pack, "Tea time", LanguageCode.EN, 1.0f, null)
                    }
                assertTrue(stopTargetEntered.await(5, TimeUnit.SECONDS))
                runner.stop()
                releaseStopTarget.countDown()
                stoppedJob.await()
                assertEquals(
                    1,
                    fakePlayer.playedClips.size,
                    "Explicit stop() must block stale in-flight synthesis from playing audio",
                )

                // 3. prewarm() populates LRU PCM cache silently; repeat speak hits cache with 0 LiteRT calls
                val callsBeforePrewarm = vectorCalls.get()
                runner.prewarm(pack, "Coffee", LanguageCode.EN, 1.0f, null)
                assertEquals(
                    1,
                    fakePlayer.playedClips.size,
                    "prewarm() must populate LRU PCM cache silently without calling audioPlayer",
                )
                assertTrue(vectorCalls.get() > callsBeforePrewarm)
                val callsAfterPrewarm = vectorCalls.get()

                runner.speak(pack, "Coffee", LanguageCode.EN, 1.0f, null)
                assertEquals(callsAfterPrewarm, vectorCalls.get(), "Prewarmed term must play directly from PCM cache")
                assertEquals(2, fakePlayer.playedClips.size)

                // 4. evictSessions() clears cached PCM entries & sessions
                assertTrue(runner.cachedPcmCount() >= 2)
                runner.evictSessions()
                assertEquals(0, runner.cachedPcmCount())
                assertEquals(4, fakeLoader.closedCount.get())
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `TtsPcmLruCache evicts eldest entries when entry count or byte ceiling is exceeded`() {
        val cache = TtsPcmLruCache(maxEntries = 2, maxTotalBytes = 20L)
        val k1 = TtsCacheKey("p", "en", "", 100, "one")
        val k2 = TtsCacheKey("p", "en", "", 100, "two")
        val k3 = TtsCacheKey("p", "en", "", 100, "three")

        cache.put(k1, CachedPcmAudio(ShortArray(4), 44_100)) // 8 bytes
        cache.put(k2, CachedPcmAudio(ShortArray(4), 44_100)) // 8 bytes (total 16)
        assertNotNull(cache.get(k1))
        cache.put(k3, CachedPcmAudio(ShortArray(4), 44_100)) // 8 bytes -> evicts k2

        assertEquals(2, cache.entryCount())
        assertEquals(16L, cache.totalBytesUsed())
        assertNotNull(cache.get(k1))
        assertNull(cache.get(k2))
        assertNotNull(cache.get(k3))

        cache.clear()
        assertEquals(0, cache.entryCount())
        assertEquals(0L, cache.totalBytesUsed())
    }

    @Test
    fun `AndroidLiteRtTtsRunner keeps bilingual prefetch alive and coalesces synthesis`(): Unit =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-supertonic3-bilingual-prefetch-test").toFile()
            try {
                createFakeLiteRtPackDir(packDir)
                val pack =
                    ResolvedSpeechPack(
                        packId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                        directoryPath = packDir.absolutePath,
                    )
                val viStartedPlayback = CountDownLatch(1)
                val releaseViPlayback = CountDownLatch(1)
                val enPrefetchEntered = CountDownLatch(1)
                val releaseEnPrefetch = CountDownLatch(1)
                val vocoderCalls = AtomicInteger(0)

                val fakeLoader =
                    ScriptedLiteRtModelLoader { modelFile ->
                        when (modelFile.name) {
                            "duration_predictor.tflite" -> { _, _, _ -> floatArrayOf(0.08f) }
                            "text_encoder.tflite" -> { sig, _, _ ->
                                val bucket = sig.removePrefix("b").toInt()
                                FloatArray(256 * bucket) { 0.2f }
                            }
                            "vector_estimator.tflite" -> { _, floatInputs, _ ->
                                val count = vocoderCalls.get()
                                if (count == 1) {
                                    enPrefetchEntered.countDown()
                                    releaseEnPrefetch.await(5, TimeUnit.SECONDS)
                                }
                                requireNotNull(floatInputs["noisy_latent"]).copyOf()
                            }
                            "vocoder.tflite" -> { sig, _, _ ->
                                vocoderCalls.incrementAndGet()
                                val bucket = sig.removePrefix("b").toInt()
                                FloatArray(bucket * 3072) { 0.15f }
                            }
                            else -> error("Unexpected model ${modelFile.name}")
                        }
                    }

                val fakePlayer =
                    object : PcmAudioPlayer {
                        val playedCount = AtomicInteger(0)

                        override fun play(
                            samples: FloatArray,
                            sampleRateHz: Int,
                        ): Boolean {
                            val idx = playedCount.incrementAndGet()
                            if (idx == 1) {
                                viStartedPlayback.countDown()
                                releaseViPlayback.await(5, TimeUnit.SECONDS)
                            }
                            return true
                        }

                        override fun stop() = Unit
                    }

                val runner =
                    AndroidLiteRtTtsRunner(
                        modelLoader = fakeLoader,
                        audioPlayer = fakePlayer,
                    )

                // 1. Start speaking VI; once audio playback begins, prefetch EN in parallel without cancelling it.
                val viSpeakJob =
                    async(Dispatchers.Default) { runner.speak(pack, "Day la", LanguageCode.VI, 1.0f, null) }
                assertTrue(viStartedPlayback.await(5, TimeUnit.SECONDS))

                val enPrefetchJob =
                    async(Dispatchers.Default) { runner.prefetch(pack, "mouse", LanguageCode.EN, 1.0f, null) }
                assertTrue(enPrefetchEntered.await(5, TimeUnit.SECONDS))

                // 2. Finish VI playback and immediately request speak(EN) while EN prefetch is mid-synthesis.
                releaseViPlayback.countDown()
                viSpeakJob.await()

                val enSpeakJob = async(Dispatchers.Default) { runner.speak(pack, "mouse", LanguageCode.EN, 1.0f, null) }
                delay(40)
                releaseEnPrefetch.countDown()

                withTimeout(5_000L) {
                    enPrefetchJob.await()
                    enSpeakJob.await()
                }

                // Coalesced speak(EN) must reuse the in-flight prefetch synthesis with zero duplicate LiteRT runs.
                assertEquals(2, vocoderCalls.get())
                assertEquals(2, fakePlayer.playedCount.get())

                // 3. Repeat speak(EN) hits PCM cache with zero additional LiteRT calls.
                runner.speak(pack, "mouse", LanguageCode.EN, 1.0f, null)
                assertEquals(2, vocoderCalls.get())
                assertEquals(3, fakePlayer.playedCount.get())
            } finally {
                packDir.deleteRecursively()
            }
        }
}

private fun createFakeLiteRtPackDir(packDir: File) {
    File(packDir, "litert").mkdirs()
    File(packDir, "voice_styles").mkdirs()
    File(packDir, "manifest.json").writeText(
        """
        {
          "pack_id": "${ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID}",
          "runtime": "litert",
          "model_files": [
            "litert/duration_predictor.tflite",
            "litert/text_encoder.tflite",
            "litert/vector_estimator.tflite",
            "litert/vocoder.tflite"
          ],
          "sample_rate_hz": 44100,
          "buckets": [32, 64, 96, 160],
          "tokens_file": "unicode_indexer.json",
          "entry_model": "litert/text_encoder.tflite"
        }
        """.trimIndent(),
    )
    File(packDir, "tts.json").writeText(
        """
        {
          "ae": { "sample_rate": 44100, "base_chunk_size": 512 },
          "ttl": { "chunk_compress_factor": 6, "latent_dim": 24 }
        }
        """.trimIndent(),
    )
    val indexer = IntArray(256) { cp -> if (cp in 32..126) cp else -1 }
    File(packDir, "unicode_indexer.json").writeText(indexer.joinToString(prefix = "[", postfix = "]"))
    File(packDir, "voice_styles/F1.json").writeText(
        """
        {
          "style_ttl": { "dims": [1, 2, 4], "data": [[[0.1, 0.2, 0.3, 0.4], [0.5, 0.6, 0.7, 0.8]]] },
          "style_dp": { "dims": [1, 1, 4], "data": [[[0.1, 0.2, 0.3, 0.4]]] }
        }
        """.trimIndent(),
    )
    File(packDir, "litert/duration_predictor.tflite").writeBytes(byteArrayOf(1, 2, 3))
    File(packDir, "litert/text_encoder.tflite").writeBytes(byteArrayOf(4, 5, 6))
    File(packDir, "litert/vector_estimator.tflite").writeBytes(byteArrayOf(7, 8, 9))
    File(packDir, "litert/vocoder.tflite").writeBytes(byteArrayOf(10, 11, 12))
}

private class ScriptedLiteRtModelLoader(
    private val shouldThrowOnCreate: Boolean = false,
    private val runnerFactory: (File) -> (
        signature: String,
        floatInputs: Map<String, FloatArray>,
        intInputs: Map<String, IntArray>,
    ) -> FloatArray = { { _, _, _ -> FloatArray(0) } },
) : LiteRtModelLoader {
    val createdCount = AtomicInteger(0)
    val closedCount = AtomicInteger(0)

    override fun loadModel(modelFile: File): LiteRtModelSession {
        createdCount.incrementAndGet()
        if (shouldThrowOnCreate) {
            throw RuntimeException("Simulated LiteRT load failure for ${modelFile.name}")
        }
        val handler = runnerFactory(modelFile)
        return object : LiteRtModelSession {
            override val modelPath: String = modelFile.absolutePath

            override fun run(
                signature: String,
                floatInputs: Map<String, FloatArray>,
                intInputs: Map<String, IntArray>,
                outputName: String,
            ): FloatArray = handler(signature, floatInputs, intInputs)

            override fun close() {
                closedCount.incrementAndGet()
            }
        }
    }

    override fun close() = Unit
}

private class FakePcmAudioPlayer : PcmAudioPlayer {
    val playedClips = mutableListOf<Pair<FloatArray, Int>>()
    val stopCount = AtomicInteger(0)

    override fun play(
        samples: FloatArray,
        sampleRateHz: Int,
    ): Boolean {
        playedClips.add(samples.copyOf() to sampleRateHz)
        return true
    }

    override fun stop() {
        stopCount.incrementAndGet()
    }
}

private class FakeOsTtsPort : TextToSpeechPort {
    val spokenTexts = mutableListOf<String>()

    override fun hasVoiceFor(language: LanguageCode): Boolean = true

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        spokenTexts.add(text)
    }

    override fun stop() = Unit
}
