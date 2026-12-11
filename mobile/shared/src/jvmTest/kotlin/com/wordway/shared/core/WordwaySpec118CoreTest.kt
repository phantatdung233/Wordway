package com.wordway.shared.core

import com.wordway.shared.contracts.ProcessingMode
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.ask.SessionLock
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwaySpec118CoreTest {
    private val baseUtcMs = 1_797_000_000_000L

    @Test
    fun `SessionLock supports reentrant nested withLock and unlocks cleanly after exceptions`() {
        val lock = SessionLock()
        val result =
            lock.withLock {
                lock.withLock {
                    lock.withLock {
                        "reentrant-ok"
                    }
                }
            }
        assertEquals("reentrant-ok", result)

        assertFailsWith<IllegalStateException> {
            lock.withLock {
                lock.withLock {
                    error("boom inside nested lock")
                }
            }
        }

        // Subsequent acquisition on a separate thread proves nested unlock restored lock count to zero.
        val otherThreadAcquired = CountDownLatch(1)
        val worker =
            Thread {
                lock.withLock {
                    otherThreadAcquired.countDown()
                }
            }
        worker.start()
        assertTrue(
            otherThreadAcquired.await(1, TimeUnit.SECONDS),
            "Lock must be fully released after nested exception unwind",
        )
        worker.join(1_000L)
    }

    @Test
    fun `TtsOrchestrator stop invokes stateListeners strictly outside lock and supports listener re-entry`() =
        runTest(StandardTestDispatcher()) {
            val speakStarted = CompletableDeferred<Unit>()
            val releaseSpeak = CompletableDeferred<Unit>()
            val stopCalls = AtomicInteger(0)
            val port =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        speakStarted.complete(Unit)
                        releaseSpeak.await()
                    }

                    override fun stop() {
                        stopCalls.incrementAndGet()
                        releaseSpeak.complete(Unit)
                    }
                }

            val orchestrator = TtsOrchestrator(port = port)
            val stopListenerInvoked = AtomicBoolean(false)
            val otherThreadEnteredLockDuringStopCallback = AtomicBoolean(false)
            val reentryCompleted = AtomicBoolean(false)

            val unregister =
                orchestrator.addStateListener { nextState ->
                    if (!nextState.isSpeaking && stopListenerInvoked.compareAndSet(false, true)) {
                        // Prove TtsOrchestrator.lock is NOT held while listener runs: a separate thread
                        // calling clearWarnings() (which acquires lock) must complete immediately.
                        val workerDone = CountDownLatch(1)
                        val probeThread =
                            Thread {
                                orchestrator.clearWarnings()
                                workerDone.countDown()
                            }
                        probeThread.start()
                        val acquired = workerDone.await(500, TimeUnit.MILLISECONDS)
                        otherThreadEnteredLockDuringStopCallback.set(acquired)
                        if (acquired) {
                            probeThread.join(1_000L)
                        }

                        // Prove same-thread re-entry into orchestrator APIs inside the callback is safe.
                        orchestrator.clearWarnings()
                        assertFalse(orchestrator.state.value.isSpeaking)
                        orchestrator.stop()
                        reentryCompleted.set(true)
                    }
                }

            try {
                val speakJob = async { orchestrator.speakText("coffee", LanguageCode.EN) }
                advanceUntilIdle()
                speakStarted.await()
                assertTrue(orchestrator.state.value.isSpeaking)

                orchestrator.stop()
                speakJob.await()

                assertTrue(stopListenerInvoked.get(), "Expected stop() to notify stateListeners")
                assertTrue(
                    otherThreadEnteredLockDuringStopCallback.get(),
                    "TtsOrchestrator.stop() must release lock before invoking stateListeners",
                )
                assertTrue(reentryCompleted.get(), "Listener re-entry into TtsOrchestrator must succeed")
                assertTrue(stopCalls.get() >= 1)
                assertFalse(orchestrator.state.value.isSpeaking)
                assertFalse(orchestrator.state.value.isSynthesizing)
                assertNull(orchestrator.state.value.activeSegmentSeq)
                assertNull(orchestrator.state.value.activeLanguage)
                assertNull(orchestrator.state.value.activeUtteranceKey)
            } finally {
                unregister()
            }
        }

    @Test
    fun `WordwayCore completeOnboarding and track switch stop TTS cleanly with 4 seeded starter cards`() =
        runTest(StandardTestDispatcher()) {
            val stopCalls = AtomicInteger(0)
            val speakStarted = CompletableDeferred<Unit>()
            val releaseSpeak = CompletableDeferred<Unit>()
            val fakeTtsPort =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        speakStarted.complete(Unit)
                        releaseSpeak.await()
                    }

                    override fun stop() {
                        stopCalls.incrementAndGet()
                        releaseSpeak.complete(Unit)
                    }
                }
            val lockFreeOnOnboardingStop = AtomicBoolean(true)

            createInMemorySqlDriver().use { driver ->
                val clock = FakeClock(utcMs = baseUtcMs)
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    textToSpeechPort = fakeTtsPort,
                ).use { core ->
                    val ttsOrchestrator = requireNotNull(core.ask.ttsOrchestrator)
                    val unregister =
                        ttsOrchestrator.addStateListener { nextState ->
                            if (!nextState.isSpeaking) {
                                val workerDone = CountDownLatch(1)
                                val probe =
                                    Thread {
                                        ttsOrchestrator.clearWarnings()
                                        workerDone.countDown()
                                    }
                                probe.start()
                                val ok = workerDone.await(500, TimeUnit.MILLISECONDS)
                                if (!ok) {
                                    lockFreeOnOnboardingStop.set(false)
                                } else {
                                    probe.join(1_000L)
                                }
                            }
                        }

                    try {
                        val activeSpeech = async { ttsOrchestrator.speakText("xin chào", LanguageCode.VI) }
                        advanceUntilIdle()
                        speakStarted.await()
                        assertTrue(ttsOrchestrator.state.value.isSpeaking)

                        val outcome =
                            core.learner.completeOnboarding(
                                targetLanguage = TargetLanguage.EN,
                                level = Level.A1,
                                persona = Persona.BUDDY,
                                dailyGoalMinutes = 10,
                            )
                        activeSpeech.await()

                        val completed = assertIs<OnboardingCompletionOutcome.Completed>(outcome)
                        assertTrue(completed.learner.onboardingCompleted)
                        assertTrue(core.learner.state.value.learner.onboardingCompleted)
                        assertEquals(TargetLanguage.EN, completed.track.targetLanguage)
                        assertEquals(4, core.cards.state.value.savedCardCount)
                        assertEquals(4, core.cards.collection().size)
                        assertTrue(
                            stopCalls.get() >= 1,
                            "completeOnboarding track switch must invoke TtsOrchestrator.stop()",
                        )
                        assertFalse(ttsOrchestrator.state.value.isSpeaking)
                        assertTrue(
                            lockFreeOnOnboardingStop.get(),
                            "TtsOrchestrator.stop() during completeOnboarding must not hold lock across listeners",
                        )

                        // Switching to another track also stops TTS cleanly without deadlock.
                        val createdJa =
                            assertIs<TrackMutationOutcome.Succeeded>(
                                core.learner.createTrack(
                                    targetLanguage = TargetLanguage.JA,
                                    level = Level.A1,
                                ),
                            )
                        val stopsBeforeSwitch = stopCalls.get()
                        assertIs<TrackMutationOutcome.Succeeded>(
                            core.learner.switchActiveTrack(createdJa.track.id),
                        )
                        assertEquals(createdJa.track.id, core.learner.activeTrack()?.id)
                        assertTrue(stopCalls.get() > stopsBeforeSwitch)
                        assertFalse(ttsOrchestrator.state.value.isSpeaking)
                    } finally {
                        unregister()
                    }
                }
            }
        }

    @Test
    fun `TtsOrchestrator replayResponse prefetches upcoming bilingual segment while current segment plays`() =
        runTest(StandardTestDispatcher()) {
            val releaseFirstSpeak = CompletableDeferred<Unit>()
            val firstSpeakStarted = CompletableDeferred<Unit>()
            val secondPrefetchStarted = CompletableDeferred<Unit>()
            val prefetchedCalls = mutableListOf<Pair<LanguageCode, String>>()
            val spokenCalls = mutableListOf<Pair<LanguageCode, String>>()

            val port =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        spokenCalls += language to text
                        if (language == LanguageCode.VI) {
                            firstSpeakStarted.complete(Unit)
                            releaseFirstSpeak.await()
                        }
                    }

                    override suspend fun prefetch(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        prefetchedCalls += language to text
                        secondPrefetchStarted.complete(Unit)
                    }

                    override fun stop() = Unit
                }

            val orchestrator = TtsOrchestrator(port = port)
            val response =
                Response(
                    responseId = "resp-prefetch",
                    askId = "ask-prefetch",
                    nativeLanguage = LanguageCode.VI,
                    targetLanguage = TargetLanguage.EN,
                    processingMode = ProcessingMode.OFFLINE,
                    confidence = 0.96,
                    isLowConfidence = false,
                    modelVersion = "test-v1",
                    segments =
                        listOf(
                            ResponseSegment(0, LanguageCode.VI, "Đây là tách cà phê"),
                            ResponseSegment(1, LanguageCode.EN, "coffee cup"),
                        ),
                )

            val replayJob = async { orchestrator.replayResponse(response) }
            firstSpeakStarted.await()
            secondPrefetchStarted.await()

            assertEquals(listOf(LanguageCode.EN to "coffee cup"), prefetchedCalls)
            assertEquals(listOf(LanguageCode.VI to "Đây là tách cà phê"), spokenCalls)

            releaseFirstSpeak.complete(Unit)
            replayJob.await()

            assertEquals(
                listOf(
                    LanguageCode.VI to "Đây là tách cà phê",
                    LanguageCode.EN to "coffee cup",
                ),
                spokenCalls,
            )
        }
}
