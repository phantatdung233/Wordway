package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.packs.ModelPackCatalog
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Supertonic3LiteRtTtsPipelineTest {
    private data class RecordedCall(
        val modelName: String,
        val signature: String,
        val floatInputs: Map<String, FloatArray>,
        val intInputs: Map<String, IntArray>,
    )

    @Test
    fun `pipeline selects buckets, passes int32 text_ids, runs 4 or 3 steps, replicates last frame`() {
        val packDir = Files.createTempDirectory("wordway-litert-tts-pipeline").toFile()
        try {
            createFakeLiteRtSupertonic3PackDir(packDir)

            val recordedCalls = mutableListOf<RecordedCall>()
            // 0.7s @ 44100 Hz = 30870 samples -> ceil(30870 / 3072) = 11 latent frames -> b32
            // 3.5s @ 44100 Hz = 154350 samples -> ceil(154350 / 3072) = 51 latent frames -> b64
            var nextPredictedDurationSec = 0.7f
            val fakeLoader =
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
                                assertEquals(LiteRtModelSession.DEFAULT_OUTPUT_NAME, outputName)
                                recordedCalls.add(
                                    RecordedCall(
                                        modelName = modelFile.name,
                                        signature = signature,
                                        floatInputs = floatInputs.mapValues { (_, v) -> v.copyOf() },
                                        intInputs = intInputs.mapValues { (_, v) -> v.copyOf() },
                                    ),
                                )
                                val bucket = signature.removePrefix("b").toInt()
                                return when (modelFile.name) {
                                    "duration_predictor.tflite" -> floatArrayOf(nextPredictedDurationSec)
                                    "text_encoder.tflite" -> FloatArray(256 * bucket) { 0.25f }
                                    "vector_estimator.tflite" -> {
                                        val noisy = requireNotNull(floatInputs["noisy_latent"])
                                        val out = FloatArray(noisy.size)
                                        for (d in 0 until 144) {
                                            for (t in 0 until bucket) {
                                                out[d * bucket + t] = (d + 1) * 0.01f + t * 0.001f
                                            }
                                        }
                                        out
                                    }
                                    "vocoder.tflite" -> FloatArray(bucket * 3072) { 0.12f }
                                    else -> error("Unexpected LiteRT model ${modelFile.name}")
                                }
                            }

                            override fun close() = Unit
                        }

                    override fun close() = Unit
                }

            val pipeline = Supertonic3LiteRtTtsPipeline(modelCache = LiteRtModelCache(fakeLoader))

            // 1. Short term (<= 25 chars): expects 4 diffusion steps, int32 text_ids in b32,
            // last-frame edge replication [latentLen..32) across all 144 channels, and exact 0.7s PCM slice.
            val (shortWav, shortRate) =
                pipeline.synthesize(
                    packDirectory = packDir,
                    text = "Xin chào",
                    language = LanguageCode.VI,
                    speechRate = 1.0f,
                    voiceId = "F1",
                )
            assertEquals(44_100, shortRate)
            assertEquals((0.7f * 44_100f).toInt(), shortWav.size)

            val dpCall = recordedCalls.first { it.modelName == "duration_predictor.tflite" }
            assertEquals("b32", dpCall.signature)
            val textIds = dpCall.intInputs["text_ids"]
            assertTrue(textIds != null && textIds.size == 32, "text_ids must pass int32 [1, 32]")

            val shortVecCalls = recordedCalls.filter { it.modelName == "vector_estimator.tflite" }
            assertEquals(4, shortVecCalls.size, "Short chunk <= 25 chars must execute 4 diffusion steps")
            assertEquals(listOf(0f, 1f, 2f, 3f), shortVecCalls.map { it.floatInputs["current_step"]!!.single() })
            assertEquals(listOf(4f, 4f, 4f, 4f), shortVecCalls.map { it.floatInputs["total_step"]!!.single() })

            val shortVocCall = recordedCalls.first { it.modelName == "vocoder.tflite" }
            assertEquals("b32", shortVocCall.signature)
            val vocLatent = requireNotNull(shortVocCall.floatInputs["latent"])
            val latentLen = ((30870 + 3072 - 1) / 3072) // 11 frames
            assertEquals(144 * 32, vocLatent.size)
            for (d in 0 until 144) {
                val expectedEdge = vocLatent[d * 32 + (latentLen - 1)]
                for (t in latentLen until 32) {
                    assertEquals(
                        expectedEdge,
                        vocLatent[d * 32 + t],
                        "Vocoder frame $t in channel $d must replicate last valid frame ${latentLen - 1}",
                    )
                }
            }

            // 2. Longer sentence (> 25 chars) with 3.5s duration (51 latent frames -> b64):
            // expects 3 diffusion steps and vec/voc bucket routing to b64 while dp stays b64 or b96.
            recordedCalls.clear()
            nextPredictedDurationSec = 3.5f
            val longSentence = "Today we practice English pronunciation with natural rhythm."
            val (longWav, longRate) =
                pipeline.synthesize(
                    packDirectory = packDir,
                    text = longSentence,
                    language = LanguageCode.EN,
                    speechRate = 1.0f,
                    voiceId = "M1",
                )
            assertEquals(44_100, longRate)
            assertEquals((3.5f * 44_100f).toInt(), longWav.size)

            val longDp = recordedCalls.first { it.modelName == "duration_predictor.tflite" }
            val longEnc = recordedCalls.first { it.modelName == "text_encoder.tflite" }
            val longVecCalls = recordedCalls.filter { it.modelName == "vector_estimator.tflite" }
            val longVoc = recordedCalls.first { it.modelName == "vocoder.tflite" }

            assertEquals("b96", longDp.signature) // "<en>... .</en>" length ~69 -> b96
            assertEquals("b96", longEnc.signature)
            assertEquals(3, longVecCalls.size, "Long chunk > 25 chars must execute 3 diffusion steps")
            assertEquals("b96", longVecCalls.first().signature)
            assertEquals("b64", longVoc.signature) // 51 latent frames fits b64 cleanly

            // Verify vocoder copied valid 51 frames from stride-96 vector_estimator output and replicated [51..64)
            val longVocLatent = requireNotNull(longVoc.floatInputs["latent"])
            val longLatentLen = ((154350 + 3072 - 1) / 3072) // 51 frames
            assertEquals(144 * 64, longVocLatent.size)
            for (d in 0 until 144) {
                val expectedEdge = (d + 1) * 0.01f + (longLatentLen - 1) * 0.001f
                assertEquals((d + 1) * 0.01f, longVocLatent[d * 64 + 0])
                assertEquals(expectedEdge, longVocLatent[d * 64 + longLatentLen - 1])
                for (t in longLatentLen until 64) {
                    assertEquals(expectedEdge, longVocLatent[d * 64 + t])
                }
            }
        } finally {
            packDir.deleteRecursively()
        }
    }

    @Test
    fun `text processor enforces NFKD safe chunk limits and sub-splits heavy diacritic chunks under 160 tokens`() {
        val heavyVi = "ợ ể ữ ậ ệ ồ ừ ẩ ".repeat(14).trim() // ~224 chars NFC, expands heavily in NFKD
        val indexer = IntArray(0x3000) { cp -> if (cp in 32..0x2FFF) cp else -1 }
        val chunks =
            Supertonic3TextProcessor.chunkText(
                rawText = heavyVi,
                langTag = "vi",
                indexer = indexer,
                maxBucketTokens = 160,
            )
        assertTrue(chunks.size >= 2, "Heavy NFKD Vietnamese text must split into multiple safe chunks")
        chunks.forEach { chunk ->
            val encoded = Supertonic3TextProcessor.encodeText(chunk, LanguageCode.VI, indexer)
            assertTrue(
                encoded.textIds.size <= 160,
                "Encoded NFKD chunk '${chunk.take(30)}' exceeded max bucket 160 (${encoded.textIds.size})",
            )
        }

        val longJa = "あいうえおかきくけこさしすせそ".repeat(9)
        val jaChunks =
            Supertonic3TextProcessor.chunkText(
                rawText = longJa,
                langTag = "ja",
                indexer = indexer,
                maxBucketTokens = 160,
            )
        assertTrue(jaChunks.size >= 2)
        assertTrue(jaChunks.all { it.length <= Supertonic3TextProcessor.SAFE_CJK_CHUNK_CHARS })
    }

    @Test
    fun `pipeline fails loudly on Mandarin, missing tflite files, or vocoder empty output without silent fallback`() {
        val packDir = Files.createTempDirectory("wordway-litert-errors").toFile()
        try {
            val emptyLoader =
                object : LiteRtModelLoader {
                    override fun loadModel(modelFile: File): LiteRtModelSession = error("Unused")

                    override fun close() = Unit
                }
            val pipeline = Supertonic3LiteRtTtsPipeline(modelCache = LiteRtModelCache(emptyLoader))

            assertFailsWith<LiteRtSpeechFallbackException> {
                pipeline.synthesize(packDir, "你好", LanguageCode.ZH, 1.0f, null)
            }
            assertFailsWith<LiteRtSpeechFallbackException> {
                pipeline.synthesize(packDir, "Hello", LanguageCode.EN, 1.0f, null)
            }

            createFakeLiteRtSupertonic3PackDir(packDir)
            val emptyVocoderCalls = AtomicInteger(0)
            val badVocoderLoader =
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
                                val b = signature.removePrefix("b").toInt()
                                return when (modelFile.name) {
                                    "duration_predictor.tflite" -> floatArrayOf(0.5f)
                                    "text_encoder.tflite" -> FloatArray(256 * b) { 0.1f }
                                    "vector_estimator.tflite" -> FloatArray(144 * b) { 0.1f }
                                    "vocoder.tflite" -> {
                                        emptyVocoderCalls.incrementAndGet()
                                        FloatArray(0)
                                    }
                                    else -> FloatArray(0)
                                }
                            }

                            override fun close() = Unit
                        }

                    override fun close() = Unit
                }
            val brokenPipeline = Supertonic3LiteRtTtsPipeline(modelCache = LiteRtModelCache(badVocoderLoader))
            assertFailsWith<LiteRtSpeechFallbackException> {
                brokenPipeline.synthesize(packDir, "Hello", LanguageCode.EN, 1.0f, null)
            }
            assertEquals(1, emptyVocoderCalls.get())
        } finally {
            packDir.deleteRecursively()
        }
    }
}

private fun createFakeLiteRtSupertonic3PackDir(packDir: File) {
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
    val indexer = IntArray(0x0400) { cp -> if (cp in 32..0x03FF) cp else -1 }
    File(packDir, "unicode_indexer.json").writeText(indexer.joinToString(prefix = "[", postfix = "]"))
    val styleJson =
        """
        {
          "style_ttl": { "dims": [1, 2, 4], "data": [[[0.1, 0.2, 0.3, 0.4], [0.5, 0.6, 0.7, 0.8]]] },
          "style_dp": { "dims": [1, 1, 4], "data": [[[0.1, 0.2, 0.3, 0.4]]] }
        }
        """.trimIndent()
    File(packDir, "voice_styles/F1.json").writeText(styleJson)
    File(packDir, "voice_styles/M1.json").writeText(styleJson)
    File(packDir, "litert/duration_predictor.tflite").writeBytes(byteArrayOf(1, 2, 3))
    File(packDir, "litert/text_encoder.tflite").writeBytes(byteArrayOf(4, 5, 6))
    File(packDir, "litert/vector_estimator.tflite").writeBytes(byteArrayOf(7, 8, 9))
    File(packDir, "litert/vocoder.tflite").writeBytes(byteArrayOf(10, 11, 12))
}
