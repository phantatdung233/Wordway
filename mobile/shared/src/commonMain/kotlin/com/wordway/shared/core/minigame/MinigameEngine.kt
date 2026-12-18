package com.wordway.shared.core.minigame

import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.Clock
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.LocalDateCodec
import com.wordway.shared.core.demo.StarterCardCatalog
import com.wordway.shared.core.review.RecallOutcome
import kotlinx.serialization.Serializable
import kotlin.random.Random

@Serializable
enum class MinigameKind(
    val titleVi: String,
    val minRequiredCards: Int,
) {
    ARCADE_BLITZ("Phản xạ 60s", 0),
    MATCH_PHOTO_TERM("Ghép ảnh và từ", 4),
    LISTEN_AND_PICK("Nghe và chọn ảnh", 4),
    SAY_THE_WORD("Nói đúng từ", 1),
    MEMORY_FLIP("Lật thẻ trí nhớ", 4),
    LETTER_SCRAMBLE("Xếp chữ", 1),
    FILL_IN_THE_BLANK("Điền vào chỗ trống", 1),
    OBJECT_HUNT("Săn đồ vật", 1),
}

@Serializable
enum class MinigameLockReason {
    NOT_ENOUGH_COMPLETE_CARDS,
    MISSING_EXAMPLES,
    OFFLINE_ASR_UNAVAILABLE,
    CLOUD_QUOTA_EXCEEDED,
    DISABLED_BY_LEARNER,
}

@Serializable
data class MinigamePreferences(
    val disabledKinds: Set<MinigameKind> = emptySet(),
    val soundEffectsEnabled: Boolean = true,
)

@Serializable
data class MinigameAvailability(
    val kind: MinigameKind,
    val titleVi: String,
    val isAvailable: Boolean,
    val lockReason: MinigameLockReason? = null,
    val lockMessageVi: String? = null,
    val canTryWithDemoCards: Boolean = false,
    val remainingCloudAsks: Int? = null,
)

@Serializable
data class MinigameChoice(
    val cardId: String,
    val term: String,
    val sense: String,
    val photoUri: String?,
)

@Serializable
data class MinigameQuestion(
    val kind: MinigameKind,
    val targetCardId: String,
    val targetTerm: String,
    val targetSense: String,
    val promptText: String,
    val photoUri: String?,
    val choices: List<MinigameChoice> = emptyList(),
    val scrambledLetters: List<String> = emptyList(),
    val blankSentence: String? = null,
    val isDemoRound: Boolean = false,
)

@Serializable
data class MinigameRound(
    val kind: MinigameKind,
    val questions: List<MinigameQuestion>,
    val isDemoRound: Boolean,
    val dailyBonusPointsCap: Int = DAILY_POINTS_CAP,
) {
    companion object {
        const val DAILY_POINTS_CAP = 100
        const val POINTS_PER_CORRECT_ANSWER = 10
    }
}

@Serializable
data class MinigameAnswerOutcome(
    val correct: Boolean,
    val recallRecorded: Boolean,
    val pointsAwarded: Int,
    val dailyPointsTotal: Int,
    val dailyCapReached: Boolean,
)

@Serializable
data class ArcadeBlitzState(
    val score: Int = 0,
    val streak: Int = 0,
    val maxStreak: Int = 0,
    val heartsRemaining: Int = DEFAULT_HEARTS,
    val correctCount: Int = 0,
    val totalAnswered: Int = 0,
    val uniqueCorrectCardIds: Set<String> = emptySet(),
) {
    val currentMultiplier: Int
        get() = MinigameRules.arcadeBlitzMultiplier(streak)

    val isGameOver: Boolean
        get() = heartsRemaining <= 0

    companion object {
        const val DEFAULT_DURATION_SECONDS = 60
        const val DEFAULT_HEARTS = 3
        const val BASE_POINTS_PER_CORRECT = 10
        const val MAX_MULTIPLIER = 4
        const val STREAK_STEP_PER_MULTIPLIER = 3
    }
}

@Serializable
data class ArcadeBlitzStepResult(
    val state: ArcadeBlitzState,
    val correct: Boolean,
    val multiplierApplied: Int,
    val pointsAwarded: Int,
)

@Serializable
data class LetterScrambleEvaluation(
    val assembledAnswer: String,
    val expectedAnswer: String,
    val isComplete: Boolean,
    val isCorrect: Boolean,
)

@Serializable
data class PairMatchBoard(
    val leftItems: List<MinigameChoice>,
    val rightItems: List<MinigameChoice>,
)

@Serializable
enum class MemoryTileSide {
    PHOTO_SENSE,
    TERM,
}

@Serializable
data class MemoryFlipTile(
    val tileId: String,
    val cardId: String,
    val side: MemoryTileSide,
    val term: String,
    val sense: String,
    val photoUri: String?,
)

/**
 * Pure, SKIE-friendly KMP minigame rules shared across Android and iOS (ADR-0001).
 */
object MinigameRules {
    private fun isCjkOrNonSpacedChar(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x3040..0x30FF) ||
            (code in 0x4E00..0x9FFF) ||
            (code in 0x3400..0x4DBF) ||
            (code in 0xAC00..0xD7AF) ||
            (code in 0x1100..0x11FF)
    }

    private fun replaceWholeTermIgnoreCase(
        sentence: String,
        candidate: String,
    ): String? {
        if (candidate.isBlank()) return null
        val sb = StringBuilder()
        var index = 0
        var replaced = false
        while (index < sentence.length) {
            val hit = sentence.indexOf(candidate, startIndex = index, ignoreCase = true)
            if (hit < 0) {
                sb.append(sentence, index, sentence.length)
                break
            }
            val end = hit + candidate.length
            val boundaryBefore = hit == 0 || !sentence[hit - 1].isLetterOrDigit()
            val boundaryAfter = end >= sentence.length || !sentence[end].isLetterOrDigit()
            if (boundaryBefore && boundaryAfter) {
                sb.append(sentence, index, hit)
                sb.append("____")
                index = end
                replaced = true
            } else {
                sb.append(sentence, index, hit + 1)
                index = hit + 1
            }
        }
        return if (replaced) sb.toString() else null
    }

    private fun replaceSubstringIgnoreCase(
        sentence: String,
        candidate: String,
    ): String? {
        if (candidate.isBlank()) return null
        val sb = StringBuilder()
        var index = 0
        var replaced = false
        while (index < sentence.length) {
            val hit = sentence.indexOf(candidate, startIndex = index, ignoreCase = true)
            if (hit < 0) {
                sb.append(sentence, index, sentence.length)
                break
            }
            sb.append(sentence, index, hit)
            sb.append("____")
            index = hit + candidate.length
            replaced = true
        }
        return if (replaced) sb.toString() else null
    }

    fun maskTermInSentence(
        sentence: String,
        targetTerm: String,
        targetSense: String,
    ): String {
        val cleanSentence = sentence.trim()
        val cleanTerm = targetTerm.trim()
        val fallback =
            if (targetSense.isNotBlank()) "____ ($targetSense)" else "____"
        if (cleanSentence.isBlank() || cleanTerm.isBlank()) return fallback

        if (cleanTerm.any(::isCjkOrNonSpacedChar)) {
            return replaceSubstringIgnoreCase(cleanSentence, cleanTerm) ?: fallback
        }

        val inflections =
            buildList {
                add(cleanTerm)
                add("${cleanTerm}s")
                add("${cleanTerm}es")
                add("${cleanTerm}ed")
                add("${cleanTerm}ing")
                if (cleanTerm.length > 2 && cleanTerm.endsWith("y", ignoreCase = true)) {
                    val stem = cleanTerm.dropLast(1)
                    add("${stem}ies")
                    add("${stem}ied")
                }
                if (cleanTerm.length > 2 && cleanTerm.endsWith("e", ignoreCase = true)) {
                    val stem = cleanTerm.dropLast(1)
                    add("${stem}d")
                    add("${stem}ing")
                }
            }
        for (variant in inflections) {
            val masked = replaceWholeTermIgnoreCase(cleanSentence, variant)
            if (masked != null) return masked
        }

        val words = cleanTerm.split(' ').filter { it.isNotBlank() }
        if (words.size >= 2) {
            val firstLower = words.first().lowercase()
            if (firstLower in setOf("a", "an", "the", "le", "la", "un", "une")) {
                val stripped = words.drop(1).joinToString(" ")
                if (stripped.length >= 3) {
                    val masked = replaceWholeTermIgnoreCase(cleanSentence, stripped)
                    if (masked != null) return masked
                }
            }
        }
        return fallback
    }

    fun scrambleTermLetters(
        term: String,
        seed: Int,
    ): List<String> {
        val letters = term.filter { !it.isWhitespace() }.map { it.toString() }
        if (letters.size <= 1) return letters
        if (letters.distinctBy { it.lowercase() }.size <= 1) return letters

        val rng = Random(seed * 7919 + term.hashCode())
        val shuffled = letters.toMutableList()
        for (i in shuffled.lastIndex downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = shuffled[i]
            shuffled[i] = shuffled[j]
            shuffled[j] = tmp
        }
        if (shuffled.joinToString("").equals(letters.joinToString(""), ignoreCase = true)) {
            val pivot = shuffled.indices.firstOrNull { idx -> !shuffled[idx].equals(shuffled[0], ignoreCase = true) }
            if (pivot != null) {
                val tmp = shuffled[0]
                shuffled[0] = shuffled[pivot]
                shuffled[pivot] = tmp
            } else {
                shuffled.reverse()
            }
        }
        return shuffled
    }

    fun letterScrambleWordLengths(targetTerm: String): List<Int> =
        targetTerm
            .trim()
            .split(' ', '\t', '\n')
            .mapNotNull { part -> part.filter { !it.isWhitespace() }.length.takeIf { it > 0 } }

    fun buildPairMatchBoard(
        questions: List<MinigameQuestion>,
        seed: Int = 0,
    ): PairMatchBoard {
        val unique = questions.distinctBy { it.targetCardId }.take(5)
        val leftItems =
            unique.map { q ->
                MinigameChoice(
                    cardId = q.targetCardId,
                    term = q.targetTerm,
                    sense = q.targetSense,
                    photoUri = q.photoUri,
                )
            }
        if (leftItems.size <= 1) {
            return PairMatchBoard(leftItems = leftItems, rightItems = leftItems)
        }
        val rng = Random(seed * 104729 + leftItems.size)
        val rightItems = leftItems.toMutableList()
        for (i in rightItems.lastIndex downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = rightItems[i]
            rightItems[i] = rightItems[j]
            rightItems[j] = tmp
        }
        if (rightItems.map { it.cardId } == leftItems.map { it.cardId }) {
            val first = rightItems.removeAt(0)
            rightItems.add(first)
        }
        return PairMatchBoard(leftItems = leftItems, rightItems = rightItems)
    }

    fun buildMemoryFlipBoard(
        questions: List<MinigameQuestion>,
        seed: Int = 0,
    ): List<MemoryFlipTile> {
        val unique = questions.distinctBy { it.targetCardId }.take(4)
        val tiles =
            unique
                .flatMap { q ->
                    listOf(
                        MemoryFlipTile(
                            tileId = "${q.targetCardId}:sense",
                            cardId = q.targetCardId,
                            side = MemoryTileSide.PHOTO_SENSE,
                            term = q.targetTerm,
                            sense = q.targetSense,
                            photoUri = q.photoUri,
                        ),
                        MemoryFlipTile(
                            tileId = "${q.targetCardId}:term",
                            cardId = q.targetCardId,
                            side = MemoryTileSide.TERM,
                            term = q.targetTerm,
                            sense = q.targetSense,
                            photoUri = q.photoUri,
                        ),
                    )
                }.toMutableList()
        if (tiles.size <= 2) return tiles
        val rng = Random(seed * 65537 + unique.size)
        for (i in tiles.lastIndex downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = tiles[i]
            tiles[i] = tiles[j]
            tiles[j] = tmp
        }
        return tiles
    }

    fun arcadeBlitzMultiplier(streak: Int): Int =
        (1 + (streak.coerceAtLeast(0) / ArcadeBlitzState.STREAK_STEP_PER_MULTIPLIER))
            .coerceAtMost(ArcadeBlitzState.MAX_MULTIPLIER)

    fun stepArcadeBlitz(
        state: ArcadeBlitzState,
        cardId: String,
        correct: Boolean,
    ): ArcadeBlitzStepResult {
        if (correct) {
            val multiplier = arcadeBlitzMultiplier(state.streak)
            val points = ArcadeBlitzState.BASE_POINTS_PER_CORRECT * multiplier
            val nextStreak = state.streak + 1
            val nextState =
                state.copy(
                    score = state.score + points,
                    streak = nextStreak,
                    maxStreak = maxOf(state.maxStreak, nextStreak),
                    correctCount = state.correctCount + 1,
                    totalAnswered = state.totalAnswered + 1,
                    uniqueCorrectCardIds = state.uniqueCorrectCardIds + cardId,
                )
            return ArcadeBlitzStepResult(
                state = nextState,
                correct = true,
                multiplierApplied = multiplier,
                pointsAwarded = points,
            )
        }
        val nextState =
            state.copy(
                streak = 0,
                heartsRemaining = (state.heartsRemaining - 1).coerceAtLeast(0),
                totalAnswered = state.totalAnswered + 1,
            )
        return ArcadeBlitzStepResult(
            state = nextState,
            correct = false,
            multiplierApplied = 1,
            pointsAwarded = 0,
        )
    }

    fun formatCountdown(secondsRemaining: Int): String {
        val clamped = secondsRemaining.coerceAtLeast(0)
        val minutes = clamped / 60
        val seconds = clamped % 60
        return "$minutes:${seconds.toString().padStart(2, '0')}"
    }

    fun letterScrambleTiles(question: MinigameQuestion): List<String> =
        question.scrambledLetters.ifEmpty {
            question.targetTerm.filter { !it.isWhitespace() }.map { it.toString() }
        }

    fun letterScramblePrefixHint(
        tiles: List<String>,
        targetTerm: String,
        selectedIndices: List<Int>,
    ): List<Int> {
        val expectedChars = targetTerm.filter { !it.isWhitespace() }.map { it.toString() }
        val validPrefix = mutableListOf<Int>()
        val used = mutableSetOf<Int>()
        for (idx in selectedIndices) {
            if (validPrefix.size >= expectedChars.size) break
            if (idx !in tiles.indices || idx in used) break
            if (!tiles[idx].equals(expectedChars[validPrefix.size], ignoreCase = true)) break
            validPrefix.add(idx)
            used.add(idx)
        }
        if (validPrefix.size >= expectedChars.size) return validPrefix
        val neededChar = expectedChars[validPrefix.size]
        val nextIdx =
            tiles.indices.firstOrNull { idx ->
                idx !in used && tiles[idx].equals(neededChar, ignoreCase = true)
            }
        return if (nextIdx != null) validPrefix + nextIdx else validPrefix
    }

    fun evaluateLetterScramble(
        tiles: List<String>,
        targetTerm: String,
        selectedIndices: List<Int>,
    ): LetterScrambleEvaluation {
        val expected = targetTerm.filter { !it.isWhitespace() }
        val assembled = selectedIndices.mapNotNull { tiles.getOrNull(it) }.joinToString("")
        val isComplete = expected.isNotEmpty() && selectedIndices.size == expected.length
        val isCorrect = isComplete && assembled.equals(expected, ignoreCase = true)
        return LetterScrambleEvaluation(
            assembledAnswer = assembled,
            expectedAnswer = expected,
            isComplete = isComplete,
            isCorrect = isCorrect,
        )
    }
}

/**
 * Offline-first Minigame round generator, eligibility evaluator, and grader (EPIC-05: F-52..F-58,
 * EC-29, AC-05.1, AC-05.2). Records graded answers through unified FSRS-5 RecallSource.MINIGAME (0.7x).
 */
internal class MinigameEngine(
    private val clock: Clock,
    private val recordMinigameRecall: (cardId: String, passed: Boolean) -> CoreResult<RecallOutcome>,
) {
    private var preferences = MinigamePreferences()
    private var pointsDay: String = ""
    private var pointsToday: Int = 0

    fun currentPreferences(): MinigamePreferences = preferences

    fun updatePreferences(updated: MinigamePreferences): MinigamePreferences {
        preferences = updated
        return preferences
    }

    fun dailyPointsEarned(): Int {
        rollDayIfNeeded()
        return pointsToday
    }

    fun evaluateAvailability(
        eligibleCards: List<Card>,
        targetLanguage: TargetLanguage?,
        processingMode: ProcessingMode,
        osOfflineAsrAvailable: Boolean = true,
        remainingCloudAsks: Int? = null,
        includeObjectHunt: Boolean = true,
    ): List<MinigameAvailability> {
        val completeCount = eligibleCards.size
        val withExamplesCount = eligibleCards.count { it.example != null && it.example.target.isNotBlank() }

        val kinds =
            if (includeObjectHunt) {
                MinigameKind.entries
            } else {
                MinigameKind.entries.filter { it != MinigameKind.OBJECT_HUNT }
            }

        return kinds.map { kind ->
            if (kind in preferences.disabledKinds) {
                return@map MinigameAvailability(
                    kind = kind,
                    titleVi = kind.titleVi,
                    isAvailable = false,
                    lockReason = MinigameLockReason.DISABLED_BY_LEARNER,
                    lockMessageVi = "Bạn đang tắt minigame này trong cài đặt.",
                )
            }

            if (kind == MinigameKind.SAY_THE_WORD &&
                processingMode == ProcessingMode.OFFLINE &&
                targetLanguage != null &&
                !osOfflineAsrAvailable
            ) {
                return@map MinigameAvailability(
                    kind = kind,
                    titleVi = kind.titleVi,
                    isAvailable = false,
                    lockReason = MinigameLockReason.OFFLINE_ASR_UNAVAILABLE,
                    lockMessageVi = "Ngôn ngữ này chưa hỗ trợ nhận diện giọng nói ngoại tuyến trên máy.",
                )
            }

            if (kind == MinigameKind.OBJECT_HUNT &&
                processingMode == ProcessingMode.CLOUD &&
                remainingCloudAsks != null &&
                remainingCloudAsks <= 0
            ) {
                return@map MinigameAvailability(
                    kind = kind,
                    titleVi = kind.titleVi,
                    isAvailable = false,
                    lockReason = MinigameLockReason.CLOUD_QUOTA_EXCEEDED,
                    lockMessageVi = "Đã hết lượt AI đám mây trong ngày cho Săn đồ vật.",
                    remainingCloudAsks = 0,
                )
            }

            if (completeCount < kind.minRequiredCards) {
                return@map MinigameAvailability(
                    kind = kind,
                    titleVi = kind.titleVi,
                    isAvailable = false,
                    lockReason = MinigameLockReason.NOT_ENOUGH_COMPLETE_CARDS,
                    lockMessageVi =
                        "Cần ít nhất ${kind.minRequiredCards} thẻ đầy đủ (hiện có $completeCount). " +
                            "Bạn có thể chơi thử bằng bộ từ khởi động.",
                    canTryWithDemoCards = true,
                    remainingCloudAsks = if (kind == MinigameKind.OBJECT_HUNT) remainingCloudAsks else null,
                )
            }

            if (kind == MinigameKind.FILL_IN_THE_BLANK && withExamplesCount == 0) {
                return@map MinigameAvailability(
                    kind = kind,
                    titleVi = kind.titleVi,
                    isAvailable = false,
                    lockReason = MinigameLockReason.MISSING_EXAMPLES,
                    lockMessageVi = "Chưa có thẻ kèm câu ví dụ. Bạn có thể chơi thử bằng bộ từ khởi động.",
                    canTryWithDemoCards = true,
                )
            }

            MinigameAvailability(
                kind = kind,
                titleVi = kind.titleVi,
                isAvailable = true,
                canTryWithDemoCards = false,
                remainingCloudAsks = if (kind == MinigameKind.OBJECT_HUNT) remainingCloudAsks else null,
            )
        }
    }

    fun startRound(
        kind: MinigameKind,
        eligibleCards: List<Card>,
        maxQuestions: Int = 5,
        targetLanguage: TargetLanguage = TargetLanguage.EN,
        roundSeed: Int = 0,
    ): MinigameRound? {
        if (eligibleCards.size < kind.minRequiredCards) {
            return null
        }

        val today = LocalDateCodec.localDateString(clock)
        // Adaptive selection: prioritize due & non-mastered cards, space out mastered cards.
        val prioritized =
            eligibleCards.sortedWith(
                compareBy<Card> { it.mastery == Mastery.MASTERED }
                    .thenBy { it.dueLocalDay > today }
                    .thenBy { it.schedule.stability }
                    .thenBy { it.id },
            )

        val candidates =
            if (kind == MinigameKind.FILL_IN_THE_BLANK) {
                prioritized.filter { it.example != null && it.example.target.isNotBlank() }
            } else {
                prioritized
            }
        if (candidates.isEmpty()) return null

        val chosen = candidates.take(maxQuestions.coerceIn(1, 6))
        val starterDistractors =
            StarterCardCatalog.seedsFor(targetLanguage).mapIndexed { sIdx, seed ->
                MinigameChoice(
                    cardId = "starter-${targetLanguage.isoCode}-$sIdx",
                    term = seed.candidate.term,
                    sense = seed.candidate.sense,
                    photoUri = seed.stickerUri,
                )
            }
        val questions =
            chosen.mapIndexed { idx, target ->
                val rawPool =
                    prioritized
                        .filter {
                            it.id != target.id && !it.term.trim().equals(target.term.trim(), ignoreCase = true)
                        }.map {
                            MinigameChoice(
                                cardId = it.id,
                                term = it.term,
                                sense = it.sense.orEmpty(),
                                photoUri = it.coverPhoto?.uri,
                            )
                        } +
                        starterDistractors.filter { starter ->
                            !starter.term.trim().equals(target.term.trim(), ignoreCase = true)
                        }
                val uniquePool = rawPool.distinctBy { it.term.trim().lowercase() }
                buildQuestion(
                    kind = kind,
                    targetId = target.id,
                    targetTerm = target.term,
                    targetSense = target.sense.orEmpty(),
                    photoUri = target.coverPhoto?.uri,
                    exampleTarget = target.example?.target,
                    distractorPool = rotateList(uniquePool, idx + roundSeed),
                    seedIndex = idx + roundSeed,
                    isDemoRound = false,
                )
            }
        return MinigameRound(kind = kind, questions = questions, isDemoRound = false)
    }

    /**
     * Generates a 60-second Arcade Blitz round (`ARCADE_BLITZ`) prioritizing real saved Cards and
     * topping up with language-matched [StarterCardCatalog] cards when the learner has fewer than
     * 4 complete cards (`ADR-0014` — never pads non-English tracks with English cards).
     * Starter padding items are tagged `isDemoRound = true` so `submitAnswer` records SRS Recalls
     * ONLY for real saved cards.
     */
    fun startArcadeBlitzRound(
        eligibleCards: List<Card>,
        targetLanguage: TargetLanguage = TargetLanguage.EN,
        maxQuestions: Int = 16,
        roundSeed: Int = 0,
    ): MinigameRound {
        val today = LocalDateCodec.localDateString(clock)
        val starterSeeds = StarterCardCatalog.seedsFor(targetLanguage)
        val prioritizedReal =
            eligibleCards.sortedWith(
                compareBy<Card> { it.mastery == Mastery.MASTERED }
                    .thenBy { it.dueLocalDay > today }
                    .thenBy { it.schedule.stability }
                    .thenBy { it.id },
            )
        val realChoices =
            prioritizedReal.map { card ->
                MinigameChoice(
                    cardId = card.id,
                    term = card.term,
                    sense = card.sense.orEmpty(),
                    photoUri = card.coverPhoto?.uri,
                )
            }
        val starterChoices =
            starterSeeds.mapIndexed { idx, seed ->
                MinigameChoice(
                    cardId = "starter-${targetLanguage.isoCode}-$idx",
                    term = seed.candidate.term,
                    sense = seed.candidate.sense,
                    photoUri = seed.stickerUri,
                )
            }
        val combinedPool =
            (realChoices + starterChoices).distinctBy { it.term.trim().lowercase() }

        val targetCount = maxQuestions.coerceIn(4, 24)
        val questions = mutableListOf<MinigameQuestion>()

        // Queue real cards first, then fill remaining slots with language-matched starter cards (if < 4 real).
        var idx = 0
        for (card in rotateList(prioritizedReal, roundSeed)) {
            if (questions.size >= targetCount) break
            val distractors =
                combinedPool
                    .filter { it.cardId != card.id && !it.term.equals(card.term, ignoreCase = true) }
            questions.add(
                buildQuestion(
                    kind = MinigameKind.ARCADE_BLITZ,
                    targetId = card.id,
                    targetTerm = card.term,
                    targetSense = card.sense.orEmpty(),
                    photoUri = card.coverPhoto?.uri,
                    exampleTarget = card.example?.target,
                    distractorPool = rotateList(distractors, idx + roundSeed),
                    seedIndex = idx + roundSeed,
                    isDemoRound = false,
                ),
            )
            idx += 1
        }

        if (prioritizedReal.size < 4) {
            val realTermsLower = prioritizedReal.map { it.term.trim().lowercase() }.toSet()
            val unusedStarter =
                starterSeeds.mapIndexedNotNull { starterIdx, seed ->
                    if (seed.candidate.term
                            .trim()
                            .lowercase() in realTermsLower
                    ) {
                        null
                    } else {
                        starterIdx to seed
                    }
                }
            for ((starterIdx, seed) in rotateList(unusedStarter, roundSeed)) {
                if (questions.size >= targetCount) break
                val c = seed.candidate
                val selfId = "starter-${targetLanguage.isoCode}-$starterIdx"
                val distractors =
                    combinedPool.filter { it.cardId != selfId && !it.term.equals(c.term, ignoreCase = true) }
                questions.add(
                    buildQuestion(
                        kind = MinigameKind.ARCADE_BLITZ,
                        targetId = selfId,
                        targetTerm = c.term,
                        targetSense = c.sense,
                        photoUri = seed.stickerUri,
                        exampleTarget = c.example.target,
                        distractorPool = rotateList(distractors, idx + roundSeed),
                        seedIndex = idx + roundSeed,
                        isDemoRound = true,
                    ),
                )
                idx += 1
            }
        }

        // Top up to targetCount for rapid 60-second play while avoiding consecutive duplicate cards.
        val baseQuestions = questions.toList()
        var cycleCursor = 0
        while (questions.size < targetCount && baseQuestions.isNotEmpty()) {
            var candidate = baseQuestions[cycleCursor % baseQuestions.size]
            if (baseQuestions.size > 1 && questions.lastOrNull()?.targetCardId == candidate.targetCardId) {
                cycleCursor += 1
                candidate = baseQuestions[cycleCursor % baseQuestions.size]
            }
            questions.add(candidate.copy(choices = rotateList(candidate.choices, questions.size + roundSeed)))
            cycleCursor += 1
        }

        return MinigameRound(
            kind = MinigameKind.ARCADE_BLITZ,
            questions = questions,
            isDemoRound = prioritizedReal.isEmpty(),
        )
    }

    /**
     * EC-29: Fallback demo round using language-matched [StarterCardCatalog] cards when learner
     * has < 4 complete cards. Demo rounds never mutate FSRS-5 schedules or real saved cards.
     */
    fun startDemoRound(
        kind: MinigameKind,
        targetLanguage: TargetLanguage = TargetLanguage.EN,
        maxQuestions: Int = 4,
        roundSeed: Int = 0,
    ): MinigameRound {
        val starterSeeds = StarterCardCatalog.seedsFor(targetLanguage)
        val demoChoices =
            starterSeeds.mapIndexed { idx, seed ->
                MinigameChoice(
                    cardId = "starter-${targetLanguage.isoCode}-$idx",
                    term = seed.candidate.term,
                    sense = seed.candidate.sense,
                    photoUri = seed.stickerUri,
                )
            }
        val selectedStarterIndices =
            rotateList(starterSeeds.indices.toList(), roundSeed)
                .take(maxQuestions.coerceIn(1, demoChoices.size))
        val questions =
            selectedStarterIndices.mapIndexed { stepIdx, origIdx ->
                val seed = starterSeeds[origIdx]
                val c = seed.candidate
                val selfId = "starter-${targetLanguage.isoCode}-$origIdx"
                val distractors =
                    demoChoices
                        .filter { it.cardId != selfId }
                        .let { pool -> rotateList(pool, stepIdx + roundSeed) }
                buildQuestion(
                    kind = kind,
                    targetId = selfId,
                    targetTerm = c.term,
                    targetSense = c.sense,
                    photoUri = seed.stickerUri,
                    exampleTarget = c.example.target,
                    distractorPool = distractors,
                    seedIndex = stepIdx + roundSeed,
                    isDemoRound = true,
                )
            }
        return MinigameRound(kind = kind, questions = questions, isDemoRound = true)
    }

    fun submitAnswer(
        question: MinigameQuestion,
        correct: Boolean,
    ): MinigameAnswerOutcome {
        rollDayIfNeeded()
        var recallRecorded = false
        if (!question.isDemoRound) {
            val res = recordMinigameRecall(question.targetCardId, correct)
            recallRecorded = res is CoreResult.Success
        }

        val awarded =
            if (correct && pointsToday < MinigameRound.DAILY_POINTS_CAP) {
                val room = MinigameRound.DAILY_POINTS_CAP - pointsToday
                minOf(MinigameRound.POINTS_PER_CORRECT_ANSWER, room).also { pointsToday += it }
            } else {
                0
            }

        return MinigameAnswerOutcome(
            correct = correct,
            recallRecorded = recallRecorded,
            pointsAwarded = awarded,
            dailyPointsTotal = pointsToday,
            dailyCapReached = pointsToday >= MinigameRound.DAILY_POINTS_CAP,
        )
    }

    private fun buildQuestion(
        kind: MinigameKind,
        targetId: String,
        targetTerm: String,
        targetSense: String,
        photoUri: String?,
        exampleTarget: String?,
        distractorPool: List<MinigameChoice>,
        seedIndex: Int,
        isDemoRound: Boolean,
    ): MinigameQuestion {
        val selfChoice = MinigameChoice(targetId, targetTerm, targetSense, photoUri)
        val fourChoices =
            (listOf(selfChoice) + distractorPool.take(3))
                .let { list -> rotateList(list, seedIndex) }

        return when (kind) {
            MinigameKind.ARCADE_BLITZ,
            MinigameKind.MATCH_PHOTO_TERM,
            MinigameKind.LISTEN_AND_PICK,
            MinigameKind.MEMORY_FLIP,
            ->
                MinigameQuestion(
                    kind = kind,
                    targetCardId = targetId,
                    targetTerm = targetTerm,
                    targetSense = targetSense,
                    promptText =
                        when (kind) {
                            MinigameKind.ARCADE_BLITZ -> "Chọn nhanh từ đúng!"
                            MinigameKind.LISTEN_AND_PICK -> "Nghe phát âm và chọn đúng thẻ"
                            MinigameKind.MEMORY_FLIP -> "Lật thẻ để ghép cặp đúng"
                            else -> "Ghép từ và ảnh tương ứng"
                        },
                    photoUri = photoUri,
                    choices = fourChoices,
                    isDemoRound = isDemoRound,
                )
            MinigameKind.LETTER_SCRAMBLE ->
                MinigameQuestion(
                    kind = kind,
                    targetCardId = targetId,
                    targetTerm = targetTerm,
                    targetSense = targetSense,
                    promptText = "Xếp chữ cho nghĩa '$targetSense':",
                    photoUri = photoUri,
                    scrambledLetters = MinigameRules.scrambleTermLetters(targetTerm, seedIndex),
                    isDemoRound = isDemoRound,
                )
            MinigameKind.FILL_IN_THE_BLANK -> {
                val sentence = exampleTarget?.takeIf { it.isNotBlank() }
                val masked =
                    if (sentence != null) {
                        MinigameRules.maskTermInSentence(sentence, targetTerm, targetSense)
                    } else {
                        "____ ($targetSense)"
                    }
                MinigameQuestion(
                    kind = kind,
                    targetCardId = targetId,
                    targetTerm = targetTerm,
                    targetSense = targetSense,
                    promptText = "Chọn từ phù hợp điền vào chỗ trống:",
                    photoUri = photoUri,
                    choices = fourChoices,
                    blankSentence = masked,
                    isDemoRound = isDemoRound,
                )
            }
            MinigameKind.SAY_THE_WORD ->
                MinigameQuestion(
                    kind = kind,
                    targetCardId = targetId,
                    targetTerm = targetTerm,
                    targetSense = targetSense,
                    promptText = "Đọc to từ tương ứng với '$targetSense':",
                    photoUri = photoUri,
                    isDemoRound = isDemoRound,
                )
            MinigameKind.OBJECT_HUNT ->
                MinigameQuestion(
                    kind = kind,
                    targetCardId = targetId,
                    targetTerm = targetTerm,
                    targetSense = targetSense,
                    promptText = "Hướng camera tìm '$targetSense' ($targetTerm):",
                    photoUri = photoUri,
                    isDemoRound = isDemoRound,
                )
        }
    }

    private fun rollDayIfNeeded() {
        val today = LocalDateCodec.localDateString(clock)
        if (pointsDay != today) {
            pointsDay = today
            pointsToday = 0
        }
    }

    private fun <T> rotateList(
        items: List<T>,
        shift: Int,
    ): List<T> {
        if (items.size <= 1) return items
        val n = items.size
        val k = ((shift % n) + n) % n
        return items.drop(k) + items.take(k)
    }
}
