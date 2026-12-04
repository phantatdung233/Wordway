package com.wordway.shared.core

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.LanguageCode as ContractLanguageCode
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.PhonemeAssessment
import com.wordway.shared.contracts.PhonemeErrorType
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.contracts.TargetLanguageCode
import com.wordway.shared.contracts.WordAssessment
import com.wordway.shared.core.cards.CardSchedule
import com.wordway.shared.core.cards.IncompleteCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayCoreReviewTest {
    private fun englishCandidate(
        term: String = "cup",
        canonicalTerm: String = term.lowercase(),
        sense: String = "cái cốc",
        topic: String = "Dining",
    ): CardCandidate = CardCandidate(
        term = term,
        canonicalTerm = canonicalTerm,
        partOfSpeech = PartOfSpeech.NOUN,
        sense = sense,
        phonetic = "/kʌp/",
        example = CardExample(
            target = "I drink coffee from a $term.",
            native = "Tôi uống cà phê bằng $sense.",
        ),
        topic = topic,
        difficulty = Difficulty.A1,
        targetLanguage = TargetLanguageCode.EN,
        nativeLanguage = ContractLanguageCode.VI,
        confidence = 0.96,
    )

    @Test
    fun ac04_2StandardReviewHappyPathProgressesNewToLearningToMasteredAndPersistsRecalls() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-04T02:00:00Z = 2026-12-04 09:00 +07:00 (matches prototype Scenario 1)
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            // Guard: no active track.
            assertEquals(
                CoreResult.Failure(CoreError.NoActiveTrack),
                core.recordRecall("missing-card", RecallSource.REVIEW, passed = true),
            )

            val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1, activate = false).getOrThrow()

            // Guard: missing card.
            assertEquals(
                CoreResult.Failure(CoreError.CardNotFound("missing-card")),
                core.recordRecall("missing-card", RecallSource.REVIEW, passed = true),
            )

            // Guard: EC-10 IncompleteCard is strictly rejected from recordRecall.
            val incomplete = core.saveIncompleteCard(
                IncompleteCardInput(term = "kettle", partOfSpeech = PartOfSpeech.NOUN),
            ).getOrThrow()
            assertEquals(
                CoreResult.Failure(CoreError.IncompleteCardNotEligible(incomplete.id)),
                core.recordRecall(incomplete.id, RecallSource.REVIEW, passed = true),
            )
            assertEquals(emptyList(), core.recallsForCard(incomplete.id))

            // Save complete card in active EN track.
            val created = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "cup", sense = "cái cốc")).getOrThrow(),
            ).card
            assertEquals(Mastery.NEW, created.mastery)
            assertEquals(0, core.state.value.masteredCardCount)

            // Guard: F-69 illegal failing PRONUNCIATION Recall rejected without side effects.
            val invalidPronRecall = core.recordRecall(created.id, RecallSource.PRONUNCIATION, passed = false)
            assertIs<CoreResult.Failure>(invalidPronRecall)
            assertIs<CoreError.InvalidRecall>(invalidPronRecall.error)
            assertEquals(emptyList(), core.recallsForCard(created.id))
            assertEquals(Mastery.NEW, core.card(created.id)!!.mastery)

            // Step 1: First REVIEW pass on 2026-12-04 -> NEW -> LEARNING, interval 3d (due 2026-12-07).
            val step1 = core.recordRecall(created.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertTrue(step1.intervalAdvanced)
            assertEquals(Mastery.LEARNING, step1.card.mastery)
            assertEquals(3, step1.card.schedule.intervalDays)
            assertEquals("2026-12-07", step1.card.dueLocalDay)
            assertEquals("2026-12-04", step1.card.schedule.lastReviewLocalDay)
            assertEquals("2026-12-04", step1.card.schedule.lastIntervalAdvancedLocalDay)
            assertEquals(3.17, step1.card.schedule.stability)
            assertEquals(5.28, step1.card.schedule.difficultyFsrs)
            assertEquals(1, step1.card.schedule.totalRecalls)
            assertTrue(step1.card.schedule.hasNonPronunciationPass)
            assertEquals(Mastery.NEW, step1.recall.prevMastery)
            assertEquals(Mastery.LEARNING, step1.recall.nextMastery)
            assertEquals(0, step1.recall.prevIntervalDays)
            assertEquals(3, step1.recall.nextIntervalDays)
            assertEquals(0, core.state.value.masteredCardCount)

            // Step 2: Advance +3 days to due date 2026-12-07 -> REVIEW pass -> interval 11d (due 2026-12-18).
            clock.advanceDays(3)
            val step2 = core.recordRecall(created.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertTrue(step2.intervalAdvanced)
            assertEquals(Mastery.LEARNING, step2.card.mastery)
            assertEquals(11, step2.card.schedule.intervalDays)
            assertEquals(10.74, step2.card.schedule.stability)
            assertEquals("2026-12-18", step2.card.dueLocalDay)
            assertEquals(2, step2.card.schedule.totalRecalls)
            assertEquals(3, step2.recall.prevIntervalDays)
            assertEquals(11, step2.recall.nextIntervalDays)
            assertEquals(0, core.state.value.masteredCardCount)

            // Step 3: Advance +11 days to due date 2026-12-18 -> REVIEW pass -> >= 21d -> MASTERED!
            clock.advanceDays(11)
            val step3 = core.recordRecall(created.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertTrue(step3.intervalAdvanced)
            assertEquals(Mastery.MASTERED, step3.card.mastery)
            assertTrue(
                step3.card.schedule.intervalDays >= 21,
                "Expected interval >= 21 days to graduate to MASTERED, got ${step3.card.schedule.intervalDays}",
            )
            assertEquals(35, step3.card.schedule.intervalDays)
            assertEquals(34.55, step3.card.schedule.stability)
            assertEquals("2027-01-22", step3.card.dueLocalDay)
            assertEquals(3, step3.card.schedule.totalRecalls)
            assertEquals(Mastery.LEARNING, step3.recall.prevMastery)
            assertEquals(Mastery.MASTERED, step3.recall.nextMastery)
            assertEquals(11, step3.recall.prevIntervalDays)
            assertEquals(35, step3.recall.nextIntervalDays)
            assertEquals(1, core.state.value.masteredCardCount)

            // Track isolation (EC-14): switching to JA track hides EN card recalls and blocks mutations.
            core.switchActiveTrack(jaTrack.id).getOrThrow()
            assertEquals(0, core.state.value.masteredCardCount)
            assertEquals(emptyList(), core.recallsForCard(created.id))
            assertEquals(
                CoreResult.Failure(CoreError.CardNotFound(created.id)),
                core.recordRecall(created.id, RecallSource.REVIEW, passed = true),
            )

            // Persistence across WordwayCore restart.
            val restarted = WordwayCore(driver = it, clock = clock)
            restarted.switchActiveTrack(enTrack.id).getOrThrow()
            assertEquals(1, restarted.state.value.masteredCardCount)
            val persistedCard = restarted.card(created.id)!!
            assertEquals(Mastery.MASTERED, persistedCard.mastery)
            assertEquals(35, persistedCard.schedule.intervalDays)
            val recalls = restarted.recallsForCard(created.id)
            assertEquals(3, recalls.size)
            assertEquals(listOf(3, 11, 35), recalls.map { r -> r.nextIntervalDays })
            assertEquals(
                listOf(Mastery.LEARNING, Mastery.LEARNING, Mastery.MASTERED),
                recalls.map { r -> r.nextMastery },
            )
            assertTrue(recalls.all { r -> r.source == RecallSource.REVIEW && r.passed })
            assertFalse(recalls.any { r -> r.trackId != enTrack.id })
        }
    }

    @Test
    fun passingFiveMinigameRecallsOnDayOneAdvancesIntervalOnceWithZeroPointSevenDeltaAndBlocksEarlySpam() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-04 09:00 +07:00 (matches prototype Scenario 2)
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val card = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "cup", sense = "cái cốc")).getOrThrow(),
            ).card

            // Spam 5 passing MINIGAME recalls on day 1.
            val first = core.recordRecall(card.id, RecallSource.MINIGAME, passed = true).getOrThrow()
            assertTrue(first.intervalAdvanced)
            assertEquals(2, first.card.schedule.intervalDays) // delta=3 * 0.7 -> 2
            assertEquals(2.0, first.card.schedule.stability)
            assertEquals(5.28, first.card.schedule.difficultyFsrs)
            assertEquals("2026-12-06", first.card.dueLocalDay)
            assertEquals("2026-12-04", first.card.schedule.lastIntervalAdvancedLocalDay)
            assertEquals(Mastery.LEARNING, first.card.mastery)

            repeat(4) { attemptIndex ->
                clock.advanceMinutes(5)
                val repeated = core.recordRecall(card.id, RecallSource.MINIGAME, passed = true).getOrThrow()
                assertFalse(
                    repeated.intervalAdvanced,
                    "Same-day minigame pass #${attemptIndex + 2} must not advance interval again",
                )
                assertEquals(2, repeated.card.schedule.intervalDays)
                assertEquals("2026-12-06", repeated.card.dueLocalDay)
                assertEquals(Mastery.LEARNING, repeated.card.mastery)
                assertEquals(2, repeated.recall.prevIntervalDays)
                assertEquals(2, repeated.recall.nextIntervalDays)
            }

            val afterFive = core.card(card.id)!!
            assertEquals(5, afterFive.schedule.totalRecalls)
            assertEquals(5, core.recallsForCard(card.id).size)
            assertEquals(Mastery.LEARNING, afterFive.mastery)
            assertEquals(0, core.state.value.masteredCardCount)

            // Day +1 (2026-12-05, NOT due yet since due is 2026-12-06): early REVIEW logs recall without multiplying interval.
            clock.advanceDays(1)
            val earlyReview = core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertFalse(earlyReview.intervalAdvanced)
            assertEquals(2, earlyReview.card.schedule.intervalDays)
            assertEquals("2026-12-06", earlyReview.card.dueLocalDay)
            assertEquals("2026-12-05", earlyReview.card.schedule.lastReviewLocalDay)
            assertEquals("2026-12-04", earlyReview.card.schedule.lastIntervalAdvancedLocalDay)
            assertEquals(6, earlyReview.card.schedule.totalRecalls)

            // Day +2 (2026-12-06, now DUE): MINIGAME pass applies 0.7x strictly to delta, advancing 2d -> 4d.
            clock.advanceDays(1)
            val dueMinigame = core.recordRecall(card.id, RecallSource.MINIGAME, passed = true).getOrThrow()
            assertTrue(dueMinigame.intervalAdvanced)
            assertEquals(4, dueMinigame.card.schedule.intervalDays)
            assertEquals(4.0, dueMinigame.card.schedule.stability)
            assertEquals("2026-12-10", dueMinigame.card.dueLocalDay)
            assertEquals("2026-12-06", dueMinigame.card.schedule.lastIntervalAdvancedLocalDay)
            assertEquals(7, dueMinigame.card.schedule.totalRecalls)

            // Second recall on the same due day (even REVIEW) does not advance a second time.
            val sameDaySecond = core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertFalse(sameDaySecond.intervalAdvanced)
            assertEquals(4, sameDaySecond.card.schedule.intervalDays)
            assertEquals("2026-12-10", sameDaySecond.card.dueLocalDay)
            assertEquals(8, sameDaySecond.card.schedule.totalRecalls)
            assertEquals(8, core.recallsForCard(card.id).size)
        }
    }

    private fun sampleAssessment(
        term: String,
        band: Band,
        overall: Double = when (band) {
            Band.GOOD -> 91.5
            Band.CLOSE -> 76.0
            Band.NEEDS_PRACTICE -> 48.0
        },
        modelVersion: String = "pam-v1.0-en",
    ): PronunciationAssessment = PronunciationAssessment(
        overall = overall,
        band = band,
        confidence = 0.92,
        modelVersion = modelVersion,
        words = listOf(
            WordAssessment(
                text = term,
                score = overall,
                phonemes = listOf(
                    PhonemeAssessment(
                        expected = "θ",
                        heard = if (band == Band.NEEDS_PRACTICE) "t" else "θ",
                        score = overall,
                        error = if (band == Band.NEEDS_PRACTICE) PhonemeErrorType.SUBSTITUTION else null,
                    ),
                ),
            ),
        ),
    )

    @Test
    fun pronunciationCapsLearningAtTwentyDaysNeverGraduatesWithoutReviewAndNeverShrinks() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-18 09:00 +07:00 (matches prototype Scenario 3)
            val clock = FakeClock(utcMs = 1_797_559_200_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            // EC-10: IncompleteCard rejected from recordPronunciationAttempt.
            val incomplete = core.saveIncompleteCard(
                IncompleteCardInput(term = "three", partOfSpeech = PartOfSpeech.NUMERAL),
            ).getOrThrow()
            assertEquals(
                CoreResult.Failure(CoreError.IncompleteCardNotEligible(incomplete.id)),
                core.recordPronunciationAttempt(incomplete.id, Band.GOOD),
            )
            assertEquals(emptyList(), core.pronunciationHistoryForCard(incomplete.id))

            // Setup LEARNING card at 14d due today, with hasNonPronunciationPass = false (prototype Scenario 3).
            val card = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "cup", sense = "cái cốc")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                card.id,
                CardSchedule(
                    stability = 14.0,
                    difficultyFsrs = 5.2,
                    intervalDays = 14,
                    dueLocalDay = "2026-12-18",
                    lastReviewLocalDay = "2026-12-04",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 2,
                    hasNonPronunciationPass = false,
                    mastery = Mastery.LEARNING,
                ),
            ).getOrThrow()

            // Validation guards: mismatched assessment band and blank audioUri are rejected.
            val mismatched = core.recordPronunciationAttempt(
                cardId = card.id,
                band = Band.GOOD,
                assessment = sampleAssessment("cup", Band.CLOSE),
            )
            assertIs<CoreResult.Failure>(mismatched)
            assertIs<CoreError.InvalidPronunciationAttempt>(mismatched.error)

            val blankAudio = core.recordPronunciationAttempt(
                cardId = card.id,
                band = Band.GOOD,
                audioUri = "   ",
            )
            assertIs<CoreResult.Failure>(blankAudio)
            assertIs<CoreError.InvalidPronunciationAttempt>(blankAudio.error)

            // Step 1: GOOD at 14d -> 0.5x delta capped at 20d, stays LEARNING, links attempt -> recall.
            val goodAssessment = sampleAssessment("cup", Band.GOOD)
            val p1 = core.recordPronunciationAttempt(
                cardId = card.id,
                band = Band.GOOD,
                assessment = goodAssessment,
                audioUri = "file:///audio/cup-1.wav",
            ).getOrThrow()
            val p1Recall = assertNotNull(p1.recallOutcome)
            assertTrue(p1Recall.intervalAdvanced)
            assertEquals(p1Recall.recall.id, p1.attempt.recallId)
            assertEquals(Band.GOOD, p1.attempt.band)
            assertEquals(goodAssessment, p1.attempt.assessment)
            assertEquals("pam-v1.0-en", p1.attempt.modelVersion)
            assertEquals("file:///audio/cup-1.wav", p1.attempt.audioUri)
            assertEquals(20, p1.card.schedule.intervalDays)
            assertEquals(20.0, p1.card.schedule.stability)
            assertEquals("2027-01-07", p1.card.dueLocalDay)
            assertEquals(Mastery.LEARNING, p1.card.mastery)
            assertFalse(p1.card.schedule.hasNonPronunciationPass)

            // Step 2: Advance +20d -> CLOSE at 20d -> stays capped at 20d, never shrinks, never graduates to MASTERED.
            clock.advanceDays(20)
            val p2 = core.recordPronunciationAttempt(
                cardId = card.id,
                band = Band.CLOSE,
                assessment = sampleAssessment("cup", Band.CLOSE),
            ).getOrThrow()
            val p2Recall = assertNotNull(p2.recallOutcome)
            assertFalse(p2Recall.intervalAdvanced)
            assertEquals(p2Recall.recall.id, p2.attempt.recallId)
            assertEquals(20, p2.card.schedule.intervalDays)
            assertEquals(20.0, p2.card.schedule.stability)
            assertEquals("2027-01-27", p2.card.dueLocalDay)
            assertEquals(Mastery.LEARNING, p2.card.mastery)
            assertFalse(p2.card.schedule.hasNonPronunciationPass)
            assertEquals(4, p2.card.schedule.totalRecalls)

            // Step 3: NEEDS_PRACTICE -> saves attempt only, ZERO Recall, schedule unchanged.
            val recallsBeforeNeedsPractice = core.recallsForCard(card.id)
            val np = core.recordPronunciationAttempt(
                cardId = card.id,
                band = Band.NEEDS_PRACTICE,
                assessment = sampleAssessment("cup", Band.NEEDS_PRACTICE),
            ).getOrThrow()
            assertNull(np.recallOutcome)
            assertNull(np.attempt.recallId)
            assertEquals(Band.NEEDS_PRACTICE, np.attempt.band)
            assertEquals(20, np.card.schedule.intervalDays)
            assertEquals("2027-01-27", np.card.dueLocalDay)
            assertEquals(Mastery.LEARNING, np.card.mastery)
            assertEquals(recallsBeforeNeedsPractice, core.recallsForCard(card.id))
            assertEquals(3, core.pronunciationHistoryForCard(card.id).size)

            // Step 4: Advance +20d -> passing REVIEW graduates card to MASTERED (61d).
            clock.advanceDays(20)
            val reviewGrad = core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertTrue(reviewGrad.intervalAdvanced)
            assertEquals(Mastery.MASTERED, reviewGrad.card.mastery)
            assertEquals(61, reviewGrad.card.schedule.intervalDays)
            assertEquals(60.86, reviewGrad.card.schedule.stability)
            assertEquals("2027-03-29", reviewGrad.card.dueLocalDay)
            assertTrue(reviewGrad.card.schedule.hasNonPronunciationPass)

            // Also verify 4d LEARNING card advances via 0.5x delta without shrinking (4d -> 9d).
            val smallCard = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "mug", sense = "ca uống nước")).getOrThrow(),
            ).card
            val smallClockDay = "2027-01-27"
            core.applyCardSchedule(
                smallCard.id,
                CardSchedule(
                    stability = 4.0,
                    difficultyFsrs = 5.2,
                    intervalDays = 4,
                    dueLocalDay = smallClockDay,
                    lastReviewLocalDay = "2027-01-23",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 1,
                    hasNonPronunciationPass = false,
                    mastery = Mastery.LEARNING,
                ),
            ).getOrThrow()
            val smallPron = core.recordPronunciationAttempt(smallCard.id, Band.GOOD).getOrThrow()
            assertEquals(9, smallPron.card.schedule.intervalDays)
            assertEquals(9.0, smallPron.card.schedule.stability)
            assertEquals(Mastery.LEARNING, smallPron.card.mastery)
        }
    }

    @Test
    fun ac06_1NeedsPracticeOnMasteredLeavesMasteryScheduleAndRecallsUnchangedAndGoodDoesNotShrinkMastered() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-20 09:00 +07:00
            val clock = FakeClock(utcMs = 1_797_732_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val three = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "three", sense = "số ba")).getOrThrow(),
            ).card
            val masteredSchedule = CardSchedule(
                stability = 30.0,
                difficultyFsrs = 4.8,
                intervalDays = 30,
                dueLocalDay = "2026-12-20",
                lastReviewLocalDay = "2026-11-20",
                lastIntervalAdvancedLocalDay = null,
                totalRecalls = 4,
                hasNonPronunciationPass = true,
                mastery = Mastery.MASTERED,
            )
            core.applyCardSchedule(three.id, masteredSchedule).getOrThrow()
            assertEquals(1, core.state.value.masteredCardCount)

            // AC-06.1: NEEDS_PRACTICE leaves Mastery, due date, schedule, and recalls table untouched.
            val npAssessment = sampleAssessment("three", Band.NEEDS_PRACTICE)
            val npOutcome = core.recordPronunciationAttempt(
                cardId = three.id,
                band = Band.NEEDS_PRACTICE,
                assessment = npAssessment,
                audioUri = "file:///audio/three-1.wav",
            ).getOrThrow()

            assertNull(npOutcome.recallOutcome)
            assertNull(npOutcome.attempt.recallId)
            assertEquals(Mastery.MASTERED, npOutcome.card.mastery)
            assertEquals(masteredSchedule, npOutcome.card.schedule)
            assertEquals(emptyList(), core.recallsForCard(three.id))
            assertEquals(1, core.state.value.masteredCardCount)

            // GOOD pronunciation on already-MASTERED 30d card must NOT shrink interval to 20d.
            clock.advanceMinutes(10)
            val goodAssessment = sampleAssessment("three", Band.GOOD)
            val goodOutcome = core.recordPronunciationAttempt(
                cardId = three.id,
                band = Band.GOOD,
                assessment = goodAssessment,
            ).getOrThrow()

            val goodRecall = assertNotNull(goodOutcome.recallOutcome)
            assertFalse(goodRecall.intervalAdvanced)
            assertEquals(goodRecall.recall.id, goodOutcome.attempt.recallId)
            assertEquals(Mastery.MASTERED, goodOutcome.card.mastery)
            assertEquals(30, goodOutcome.card.schedule.intervalDays)
            assertEquals(92.4, goodOutcome.card.schedule.stability)
            assertEquals("2027-01-19", goodOutcome.card.dueLocalDay)
            assertEquals(1, core.recallsForCard(three.id).size)

            // Persists across restart with full assessment JSON round-trip.
            val restarted = WordwayCore(driver = it, clock = clock)
            restarted.switchActiveTrack(enTrack.id).getOrThrow()
            val history = restarted.pronunciationHistoryForCard(three.id)
            assertEquals(2, history.size)
            assertEquals(listOf(Band.NEEDS_PRACTICE, Band.GOOD), history.map { h -> h.band })
            assertNull(history[0].recallId)
            assertEquals(goodRecall.recall.id, history[1].recallId)
            assertEquals(npAssessment, history[0].assessment)
            assertEquals(goodAssessment, history[1].assessment)
        }
    }

    @Test
    fun forgettingMasteredCardAppliesSoftLapseAndForgettingNewOrLearningResetsToOneDay() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-20 09:00 +07:00 (matches prototype Scenario 4)
            val clock = FakeClock(utcMs = 1_797_732_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            // 1. MASTERED at 35d forgotten via REVIEW -> LEARNING with 7-day soft lapse (not 1 day!).
            val mastered35 = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "cup", sense = "cái cốc")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                mastered35.id,
                CardSchedule(
                    stability = 35.0,
                    difficultyFsrs = 4.8,
                    intervalDays = 35,
                    dueLocalDay = "2026-12-20",
                    lastReviewLocalDay = "2026-11-15",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 5,
                    hasNonPronunciationPass = true,
                    mastery = Mastery.MASTERED,
                ),
            ).getOrThrow()
            assertEquals(1, core.state.value.masteredCardCount)

            val softLapse35 = core.recordRecall(mastered35.id, RecallSource.REVIEW, passed = false).getOrThrow()
            assertFalse(softLapse35.intervalAdvanced)
            assertEquals(Mastery.LEARNING, softLapse35.card.mastery)
            assertEquals(7, softLapse35.card.schedule.intervalDays)
            assertEquals(7.0, softLapse35.card.schedule.stability)
            assertEquals(6.48, softLapse35.card.schedule.difficultyFsrs)
            assertEquals("2026-12-27", softLapse35.card.dueLocalDay)
            assertEquals("2026-12-20", softLapse35.card.schedule.lastIntervalAdvancedLocalDay)
            assertEquals(6, softLapse35.card.schedule.totalRecalls)
            assertTrue(softLapse35.card.schedule.hasNonPronunciationPass)
            assertEquals(Mastery.MASTERED, softLapse35.recall.prevMastery)
            assertEquals(Mastery.LEARNING, softLapse35.recall.nextMastery)
            assertEquals(35, softLapse35.recall.prevIntervalDays)
            assertEquals(7, softLapse35.recall.nextIntervalDays)
            assertFalse(softLapse35.recall.passed)
            assertEquals(0, core.state.value.masteredCardCount)

            // 2. MASTERED at 21d forgotten via MINIGAME -> LEARNING with 5-day soft lapse (floor(0.25 * 21) = 5).
            val mastered21 = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "plate", sense = "cái đĩa")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                mastered21.id,
                CardSchedule(
                    stability = 21.0,
                    difficultyFsrs = 5.0,
                    intervalDays = 21,
                    dueLocalDay = "2026-12-20",
                    lastReviewLocalDay = "2026-11-29",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 3,
                    hasNonPronunciationPass = true,
                    mastery = Mastery.MASTERED,
                ),
            ).getOrThrow()
            val softLapse21 = core.recordRecall(mastered21.id, RecallSource.MINIGAME, passed = false).getOrThrow()
            assertFalse(softLapse21.intervalAdvanced)
            assertEquals(Mastery.LEARNING, softLapse21.card.mastery)
            assertEquals(5, softLapse21.card.schedule.intervalDays)
            assertEquals(5.0, softLapse21.card.schedule.stability)
            assertEquals(6.62, softLapse21.card.schedule.difficultyFsrs)
            assertEquals("2026-12-25", softLapse21.card.dueLocalDay)

            // 3. NEW card forgotten via REVIEW -> 1-day interval, LEARNING.
            val newCard = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "spoon", sense = "cái thìa")).getOrThrow(),
            ).card
            val newFail = core.recordRecall(newCard.id, RecallSource.REVIEW, passed = false).getOrThrow()
            assertFalse(newFail.intervalAdvanced)
            assertEquals(Mastery.LEARNING, newFail.card.mastery)
            assertEquals(1, newFail.card.schedule.intervalDays)
            assertEquals(0.4, newFail.card.schedule.stability)
            assertEquals(7.19, newFail.card.schedule.difficultyFsrs)
            assertEquals("2026-12-21", newFail.card.dueLocalDay)
            assertFalse(newFail.card.schedule.hasNonPronunciationPass)

            // 4. LEARNING card (11d) forgotten via MINIGAME -> resets to 1-day interval.
            val learningCard = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "fork", sense = "cái nĩa")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                learningCard.id,
                CardSchedule(
                    stability = 10.74,
                    difficultyFsrs = 5.28,
                    intervalDays = 11,
                    dueLocalDay = "2026-12-20",
                    lastReviewLocalDay = "2026-12-09",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 2,
                    hasNonPronunciationPass = true,
                    mastery = Mastery.LEARNING,
                ),
            ).getOrThrow()
            val learningFail = core.recordRecall(learningCard.id, RecallSource.MINIGAME, passed = false).getOrThrow()
            assertFalse(learningFail.intervalAdvanced)
            assertEquals(Mastery.LEARNING, learningFail.card.mastery)
            assertEquals(1, learningFail.card.schedule.intervalDays)
            assertEquals(2.13, learningFail.card.schedule.stability)
            assertEquals(6.8, learningFail.card.schedule.difficultyFsrs)
            assertEquals("2026-12-21", learningFail.card.dueLocalDay)

            // 5. Advance +7 days -> soft-lapsed mastered35 recovers strongly to 20d (stability 19.65).
            clock.advanceDays(7)
            val recovery = core.recordRecall(mastered35.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertTrue(recovery.intervalAdvanced)
            assertEquals(20, recovery.card.schedule.intervalDays)
            assertEquals(19.65, recovery.card.schedule.stability)
            assertEquals(6.47, recovery.card.schedule.difficultyFsrs)
            assertEquals("2027-01-16", recovery.card.dueLocalDay)
            assertEquals(Mastery.LEARNING, recovery.card.mastery)
        }
    }

    @Test
    fun ec15OverdueReviewQueueRespectsDailyCapPrioritizesLowestRetrievabilityAndExcludesIncompleteCards() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-30 09:00 +07:00
            val clock = FakeClock(utcMs = 1_798_596_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            // Empty queue when no active track exists.
            assertEquals(emptyList(), core.reviewQueue())

            val enTrack = core.createTrack(TargetLanguage.EN, Level.A2, dailyReviewCap = 3).getOrThrow()
            val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1, dailyReviewCap = 10, activate = false)
                .getOrThrow()

            // EC-10: IncompleteCard must NEVER appear in reviewQueue.
            val incomplete = core.saveIncompleteCard(
                IncompleteCardInput(term = "incomplete-term", partOfSpeech = PartOfSpeech.NOUN),
            ).getOrThrow()

            // Future card (due 2027-01-05): not due yet, excluded.
            val futureCard = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "future", sense = "tương lai")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                futureCard.id,
                CardSchedule(
                    stability = 10.0,
                    difficultyFsrs = 5.0,
                    intervalDays = 10,
                    dueLocalDay = "2027-01-05",
                    lastReviewLocalDay = "2026-12-26",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 2,
                    hasNonPronunciationPass = true,
                    mastery = Mastery.LEARNING,
                ),
            ).getOrThrow()

            // Brand-new NEW card created today: due, but lower priority than overdue reviewed cards about to be forgotten.
            val newCard = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "fresh", sense = "mới")).getOrThrow(),
            ).card

            // Reviewed due cards with distinct FSRS-5 retrievabilities on 2026-12-30:
            // - cardHighR:  S = 30.0, lastReview = 2026-11-30 (elapsed 30d -> R = 0.900)
            // - cardMidR:   S = 10.0, lastReview = 2026-12-15 (elapsed 15d -> R = 0.860)
            // - cardLowR:   S =  3.17, lastReview = 2026-12-10 (elapsed 20d -> R = 0.635) -- MOST URGENT!
            // - cardLowestR: S = 2.0, lastReview = 2026-12-05 (elapsed 25d -> R = 0.504) -- ABSOLUTE LOWEST R!
            val cardHighR = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "steady", sense = "ổn định")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                cardHighR.id,
                CardSchedule(
                    stability = 30.0,
                    difficultyFsrs = 4.8,
                    intervalDays = 30,
                    dueLocalDay = "2026-12-30",
                    lastReviewLocalDay = "2026-11-30",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 4,
                    hasNonPronunciationPass = true,
                    mastery = Mastery.MASTERED,
                ),
            ).getOrThrow()

            val cardMidR = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "fading", sense = "mờ dần")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                cardMidR.id,
                CardSchedule(
                    stability = 10.0,
                    difficultyFsrs = 5.2,
                    intervalDays = 10,
                    dueLocalDay = "2026-12-25",
                    lastReviewLocalDay = "2026-12-15",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 2,
                    hasNonPronunciationPass = true,
                    mastery = Mastery.LEARNING,
                ),
            ).getOrThrow()

            val cardLowR = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "urgent", sense = "khẩn cấp")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                cardLowR.id,
                CardSchedule(
                    stability = 3.17,
                    difficultyFsrs = 5.28,
                    intervalDays = 3,
                    dueLocalDay = "2026-12-13",
                    lastReviewLocalDay = "2026-12-10",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 1,
                    hasNonPronunciationPass = true,
                    mastery = Mastery.LEARNING,
                ),
            ).getOrThrow()

            val cardLowestR = assertIs<SaveCardOutcome.Created>(
                core.saveCardCandidate(englishCandidate(term = "critical", sense = "nguy cấp")).getOrThrow(),
            ).card
            core.applyCardSchedule(
                cardLowestR.id,
                CardSchedule(
                    stability = 2.0,
                    difficultyFsrs = 5.28,
                    intervalDays = 2,
                    dueLocalDay = "2026-12-07",
                    lastReviewLocalDay = "2026-12-05",
                    lastIntervalAdvancedLocalDay = null,
                    totalRecalls = 1,
                    hasNonPronunciationPass = true,
                    mastery = Mastery.LEARNING,
                ),
            ).getOrThrow()

            // Default reviewQueue() caps at Track.dailyReviewCap = 3 and orders strictly by lowest retrievability first!
            val queue = core.reviewQueue()
            assertEquals(listOf(cardLowestR.id, cardLowR.id, cardMidR.id), queue.map { c -> c.id })
            assertFalse(queue.any { c -> c.id == incomplete.id || c.id == futureCard.id })
            assertEquals(3, core.state.value.dueReviewCount)

            // Explicit limit=5 returns all 5 due complete cards in priority order: 4 reviewed (lowest R first), then NEW.
            assertEquals(
                listOf(cardLowestR.id, cardLowR.id, cardMidR.id, cardHighR.id, newCard.id),
                core.reviewQueue(limit = 5).map { c -> c.id },
            )
            assertEquals(emptyList(), core.reviewQueue(limit = 0))

            // Track isolation (EC-14): switching to JA track gives empty review queue.
            core.switchActiveTrack(jaTrack.id).getOrThrow()
            assertEquals(emptyList(), core.reviewQueue())
            assertEquals(0, core.state.value.dueReviewCount)
            core.switchActiveTrack(enTrack.id).getOrThrow()

            // Reviewing cards against today's dailyReviewCap = 3 decrements remaining budget to 0 cleanly (EC-15).
            core.recordRecall(cardLowestR.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(listOf(cardLowR.id, cardMidR.id), core.reviewQueue().map { c -> c.id })
            assertEquals(2, core.state.value.dueReviewCount)

            // Repeating REVIEW on cardLowestR same day does NOT double-count against daily cap.
            core.recordRecall(cardLowestR.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(2, core.reviewQueue().size)

            // Failing cardLowR counts as 1 reviewed card today; passing cardMidR exhausts cap of 3.
            core.recordRecall(cardLowR.id, RecallSource.REVIEW, passed = false).getOrThrow()
            assertEquals(listOf(cardMidR.id), core.reviewQueue().map { c -> c.id })
            assertEquals(1, core.state.value.dueReviewCount)

            core.recordRecall(cardMidR.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(emptyList(), core.reviewQueue())
            assertEquals(0, core.state.value.dueReviewCount)

            // Raising dailyReviewCap to 4 on the same day unlocks 1 more due card (cardHighR).
            core.updateTrackDailyReviewCap(enTrack.id, 4).getOrThrow()
            assertEquals(listOf(cardHighR.id), core.reviewQueue().map { c -> c.id })
            assertEquals(1, core.state.value.dueReviewCount)

            // Next day (2026-12-31): daily budget resets cleanly.
            // cardHighR is now 1 day overdue (elapsed 31d / S=30 -> R≈0.897), lower than cardLowR
            // which was just lapsed yesterday (elapsed 1d / S≈1.89 -> R≈0.943), followed by newCard.
            clock.advanceDays(1)
            val nextDayQueue = core.reviewQueue()
            assertEquals(listOf(cardHighR.id, cardLowR.id, newCard.id), nextDayQueue.map { c -> c.id })
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelSurfacesReviewAndPronunciationStateUpdatesAndMergePreservesRecallHistory() = runTest {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            val viewModel = WordwayViewModel(core)
            val emissions = mutableListOf<WordwayUiState>()
            val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.uiState.collect { snapshot -> emissions.add(snapshot) }
            }

            try {
                core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                val incomplete = core.saveIncompleteCard(
                    IncompleteCardInput(term = "draft", partOfSpeech = PartOfSpeech.NOUN),
                ).getOrThrow()
                val cardA = assertIs<SaveCardOutcome.Created>(
                    core.saveCardCandidate(englishCandidate(term = "cup", sense = "cái cốc")).getOrThrow(),
                ).card
                val cardB = assertIs<SaveCardOutcome.Created>(
                    core.saveCardCandidate(englishCandidate(term = "mug", sense = "cái ca")).getOrThrow(),
                ).card
                assertEquals(2, emissions.last().dueReviewCount)

                // ViewModel surfaces IncompleteCardNotEligible in lastError.
                val badRecall = viewModel.recordRecall(incomplete.id, RecallSource.REVIEW, passed = true)
                assertIs<CoreResult.Failure>(badRecall)
                assertEquals(CoreError.IncompleteCardNotEligible(incomplete.id), emissions.last().lastError)

                // Successful recall clears lastError and updates dueReviewCount.
                viewModel.recordRecall(cardA.id, RecallSource.REVIEW, passed = true).getOrThrow()
                assertNull(emissions.last().lastError)
                assertEquals(1, emissions.last().dueReviewCount)
                assertEquals(listOf(cardB.id), viewModel.reviewQueue().map { c -> c.id })
                assertEquals(1, viewModel.recallsForCard(cardA.id).size)

                // Pronunciation attempt through ViewModel persists and links history.
                viewModel.recordPronunciationAttempt(
                    cardId = cardB.id,
                    band = Band.NEEDS_PRACTICE,
                    assessment = sampleAssessment("mug", Band.NEEDS_PRACTICE),
                ).getOrThrow()
                assertEquals(1, viewModel.pronunciationHistoryForCard(cardB.id).size)
                assertEquals(emptyList(), viewModel.recallsForCard(cardB.id))

                // Merging cardA into cardB preserves cardA's recall history and cardB's pronunciation history on survivor!
                val merged = core.mergeCards(sourceCardId = cardA.id, targetCardId = cardB.id).getOrThrow()
                assertEquals(cardB.id, merged.id)
                assertEquals(1, core.recallsForCard(merged.id).size)
                assertEquals(1, core.pronunciationHistoryForCard(merged.id).size)
            } finally {
                collectJob.cancel()
                viewModel.close()
            }
        }
    }
}
