package com.wordway.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.contracts.Band
import com.wordway.shared.core.ArcadeScoreOutcome
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.LearningSessionSummary
import com.wordway.shared.core.PronunciationEvaluationOutcome
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigameLockReason
import com.wordway.shared.core.minigame.MinigameQuestion
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.minigame.MinigameRules
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch

private data class GameCardTheme(
    val cardBg: Color,
    val borderColor: Color,
    val lipColor: Color,
    val badgeBg: Color,
    val badgeInk: Color,
    val mascotPose: WordwayMascotPose,
)

private data class QueuedMinigameStep(
    val question: MinigameQuestion,
    val isRetry: Boolean = false,
)

private data class PendingMinigameFeedback(
    val isCorrect: Boolean,
    val pointsAwarded: Int,
    val targetTerm: String,
    val targetSense: String,
    val customHeadlineVi: String? = null,
    val customDetailVi: String? = null,
)

@Composable
fun ProgressAndPlayScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    audioRecorder: AndroidAudioRecorder,
    onImmersiveChanged: (Boolean) -> Unit = {},
    onStartReview: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val modelPacksState by core.modelPacks.state.collectAsState()
    val ttsState by ttsOrchestrator.state.collectAsState()
    val hapticsEnabled = learnerState.learner.hapticsEnabled

    var answerNonce by remember { mutableIntStateOf(0) }
    var roundKey by remember { mutableIntStateOf(0) }
    var activeRound by remember { mutableStateOf<MinigameRound?>(null) }
    var roundStartUtcMs by remember { mutableLongStateOf(0L) }

    var questionQueue by remember { mutableStateOf<List<QueuedMinigameStep>>(emptyList()) }
    var initialQuestionCount by remember { mutableIntStateOf(1) }
    var questionIndex by remember { mutableIntStateOf(0) }
    var resolvedOriginalCount by remember { mutableIntStateOf(0) }
    var roundCorrectCount by remember { mutableIntStateOf(0) }
    var retriedCardIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var streakCount by remember { mutableIntStateOf(0) }

    var boardProgressCurrent by remember { mutableIntStateOf(0) }
    var boardProgressTotal by remember { mutableIntStateOf(1) }

    var selectedChoiceId by remember { mutableStateOf<String?>(null) }
    var scrambleSelectedIndices by remember { mutableStateOf<List<Int>>(emptyList()) }
    var pendingFeedback by remember { mutableStateOf<PendingMinigameFeedback?>(null) }

    var celebrationNonce by remember { mutableIntStateOf(0) }
    var showExitConfirm by remember { mutableStateOf(false) }
    var completedSummary by remember { mutableStateOf<LearningSessionSummary?>(null) }
    var completedBadgeText by remember { mutableStateOf<String?>(null) }
    var completedKind by remember { mutableStateOf<MinigameKind?>(null) }
    var completedWasDemo by remember { mutableStateOf(false) }

    val immersive = activeRound != null || showExitConfirm || completedSummary != null
    val isBgmActive = activeRound != null && completedSummary == null
    LaunchedEffect(immersive) { onImmersiveChanged(immersive) }
    LaunchedEffect(isBgmActive) { core.setBackgroundMusicActive(isBgmActive) }
    DisposableEffect(Unit) {
        onDispose {
            core.setBackgroundMusicActive(false)
            core.setMicrophoneDucking(false)
            ttsOrchestrator.stop()
            onImmersiveChanged(false)
        }
    }

    BackHandler(enabled = activeRound != null && completedSummary == null) {
        showExitConfirm = true
    }

    fun resetPerStepInputs() {
        selectedChoiceId = null
        scrambleSelectedIndices = emptyList()
    }

    fun speakTargetTerm(term: String) {
        if (term.isBlank()) return
        val lang =
            learnerState.activeTrack?.targetLanguage?.isoCode?.let {
                LanguageCode.fromIsoCode(it)
            } ?: LanguageCode.EN
        scope.launch { ttsOrchestrator.speakText(term, lang) }
    }

    fun launchGame(
        kind: MinigameKind,
        useDemoCards: Boolean,
    ) {
        val loaded =
            when {
                kind == MinigameKind.ARCADE_BLITZ ->
                    core.cards.startArcadeBlitzRound(maxQuestions = 16)
                useDemoCards ->
                    core.cards.startDemoMinigameRound(kind)
                else ->
                    core.cards.startMinigameRound(kind)
            }
        if (loaded == null || loaded.questions.isEmpty()) return
        roundKey += 1
        activeRound = loaded
        roundStartUtcMs = core.currentUtcMs()
        questionQueue = loaded.questions.map { q -> QueuedMinigameStep(q, isRetry = false) }
        initialQuestionCount = loaded.questions.size.coerceAtLeast(1)
        questionIndex = 0
        resolvedOriginalCount = 0
        roundCorrectCount = 0
        retriedCardIds = emptySet()
        streakCount = 0
        boardProgressCurrent = 0
        boardProgressTotal =
            loaded.questions
                .distinctBy { it.targetCardId }
                .size
                .coerceAtLeast(1)
        resetPerStepInputs()
        pendingFeedback = null
        completedSummary = null
        completedBadgeText = null
        completedKind = kind
        completedWasDemo = useDemoCards
    }

    fun completeMinigameRound(
        kind: MinigameKind,
        totalQuestions: Int,
        correctCount: Int,
        elapsedSeconds: Int? = null,
        highlightBadge: String? = null,
    ) {
        ttsOrchestrator.stop()
        val resolvedElapsed =
            elapsedSeconds
                ?: if (roundStartUtcMs > 0L) {
                    ((core.currentUtcMs() - roundStartUtcMs) / 1000L).toInt().coerceAtLeast(1)
                } else {
                    1
                }
        completedBadgeText = highlightBadge
        completedSummary =
            core.cards.completeMinigameRound(
                gameTitleVi = cleanMinigameTitle(kind),
                totalQuestions = totalQuestions,
                correctCount = correctCount,
                elapsedSeconds = resolvedElapsed,
            )
    }

    fun recordQuestionAnswer(
        step: QueuedMinigameStep,
        isCorrect: Boolean,
    ) {
        if (pendingFeedback != null) return
        val q = step.question
        val pointsAwarded: Int
        if (!step.isRetry) {
            val outcome = core.cards.submitMinigameAnswer(q, isCorrect)
            pointsAwarded = outcome.pointsAwarded
            resolvedOriginalCount = (resolvedOriginalCount + 1).coerceAtMost(initialQuestionCount)
            if (isCorrect) {
                roundCorrectCount += 1
            } else if (q.targetCardId !in retriedCardIds) {
                retriedCardIds = retriedCardIds + q.targetCardId
                questionQueue = questionQueue + QueuedMinigameStep(question = q, isRetry = true)
            }
            answerNonce += 1
        } else {
            pointsAwarded = 0
        }

        val nextStreak = if (isCorrect) streakCount + 1 else 0
        streakCount = nextStreak
        if (isCorrect) {
            celebrationNonce += 1
            core.playCorrectStreakSound(nextStreak)
            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
        } else {
            core.playSoundEffect(SoundCue.WRONG_SOFT)
            WordwayAndroidHaptics.performError(view, hapticsEnabled)
        }
        pendingFeedback =
            PendingMinigameFeedback(
                isCorrect = isCorrect,
                pointsAwarded = pointsAwarded,
                targetTerm = q.targetTerm,
                targetSense = q.targetSense,
            )
    }

    fun skipQuestion(
        round: MinigameRound,
        step: QueuedMinigameStep,
    ) {
        if (pendingFeedback != null) return
        ttsOrchestrator.stop()
        streakCount = 0
        if (!step.isRetry) {
            resolvedOriginalCount = (resolvedOriginalCount + 1).coerceAtMost(initialQuestionCount)
        }
        resetPerStepInputs()
        val nextIndex = questionIndex + 1
        questionIndex = nextIndex
        if (nextIndex >= questionQueue.size) {
            completeMinigameRound(
                kind = round.kind,
                totalQuestions = initialQuestionCount,
                correctCount = roundCorrectCount,
            )
        }
    }

    val activeTargetLanguage = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
    val targetLanguageAsrReady =
        remember(
            activeTargetLanguage,
            modelPacksState.speechPackItems,
            learnerState.processingMode,
        ) {
            core.speechRecognizer.isAvailable(activeTargetLanguage.languageCode)
        }
    val availability =
        remember(
            cardsState.activeTrackId,
            cardsState.revision,
            learnerState.processingMode,
            targetLanguageAsrReady,
        ) {
            core.cards.minigameAvailability(
                osOfflineAsrAvailable = targetLanguageAsrReady,
                includeObjectHunt = false,
            )
        }
    val dailyPoints = remember(cardsState.revision, answerNonce) { core.cards.minigameDailyPoints() }
    val pronunciationCapability = cardsState.pronunciationCapability

    val currentRound = activeRound
    val activeCelebration = completedSummary

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CanvasCream)) {
        if (activeCelebration != null) {
            CompletionCelebrationScreen(
                summary = activeCelebration,
                hapticsEnabled = hapticsEnabled,
                onPlayFanfare = { core.playSoundEffect(SoundCue.LESSON_FANFARE) },
                primaryButtonText = "Tiếp tục",
                onContinue = {
                    completedSummary = null
                    completedBadgeText = null
                    activeRound = null
                    streakCount = 0
                },
                secondaryButtonText = completedKind?.let { "Chơi lại ${cleanMinigameTitle(it)}" },
                onSecondaryAction =
                    completedKind?.let { kind ->
                        { launchGame(kind = kind, useDemoCards = completedWasDemo) }
                    },
                highlightBadgeText = completedBadgeText,
            )
            return@Box
        }

        if (currentRound != null) {
            if (currentRound.kind == MinigameKind.ARCADE_BLITZ) {
                val learner = learnerState.learner
                val isAudioMuted = !learner.soundEffectsEnabled && !learner.backgroundMusicEnabled
                ArcadeBlitzPlayStage(
                    initialRound = currentRound,
                    initialBestScore = learnerState.activeTrack?.arcadeBestScore ?: 0,
                    isAudioMuted = isAudioMuted,
                    isPaused = showExitConfirm,
                    onToggleAudioMute = {
                        val nextEnabled = isAudioMuted
                        core.learner.setAudioPreferences(
                            soundEffectsEnabled = nextEnabled,
                            backgroundMusicEnabled = nextEnabled,
                            hapticsEnabled = learner.hapticsEnabled,
                        )
                    },
                    onLoadNextBatch = { core.cards.startArcadeBlitzRound(maxQuestions = 16) },
                    onStepArcadeBlitz = core.cards::stepArcadeBlitz,
                    onSpeakTerm = ::speakTargetTerm,
                    onSubmitAnswer = { q, isCorrect ->
                        core.cards.submitMinigameAnswer(q, isCorrect)
                        answerNonce += 1
                    },
                    onRecordFinalScore = { finalScore ->
                        when (core.cards.recordArcadeBlitzScore(finalScore)) {
                            is ArcadeScoreOutcome.Recorded -> Unit
                            is ArcadeScoreOutcome.Failed -> Unit
                        }
                        answerNonce += 1
                    },
                    onCelebration = { celebrationNonce += 1 },
                    onAnswerFeedback = { isCorrect, nextStreak ->
                        if (isCorrect) {
                            core.playCorrectStreakSound(nextStreak)
                            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                        } else {
                            core.playSoundEffect(SoundCue.WRONG_SOFT)
                            WordwayAndroidHaptics.performError(view, hapticsEnabled)
                        }
                    },
                    onArcadeFinished = { totalAnswered, correctCount, elapsedSeconds, finalScore, beatRecord ->
                        val badge =
                            when {
                                beatRecord -> "Kỷ lục mới: $finalScore điểm"
                                finalScore > 0 -> "Tổng điểm: $finalScore"
                                else -> null
                            }
                        completeMinigameRound(
                            kind = MinigameKind.ARCADE_BLITZ,
                            totalQuestions = totalAnswered,
                            correctCount = correctCount,
                            elapsedSeconds = elapsedSeconds,
                            highlightBadge = badge,
                        )
                    },
                    onRequestExit = { isFinished ->
                        if (isFinished) {
                            activeRound = null
                        } else {
                            showExitConfirm = true
                        }
                    },
                )
            } else {
                val currentStep = questionQueue.getOrNull(questionIndex)
                val targetLanguage = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
                val pamAvailable =
                    !currentRound.isDemoRound &&
                        (
                            pronunciationCapability == PronunciationCapability.CALIBRATED_PAM_CLOUD ||
                                pronunciationCapability == PronunciationCapability.CALIBRATED_PAM_OFFLINE
                        )
                val isBoardGame =
                    currentRound.kind == MinigameKind.MATCH_PHOTO_TERM ||
                        currentRound.kind == MinigameKind.MEMORY_FLIP

                val topCurrentStep =
                    if (isBoardGame) {
                        boardProgressCurrent
                    } else {
                        resolvedOriginalCount
                    }
                val topTotalSteps =
                    if (isBoardGame) {
                        boardProgressTotal
                    } else {
                        initialQuestionCount
                    }
                val topProgress =
                    topCurrentStep.toFloat() / topTotalSteps.coerceAtLeast(1).toFloat()

                val scrambleLetters =
                    remember(
                        roundKey,
                        questionIndex,
                        currentStep?.question?.targetCardId,
                        currentStep?.question?.scrambledLetters,
                    ) {
                        currentStep?.question?.let { MinigameRules.letterScrambleTiles(it) }.orEmpty()
                    }
                val scrambleEvaluation =
                    remember(scrambleLetters, currentStep?.question?.targetTerm, scrambleSelectedIndices) {
                        val q = currentStep?.question
                        if (q != null && currentRound.kind == MinigameKind.LETTER_SCRAMBLE) {
                            core.cards.evaluateLetterScramble(scrambleLetters, q.targetTerm, scrambleSelectedIndices)
                        } else {
                            null
                        }
                    }

                Column(modifier = Modifier.fillMaxSize()) {
                    MinigameLessonTopBar(
                        progress = topProgress,
                        currentStep = topCurrentStep,
                        totalSteps = topTotalSteps,
                        streakCount = streakCount,
                        onRequestExit = { showExitConfirm = true },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )

                    Column(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (isBoardGame) {
                            if (currentRound.kind == MinigameKind.MATCH_PHOTO_TERM) {
                                PairMatchBoardArena(
                                    round = currentRound,
                                    roundKey = roundKey,
                                    onPlayCue = { cue -> core.playSoundEffect(cue) },
                                    onPlayStreakCue = { s -> core.playCorrectStreakSound(s) },
                                    onSpeakTerm = ::speakTargetTerm,
                                    onTriggerHaptic = { success ->
                                        if (success) {
                                            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                        } else {
                                            WordwayAndroidHaptics.performError(view, hapticsEnabled)
                                        }
                                    },
                                    onRecordPairResult = { q, cleanFirstTry ->
                                        core.cards.submitMinigameAnswer(q, cleanFirstTry)
                                        if (cleanFirstTry) {
                                            celebrationNonce += 1
                                        }
                                        answerNonce += 1
                                    },
                                    onProgressChanged = { matched, total, nextStreak ->
                                        boardProgressCurrent = matched
                                        boardProgressTotal = total.coerceAtLeast(1)
                                        streakCount = nextStreak
                                    },
                                    onBoardCompleted = { totalPairs, cleanFirstTryCount ->
                                        initialQuestionCount = totalPairs.coerceAtLeast(1)
                                        roundCorrectCount = cleanFirstTryCount
                                        pendingFeedback =
                                            PendingMinigameFeedback(
                                                isCorrect = true,
                                                pointsAwarded = 0,
                                                targetTerm = "",
                                                targetSense = "",
                                                customHeadlineVi = "Xuất sắc! Hoàn thành bảng ghép!",
                                                customDetailVi =
                                                    "Ghép đúng $cleanFirstTryCount/$totalPairs cặp ngay lần đầu.",
                                            )
                                    },
                                )
                            } else {
                                MemoryFlipBoardArena(
                                    round = currentRound,
                                    roundKey = roundKey,
                                    onPlayCue = { cue -> core.playSoundEffect(cue) },
                                    onPlayStreakCue = { s -> core.playCorrectStreakSound(s) },
                                    onSpeakTerm = ::speakTargetTerm,
                                    onTriggerHaptic = { success ->
                                        if (success) {
                                            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                        } else {
                                            WordwayAndroidHaptics.performError(view, hapticsEnabled)
                                        }
                                    },
                                    onRecordPairResult = { q, cleanFirstTry ->
                                        core.cards.submitMinigameAnswer(q, cleanFirstTry)
                                        if (cleanFirstTry) {
                                            celebrationNonce += 1
                                        }
                                        answerNonce += 1
                                    },
                                    onProgressChanged = { matched, total, nextStreak ->
                                        boardProgressCurrent = matched
                                        boardProgressTotal = total.coerceAtLeast(1)
                                        streakCount = nextStreak
                                    },
                                    onBoardCompleted = { totalPairs, cleanFirstTryCount ->
                                        initialQuestionCount = totalPairs.coerceAtLeast(1)
                                        roundCorrectCount = cleanFirstTryCount
                                        pendingFeedback =
                                            PendingMinigameFeedback(
                                                isCorrect = true,
                                                pointsAwarded = 0,
                                                targetTerm = "",
                                                targetSense = "",
                                                customHeadlineVi = "Tuyệt vời! Đã lật hết thẻ!",
                                                customDetailVi =
                                                    "Ghi nhớ chính xác $cleanFirstTryCount/$totalPairs cặp ngay lần đầu.",
                                            )
                                    },
                                )
                            }
                        } else if (currentStep != null) {
                            val q = currentStep.question
                            val isSpeaking =
                                isTtsUtteranceActive(
                                    ttsState = ttsState,
                                    text = q.targetTerm,
                                    language = targetLanguage.languageCode,
                                )
                            when (currentRound.kind) {
                                MinigameKind.LISTEN_AND_PICK ->
                                    ListenAndPickArena(
                                        question = q,
                                        roundKey = roundKey,
                                        questionStepKey = questionIndex,
                                        isRetry = currentStep.isRetry,
                                        isQuestionLocked = pendingFeedback != null,
                                        selectedChoiceId = selectedChoiceId,
                                        onSelectChoice = { id ->
                                            selectedChoiceId = id
                                            core.playSoundEffect(SoundCue.TAP)
                                        },
                                        isSpeaking = isSpeaking,
                                        onSpeak = { speakTargetTerm(q.targetTerm) },
                                    )
                                MinigameKind.LETTER_SCRAMBLE ->
                                    if (scrambleEvaluation != null) {
                                        LetterScrambleArena(
                                            question = q,
                                            letters = scrambleLetters,
                                            selectedIndices = scrambleSelectedIndices,
                                            evaluation = scrambleEvaluation,
                                            isRetry = currentStep.isRetry,
                                            isQuestionLocked = pendingFeedback != null,
                                            isSpeaking = isSpeaking,
                                            onSelectedIndicesChange = { next ->
                                                scrambleSelectedIndices = next
                                                core.playSoundEffect(SoundCue.TAP)
                                            },
                                            onPrefixHint = core.cards::letterScramblePrefixHint,
                                            onSpeak = { speakTargetTerm(q.targetTerm) },
                                        )
                                    }
                                MinigameKind.FILL_IN_THE_BLANK ->
                                    FillInTheBlankArena(
                                        question = q,
                                        isRetry = currentStep.isRetry,
                                        isQuestionLocked = pendingFeedback != null,
                                        selectedChoiceId = selectedChoiceId,
                                        onSelectChoice = { id ->
                                            selectedChoiceId = id
                                            core.playSoundEffect(SoundCue.TAP)
                                            q.choices
                                                .firstOrNull { it.cardId == id }
                                                ?.let { speakTargetTerm(it.term) }
                                        },
                                        isSpeaking = isSpeaking,
                                        onSpeak = { speakTargetTerm(q.targetTerm) },
                                    )
                                MinigameKind.SAY_THE_WORD ->
                                    SayTheWordArena(
                                        question = q,
                                        roundKey = roundKey,
                                        questionStepKey = questionIndex,
                                        isRetry = currentStep.isRetry,
                                        targetLanguage = targetLanguage,
                                        pamAvailable = pamAvailable,
                                        isQuestionLocked = pendingFeedback != null,
                                        isSpeaking = isSpeaking,
                                        audioRecorder = audioRecorder,
                                        speechRecognizer = core.speechRecognizer,
                                        onOpenSettings = onOpenSettings,
                                        onMicrophoneActiveChanged = { active -> core.setMicrophoneDucking(active) },
                                        onEvaluatePronunciation = { evalQ, audioUri ->
                                            when (
                                                val res =
                                                    core.cards.evaluateCardPronunciation(
                                                        cardId = evalQ.targetCardId,
                                                        audioUri = audioUri,
                                                    )
                                            ) {
                                                is PronunciationEvaluationOutcome.Evaluated ->
                                                    when (val fb = res.feedback) {
                                                        is PronunciationFeedback.BandEvaluated ->
                                                            if (fb.band == Band.GOOD || fb.band == Band.CLOSE) {
                                                                SayWordEvalOutcome.Passed("Phát âm ${fb.bandLabelVi}!")
                                                            } else {
                                                                SayWordEvalOutcome.Retry(
                                                                    "Kết quả: ${fb.bandLabelVi}. Hãy nghe mẫu rồi đọc lại nhé!",
                                                                )
                                                            }
                                                        is PronunciationFeedback.WrongWordSpoken ->
                                                            SayWordEvalOutcome.Retry(fb.messageVi)
                                                        is PronunciationFeedback.AudioQualityRejected ->
                                                            SayWordEvalOutcome.Retry(fb.messageVi)
                                                        is PronunciationFeedback.OfflinePamUnavailable,
                                                        is PronunciationFeedback.LanguageNotCalibrated,
                                                        is PronunciationFeedback.OutOfLexicon,
                                                        -> SayWordEvalOutcome.FallbackToAsr
                                                    }
                                                is PronunciationEvaluationOutcome.Failed ->
                                                    SayWordEvalOutcome.Retry(res.messageVi)
                                            }
                                        },
                                        onSpeak = { speakTargetTerm(q.targetTerm) },
                                        onAnswer = { answeredQ, passed ->
                                            if (currentStep.question.targetCardId == answeredQ.targetCardId) {
                                                recordQuestionAnswer(currentStep, passed)
                                            }
                                        },
                                    )
                                else -> Unit
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    // Bottom zone: either sticky Duolingo feedback tray OR Check/Skip dock
                    if (pendingFeedback != null) {
                        AnimatedVisibility(
                            visible = true,
                            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                        ) {
                            val fb = pendingFeedback
                            if (fb != null) {
                                MinigameStickyFeedbackTray(
                                    feedback = fb,
                                    onSpeakTerm =
                                        fb.targetTerm.takeIf { it.isNotBlank() }?.let { term ->
                                            { speakTargetTerm(term) }
                                        },
                                    onContinue = {
                                        core.playSoundEffect(SoundCue.TAP)
                                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                                        pendingFeedback = null
                                        if (isBoardGame) {
                                            completeMinigameRound(
                                                kind = currentRound.kind,
                                                totalQuestions = initialQuestionCount,
                                                correctCount = roundCorrectCount,
                                            )
                                        } else {
                                            resetPerStepInputs()
                                            val nextIndex = questionIndex + 1
                                            questionIndex = nextIndex
                                            if (nextIndex >= questionQueue.size) {
                                                completeMinigameRound(
                                                    kind = currentRound.kind,
                                                    totalQuestions = initialQuestionCount,
                                                    correctCount = roundCorrectCount,
                                                )
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    } else if (!isBoardGame && currentStep != null) {
                        when (currentRound.kind) {
                            MinigameKind.LISTEN_AND_PICK, MinigameKind.FILL_IN_THE_BLANK -> {
                                val skipText =
                                    if (currentRound.kind == MinigameKind.LISTEN_AND_PICK) {
                                        "Không thể nghe lúc này"
                                    } else {
                                        "Bỏ qua"
                                    }
                                MinigameBottomCheckDock(
                                    canCheck = selectedChoiceId != null,
                                    isQuestionLocked = false,
                                    skipLabel = skipText,
                                    onSkip = { skipQuestion(currentRound, currentStep) },
                                    onCheck = {
                                        val picked = selectedChoiceId ?: return@MinigameBottomCheckDock
                                        recordQuestionAnswer(
                                            step = currentStep,
                                            isCorrect = picked == currentStep.question.targetCardId,
                                        )
                                    },
                                )
                            }
                            MinigameKind.LETTER_SCRAMBLE ->
                                MinigameBottomCheckDock(
                                    canCheck = scrambleEvaluation?.isComplete == true,
                                    isQuestionLocked = false,
                                    skipLabel = "Bỏ qua",
                                    onSkip = { skipQuestion(currentRound, currentStep) },
                                    onCheck = {
                                        val eval = scrambleEvaluation ?: return@MinigameBottomCheckDock
                                        recordQuestionAnswer(step = currentStep, isCorrect = eval.isCorrect)
                                    },
                                )
                            MinigameKind.SAY_THE_WORD ->
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayGhostButton(
                                        text = "Không thể nói lúc này",
                                        onClick = { skipQuestion(currentRound, currentStep) },
                                    )
                                }
                            else -> Spacer(Modifier.height(10.dp))
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item {
                    ReviewSessionHeroCard(
                        dueCount = cardsState.dueReviewCount,
                        savedCount = cardsState.savedCardCount,
                        onStartReview = onStartReview,
                    )
                }

                item {
                    ArcadeBlitzHeroCard(
                        bestScore = learnerState.activeTrack?.arcadeBestScore ?: 0,
                        onStartArcade = {
                            launchGame(kind = MinigameKind.ARCADE_BLITZ, useDemoCards = false)
                        },
                    )
                }

                val classicGames = availability.filter { it.kind != MinigameKind.ARCADE_BLITZ }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Trò chơi ôn từ (${classicGames.size})",
                            style = WordwayDesign.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        WordwayPillTag(
                            text = "$dailyPoints/${MinigameRound.DAILY_POINTS_CAP} XP",
                            icon = WordwayIconGlyph.STAR,
                            background = WordwayColors.SunGoldSoft,
                            contentColor = WordwayColors.InkWarmBrown,
                            borderColor = WordwayColors.SunGold,
                            tabularNums = true,
                        )
                    }
                }

                val classicRows = classicGames.chunked(2)
                items(classicRows, key = { row -> row.joinToString(":") { it.kind.name } }) { rowEntries ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowEntries.forEach { entry ->
                            val theme = gameCardTheme(entry.kind)
                            val actionIsSettings =
                                !entry.isAvailable &&
                                    entry.lockReason == MinigameLockReason.OFFLINE_ASR_UNAVAILABLE
                            val canOpen =
                                entry.isAvailable || entry.canTryWithDemoCards || actionIsSettings
                            val badgeText: String?
                            val badgeBg: Color
                            val badgeInk: Color
                            when {
                                actionIsSettings -> {
                                    badgeText = "Tải gói nghe nói"
                                    badgeBg = WordwayColors.AccentBlueSoft
                                    badgeInk = WordwayColors.AccentBlueInk
                                }
                                !entry.isAvailable && entry.canTryWithDemoCards -> {
                                    badgeText = "Chơi thử"
                                    badgeBg = WordwayColors.SunGoldSoft
                                    badgeInk = WordwayColors.InkWarmBrown
                                }
                                !entry.isAvailable -> {
                                    badgeText = "Cần thêm thẻ"
                                    badgeBg = WordwayColors.SurfaceMuted
                                    badgeInk = WordwayColors.InkTertiary
                                }
                                else -> {
                                    badgeText = "Sẵn sàng"
                                    badgeBg = theme.cardBg
                                    badgeInk = theme.badgeInk
                                }
                            }

                            WordwayCard(
                                cornerRadius = 20.dp,
                                containerColor = WordwayColors.SurfaceElevated,
                                borderColor = theme.borderColor,
                                lipColor = theme.lipColor,
                                contentPadding = PaddingValues(14.dp),
                                showBottomLip = true,
                                lipDepth = 4.dp,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .height(178.dp)
                                        .then(
                                            if (canOpen) {
                                                Modifier.clickable {
                                                    if (actionIsSettings) {
                                                        onOpenSettings()
                                                    } else {
                                                        launchGame(
                                                            kind = entry.kind,
                                                            useDemoCards = !entry.isAvailable,
                                                        )
                                                    }
                                                }
                                            } else {
                                                Modifier.alpha(0.68f)
                                            },
                                        ),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(58.dp)
                                                .clip(CircleShape)
                                                .background(theme.cardBg),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        WordwayMascotView(
                                            pose = theme.mascotPose,
                                            height = 50.dp,
                                            animated = false,
                                            showShadow = false,
                                        )
                                    }

                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        WordwayText(
                                            text = cleanMinigameTitle(entry.kind),
                                            style = WordwayDesign.typography.titleSmall,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = WordwayColors.InkPrimary,
                                            textAlign = TextAlign.Center,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        WordwayText(
                                            text = WordwayDisplayLabels.minigameSubtitleVi(entry.kind),
                                            style = WordwayDesign.typography.labelNav,
                                            color = WordwayColors.InkSecondary,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    if (badgeText != null) {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(badgeBg)
                                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                                        ) {
                                            WordwayText(
                                                text = badgeText,
                                                style = WordwayDesign.typography.labelNav,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = badgeInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (rowEntries.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        WordwayCelebrationBurst(triggerKey = celebrationNonce)
    }

    if (showExitConfirm && currentRound != null) {
        WordwayDialog(
            title = "Thoát ván chơi?",
            onDismissRequest = { showExitConfirm = false },
            confirmText = "Thoát ván",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = {
                showExitConfirm = false
                ttsOrchestrator.stop()
                activeRound = null
                pendingFeedback = null
                streakCount = 0
                resetPerStepInputs()
            },
            dismissText = "Chơi tiếp",
            badgePose = WordwayMascotPose.WAVE_BYE,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            WordwayText(
                text = "Tiến độ các câu đã làm vẫn được lưu.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun ReviewSessionHeroCard(
    dueCount: Int,
    savedCount: Int,
    onStartReview: () -> Unit,
) {
    val hasDue = dueCount > 0
    val cardBg = if (hasDue) WordwayColors.ActionGreenSoft else WordwayColors.SurfaceElevated
    val borderColor =
        if (hasDue) {
            WordwayColors.ActionGreenPrimary.copy(alpha = 0.55f)
        } else {
            WordwayColors.BorderCrisp
        }
    val lipColor = if (hasDue) WordwayColors.BlobSage else WordwayColors.LipNeutral

    WordwayCard(
        cornerRadius = 22.dp,
        containerColor = cardBg,
        borderColor = borderColor,
        lipColor = lipColor,
        contentPadding = PaddingValues(18.dp),
        showBottomLip = true,
        lipDepth = 4.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayPillTag(
                text = if (hasDue) "$dueCount thẻ đến hạn" else "Đã ôn xong hôm nay",
                icon = if (hasDue) WordwayIconGlyph.CLOCK else WordwayIconGlyph.CHECK,
                background = WordwayColors.SurfaceElevated,
                contentColor = if (hasDue) WordwayColors.PamGoodInk else WordwayColors.InkSecondary,
                borderColor =
                    if (hasDue) {
                        WordwayColors.ActionGreenPrimary.copy(alpha = 0.35f)
                    } else {
                        WordwayColors.BorderCrisp
                    },
                tabularNums = true,
            )
            WordwayPillTag(
                text = "$savedCount thẻ",
                icon = WordwayIconGlyph.LIBRARY,
                background = WordwayColors.SurfaceElevated,
                contentColor = WordwayColors.InkWarmBrown,
                borderColor = WordwayColors.BorderTonal,
                tabularNums = true,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.BOOK,
                height = 72.dp,
                animated = hasDue,
                showShadow = false,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                WordwayText(
                    text = "Ôn tập thẻ nhớ",
                    style = WordwayDesign.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                )
                WordwayText(
                    text =
                        if (hasDue) {
                            "Ôn lại các từ sắp quên để ghi nhớ dài lâu."
                        } else {
                            "Lật nhanh bộ thẻ hoặc mở luyện tập tự do."
                        },
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }

        Spacer(Modifier.height(4.dp))
        WordwayPrimaryButton(
            text = if (hasDue) "Bắt đầu ôn tập ($dueCount)" else "Ôn tập tự do",
            icon = WordwayIconGlyph.REFRESH,
            onClick = onStartReview,
            tone = if (hasDue) WordwayButtonTone.SUCCESS else WordwayButtonTone.TANGERINE,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun gameCardTheme(kind: MinigameKind): GameCardTheme =
    when (kind) {
        MinigameKind.ARCADE_BLITZ ->
            GameCardTheme(
                cardBg = WordwayColors.HeroPeachBg,
                borderColor = WordwayColors.ActionOrangePrimary,
                lipColor = WordwayColors.BrandTangerineLip,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionOrangePrimary,
                mascotPose = WordwayMascotPose.ARCADE,
            )
        MinigameKind.MATCH_PHOTO_TERM ->
            GameCardTheme(
                cardBg = WordwayColors.HeroPeachBg,
                borderColor = WordwayColors.BorderTonal,
                lipColor = WordwayColors.BlobPeach,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionOrangePrimary,
                mascotPose = WordwayMascotPose.CARDS,
            )
        MinigameKind.LISTEN_AND_PICK ->
            GameCardTheme(
                cardBg = WordwayColors.ActionGreenSoft,
                borderColor = WordwayColors.MeadowMid.copy(alpha = 0.6f),
                lipColor = WordwayColors.BlobSage,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionGreenPrimary,
                mascotPose = WordwayMascotPose.HEADPHONES,
            )
        MinigameKind.SAY_THE_WORD ->
            GameCardTheme(
                cardBg = WordwayColors.AccentBlueSoft,
                borderColor = WordwayColors.AccentBlueInk.copy(alpha = 0.35f),
                lipColor = Color(0xFFD5E5FF),
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.AccentBlueInk,
                mascotPose = WordwayMascotPose.MIC,
            )
        MinigameKind.MEMORY_FLIP ->
            GameCardTheme(
                cardBg = WordwayColors.SunGoldSoft,
                borderColor = WordwayColors.SunGold.copy(alpha = 0.65f),
                lipColor = WordwayColors.BlobButter,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionOrangeInk,
                mascotPose = WordwayMascotPose.THINKING,
            )
        MinigameKind.LETTER_SCRAMBLE ->
            GameCardTheme(
                cardBg = WordwayColors.LavenderSoft,
                borderColor = WordwayColors.LavenderInk.copy(alpha = 0.32f),
                lipColor = Color(0xFFE0D7FF),
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.LavenderInk,
                mascotPose = WordwayMascotPose.BOOK,
            )
        MinigameKind.FILL_IN_THE_BLANK ->
            GameCardTheme(
                cardBg = Color(0xFFF1F8E9),
                borderColor = WordwayColors.MeadowMid.copy(alpha = 0.55f),
                lipColor = WordwayColors.BlobSage,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.PamGoodInk,
                mascotPose = WordwayMascotPose.EXPLORE,
            )
        MinigameKind.OBJECT_HUNT ->
            GameCardTheme(
                cardBg = Color(0xFFFFF0E8),
                borderColor = WordwayColors.BorderTonal,
                lipColor = WordwayColors.BlobPeach,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionOrangePrimary,
                mascotPose = WordwayMascotPose.CAMERA,
            )
    }

private fun cleanMinigameTitle(kind: MinigameKind): String =
    when (kind) {
        MinigameKind.ARCADE_BLITZ -> "Phản xạ 60s"
        MinigameKind.MATCH_PHOTO_TERM -> "Ghép ảnh và từ"
        MinigameKind.LISTEN_AND_PICK -> "Nghe và chọn ảnh"
        MinigameKind.SAY_THE_WORD -> "Nói đúng từ"
        MinigameKind.MEMORY_FLIP -> "Lật thẻ trí nhớ"
        MinigameKind.LETTER_SCRAMBLE -> "Xếp chữ"
        MinigameKind.FILL_IN_THE_BLANK -> "Điền vào chỗ trống"
        MinigameKind.OBJECT_HUNT -> "Săn đồ vật quanh bạn"
    }

@Composable
private fun MinigameStickyFeedbackTray(
    feedback: PendingMinigameFeedback,
    onSpeakTerm: (() -> Unit)?,
    onContinue: () -> Unit,
) {
    val trayBg = if (feedback.isCorrect) WordwayColors.ActionGreenSoft else WordwayColors.DangerSoft
    val topBorder =
        if (feedback.isCorrect) {
            WordwayColors.ActionGreenPrimary.copy(alpha = 0.35f)
        } else {
            WordwayColors.DangerPrimary.copy(alpha = 0.35f)
        }
    val headlineInk = if (feedback.isCorrect) WordwayColors.PamGoodInk else WordwayColors.DangerInk
    val badgeBg = if (feedback.isCorrect) WordwayColors.ActionGreenPrimary else WordwayColors.DangerPrimary
    val headlineText =
        feedback.customHeadlineVi
            ?: if (feedback.isCorrect) "Đúng rồi!" else "Chưa chính xác"

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(trayBg),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(topBorder),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(badgeBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = if (feedback.isCorrect) WordwayIconGlyph.CHECK else WordwayIconGlyph.CLOSE,
                            tint = WordwayColors.InkOnDark,
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.6.dp,
                        )
                    }
                    WordwayText(
                        text = headlineText,
                        style = WordwayDesign.typography.headlineSmall,
                        color = headlineInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (feedback.isCorrect && feedback.pointsAwarded > 0) {
                        WordwayPillTag(
                            text = "+${feedback.pointsAwarded} XP",
                            icon = WordwayIconGlyph.STAR,
                            background = WordwayColors.SurfaceElevated,
                            contentColor = WordwayColors.PamGoodInk,
                            borderColor = WordwayColors.ActionGreenPrimary.copy(alpha = 0.30f),
                            tabularNums = true,
                        )
                    }
                    if (onSpeakTerm != null) {
                        WordwayIconButton(
                            glyph = WordwayIconGlyph.SPEAKER,
                            size = 38.dp,
                            cornerRadius = 12.dp,
                            faceColor = WordwayColors.SurfaceElevated,
                            borderColor = topBorder,
                            lipColor = topBorder,
                            tint = headlineInk,
                            contentDescription = "Nghe lại đáp án",
                            onClick = onSpeakTerm,
                        )
                    }
                }
            }

            val detail =
                feedback.customDetailVi
                    ?: if (feedback.isCorrect) {
                        feedback.targetTerm.takeIf { it.isNotBlank() }?.let { term ->
                            if (feedback.targetSense.isNotBlank()) {
                                "$term — ${feedback.targetSense}"
                            } else {
                                term
                            }
                        }
                    } else {
                        "Đáp án đúng: ${feedback.targetTerm} (${feedback.targetSense})"
                    }
            if (!detail.isNullOrBlank()) {
                WordwayText(
                    text = detail,
                    style = WordwayDesign.typography.titleSmall,
                    color = if (feedback.isCorrect) WordwayColors.PamGoodInk else WordwayColors.InkPrimary,
                )
            }

            WordwayPrimaryButton(
                text = "Tiếp tục",
                icon = WordwayIconGlyph.FORWARD,
                tone = if (feedback.isCorrect) WordwayButtonTone.SUCCESS else WordwayButtonTone.DANGER,
                modifier = Modifier.fillMaxWidth(),
                onClick = onContinue,
            )
        }
    }
}
