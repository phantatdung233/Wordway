package com.wordway.android.platform

import com.google.mlkit.genai.common.FeatureStatus
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.SpeechEngineIds
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidMlKitSpeechRecognizerPortTest {
    private class FakeMlKitClient(
        private val statusByLang: MutableMap<String, Int> = mutableMapOf(),
        private val downloadOutcomeByLang: Map<String, MlKitDownloadOutcome> = emptyMap(),
        private val recognitionFlowFactory: (Locale) -> Flow<MlKitRecognitionEvent> = { flowOf() },
    ) : MlKitGenAiSpeechClient {
        val downloadCalls = mutableListOf<String>()
        val recognitionCalls = mutableListOf<String>()
        var stopCalledCount = 0

        override suspend fun checkStatus(locale: Locale): Int =
            statusByLang[locale.language.lowercase(Locale.US)] ?: FeatureStatus.UNAVAILABLE

        override suspend fun downloadModel(locale: Locale): MlKitDownloadOutcome {
            val lang = locale.language.lowercase(Locale.US)
            downloadCalls.add(lang)
            val outcome = downloadOutcomeByLang[lang] ?: MlKitDownloadOutcome.InProgress
            if (outcome == MlKitDownloadOutcome.Completed) {
                statusByLang[lang] = FeatureStatus.AVAILABLE
            }
            return outcome
        }

        override fun startRecognition(locale: Locale): Flow<MlKitRecognitionEvent> {
            recognitionCalls.add(locale.toLanguageTag())
            return recognitionFlowFactory(locale)
        }

        override suspend fun stopRecognition(locale: Locale) {
            stopCalledCount++
        }

        override fun close() = Unit
    }

    private class FakeSystemPort(
        private val availableLanguages: Set<LanguageCode> = emptySet(),
        private val result: SpeechRecognitionResult =
            SpeechRecognitionResult.Failed("system err", shouldFallbackToAudio = true),
    ) : SpeechRecognizerPort {
        val listenCalls = mutableListOf<String>()
        var cancelCalled = false

        override fun isAvailable(language: LanguageCode): Boolean = language in availableLanguages

        override suspend fun listenOnce(
            languageTag: String,
            onPartial: (String) -> Unit,
            onRmsChanged: (Float) -> Unit,
        ): SpeechRecognitionResult {
            listenCalls.add(languageTag)
            return result
        }

        override fun stopListening() = Unit

        override fun cancel() {
            cancelCalled = true
        }
    }

    @Test
    fun `ML Kit AVAILABLE runs recognition, emits partials and RMS, records engine`(): Unit =
        runBlocking {
            val mlKit =
                FakeMlKitClient(
                    statusByLang = mutableMapOf("en" to FeatureStatus.AVAILABLE),
                    recognitionFlowFactory = {
                        flow {
                            emit(MlKitRecognitionEvent.AudioLevel(0.65f))
                            emit(MlKitRecognitionEvent.Partial("cof"))
                            emit(MlKitRecognitionEvent.Final("coffee"))
                            emit(MlKitRecognitionEvent.Completed)
                        }
                    },
                )
            val system = FakeSystemPort()
            val adapter =
                AndroidMlKitSpeechRecognizerAdapter(
                    mlKitClient = mlKit,
                    fallbackSystemPort = system,
                    hasRecordPermission = { true },
                )

            val partials = mutableListOf<String>()
            val rmsValues = mutableListOf<Float>()
            val result =
                adapter.listenOnce(
                    languageTag = "en-US",
                    onPartial = { partials.add(it) },
                    onRmsChanged = { rmsValues.add(it) },
                )

            val transcript = assertIs<SpeechRecognitionResult.Transcript>(result)
            assertEquals("coffee", transcript.text)
            assertEquals(listOf("cof"), partials)
            assertEquals(listOf(0.65f), rmsValues)
            assertEquals(SpeechEngineIds.ENGINE_MLKIT_GENAI_ASR, adapter.lastEngineUsed.value)
            assertNull(adapter.lastFallbackReason.value)
            assertTrue(system.listenCalls.isEmpty())
        }

    @Test
    fun `DOWNLOADABLE completes or cascades to OS and Failed triggers Gemma audio fallback`(): Unit =
        runBlocking {
            // 1. DOWNLOADABLE completes cleanly -> runs ML Kit directly
            val quickMlKit =
                FakeMlKitClient(
                    statusByLang = mutableMapOf("ja" to FeatureStatus.DOWNLOADABLE),
                    downloadOutcomeByLang = mapOf("ja" to MlKitDownloadOutcome.Completed),
                    recognitionFlowFactory = {
                        flowOf(
                            MlKitRecognitionEvent.Final("さくら"),
                            MlKitRecognitionEvent.Completed,
                        )
                    },
                )
            val quickSystem = FakeSystemPort()
            val quickAdapter =
                AndroidMlKitSpeechRecognizerAdapter(
                    mlKitClient = quickMlKit,
                    fallbackSystemPort = quickSystem,
                    hasRecordPermission = { true },
                )
            val jaRes = assertIs<SpeechRecognitionResult.Transcript>(quickAdapter.listenOnce("ja-JP"))
            assertEquals("さくら", jaRes.text)
            assertEquals(listOf("ja"), quickMlKit.downloadCalls)
            assertEquals(SpeechEngineIds.ENGINE_MLKIT_GENAI_ASR, quickAdapter.lastEngineUsed.value)
            assertNull(quickAdapter.lastFallbackReason.value)

            // 2. DOWNLOADABLE InProgress -> cascades immediately to OS SpeechRecognizer
            val slowMlKit =
                FakeMlKitClient(
                    statusByLang = mutableMapOf("ko" to FeatureStatus.DOWNLOADABLE),
                    downloadOutcomeByLang = mapOf("ko" to MlKitDownloadOutcome.InProgress),
                )
            val workingSystem = FakeSystemPort(result = SpeechRecognitionResult.Transcript("사과"))
            val koAdapter =
                AndroidMlKitSpeechRecognizerAdapter(
                    mlKitClient = slowMlKit,
                    fallbackSystemPort = workingSystem,
                    hasRecordPermission = { true },
                )
            val koRes = assertIs<SpeechRecognitionResult.Transcript>(koAdapter.listenOnce("ko-KR"))
            assertEquals("사과", koRes.text)
            assertEquals(listOf("ko"), slowMlKit.downloadCalls)
            assertEquals(listOf("ko-KR"), workingSystem.listenCalls)
            assertEquals(SpeechEngineIds.ENGINE_SYSTEM_ASR, koAdapter.lastEngineUsed.value)
            assertNotNull(koAdapter.lastFallbackReason.value)

            // 3. ML Kit AVAILABLE throws/errors AND OS is Unavailable -> Failed(shouldFallbackToAudio = true) for Gemma 4 ADR-0007
            val errorMlKit =
                FakeMlKitClient(
                    statusByLang = mutableMapOf("fr" to FeatureStatus.AVAILABLE),
                    recognitionFlowFactory = {
                        flowOf(MlKitRecognitionEvent.Failed("ML Kit error 7"))
                    },
                )
            val unavailableSystem =
                FakeSystemPort(
                    result = SpeechRecognitionResult.Unavailable("No OS offline pack"),
                )
            val frAdapter =
                AndroidMlKitSpeechRecognizerAdapter(
                    mlKitClient = errorMlKit,
                    fallbackSystemPort = unavailableSystem,
                    hasRecordPermission = { true },
                )
            val frRes = assertIs<SpeechRecognitionResult.Failed>(frAdapter.listenOnce("fr-FR"))
            assertTrue(
                frRes.shouldFallbackToAudio,
                "ADR-0007 requires shouldFallbackToAudio=true when mic permitted and speech stacks fail",
            )
            assertEquals(SpeechEngineIds.ENGINE_SYSTEM_ASR, frAdapter.lastEngineUsed.value)
            assertTrue(
                frAdapter.lastFallbackReason.value
                    .orEmpty()
                    .contains("ML Kit error 7"),
            )
        }

    @Test
    fun `honest per-language readiness across EN JA KO FR respects FeatureStatus and mic permission`(): Unit =
        runBlocking {
            val mlKit =
                FakeMlKitClient(
                    statusByLang =
                        mutableMapOf(
                            "en" to FeatureStatus.AVAILABLE,
                            "ja" to FeatureStatus.DOWNLOADABLE,
                            "ko" to FeatureStatus.UNAVAILABLE,
                            "fr" to FeatureStatus.UNAVAILABLE,
                        ),
                )
            val system = FakeSystemPort(availableLanguages = setOf(LanguageCode.FR))
            var micAllowed = true
            val adapter =
                AndroidMlKitSpeechRecognizerAdapter(
                    mlKitClient = mlKit,
                    fallbackSystemPort = system,
                    hasRecordPermission = { micAllowed },
                )

            assertEquals(FeatureStatus.AVAILABLE, adapter.refreshAvailability(LanguageCode.EN))
            assertEquals(FeatureStatus.DOWNLOADABLE, adapter.refreshAvailability(LanguageCode.JA))
            assertEquals(FeatureStatus.UNAVAILABLE, adapter.refreshAvailability(LanguageCode.KO))
            assertEquals(FeatureStatus.UNAVAILABLE, adapter.refreshAvailability(LanguageCode.FR))

            assertTrue(adapter.isAvailable(LanguageCode.EN))
            assertFalse(adapter.isAvailable(LanguageCode.JA), "DOWNLOADABLE without OS ASR is not yet ready offline")
            assertFalse(adapter.isAvailable(LanguageCode.KO))
            assertTrue(adapter.isAvailable(LanguageCode.FR), "System OS ASR available for FR")

            // Denied RECORD_AUDIO blocks all languages and never falls back to Gemma audio capture
            micAllowed = false
            listOf(LanguageCode.EN, LanguageCode.JA, LanguageCode.KO, LanguageCode.FR).forEach { lang ->
                assertFalse(adapter.isAvailable(lang))
            }
            assertIs<SpeechRecognitionResult.Unavailable>(adapter.listenOnce("en-US"))

            // stopListening() & cancel() forward cleanly to fallback OS recognizer
            micAllowed = true
            adapter.stopListening()
            adapter.cancel()
            assertTrue(system.cancelCalled)
        }
}
