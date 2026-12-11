package com.wordway.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
        containerColor = WordwayColors.SurfaceElevated,
        borderColor = WordwayColors.ActionOrangePrimary.copy(alpha = 0.45f),
        contentPadding = PaddingValues(18.dp),
        showBottomLip = false,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.HEART,
                    tint = WordwayColors.DangerInk,
                    filled = true,
                    modifier = Modifier.size(14.dp),
                )
                WordwayText(
                    text = "60s, 3 tim",
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.DangerInk,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.STAR,
                    tint = WordwayColors.ActionOrangeInk,
                    filled = true,
                    modifier = Modifier.size(14.dp),
                )
                WordwayText(
                    text = "Kỷ lục: $bestScore",
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkWarmBrown,
                )
            }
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
 * - Top HUD: close `✕`, live `0:59` countdown, 3 heart lives, sound toggle.
 * - Scoreboard: Score / Unique / Best / Streak multiplier.
 * - Center spotlight: Bé Cam + circular cropped object Photo + Vietnamese sense cue.
 * - 2x2 tactile answer grid with instant green/red feedback & auto-advancing questions.
 */
@Composable
fun ArcadeBlitzPlayStage(
    initialRound: MinigameRound,
    initialBestScore: Int,
    isAudioMuted: Boolean,
    onToggleAudioMute: () -> Unit,
    onLoadNextBatch: () -> MinigameRound,
    onStepArcadeBlitz: (ArcadeBlitzState, String, Boolean) -> ArcadeBlitzStepResult,
    onSpeakTerm: (String) -> Unit,
    onSubmitAnswer: (MinigameQuestion, Boolean) -> Unit,
    onRecordFinalScore: (Int) -> Unit,
    onCelebration: () -> Unit,
    onAnswerFeedback: (isCorrect: Boolean, nextStreak: Int) -> Unit = { _, _ -> },
    onArcadeFinished: (totalAnswered: Int, correctCount: Int, elapsedSeconds: Int) -> Unit = { _, _, _ -> },
    onRequestExit: (isFinished: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var round by remember(initialRound) { mutableStateOf(initialRound) }
    var questionIndex by remember(initialRound) { mutableIntStateOf(0) }
    var remainingSeconds by remember(initialRound) { mutableIntStateOf(ArcadeBlitzState.DEFAULT_DURATION_SECONDS) }
    var blitzState by remember(initialRound) { mutableStateOf(ArcadeBlitzState()) }
    var selectedChoiceId by remember { mutableStateOf<String?>(null) }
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

    // 1-second live countdown while game is active (do not depend on `round` so batch reloads keep smooth cadence)
    LaunchedEffect(isFinished) {
        while (!isFinished && remainingSeconds > 0 && !blitzState.isGameOver) {
            delay(1000L)
            if (remainingSeconds > 0 && !blitzState.isGameOver) {
                remainingSeconds -= 1
            }
        }
    }

    // Cancel any pending auto-advance and persist best score once as soon as the round ends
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
                onArcadeFinished(blitzState.totalAnswered, blitzState.correctCount, elapsed)
            }
        }
    }

    fun restartArcade() {
        advanceJob?.cancel()
        advanceJob = null
        round = onLoadNextBatch()
        questionIndex = 0
        remainingSeconds = ArcadeBlitzState.DEFAULT_DURATION_SECONDS
        blitzState = ArcadeBlitzState()
        selectedChoiceId = null
        isLocked = false
        hasRecordedFinal = false
    }

    fun handleChoiceTap(
        question: MinigameQuestion,
        choiceCardId: String,
    ) {
        if (isLocked || isFinished) return
        isLocked = true
        selectedChoiceId = choiceCardId
        val isCorrect = choiceCardId == question.targetCardId
        onSubmitAnswer(question, isCorrect)

        val stepResult = onStepArcadeBlitz(blitzState, question.targetCardId, isCorrect)
        blitzState = stepResult.state
        onAnswerFeedback(isCorrect, blitzState.streak)
        if (isCorrect) {
            onCelebration()
            if (!isAudioMuted) {
                onSpeakTerm(question.targetTerm)
            }
        }

        advanceJob?.cancel()
        advanceJob =
            scope.launch {
                delay(360L)
                selectedChoiceId = null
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
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Arcade Top HUD: Exit | Timer | 3 Hearts | Audio Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayIconButton(
                glyph = WordwayIconGlyph.CLOSE,
                onClick = { onRequestExit(isFinished) },
                size = 44.dp,
                cornerRadius = 22.dp,
                faceColor = WordwayColors.SurfaceTonal,
                borderColor = WordwayColors.BorderTonal,
                lipColor = WordwayColors.BlobPeach,
                contentDescription = "Thoát",
            )

            // Live countdown pill formatted as m:ss (1:00 -> 0:59) via KMP MinigameRules
            val urgent = remainingSeconds <= 10 && !isFinished
            val formattedClock = MinigameRules.formatCountdown(remainingSeconds)
            Box(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (urgent) WordwayColors.DangerSoft else WordwayColors.SurfaceElevated)
                        .border(
                            2.dp,
                            if (urgent) WordwayColors.DangerInk else WordwayColors.ActionOrangePrimary,
                            RoundedCornerShape(20.dp),
                        ).padding(horizontal = 16.dp, vertical = 8.dp),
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

            // 3 Hearts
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

            // Mute / Unmute Audio Toggle (persists SFX + BGM via WordwayCore)
            WordwayIconButton(
                glyph = WordwayIconGlyph.SPEAKER,
                onClick = onToggleAudioMute,
                size = 44.dp,
                cornerRadius = 22.dp,
                faceColor = if (isAudioMuted) WordwayColors.SurfaceMuted else WordwayColors.ActionGreenSoft,
                borderColor = if (isAudioMuted) WordwayColors.BorderCrisp else WordwayColors.ActionGreenPrimary,
                lipColor = if (isAudioMuted) WordwayColors.LipNeutral else WordwayColors.BlobSage,
                tint = if (isAudioMuted) WordwayColors.InkTertiary else WordwayColors.PamGoodInk,
                contentDescription = if (isAudioMuted) "Bật âm thanh" else "Tắt âm thanh",
            )
        }

        // 2. Single lightweight score line (eliminates 4 boxed ArcadeStatTiles)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayText(
                text = "Điểm ${blitzState.score}",
                style = WordwayDesign.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.ActionOrangePrimary,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (multiplier >= 2) {
                    WordwayPillTag(
                        text = "${multiplier}x chuỗi",
                        background = WordwayColors.SunGoldSoft,
                        contentColor = WordwayColors.InkWarmBrown,
                        borderColor = null,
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

        if (isFinished) {
            // 3A. End-of-Round Summary Card
            val beatRecord = blitzState.score > initialBestScore && blitzState.score > 0
            WordwayCard(
                cornerRadius = 24.dp,
                containerColor = WordwayColors.SurfaceElevated,
                borderColor = WordwayColors.BorderCrisp,
                contentPadding = PaddingValues(22.dp),
                showBottomLip = false,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WordwayMascotView(
                        pose = if (blitzState.score > 0) WordwayMascotPose.CELEBRATE else WordwayMascotPose.WAVE_BYE,
                        height = 136.dp,
                        animated = true,
                        showShadow = true,
                        showSparkles = false,
                    )
                    if (beatRecord) {
                        WordwayPillTag(
                            text = "Kỷ lục mới!",
                            icon = WordwayIconGlyph.STAR,
                            background = WordwayColors.SunGoldSoft,
                            contentColor = WordwayColors.InkWarmBrown,
                            borderColor = WordwayColors.SunGold,
                        )
                    }
                    WordwayText(
                        text = if (blitzState.heartsRemaining == 0) "Hết 3 tim rồi!" else "Hết giờ 60 giây!",
                        style = WordwayDesign.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                    WordwayText(
                        text =
                            "Bạn đạt ${blitzState.score} điểm, " +
                                "${blitzState.uniqueCorrectCardIds.size} từ chính xác, " +
                                "chuỗi dài nhất ${blitzState.maxStreak}.",
                        style = WordwayDesign.typography.bodyMedium,
                        color = WordwayColors.InkSecondary,
                        textAlign = TextAlign.Center,
                    )
                    WordwayPrimaryButton(
                        text = "Chơi lại 60s",
                        icon = WordwayIconGlyph.REFRESH,
                        onClick = { restartArcade() },
                        tone = WordwayButtonTone.BURNT_ORANGE,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    WordwayGhostButton(
                        text = "Về danh sách trò chơi",
                        onClick = { onRequestExit(true) },
                    )
                }
            }
        } else if (currentQuestion != null) {
            // 3B. Flat Question Spotlight (Photo or Prominent Meaning Prompt, zero nested 3D lip)
            val hasQuestionPhoto = !currentQuestion.photoUri.isNullOrBlank()
            WordwayCard(
                cornerRadius = 24.dp,
                containerColor = WordwayColors.SurfaceElevated,
                borderColor = WordwayColors.BorderCrisp,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 20.dp),
                showBottomLip = false,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WordwayText(
                        text = "Vật này gọi là gì?",
                        style = WordwayDesign.typography.labelChip,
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
                            style = WordwayDesign.typography.titleMedium,
                            color = WordwayColors.InkWarmBrown,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        WordwayText(
                            text = currentQuestion.targetSense,
                            style = WordwayDesign.typography.headlineLarge,
                            color = WordwayColors.InkPrimary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 18.dp, horizontal = 8.dp),
                        )
                    }
                }
            }

            // 4. 2x2 Tactile Choice Grid
            val rows = currentQuestion.choices.take(4).chunked(2)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { choice ->
                            val isSelected = selectedChoiceId == choice.cardId
                            val isCorrectChoice = choice.cardId == currentQuestion.targetCardId
                            val showCorrectHighlight =
                                selectedChoiceId != null && isCorrectChoice
                            val showWrongHighlight =
                                isSelected && !isCorrectChoice

                            val faceColor =
                                when {
                                    showCorrectHighlight -> WordwayColors.ActionGreenPrimary
                                    showWrongHighlight -> WordwayColors.DangerInk
                                    else -> WordwayColors.SurfaceElevated
                                }
                            val lipColor =
                                when {
                                    showCorrectHighlight -> WordwayColors.ActionGreenLip
                                    showWrongHighlight -> WordwayColors.PamRetryInk
                                    else -> WordwayColors.BlobPeach
                                }
                            val borderColor =
                                when {
                                    showCorrectHighlight -> WordwayColors.ActionGreenPrimary
                                    showWrongHighlight -> WordwayColors.DangerInk
                                    else -> WordwayColors.BorderTonal
                                }
                            val textColor =
                                if (showCorrectHighlight || showWrongHighlight) {
                                    WordwayColors.InkOnDark
                                } else {
                                    WordwayColors.InkPrimary
                                }

                            val shape = RoundedCornerShape(20.dp)
                            Box(
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .height(82.dp)
                                        .clickable(enabled = !isLocked) {
                                            handleChoiceTap(currentQuestion, choice.cardId)
                                        },
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .matchParentSize()
                                            .padding(top = 4.dp)
                                            .clip(shape)
                                            .background(lipColor),
                                )
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .padding(bottom = 4.dp)
                                            .clip(shape)
                                            .background(faceColor)
                                            .border(2.dp, borderColor, shape)
                                            .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayText(
                                        text = choice.term,
                                        style = WordwayDesign.typography.titleMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = textColor,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
