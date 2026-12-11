package com.wordway.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.shared.core.minigame.ArcadeBlitzState
import com.wordway.shared.core.minigame.ArcadeBlitzStepResult
import com.wordway.shared.core.minigame.MinigameQuestion
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.minigame.MinigameRules
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pinned hero card at the top of the Play tab launching the 60-second Arcade Blitz minigame.
 */
@Composable
fun ArcadeBlitzHeroCard(
    bestScore: Int,
    onStartArcade: () -> Unit,
) {
    WordwayCard(
        cornerRadius = 22.dp,
        containerColor = WordwayColors.HeroPeachBg,
        borderColor = WordwayColors.ActionOrangePrimary.copy(alpha = 0.55f),
        lipColor = WordwayColors.BrandTangerineLip,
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
                text = "60s · 3 tim",
                icon = WordwayIconGlyph.HEART,
                background = WordwayColors.DangerSoft,
                contentColor = WordwayColors.DangerInk,
                borderColor = WordwayColors.DangerPrimary.copy(alpha = 0.28f),
                tabularNums = true,
            )
            WordwayPillTag(
                text = "Kỷ lục: $bestScore",
                icon = WordwayIconGlyph.STAR,
                background = WordwayColors.SunGoldSoft,
                contentColor = WordwayColors.InkWarmBrown,
                borderColor = WordwayColors.SunGold,
                tabularNums = true,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.ARCADE,
                height = 76.dp,
                animated = true,
                showShadow = false,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                WordwayText(
                    text = "Phản xạ 60s",
                    style = WordwayDesign.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                )
                WordwayText(
                    text = "Chọn nhanh từ đúng trong 60 giây.",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        WordwayPrimaryButton(
            text = "Bắt đầu Phản xạ 60s",
            icon = WordwayIconGlyph.GAMEPAD,
            onClick = onStartArcade,
            tone = WordwayButtonTone.BURNT_ORANGE,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Immersive 60-second Arcade Blitz gameplay stage:
 * - Top HUD: close `✕`, live `0:59` countdown, 3 heart lives, sound toggle, and countdown bar.
 * - Scoreboard: Live score, floating step bonus, multiplier streak pill, and personal best.
 * - Center spotlight: Real object photo + sense, or crisp sense card (never ugly placeholder monograms).
 * - 2x2 tactile Duolingo answer grid with clear 380ms/780ms feedback cadence.
 */
@Composable
fun ArcadeBlitzPlayStage(
    initialRound: MinigameRound,
    initialBestScore: Int,
    isAudioMuted: Boolean,
    isPaused: Boolean = false,
    onToggleAudioMute: () -> Unit,
    onLoadNextBatch: () -> MinigameRound,
    onStepArcadeBlitz: (ArcadeBlitzState, String, Boolean) -> ArcadeBlitzStepResult,
    onSpeakTerm: (String) -> Unit,
    onSubmitAnswer: (MinigameQuestion, Boolean) -> Unit,
    onRecordFinalScore: (Int) -> Unit,
    onCelebration: () -> Unit,
    onAnswerFeedback: (isCorrect: Boolean, nextStreak: Int) -> Unit = { _, _ -> },
    onArcadeFinished: (
        totalAnswered: Int,
        correctCount: Int,
        elapsedSeconds: Int,
        finalScore: Int,
        beatRecord: Boolean,
    ) -> Unit = { _, _, _, _, _ -> },
    onRequestExit: (isFinished: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var round by remember(initialRound) { mutableStateOf(initialRound) }
    var questionIndex by remember(initialRound) { mutableIntStateOf(0) }
    var remainingSeconds by remember(initialRound) { mutableIntStateOf(ArcadeBlitzState.DEFAULT_DURATION_SECONDS) }
    var blitzState by remember(initialRound) { mutableStateOf(ArcadeBlitzState()) }
    var selectedChoiceId by remember { mutableStateOf<String?>(null) }
    var lastPointsDelta by remember { mutableIntStateOf(0) }
    var isLocked by remember { mutableStateOf(false) }
    var hasRecordedFinal by remember(initialRound) { mutableStateOf(false) }
    var advanceJob by remember { mutableStateOf<Job?>(null) }

    val isFinished = remainingSeconds <= 0 || blitzState.isGameOver
    val currentQuestion = round.questions.getOrNull(questionIndex)
    val multiplier = blitzState.currentMultiplier
    val liveBest = maxOf(initialBestScore, blitzState.score)

    DisposableEffect(Unit) {
        onDispose {
            advanceJob?.cancel()
            advanceJob = null
        }
    }

    // 1-second live countdown paused cleanly while exit confirm dialog is visible
    LaunchedEffect(isFinished, isPaused) {
        while (!isFinished && !isPaused && remainingSeconds > 0 && !blitzState.isGameOver) {
            delay(1000L)
            if (!isPaused && remainingSeconds > 0 && !blitzState.isGameOver) {
                remainingSeconds -= 1
            }
        }
    }

    // Persist score and notify celebration screen once as soon as countdown or hearts finish
    LaunchedEffect(isFinished) {
        if (isFinished) {
            advanceJob?.cancel()
            advanceJob = null
            selectedChoiceId = null
            isLocked = false
            if (!hasRecordedFinal) {
                hasRecordedFinal = true
                onRecordFinalScore(blitzState.score)
                val elapsed = (ArcadeBlitzState.DEFAULT_DURATION_SECONDS - remainingSeconds).coerceAtLeast(1)
                val beatRecord = blitzState.score > initialBestScore && blitzState.score > 0
                onArcadeFinished(
                    blitzState.totalAnswered,
                    blitzState.correctCount,
                    elapsed,
                    blitzState.score,
                    beatRecord,
                )
            }
        }
    }

    fun handleChoiceTap(
        question: MinigameQuestion,
        choiceCardId: String,
    ) {
        if (isLocked || isFinished || isPaused) return
        isLocked = true
        selectedChoiceId = choiceCardId
        val isCorrect = choiceCardId == question.targetCardId
        onSubmitAnswer(question, isCorrect)

        val stepResult = onStepArcadeBlitz(blitzState, question.targetCardId, isCorrect)
        blitzState = stepResult.state
        lastPointsDelta = stepResult.pointsAwarded
        onAnswerFeedback(isCorrect, blitzState.streak)
        if (isCorrect) {
            onCelebration()
            if (!isAudioMuted) {
                onSpeakTerm(question.targetTerm)
            }
        }

        val feedbackPauseMs = if (isCorrect) 380L else 780L
        advanceJob?.cancel()
        advanceJob =
            scope.launch {
                delay(feedbackPauseMs)
                selectedChoiceId = null
                lastPointsDelta = 0
                isLocked = false
                if (!blitzState.isGameOver && remainingSeconds > 0) {
                    if (questionIndex + 1 < round.questions.size) {
                        questionIndex += 1
                    } else {
                        round = onLoadNextBatch()
                        questionIndex = 0
                    }
                }
            }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Arcade Top HUD: Exit | Countdown Pill | 3 Hearts | Audio Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayIconButton(
                glyph = WordwayIconGlyph.CLOSE,
                onClick = { onRequestExit(isFinished) },
                size = 42.dp,
                cornerRadius = 21.dp,
                faceColor = WordwayColors.SurfaceTonal,
                borderColor = WordwayColors.BorderTonal,
                lipColor = WordwayColors.BlobPeach,
                contentDescription = "Thoát",
            )

            val urgent = remainingSeconds <= 10 && !isFinished
            val formattedClock = MinigameRules.formatCountdown(remainingSeconds)
            Box(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (urgent) WordwayColors.DangerSoft else WordwayColors.SurfaceElevated)
                        .border(
                            2.dp,
                            if (urgent) WordwayColors.DangerPrimary else WordwayColors.ActionOrangePrimary,
                            RoundedCornerShape(20.dp),
                        ).padding(horizontal = 16.dp, vertical = 7.dp),
            ) {
                WordwayText(
                    text = formattedClock,
                    style =
                        WordwayDesign.typography.titleLarge.copy(
                            fontFeatureSettings = "tnum",
                            fontSize = 20.sp,
                        ),
                    fontWeight = FontWeight.ExtraBold,
                    color = if (urgent) WordwayColors.DangerInk else WordwayColors.InkPrimary,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(ArcadeBlitzState.DEFAULT_HEARTS) { idx ->
                    val alive = idx < blitzState.heartsRemaining
                    WordwayIcon(
                        glyph = WordwayIconGlyph.HEART,
                        tint = if (alive) WordwayColors.DangerInk else WordwayColors.BorderCrisp,
                        modifier = Modifier.size(22.dp),
                        filled = alive,
                        strokeWidth = 2.4.dp,
                    )
                }
            }

            WordwayIconButton(
                glyph = WordwayIconGlyph.SPEAKER,
                onClick = onToggleAudioMute,
                size = 42.dp,
                cornerRadius = 21.dp,
                faceColor = if (isAudioMuted) WordwayColors.SurfaceMuted else WordwayColors.ActionGreenSoft,
                borderColor = if (isAudioMuted) WordwayColors.BorderCrisp else WordwayColors.ActionGreenPrimary,
                lipColor = if (isAudioMuted) WordwayColors.LipNeutral else WordwayColors.BlobSage,
                tint = if (isAudioMuted) WordwayColors.InkTertiary else WordwayColors.PamGoodInk,
                contentDescription = if (isAudioMuted) "Bật âm thanh" else "Tắt âm thanh",
            )
        }

        // Countdown timer bar
        val timerProgress =
            remainingSeconds.toFloat() / ArcadeBlitzState.DEFAULT_DURATION_SECONDS.toFloat()
        WordwayProgressBar(
            progress = timerProgress,
            fillColor =
                if (remainingSeconds <= 10) {
                    WordwayColors.DangerPrimary
                } else {
                    WordwayColors.BrandTangerine
                },
            height = 9.dp,
        )

        // 2. Score & Multiplier Streak Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayText(
                    text = "Điểm ${blitzState.score}",
                    style = WordwayDesign.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.ExtraBold,
                    color = WordwayColors.ActionOrangePrimary,
                )
                AnimatedVisibility(
                    visible = isLocked && lastPointsDelta > 0,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    WordwayPillTag(
                        text = "+$lastPointsDelta",
                        background = WordwayColors.ActionGreenSoft,
                        contentColor = WordwayColors.PamGoodInk,
                        borderColor = WordwayColors.ActionGreenPrimary.copy(alpha = 0.3f),
                        tabularNums = true,
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (multiplier >= 2) {
                    WordwayPillTag(
                        text = "${multiplier}x chuỗi",
                        background = WordwayColors.SunGoldSoft,
                        contentColor = WordwayColors.InkWarmBrown,
                        borderColor = WordwayColors.SunGold,
                        tabularNums = true,
                    )
                }
                WordwayText(
                    text = "Kỷ lục $liveBest",
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
        }

        if (currentQuestion != null) {
            // 3. Center Question Spotlight (flex fills middle area cleanly without cramming choices)
            val hasQuestionPhoto = hasRealMinigamePhoto(currentQuestion.photoUri)
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                WordwayCard(
                    cornerRadius = 24.dp,
                    containerColor = WordwayColors.SurfaceElevated,
                    borderColor = WordwayColors.BorderCrisp,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 22.dp),
                    showBottomLip = false,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        WordwayText(
                            text = if (hasQuestionPhoto) "VẬT NÀY GỌI LÀ GÌ?" else "CHỌN TỪ ĐÚNG CHO NGHĨA",
                            style = WordwayDesign.typography.labelNav.copy(letterSpacing = 0.6.sp),
                            fontWeight = FontWeight.ExtraBold,
                            color = WordwayColors.InkTertiary,
                        )

                        if (hasQuestionPhoto) {
                            WordwayPhotoVisual(
                                photoUri = currentQuestion.photoUri,
                                label = currentQuestion.targetSense,
                                cornerRadius = 78.dp,
                                containerColor = WordwayColors.HeroPeachBg,
                                modifier =
                                    Modifier
                                        .size(152.dp)
                                        .clip(CircleShape)
                                        .border(3.dp, WordwayColors.BrandTangerine, CircleShape),
                            )
                            WordwayText(
                                text = currentQuestion.targetSense,
                                style = WordwayDesign.typography.titleLarge,
                                fontWeight = FontWeight.ExtraBold,
                                color = WordwayColors.InkPrimary,
                                textAlign = TextAlign.Center,
                            )
                        } else {
                            WordwayText(
                                text = currentQuestion.targetSense,
                                style = WordwayDesign.typography.headlineLarge,
                                fontWeight = FontWeight.ExtraBold,
                                color = WordwayColors.InkPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 22.dp, horizontal = 8.dp),
                            )
                        }
                    }
                }
            }

            // 4. 2x2 Ergonomic Bottom Tactile Choice Grid
            val rows = currentQuestion.choices.take(4).chunked(2)
            Column(
                modifier = Modifier.padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                rows.forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { choice ->
                            val isSelected = selectedChoiceId == choice.cardId
                            val isCorrectChoice = choice.cardId == currentQuestion.targetCardId
                            val visualState =
                                when {
                                    selectedChoiceId != null && isCorrectChoice -> MinigameTileVisualState.CORRECT
                                    isSelected && !isCorrectChoice -> MinigameTileVisualState.WRONG
                                    else -> MinigameTileVisualState.IDLE
                                }
                            MinigameChoiceTile(
                                visualState = visualState,
                                enabled = !isLocked && !isPaused && !isFinished,
                                shakeTrigger = isSelected && !isCorrectChoice,
                                minHeight = 76.dp,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                onClick = { handleChoiceTap(currentQuestion, choice.cardId) },
                                modifier = Modifier.weight(1f),
                            ) { inkColor ->
                                WordwayText(
                                    text = choice.term,
                                    style = WordwayDesign.typography.titleMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = inkColor,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
