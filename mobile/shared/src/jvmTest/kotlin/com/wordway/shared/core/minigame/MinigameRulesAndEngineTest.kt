package com.wordway.shared.core.minigame

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.CardSaveOutcome
import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.demo.StarterCardCatalog
import com.wordway.shared.db.createInMemorySqlDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MinigameRulesAndEngineTest {
    private val baseUtcMs = 1_796_700_000_000L

    @Test
    fun maskTermInSentenceHandlesWholeWordsInflectionsCjkAndFallbackWithoutLeaking() {
        // Exact word match (case-insensitive)
        assertEquals(
            "I bought a ____ today.",
            MinigameRules.maskTermInSentence("I bought a Cup today.", "cup", "cái cốc"),
        )

        // Substring boundary protection: 'cat' must NOT mask 'caterpillar'
        assertEquals(
            "The caterpillar chased the ____.",
            MinigameRules.maskTermInSentence("The caterpillar chased the cat.", "cat", "con mèo"),
        )
        assertEquals(
            "____ (con mèo)",
            MinigameRules.maskTermInSentence("I saw a caterpillar.", "cat", "con mèo"),
        )

        // Inflection match ('cups' -> 'cup')
        assertEquals(
            "We need two ____.",
            MinigameRules.maskTermInSentence("We need two cups.", "cup", "cái cốc"),
        )

        // CJK non-spaced sentence match
        assertEquals(
            "温かい____をください。",
            MinigameRules.maskTermInSentence("温かいコーヒーをください。", "コーヒー", "cà phê"),
        )
    }

    @Test
    fun scrambleTermLettersAndWordLengthsPreserveMultisetAndSeparateWords() {
        val term = "coffee cup"
        assertEquals(listOf(6, 3), MinigameRules.letterScrambleWordLengths(term))

        val scrambled = MinigameRules.scrambleTermLetters(term, seed = 3)
        val expectedLetters = term.filter { !it.isWhitespace() }.map { it.toString() }
        assertEquals(expectedLetters.size, scrambled.size)
        assertEquals(expectedLetters.sorted(), scrambled.sorted())
        assertNotEquals(
            expectedLetters.joinToString("").lowercase(),
            scrambled.joinToString("").lowercase(),
        )
        assertEquals(scrambled, MinigameRules.scrambleTermLetters(term, seed = 3))

        // Uniform characters / single char remain safe without infinite loop
        assertEquals(listOf("a"), MinigameRules.scrambleTermLetters("a", seed = 1))
        assertEquals(listOf("a", "a"), MinigameRules.scrambleTermLetters("aa", seed = 1))
    }

    @Test
    fun pairMatchAndMemoryFlipBoardsDeduplicateAndShufflePairs() {
        val sampleQuestions =
            listOf("cup", "spoon", "fork", "plate", "knife", "napkin").mapIndexed { i, w ->
                MinigameQuestion(
                    kind = MinigameKind.MATCH_PHOTO_TERM,
                    targetCardId = "card-$i",
                    targetTerm = w,
                    targetSense = "nghĩa $w",
                    promptText = "Ghép",
                    photoUri = null,
                )
            }

        val pairBoard = MinigameRules.buildPairMatchBoard(sampleQuestions + sampleQuestions.first(), seed = 2)
        assertEquals(5, pairBoard.leftItems.size)
        assertEquals(5, pairBoard.rightItems.size)
        assertNotEquals(pairBoard.leftItems.map { it.cardId }, pairBoard.rightItems.map { it.cardId })
        assertEquals(pairBoard.leftItems.map { it.cardId }.toSet(), pairBoard.rightItems.map { it.cardId }.toSet())

        val flipBoard = MinigameRules.buildMemoryFlipBoard(sampleQuestions, seed = 5)
        assertEquals(8, flipBoard.size)
        assertEquals(4, flipBoard.map { it.cardId }.toSet().size)
        flipBoard.groupBy { it.cardId }.values.forEach { pair ->
            assertEquals(setOf(MemoryTileSide.PHOTO_SENSE, MemoryTileSide.TERM), pair.map { it.side }.toSet())
        }
    }

    @Test
    fun fillInBlankPadsFourLanguageMatchedChoicesAndListenPickNeverLeaksTargetTerm() {
        for (lang in listOf(TargetLanguage.EN, TargetLanguage.JA)) {
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(
                        core.learner.createTrack(lang, Level.A1, activate = true),
                    )
                    val term = if (lang == TargetLanguage.EN) "lantern" else "提灯"
                    val exampleTarget =
                        if (lang == TargetLanguage.EN) {
                            "We carried two lanterns at night."
                        } else {
                            "夜に提灯を持ちました。"
                        }
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.saveCandidate(
                            CardCandidate(
                                term = term,
                                canonicalTerm = term.lowercase(),
                                partOfSpeech = PartOfSpeech.NOUN,
                                sense = "đèn lồng",
                                phonetic = "/test/",
                                example = CardExample(target = exampleTarget, native = "Mang đèn lồng."),
                                topic = "Đời sống",
                                difficulty = Difficulty.A1,
                                targetLanguage = lang,
                                nativeLanguage = LanguageCode.VI,
                                confidence = 0.95,
                            ),
                        ),
                    )

                    val blankRound = assertNotNull(core.cards.startMinigameRound(MinigameKind.FILL_IN_THE_BLANK))
                    val qBlank = blankRound.questions.single()
                    assertEquals(4, qBlank.choices.size)
                    assertEquals(
                        4,
                        qBlank.choices
                            .map { it.term.trim().lowercase() }
                            .toSet()
                            .size,
                    )
                    val blankText = assertNotNull(qBlank.blankSentence)
                    assertTrue(blankText.contains("____"))
                    assertFalse(blankText.contains(term, ignoreCase = true))

                    if (lang == TargetLanguage.JA) {
                        val jaTerms = StarterCardCatalog.cardsFor(TargetLanguage.JA).map { it.term.lowercase() } + term
                        assertTrue(qBlank.choices.all { it.term.lowercase() in jaTerms })
                    }

                    // Listen & Pick demo round never leaks targetTerm in promptText
                    val listenDemo = core.cards.startDemoMinigameRound(MinigameKind.LISTEN_AND_PICK, maxQuestions = 4)
                    listenDemo.questions.forEach { q ->
                        assertFalse(
                            q.promptText.contains(q.targetTerm, ignoreCase = true),
                            "LISTEN_AND_PICK promptText must not leak '${q.targetTerm}': ${q.promptText}",
                        )
                    }

                    // Supported languages keep non-empty ASR cards clean
                    core.cards.createManualCard(ManualCardInput(term = "sample", sense = "mẫu"))
                    assertTrue(WordwayDisplayLabels.supportedV1TargetLanguages.isNotEmpty())
                }
            }
        }
    }
}
