package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.ask.AskPhase
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.EngineAskResult
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.EnginePronunciationRequest
import com.wordway.shared.core.engine.EnginePronunciationResult
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardAutoTopicClassificationTest {
    private val baseUtcMs = 1_797_100_000_000L

    @Test
    fun `autoClassifyCardTopic infers topic via active Engine without writing asks or AskSession state`() =
        runTest(StandardTestDispatcher()) {
            val capturedRequests = mutableListOf<EngineAskRequest>()
            val fakeEngine =
                object : Engine {
                    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
                        capturedRequests += request
                        return EngineAskResult.Success(
                            askId = request.askId,
                            idempotencyKey = request.idempotencyKey,
                            response =
                                Response(
                                    responseId = "resp-topic-1",
                                    askId = request.askId,
                                    nativeLanguage = request.nativeLanguage,
                                    targetLanguage = request.targetLanguage,
                                    processingMode = request.processingMode,
                                    confidence = 0.95,
                                    isLowConfidence = false,
                                    modelVersion = "test-v1",
                                    segments =
                                        listOf(
                                            ResponseSegment(
                                                seq = 0,
                                                lang = LanguageCode.VI,
                                                text = "Chủ đề phù hợp nhất là Công nghệ.",
                                            ),
                                        ),
                                ),
                            cardCandidates =
                                listOf(
                                    CardCandidate(
                                        term = "keyboard",
                                        canonicalTerm = "keyboard",
                                        partOfSpeech = PartOfSpeech.NOUN,
                                        sense = "bàn phím",
                                        phonetic = "/ˈkiː.bɔːrd/",
                                        example =
                                            CardExample(
                                                target = "I use a mechanical keyboard every day.",
                                                native = "Tôi dùng bàn phím cơ mỗi ngày.",
                                            ),
                                        topic = "Công nghệ",
                                        difficulty = Difficulty.A1,
                                        targetLanguage = request.targetLanguage,
                                        nativeLanguage = request.nativeLanguage,
                                    ),
                                ),
                        )
                    }

                    override suspend fun cancelAsk(askId: String) = Unit

                    override suspend fun assessPronunciation(
                        request: EnginePronunciationRequest,
                    ): EnginePronunciationResult =
                        EnginePronunciationResult.Failure(
                            attemptId = request.attemptId,
                            idempotencyKey = request.idempotencyKey,
                            failure = EngineFailure.InvalidRequest("Unused in topic test"),
                        )
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = fakeEngine,
                ).use { core ->
                    assertIs<OnboardingCompletionOutcome.Completed>(
                        core.learner.completeOnboarding(
                            targetLanguage = TargetLanguage.EN,
                            level = Level.A1,
                            persona = Persona.BUDDY,
                            dailyGoalMinutes = 10,
                        ),
                    )
                    val saveOutcome =
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.createManualCard(
                                ManualCardInput(
                                    term = "Mechanical Keyboard",
                                    sense = "Bàn phím cơ",
                                    topicName = null,
                                    photoUri = "file:///tmp/sample-keyboard.jpg",
                                ),
                            ),
                        )
                    val createdCard = assertIs<SaveCardOutcome.Created>(saveOutcome.outcome).card
                    assertNull(createdCard.topic)

                    val resolvedTopic = core.cards.autoClassifyCardTopic(createdCard.id)
                    assertEquals("Công nghệ", resolvedTopic)

                    val reloaded = core.cards.card(createdCard.id)
                    assertEquals("Công nghệ", reloaded?.topic?.name)
                    assertEquals("file:///tmp/sample-keyboard.jpg", reloaded?.coverPhoto?.uri)

                    // Must be strictly ephemeral: zero rows written to AskSession or completed ask history.
                    assertEquals(1, capturedRequests.size)
                    assertTrue(capturedRequests.single().ephemeralStateless)
                    assertEquals(AskPhase.Viewfinder, core.ask.state.value.phase)
                    assertNull(core.ask.state.value.completedResponse)
                }
            }
        }

    @Test
    fun `autoClassifyCardTopic falls back deterministically when Engine is unavailable`() =
        runTest(StandardTestDispatcher()) {
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = null,
                ).use { core ->
                    assertIs<OnboardingCompletionOutcome.Completed>(
                        core.learner.completeOnboarding(
                            targetLanguage = TargetLanguage.EN,
                            level = Level.A1,
                            persona = Persona.BUDDY,
                            dailyGoalMinutes = 10,
                        ),
                    )
                    val foodSave =
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.createManualCard(
                                ManualCardInput(
                                    term = "Matcha Latte",
                                    sense = "Trà sữa matcha",
                                    topicName = null,
                                ),
                            ),
                        )
                    val foodCard = assertIs<SaveCardOutcome.Created>(foodSave.outcome).card
                    assertEquals("Ẩm thực", core.cards.autoClassifyCardTopic(foodCard.id))
                    assertEquals(
                        "Ẩm thực",
                        core.cards
                            .card(foodCard.id)
                            ?.topic
                            ?.name,
                    )

                    val travelSave =
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.createManualCard(
                                ManualCardInput(
                                    term = "Passport",
                                    sense = "Hộ chiếu",
                                    topicName = null,
                                ),
                            ),
                        )
                    val travelCard = assertIs<SaveCardOutcome.Created>(travelSave.outcome).card
                    assertEquals("Du lịch", core.cards.autoClassifyCardTopic(travelCard.id))
                    assertEquals(
                        "Du lịch",
                        core.cards
                            .card(travelCard.id)
                            ?.topic
                            ?.name,
                    )
                }
            }
        }
}
