package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.minigame.LetterScrambleEvaluation
import com.wordway.shared.core.minigame.MemoryTileSide
import com.wordway.shared.core.minigame.MinigameQuestion
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.minigame.MinigameRules
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.WordCheckEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal sealed interface SayWordEvalOutcome {
    data class Passed(
        val messageVi: String,
    ) : SayWordEvalOutcome

    data class Retry(
        val messageVi: String,
    ) : SayWordEvalOutcome

    data object FallbackToAsr : SayWordEvalOutcome
}

internal enum class MinigameTileVisualState {
    IDLE,
    SELECTED,
    CORRECT,
    WRONG,
    MATCHED_DIMMED,
}

internal fun hasRealMinigamePhoto(photoUri: String?): Boolean {
    val trimmed = photoUri?.trim().orEmpty()
    return trimmed.isNotEmpty() && !trimmed.startsWith("demo://", ignoreCase = true)
}

@Composable
internal fun MinigameLessonTopBar(
    progress: Float,
    currentStep: Int,
    totalSteps: Int,
    streakCount: Int,
    onRequestExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val barColor =
        if (streakCount >= 3) {
            WordwayColors.BrandTangerine
        } else {
            WordwayColors.ActionGreenPrimary
        }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClick = onRequestExit,
                    ).semantics { contentDescription = "Thoát ván chơi" },
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.CLOSE,
                tint = WordwayColors.InkTertiary,
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.5.dp,
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (streakCount >= 3) {
                WordwayText(
                    text = "CHUỖI $streakCount LIÊN TIẾP",
                    style = WordwayDesign.typography.labelNav.copy(letterSpacing = 0.6.sp),
                    fontWeight = FontWeight.ExtraBold,
                    color = WordwayColors.ActionOrangePrimary,
                )
            }
            WordwayProgressBar(
                progress = progress,
                fillColor = barColor,
                height = 14.dp,
            )
        }

        Box(
            modifier =
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(WordwayColors.SurfaceTonal)
                    .border(1.dp, WordwayColors.BorderTonal, RoundedCornerShape(999.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            WordwayText(
                text = "${currentStep.coerceAtLeast(0)}/${totalSteps.coerceAtLeast(1)}",
                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.InkWarmBrown,
            )
        }
    }
}

@Composable
internal fun MinigameRetryBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(WordwayColors.ActionOrangePrimary),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.REFRESH,
                tint = WordwayColors.InkOnDark,
                modifier = Modifier.size(13.dp),
                strokeWidth = 2.4.dp,
            )
        }
        WordwayText(
            text = "ÔN LẠI CÂU VỪA SAI",
            style = WordwayDesign.typography.labelChip.copy(letterSpacing = 0.5.sp),
            fontWeight = FontWeight.ExtraBold,
            color = WordwayColors.ActionOrangePrimary,
        )
    }
}

@Composable
internal fun MinigameBottomCheckDock(
    canCheck: Boolean,
    isQuestionLocked: Boolean,
    skipLabel: String?,
    onSkip: (() -> Unit)?,
    onCheck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(WordwayColors.CanvasCream)
                .padding(top = 6.dp, bottom = 14.dp, start = 16.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!skipLabel.isNullOrBlank() && onSkip != null && !isQuestionLocked) {
            Box(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = onSkip)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                WordwayText(
                    text = skipLabel.uppercase(),
                    style = WordwayDesign.typography.labelChip.copy(letterSpacing = 0.6.sp),
                    fontWeight = FontWeight.ExtraBold,
                    color = WordwayColors.InkTertiary,
                )
            }
        }
        WordwayPrimaryButton(
            text = "Kiểm tra",
            icon = WordwayIconGlyph.CHECK,
            tone = WordwayButtonTone.SUCCESS,
            enabled = canCheck && !isQuestionLocked,
            onClick = onCheck,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun MinigameChoiceTile(
    visualState: MinigameTileVisualState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shakeTrigger: Boolean = false,
    minHeight: Dp = 64.dp,
    cornerRadius: Dp = 18.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    content: @Composable ColumnScope.(Color) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val hapticsEnabled = LocalWordwayHapticsEnabled.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val shakeOffset = remember { Animatable(0f) }

    LaunchedEffect(shakeTrigger) {
        if (shakeTrigger) {
            val hops = listOf(-10f, 10f, -7f, 7f, -4f, 0f)
            for (hop in hops) {
                shakeOffset.animateTo(hop, animationSpec = tween(durationMillis = 48))
            }
        } else {
            shakeOffset.snapTo(0f)
        }
    }

    val lipDepth = 3.5.dp
    val pressOffset by animateDpAsState(
        targetValue = if (isPressed && enabled) lipDepth - 1.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f),
        label = "choicePress",
    )

    val targetFace: Color
    val targetBorder: Color
    val targetLip: Color
    val targetInk: Color
    when (visualState) {
        MinigameTileVisualState.IDLE -> {
            targetFace = WordwayColors.SurfaceElevated
            targetBorder = WordwayColors.BorderCrisp
            targetLip = WordwayColors.LipNeutral
            targetInk = WordwayColors.InkPrimary
        }
        MinigameTileVisualState.SELECTED -> {
            targetFace = WordwayColors.AccentBlueSoft
            targetBorder = WordwayColors.AccentBlueInk
            targetLip = Color(0xFF8AB9F5)
            targetInk = WordwayColors.AccentBlueInk
        }
        MinigameTileVisualState.CORRECT -> {
            targetFace = WordwayColors.ActionGreenSoft
            targetBorder = WordwayColors.ActionGreenPrimary
            targetLip = WordwayColors.ActionGreenPrimary.copy(alpha = 0.55f)
            targetInk = WordwayColors.PamGoodInk
        }
        MinigameTileVisualState.WRONG -> {
            targetFace = WordwayColors.DangerSoft
            targetBorder = WordwayColors.DangerPrimary
            targetLip = WordwayColors.DangerPrimary.copy(alpha = 0.55f)
            targetInk = WordwayColors.DangerInk
        }
        MinigameTileVisualState.MATCHED_DIMMED -> {
            targetFace = WordwayColors.SurfaceMuted
            targetBorder = WordwayColors.BorderCrisp.copy(alpha = 0.55f)
            targetLip = WordwayColors.LipNeutral.copy(alpha = 0.45f)
            targetInk = WordwayColors.InkTertiary
        }
    }

    val faceColor by animateColorAsState(targetFace, tween(140), label = "tileFace")
    val borderColor by animateColorAsState(targetBorder, tween(140), label = "tileBorder")
    val lipColor by animateColorAsState(targetLip, tween(140), label = "tileLip")
    val shape = RoundedCornerShape(cornerRadius)
    val tileAlpha = if (visualState == MinigameTileVisualState.MATCHED_DIMMED) 0.36f else 1f

    Box(
        modifier =
            modifier
                .offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
                .alpha(tileAlpha)
                .defaultMinSize(minHeight = minHeight + lipDepth)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = {
                        performWordwayHapticIfEnabled(haptic, hapticsEnabled, HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .padding(top = lipDepth)
                    .clip(shape)
                    .background(lipColor),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = minHeight)
                    .padding(bottom = lipDepth)
                    .offset(y = pressOffset)
                    .clip(shape)
                    .background(faceColor)
                    .border(width = 2.dp, color = borderColor, shape = shape)
                    .padding(contentPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            content = { content(targetInk) },
        )
    }
}

@Composable
internal fun PairMatchBoardArena(
    round: MinigameRound,
    roundKey: Int,
    onPlayCue: (SoundCue) -> Unit,
    onPlayStreakCue: (Int) -> Unit,
    onSpeakTerm: (String) -> Unit,
    onTriggerHaptic: (isSuccess: Boolean) -> Unit,
    onRecordPairResult: (MinigameQuestion, Boolean) -> Unit,
    onProgressChanged: (matched: Int, total: Int, streak: Int) -> Unit,
    onBoardCompleted: (totalPairs: Int, cleanFirstTryCount: Int) -> Unit,
) {
    val board = remember(roundKey, round) { MinigameRules.buildPairMatchBoard(round.questions, seed = roundKey) }
    val questionByCardId = remember(round) { round.questions.associateBy { it.targetCardId } }
    val totalPairs = board.leftItems.size

    var selectedLeftId by remember(roundKey) { mutableStateOf<String?>(null) }
    var selectedRightId by remember(roundKey) { mutableStateOf<String?>(null) }
    var matchedCardIds by remember(roundKey) { mutableStateOf<Set<String>>(emptySet()) }
    var missedCardIds by remember(roundKey) { mutableStateOf<Set<String>>(emptySet()) }
    var flashMatchId by remember(roundKey) { mutableStateOf<String?>(null) }
    var wrongPairIds by remember(roundKey) { mutableStateOf<Pair<String, String>?>(null) }
    var pairStreak by remember(roundKey) { mutableIntStateOf(0) }
    var boardDone by remember(roundKey) { mutableStateOf(false) }

    LaunchedEffect(roundKey) {
        onProgressChanged(0, totalPairs, 0)
    }

    LaunchedEffect(flashMatchId) {
        val current = flashMatchId ?: return@LaunchedEffect
        delay(260L)
        if (flashMatchId == current) {
            flashMatchId = null
        }
    }

    LaunchedEffect(wrongPairIds) {
        val activeWrong = wrongPairIds ?: return@LaunchedEffect
        delay(480L)
        if (wrongPairIds == activeWrong) {
            wrongPairIds = null
            selectedLeftId = null
            selectedRightId = null
        }
    }

    fun evaluatePairSelection(
        leftId: String,
        rightId: String,
    ) {
        if (leftId == rightId) {
            val nextMatched = matchedCardIds + leftId
            val cleanFirstTry = leftId !in missedCardIds
            val nextStreak = if (cleanFirstTry) pairStreak + 1 else pairStreak
            matchedCardIds = nextMatched
            flashMatchId = leftId
            selectedLeftId = null
            selectedRightId = null
            pairStreak = nextStreak

            val q = questionByCardId[leftId]
            onPlayStreakCue(nextStreak)
            onTriggerHaptic(true)
            if (q != null) {
                onSpeakTerm(q.targetTerm)
                onRecordPairResult(q, cleanFirstTry)
            }
            onProgressChanged(nextMatched.size, totalPairs, nextStreak)

            if (nextMatched.size >= totalPairs && !boardDone) {
                boardDone = true
                val cleanCount = board.leftItems.count { it.cardId !in missedCardIds }
                onBoardCompleted(totalPairs, cleanCount)
            }
        } else {
            missedCardIds = missedCardIds + leftId + rightId
            pairStreak = 0
            wrongPairIds = leftId to rightId
            onPlayCue(SoundCue.WRONG_SOFT)
            onTriggerHaptic(false)
            onProgressChanged(matchedCardIds.size, totalPairs, 0)
        }
    }

    fun onLeftTap(cardId: String) {
        if (boardDone || wrongPairIds != null || cardId in matchedCardIds) return
        if (selectedLeftId == cardId) {
            selectedLeftId = null
            return
        }
        val activeRight = selectedRightId
        selectedLeftId = cardId
        if (activeRight != null) {
            evaluatePairSelection(leftId = cardId, rightId = activeRight)
        }
    }

    fun onRightTap(cardId: String) {
        if (boardDone || wrongPairIds != null || cardId in matchedCardIds) return
        if (selectedRightId == cardId) {
            selectedRightId = null
            return
        }
        val activeLeft = selectedLeftId
        selectedRightId = cardId
        if (activeLeft != null) {
            evaluatePairSelection(leftId = activeLeft, rightId = cardId)
        } else {
            questionByCardId[cardId]?.let { onSpeakTerm(it.targetTerm) }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WordwayText(
                text = "Chạm các cặp tương ứng",
                style = WordwayDesign.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
            )
            WordwayText(
                text = "Chọn 1 thẻ nghĩa bên trái và 1 từ vựng bên phải (${matchedCardIds.size}/$totalPairs)",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            board.leftItems.indices.forEach { rowIdx ->
                val left = board.leftItems[rowIdx]
                val right = board.rightItems[rowIdx]

                val leftMatched = left.cardId in matchedCardIds
                val leftWrong = wrongPairIds?.first == left.cardId
                val leftState =
                    when {
                        flashMatchId == left.cardId -> MinigameTileVisualState.CORRECT
                        leftMatched -> MinigameTileVisualState.MATCHED_DIMMED
                        leftWrong -> MinigameTileVisualState.WRONG
                        selectedLeftId == left.cardId -> MinigameTileVisualState.SELECTED
                        else -> MinigameTileVisualState.IDLE
                    }

                val rightMatched = right.cardId in matchedCardIds
                val rightWrong = wrongPairIds?.second == right.cardId
                val rightState =
                    when {
                        flashMatchId == right.cardId -> MinigameTileVisualState.CORRECT
                        rightMatched -> MinigameTileVisualState.MATCHED_DIMMED
                        rightWrong -> MinigameTileVisualState.WRONG
                        selectedRightId == right.cardId -> MinigameTileVisualState.SELECTED
                        else -> MinigameTileVisualState.IDLE
                    }

                val showLeftPhoto = hasRealMinigamePhoto(left.photoUri)
                val rowMinHeight = if (showLeftPhoto) 74.dp else 64.dp

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MinigameChoiceTile(
                        visualState = leftState,
                        enabled = !leftMatched && !boardDone && wrongPairIds == null,
                        shakeTrigger = leftWrong,
                        minHeight = rowMinHeight,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        onClick = { onLeftTap(left.cardId) },
                        modifier = Modifier.weight(1f),
                    ) { inkColor ->
                        if (showLeftPhoto) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WordwayPhotoVisual(
                                    photoUri = left.photoUri,
                                    label = left.sense,
                                    modifier = Modifier.size(46.dp),
                                    cornerRadius = 10.dp,
                                )
                                WordwayText(
                                    text = left.sense,
                                    style = WordwayDesign.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = inkColor,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        } else {
                            WordwayText(
                                text = left.sense,
                                style = WordwayDesign.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = inkColor,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    MinigameChoiceTile(
                        visualState = rightState,
                        enabled = !rightMatched && !boardDone && wrongPairIds == null,
                        shakeTrigger = rightWrong,
                        minHeight = rowMinHeight,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        onClick = { onRightTap(right.cardId) },
                        modifier = Modifier.weight(1f),
                    ) { inkColor ->
                        WordwayText(
                            text = right.term,
                            style = WordwayDesign.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = inkColor,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MemoryFlipBoardArena(
    round: MinigameRound,
    roundKey: Int,
    onPlayCue: (SoundCue) -> Unit,
    onPlayStreakCue: (Int) -> Unit,
    onSpeakTerm: (String) -> Unit,
    onTriggerHaptic: (isSuccess: Boolean) -> Unit,
    onRecordPairResult: (MinigameQuestion, Boolean) -> Unit,
    onProgressChanged: (matched: Int, total: Int, streak: Int) -> Unit,
    onBoardCompleted: (totalPairs: Int, cleanFirstTryCount: Int) -> Unit,
) {
    val tiles = remember(roundKey, round) { MinigameRules.buildMemoryFlipBoard(round.questions, seed = roundKey) }
    val questionByCardId = remember(round) { round.questions.associateBy { it.targetCardId } }
    val totalPairs = tiles.map { it.cardId }.distinct().size

    var flippedTileIds by remember(roundKey) { mutableStateOf<List<String>>(emptyList()) }
    var matchedCardIds by remember(roundKey) { mutableStateOf<Set<String>>(emptySet()) }
    var missedCardIds by remember(roundKey) { mutableStateOf<Set<String>>(emptySet()) }
    var mismatchTileIds by remember(roundKey) { mutableStateOf<Set<String>>(emptySet()) }
    var flipCount by remember(roundKey) { mutableIntStateOf(0) }
    var pairStreak by remember(roundKey) { mutableIntStateOf(0) }
    var peekRemaining by remember(roundKey) { mutableStateOf(true) }
    var isPeeking by remember(roundKey) { mutableStateOf(false) }
    var boardDone by remember(roundKey) { mutableStateOf(false) }

    LaunchedEffect(roundKey) {
        onProgressChanged(0, totalPairs, 0)
    }

    LaunchedEffect(isPeeking) {
        if (!isPeeking) return@LaunchedEffect
        delay(1200L)
        isPeeking = false
    }

    LaunchedEffect(flippedTileIds) {
        if (flippedTileIds.size != 2) return@LaunchedEffect
        val first = tiles.firstOrNull { it.tileId == flippedTileIds[0] }
        val second = tiles.firstOrNull { it.tileId == flippedTileIds[1] }
        if (first == null || second == null) {
            flippedTileIds = emptyList()
            return@LaunchedEffect
        }
        if (first.cardId == second.cardId && first.side != second.side) {
            delay(200L)
            val nextMatched = matchedCardIds + first.cardId
            val cleanFirstTry = first.cardId !in missedCardIds
            val nextStreak = if (cleanFirstTry) pairStreak + 1 else pairStreak
            matchedCardIds = nextMatched
            flippedTileIds = emptyList()
            pairStreak = nextStreak

            val q = questionByCardId[first.cardId]
            onPlayStreakCue(nextStreak)
            onTriggerHaptic(true)
            onSpeakTerm(first.term)
            if (q != null) {
                onRecordPairResult(q, cleanFirstTry)
            }
            onProgressChanged(nextMatched.size, totalPairs, nextStreak)

            if (nextMatched.size >= totalPairs && !boardDone) {
                boardDone = true
                val cleanCount = tiles.map { it.cardId }.distinct().count { it !in missedCardIds }
                onBoardCompleted(totalPairs, cleanCount)
            }
        } else {
            mismatchTileIds = setOf(first.tileId, second.tileId)
            missedCardIds = missedCardIds + first.cardId + second.cardId
            pairStreak = 0
            onPlayCue(SoundCue.WRONG_SOFT)
            onTriggerHaptic(false)
            onProgressChanged(matchedCardIds.size, totalPairs, 0)
            delay(680L)
            mismatchTileIds = emptySet()
            flippedTileIds = emptyList()
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = "Lật thẻ tìm cặp khớp",
                    style = WordwayDesign.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                )
                WordwayText(
                    text = "Đã ghép ${matchedCardIds.size}/$totalPairs cặp · $flipCount lượt lật",
                    style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
            WordwayTonalChip(
                text =
                    if (isPeeking) {
                        "Đang mở..."
                    } else if (peekRemaining) {
                        "Xem nhanh"
                    } else {
                        "Đã dùng"
                    },
                icon = WordwayIconGlyph.HINT,
                selected = isPeeking,
                unselectedBg = if (peekRemaining) WordwayColors.SunGoldSoft else WordwayColors.SurfaceMuted,
                unselectedInk = if (peekRemaining) WordwayColors.InkWarmBrown else WordwayColors.InkTertiary,
                onClick =
                    if (peekRemaining && !isPeeking && flippedTileIds.isEmpty() && !boardDone) {
                        {
                            peekRemaining = false
                            isPeeking = true
                        }
                    } else {
                        null
                    },
            )
        }

        val rows = tiles.chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEachIndexed { rowIdx, pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    pair.forEachIndexed { colIdx, tile ->
                        val isMatched = tile.cardId in matchedCardIds
                        val isFlipped = tile.tileId in flippedTileIds
                        val isFaceUp = isMatched || isFlipped || isPeeking
                        val isWrong = tile.tileId in mismatchTileIds
                        val cardScale by animateFloatAsState(
                            targetValue = if (isFaceUp) 1f else 0.985f,
                            animationSpec = tween(160),
                            label = "flipScale",
                        )

                        if (!isFaceUp) {
                            WordwayOrangeCardBack(
                                winkingVariant = rowIdx * 2 + colIdx,
                                onClick = {
                                    if (!boardDone &&
                                        !isPeeking &&
                                        flippedTileIds.size < 2 &&
                                        tile.tileId !in flippedTileIds &&
                                        !isMatched
                                    ) {
                                        onPlayCue(SoundCue.TAP)
                                        flipCount += 1
                                        flippedTileIds = flippedTileIds + tile.tileId
                                        if (tile.side == MemoryTileSide.TERM) {
                                            onSpeakTerm(tile.term)
                                        }
                                    }
                                },
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .height(126.dp)
                                        .scale(cardScale),
                            )
                        } else {
                            val visualState =
                                when {
                                    isMatched -> MinigameTileVisualState.CORRECT
                                    isWrong -> MinigameTileVisualState.WRONG
                                    else -> MinigameTileVisualState.SELECTED
                                }
                            val showPhoto =
                                tile.side == MemoryTileSide.PHOTO_SENSE && hasRealMinigamePhoto(tile.photoUri)
                            MinigameChoiceTile(
                                visualState = visualState,
                                enabled = false,
                                shakeTrigger = isWrong,
                                minHeight = 122.dp,
                                contentPadding = PaddingValues(10.dp),
                                onClick = {},
                                modifier = Modifier.weight(1f).scale(cardScale),
                            ) { inkColor ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WordwayText(
                                        text = if (tile.side == MemoryTileSide.TERM) "TỪ VỰNG" else "NGHĨA",
                                        style = WordwayDesign.typography.labelNav.copy(letterSpacing = 0.5.sp),
                                        fontWeight = FontWeight.ExtraBold,
                                        color =
                                            if (tile.side == MemoryTileSide.TERM) {
                                                WordwayColors.ActionOrangePrimary
                                            } else {
                                                WordwayColors.AccentBlueInk
                                            },
                                    )
                                    if (isMatched) {
                                        WordwayIcon(
                                            glyph = WordwayIconGlyph.CHECK,
                                            tint = WordwayColors.PamGoodInk,
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.6.dp,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                if (showPhoto) {
                                    WordwayPhotoVisual(
                                        photoUri = tile.photoUri,
                                        label = tile.sense,
                                        modifier = Modifier.fillMaxWidth().height(56.dp),
                                        cornerRadius = 10.dp,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                }
                                WordwayText(
                                    text = if (tile.side == MemoryTileSide.TERM) tile.term else tile.sense,
                                    style =
                                        if (tile.side == MemoryTileSide.TERM) {
                                            WordwayDesign.typography.titleMedium
                                        } else {
                                            WordwayDesign.typography.titleSmall
                                        },
                                    fontWeight = FontWeight.ExtraBold,
                                    color = inkColor,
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

@Composable
internal fun ListenAndPickArena(
    question: MinigameQuestion,
    roundKey: Int,
    questionStepKey: Int,
    isRetry: Boolean,
    isQuestionLocked: Boolean,
    selectedChoiceId: String?,
    onSelectChoice: (String) -> Unit,
    isSpeaking: Boolean,
    onSpeak: () -> Unit,
) {
    LaunchedEffect(roundKey, questionStepKey, question.targetCardId) {
        delay(220L)
        if (!isQuestionLocked) {
            onSpeak()
        }
    }

    val hasAnyRealPhoto = remember(question) { question.choices.any { hasRealMinigamePhoto(it.photoUri) } }
    val pulseScale by animateFloatAsState(
        targetValue = if (isSpeaking) 1.04f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 420f),
        label = "speakerPulse",
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isRetry) {
                MinigameRetryBadge()
            }
            WordwayText(
                text = "Nghe và chọn ảnh đúng",
                style = WordwayDesign.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(86.dp)
                        .scale(pulseScale)
                        .clickable(
                            role = Role.Button,
                            onClick = onSpeak,
                        ).semantics { contentDescription = "Nghe phát âm" },
            ) {
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .padding(top = 5.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(Color(0xFF154983)),
                )
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(bottom = 5.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(WordwayColors.AccentBlueInk)
                            .border(
                                width = 2.dp,
                                color = if (isSpeaking) WordwayColors.SunGold else Color(0xFF3E84D1),
                                shape = RoundedCornerShape(24.dp),
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.SPEAKER,
                        tint = WordwayColors.InkOnDark,
                        modifier = Modifier.size(38.dp),
                        strokeWidth = 2.5.dp,
                    )
                }
            }
            WordwayText(
                text = if (isSpeaking) "Đang phát..." else "Chạm để nghe lại",
                style = WordwayDesign.typography.labelChip,
                color = if (isSpeaking) WordwayColors.AccentBlueInk else WordwayColors.InkTertiary,
            )
        }

        val rows = question.choices.take(4).chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    pair.forEach { choice ->
                        val isSelected = selectedChoiceId == choice.cardId
                        val isTarget = choice.cardId == question.targetCardId
                        val state =
                            when {
                                isQuestionLocked && isTarget -> MinigameTileVisualState.CORRECT
                                isQuestionLocked && isSelected && !isTarget -> MinigameTileVisualState.WRONG
                                isSelected -> MinigameTileVisualState.SELECTED
                                else -> MinigameTileVisualState.IDLE
                            }
                        val cardMinHeight = if (hasAnyRealPhoto) 142.dp else 104.dp
                        MinigameChoiceTile(
                            visualState = state,
                            enabled = !isQuestionLocked,
                            minHeight = cardMinHeight,
                            contentPadding = PaddingValues(12.dp),
                            onClick = { onSelectChoice(choice.cardId) },
                            modifier = Modifier.weight(1f),
                        ) { inkColor ->
                            if (hasRealMinigamePhoto(choice.photoUri)) {
                                WordwayPhotoVisual(
                                    photoUri = choice.photoUri,
                                    label = choice.sense,
                                    modifier = Modifier.fillMaxWidth().height(84.dp),
                                    cornerRadius = 12.dp,
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                            WordwayText(
                                text = choice.sense,
                                style = WordwayDesign.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LetterScrambleArena(
    question: MinigameQuestion,
    letters: List<String>,
    selectedIndices: List<Int>,
    evaluation: LetterScrambleEvaluation,
    isRetry: Boolean,
    isQuestionLocked: Boolean,
    isSpeaking: Boolean,
    onSelectedIndicesChange: (List<Int>) -> Unit,
    onPrefixHint: (tiles: List<String>, targetTerm: String, selectedIndices: List<Int>) -> List<Int>,
    onSpeak: () -> Unit,
) {
    val wordLengths = remember(question.targetTerm) { MinigameRules.letterScrambleWordLengths(question.targetTerm) }
    val expectedLength = evaluation.expectedAnswer.length

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isRetry) {
                MinigameRetryBadge()
            }
            WordwayText(
                text = "Xếp chữ thành từ đúng",
                style = WordwayDesign.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
            )
        }

        WordwayCard(
            cornerRadius = 22.dp,
            containerColor = WordwayColors.SurfaceElevated,
            borderColor = WordwayColors.BorderCrisp,
            contentPadding = PaddingValues(16.dp),
            showBottomLip = false,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasRealMinigamePhoto(question.photoUri)) {
                    WordwayPhotoVisual(
                        photoUri = question.photoUri,
                        label = question.targetSense,
                        modifier = Modifier.size(64.dp),
                        cornerRadius = 14.dp,
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WordwayText(
                        text = "NGHĨA TIẾNG VIỆT",
                        style = WordwayDesign.typography.labelNav.copy(letterSpacing = 0.5.sp),
                        color = WordwayColors.InkTertiary,
                    )
                    WordwayText(
                        text = question.targetSense,
                        style = WordwayDesign.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = WordwayColors.InkPrimary,
                    )
                }
                WordwayIconButton(
                    glyph = WordwayIconGlyph.SPEAKER,
                    size = 44.dp,
                    cornerRadius = 14.dp,
                    faceColor = if (isSpeaking) WordwayColors.AccentBlueSoft else WordwayColors.SurfaceTonal,
                    borderColor = if (isSpeaking) WordwayColors.AccentBlueInk else WordwayColors.BorderTonal,
                    lipColor = if (isSpeaking) Color(0xFF8AB9F5) else WordwayColors.LipNeutral,
                    tint = if (isSpeaking) WordwayColors.AccentBlueInk else WordwayColors.ActionOrangePrimary,
                    isPulsing = isSpeaking,
                    contentDescription = "Nghe gợi ý phát âm",
                    onClick = onSpeak,
                )
            }
        }

        // Answer slots grouped by words with clear spacing between multi-word terms
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            var runningSlotOffset = 0
            val groups = if (wordLengths.isNotEmpty()) wordLengths else listOf(expectedLength)
            groups.forEach { wordLen ->
                val startOffset = runningSlotOffset
                runningSlotOffset += wordLen
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    repeat(wordLen) { localIdx ->
                        val slotIndex = startOffset + localIdx
                        val pickedTileIdx = selectedIndices.getOrNull(slotIndex)
                        val charText = pickedTileIdx?.let { letters.getOrNull(it)?.uppercase() }.orEmpty()
                        val filled = pickedTileIdx != null
                        val slotShape = RoundedCornerShape(12.dp)
                        val slotBg =
                            when {
                                isQuestionLocked && evaluation.isCorrect -> WordwayColors.ActionGreenSoft
                                isQuestionLocked && !evaluation.isCorrect -> WordwayColors.DangerSoft
                                filled -> WordwayColors.SurfaceElevated
                                else -> WordwayColors.SurfaceTrack
                            }
                        val slotBorder =
                            when {
                                isQuestionLocked && evaluation.isCorrect -> WordwayColors.ActionGreenPrimary
                                isQuestionLocked && !evaluation.isCorrect -> WordwayColors.DangerPrimary
                                filled -> WordwayColors.AccentBlueInk
                                else -> WordwayColors.BorderCrisp
                            }
                        val slotInk =
                            when {
                                isQuestionLocked && evaluation.isCorrect -> WordwayColors.PamGoodInk
                                isQuestionLocked && !evaluation.isCorrect -> WordwayColors.DangerInk
                                else -> WordwayColors.InkPrimary
                            }
                        Box(
                            modifier =
                                Modifier
                                    .size(width = 40.dp, height = 46.dp)
                                    .clip(slotShape)
                                    .background(slotBg)
                                    .border(width = if (filled) 2.dp else 1.5.dp, color = slotBorder, shape = slotShape)
                                    .clickable(enabled = filled && !isQuestionLocked) {
                                        onSelectedIndicesChange(
                                            selectedIndices.filterIndexed { i, _ -> i != slotIndex },
                                        )
                                    },
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayText(
                                text = charText,
                                style = WordwayDesign.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = slotInk,
                            )
                        }
                    }
                }
            }
        }

        // Letter bank: white 3D tiles leaving recessed grey tray slots when placed
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            letters.forEachIndexed { tileIdx, letter ->
                val used = tileIdx in selectedIndices
                val tileShape = RoundedCornerShape(14.dp)
                if (used) {
                    Box(
                        modifier =
                            Modifier
                                .size(width = 44.dp, height = 49.dp)
                                .padding(top = 3.dp)
                                .clip(tileShape)
                                .background(WordwayColors.SurfaceTrack)
                                .border(1.5.dp, WordwayColors.BorderCrisp, tileShape),
                    )
                } else {
                    Box(
                        modifier =
                            Modifier
                                .size(width = 44.dp, height = 49.dp)
                                .clickable(
                                    enabled = !isQuestionLocked && selectedIndices.size < expectedLength,
                                    role = Role.Button,
                                ) {
                                    onSelectedIndicesChange(selectedIndices + tileIdx)
                                },
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .matchParentSize()
                                    .padding(top = 3.dp)
                                    .clip(tileShape)
                                    .background(WordwayColors.LipNeutral),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .matchParentSize()
                                    .padding(bottom = 3.dp)
                                    .clip(tileShape)
                                    .background(WordwayColors.SurfaceElevated)
                                    .border(2.dp, WordwayColors.BorderCrisp, tileShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayText(
                                text = letter.uppercase(),
                                style = WordwayDesign.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = WordwayColors.InkPrimary,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            WordwayTonalChip(
                text = "Gợi ý 1 chữ",
                icon = WordwayIconGlyph.HINT,
                unselectedBg = WordwayColors.SunGoldSoft,
                unselectedInk = WordwayColors.InkWarmBrown,
                onClick =
                    if (!isQuestionLocked) {
                        { onSelectedIndicesChange(onPrefixHint(letters, question.targetTerm, selectedIndices)) }
                    } else {
                        null
                    },
            )
            WordwayTonalChip(
                text = "Xóa 1",
                onClick =
                    if (!isQuestionLocked && selectedIndices.isNotEmpty()) {
                        { onSelectedIndicesChange(selectedIndices.dropLast(1)) }
                    } else {
                        null
                    },
            )
            WordwayTonalChip(
                text = "Xếp lại",
                onClick =
                    if (!isQuestionLocked && selectedIndices.isNotEmpty()) {
                        { onSelectedIndicesChange(emptyList()) }
                    } else {
                        null
                    },
            )
        }
    }
}

@Composable
internal fun FillInTheBlankArena(
    question: MinigameQuestion,
    isRetry: Boolean,
    isQuestionLocked: Boolean,
    selectedChoiceId: String?,
    onSelectChoice: (String) -> Unit,
    isSpeaking: Boolean,
    onSpeak: () -> Unit,
) {
    val selectedChoice = question.choices.firstOrNull { it.cardId == selectedChoiceId }
    val selectedIsTarget = selectedChoice?.cardId == question.targetCardId
    val rawSentence = question.blankSentence?.takeIf { it.isNotBlank() } ?: "____ (${question.targetSense})"

    val blankSpanBg: Color
    val blankSpanInk: Color
    when {
        isQuestionLocked && selectedIsTarget -> {
            blankSpanBg = WordwayColors.ActionGreenSoft
            blankSpanInk = WordwayColors.PamGoodInk
        }
        isQuestionLocked && selectedChoice != null -> {
            blankSpanBg = WordwayColors.DangerSoft
            blankSpanInk = WordwayColors.DangerInk
        }
        selectedChoice != null -> {
            blankSpanBg = WordwayColors.AccentBlueSoft
            blankSpanInk = WordwayColors.AccentBlueInk
        }
        else -> {
            blankSpanBg = WordwayColors.SurfaceTrack
            blankSpanInk = WordwayColors.InkTertiary
        }
    }

    val annotatedSentence =
        remember(rawSentence, selectedChoice?.term, blankSpanBg, blankSpanInk) {
            buildAnnotatedString {
                val marker = "____"
                val parts = rawSentence.split(marker)
                parts.forEachIndexed { idx, segment ->
                    append(segment)
                    if (idx < parts.lastIndex) {
                        val display = selectedChoice?.term ?: "________"
                        withStyle(
                            SpanStyle(
                                color = blankSpanInk,
                                background = blankSpanBg,
                                fontWeight = FontWeight.ExtraBold,
                            ),
                        ) {
                            append(" $display ")
                        }
                    }
                }
            }
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isRetry) {
                MinigameRetryBadge()
            }
            WordwayText(
                text = "Điền từ vào chỗ trống",
                style = WordwayDesign.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
            )
        }

        WordwayCard(
            cornerRadius = 22.dp,
            containerColor = WordwayColors.SurfaceElevated,
            borderColor = WordwayColors.BorderCrisp,
            contentPadding = PaddingValues(18.dp),
            showBottomLip = false,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (hasRealMinigamePhoto(question.photoUri)) {
                    WordwayPhotoVisual(
                        photoUri = question.photoUri,
                        label = question.targetSense,
                        modifier = Modifier.size(64.dp),
                        cornerRadius = 14.dp,
                    )
                }
                BasicText(
                    text = annotatedSentence,
                    style = WordwayDesign.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                WordwayIconButton(
                    glyph = WordwayIconGlyph.SPEAKER,
                    size = 42.dp,
                    cornerRadius = 14.dp,
                    faceColor = if (isSpeaking) WordwayColors.AccentBlueSoft else WordwayColors.SurfaceTonal,
                    borderColor = if (isSpeaking) WordwayColors.AccentBlueInk else WordwayColors.BorderTonal,
                    lipColor = if (isSpeaking) Color(0xFF8AB9F5) else WordwayColors.LipNeutral,
                    tint = if (isSpeaking) WordwayColors.AccentBlueInk else WordwayColors.ActionOrangePrimary,
                    isPulsing = isSpeaking,
                    contentDescription = "Nghe từ",
                    onClick = onSpeak,
                )
            }
            if (question.targetSense.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                WordwayDivider()
                Spacer(Modifier.height(8.dp))
                WordwayText(
                    text = "Nghĩa gợi ý: ${question.targetSense}",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }

        val rows = question.choices.take(4).chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    pair.forEach { choice ->
                        val isSelected = selectedChoiceId == choice.cardId
                        val isTarget = choice.cardId == question.targetCardId
                        val state =
                            when {
                                isQuestionLocked && isTarget -> MinigameTileVisualState.CORRECT
                                isQuestionLocked && isSelected && !isTarget -> MinigameTileVisualState.WRONG
                                isSelected -> MinigameTileVisualState.SELECTED
                                else -> MinigameTileVisualState.IDLE
                            }
                        MinigameChoiceTile(
                            visualState = state,
                            enabled = !isQuestionLocked,
                            minHeight = 64.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            onClick = { onSelectChoice(choice.cardId) },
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

@Composable
internal fun SayTheWordArena(
    question: MinigameQuestion,
    roundKey: Int,
    questionStepKey: Int,
    isRetry: Boolean,
    targetLanguage: TargetLanguage,
    pamAvailable: Boolean,
    isQuestionLocked: Boolean,
    isSpeaking: Boolean,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: SpeechRecognizerPort,
    onOpenSettings: () -> Unit,
    onMicrophoneActiveChanged: (Boolean) -> Unit,
    onEvaluatePronunciation: suspend (MinigameQuestion, String) -> SayWordEvalOutcome,
    onSpeak: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val stateKey = "${roundKey}_${questionStepKey}_${question.targetCardId}"
    var isRecordingAudio by remember(stateKey) { mutableStateOf(false) }
    var isAsrListening by remember(stateKey) { mutableStateOf(false) }
    var isEvaluating by remember(stateKey) { mutableStateOf(false) }
    var asrPartialTranscript by remember(stateKey) { mutableStateOf("") }
    var asrRmsLevel by remember(stateKey) { mutableFloatStateOf(0f) }
    var micLevel by remember(stateKey) { mutableFloatStateOf(0f) }
    var feedbackNotice by remember(stateKey) { mutableStateOf<String?>(null) }
    var feedbackIsError by remember(stateKey) { mutableStateOf(false) }
    var asrUnavailable by remember(stateKey) { mutableStateOf(false) }
    var recordingTimerJob by remember(stateKey) { mutableStateOf<Job?>(null) }
    var asrListenJob by remember(stateKey) { mutableStateOf<Job?>(null) }
    val isListeningAny = isRecordingAudio || isAsrListening
    val liveLevel = if (isAsrListening) asrRmsLevel else micLevel

    DisposableEffect(audioRecorder, speechRecognizer, stateKey) {
        onDispose {
            recordingTimerJob?.cancel()
            recordingTimerJob = null
            asrListenJob?.cancel()
            asrListenJob = null
            onMicrophoneActiveChanged(false)
            audioRecorder.cancelAndRelease()
            speechRecognizer.cancel()
        }
    }

    // Pause BGM cleanly during BOTH PAM recording and ASR listening
    LaunchedEffect(isListeningAny) {
        onMicrophoneActiveChanged(isListeningAny)
    }

    fun startAsrCheck() {
        val localeTag = WordwayDisplayLabels.speechLocaleTag(targetLanguage)
        asrListenJob?.cancel()
        asrPartialTranscript = ""
        asrRmsLevel = 0f
        isAsrListening = true
        feedbackIsError = false
        feedbackNotice = "Đang nghe... hãy đọc to '${question.targetTerm}'."
        asrListenJob =
            scope.launch {
                try {
                    when (
                        val result =
                            speechRecognizer.listenOnce(
                                languageTag = localeTag,
                                onPartial = { partial -> asrPartialTranscript = partial },
                                onRmsChanged = { rms -> asrRmsLevel = rms },
                            )
                    ) {
                        is SpeechRecognitionResult.Transcript -> {
                            val transcript = result.text.trim()
                            if (transcript.isEmpty()) {
                                feedbackIsError = true
                                feedbackNotice =
                                    "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '${question.targetTerm}'."
                            } else if (
                                WordCheckEvaluator.evaluate(question.targetTerm, transcript, targetLanguage).matched
                            ) {
                                feedbackIsError = false
                                feedbackNotice = "Chuẩn rồi! Bạn vừa đọc: \"$transcript\""
                                if (!isQuestionLocked) {
                                    onAnswer(question, true)
                                }
                            } else {
                                feedbackIsError = true
                                feedbackNotice =
                                    "Bạn vừa đọc: \"$transcript\", chưa khớp '${question.targetTerm}'. Hãy thử đọc lại!"
                            }
                        }
                        is SpeechRecognitionResult.Unavailable -> {
                            feedbackIsError = true
                            asrUnavailable = true
                            feedbackNotice =
                                "Chưa có nhận giọng cho ngôn ngữ này. Tải trong Cài đặt hoặc bỏ qua."
                        }
                        is SpeechRecognitionResult.Failed -> {
                            feedbackIsError = true
                            feedbackNotice =
                                result.reason.ifBlank {
                                    "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '${question.targetTerm}'."
                                }
                        }
                        SpeechRecognitionResult.Cancelled -> Unit
                    }
                } finally {
                    isAsrListening = false
                    asrPartialTranscript = ""
                    asrRmsLevel = 0f
                }
            }
    }

    suspend fun evaluateRecordedUri(uri: String?) {
        if (uri.isNullOrBlank()) {
            feedbackIsError = true
            feedbackNotice = "Chưa thu được âm thanh từ micro. Hãy nói rõ gần micro và thử lại."
            return
        }
        isEvaluating = true
        try {
            when (val outcome = onEvaluatePronunciation(question, uri)) {
                is SayWordEvalOutcome.Passed -> {
                    feedbackIsError = false
                    feedbackNotice = outcome.messageVi
                    if (!isQuestionLocked) {
                        onAnswer(question, true)
                    }
                }
                is SayWordEvalOutcome.Retry -> {
                    feedbackIsError = true
                    feedbackNotice = outcome.messageVi
                }
                SayWordEvalOutcome.FallbackToAsr -> startAsrCheck()
            }
        } finally {
            isEvaluating = false
        }
    }

    fun startOrFinishSpeech() {
        if (isEvaluating || isQuestionLocked) return
        if (isAsrListening) {
            speechRecognizer.stopListening()
            return
        }
        if (isRecordingAudio) {
            recordingTimerJob?.cancel()
            recordingTimerJob = null
            isRecordingAudio = false
            scope.launch {
                val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                micLevel = 0f
                evaluateRecordedUri(rec.audioUri)
            }
            return
        }

        if (pamAvailable) {
            val startedLive = audioRecorder.startRecording { level -> micLevel = level }
            if (!startedLive) {
                startAsrCheck()
                return
            }
            isRecordingAudio = true
            feedbackIsError = false
            feedbackNotice = "Đang ghi âm giọng đọc... chạm lại để chấm ngay."
            recordingTimerJob?.cancel()
            recordingTimerJob =
                scope.launch {
                    delay(2400L)
                    if (isRecordingAudio) {
                        isRecordingAudio = false
                        val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                        micLevel = 0f
                        evaluateRecordedUri(rec.audioUri)
                    }
                }
        } else {
            startAsrCheck()
        }
    }

    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startOrFinishSpeech()
            } else {
                feedbackIsError = true
                feedbackNotice = "Cần quyền Micro để kiểm tra phát âm của bạn."
            }
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isRetry) {
                MinigameRetryBadge()
            }
            WordwayText(
                text = "Nói đúng từ này",
                style = WordwayDesign.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
            )
        }

        WordwayCard(
            cornerRadius = 24.dp,
            containerColor = WordwayColors.SurfaceElevated,
            borderColor = WordwayColors.BorderCrisp,
            contentPadding = PaddingValues(18.dp),
            showBottomLip = false,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (hasRealMinigamePhoto(question.photoUri)) {
                    WordwayPhotoVisual(
                        photoUri = question.photoUri,
                        label = question.targetSense,
                        modifier = Modifier.fillMaxWidth().height(124.dp),
                        cornerRadius = 16.dp,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayIconButton(
                        glyph = WordwayIconGlyph.SPEAKER,
                        size = 48.dp,
                        cornerRadius = 14.dp,
                        faceColor = if (isSpeaking) WordwayColors.AccentBlueSoft else WordwayColors.SurfaceTonal,
                        borderColor = if (isSpeaking) WordwayColors.AccentBlueInk else WordwayColors.BorderTonal,
                        lipColor = if (isSpeaking) Color(0xFF8AB9F5) else WordwayColors.LipNeutral,
                        tint = if (isSpeaking) WordwayColors.AccentBlueInk else WordwayColors.ActionOrangePrimary,
                        isPulsing = isSpeaking,
                        contentDescription = "Nghe mẫu",
                        onClick = onSpeak,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        WordwayText(
                            text = question.targetTerm,
                            style = WordwayDesign.typography.headlineSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = WordwayColors.InkPrimary,
                        )
                        if (question.targetSense.isNotBlank()) {
                            WordwayText(
                                text = question.targetSense,
                                style = WordwayDesign.typography.bodyMedium,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                    }
                }
            }
        }

        if (isListeningAny) {
            val liveText =
                asrPartialTranscript.takeIf { it.isNotBlank() }
                    ?: "Đang lắng nghe giọng đọc của bạn..."
            WordwayPillTag(
                text = liveText,
                icon = WordwayIconGlyph.MIC,
                background = WordwayColors.AccentBlueSoft,
                contentColor = WordwayColors.AccentBlueInk,
                borderColor = WordwayColors.AccentBlueInk.copy(alpha = 0.45f),
            )
        }

        if (!isQuestionLocked) {
            feedbackNotice?.let { msg ->
                WordwayInlineFeedback(text = msg, isError = feedbackIsError)
            }
            if (asrUnavailable) {
                WordwaySecondaryButton(
                    text = "Tải gói nghe nói",
                    icon = WordwayIconGlyph.MIC,
                    onClick = onOpenSettings,
                    compact = true,
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        Box(
            modifier = Modifier.scale(if (isListeningAny) 1f + liveLevel * 0.14f else 1f),
            contentAlignment = Alignment.Center,
        ) {
            WordwayPulsingOrb(
                glyph = WordwayIconGlyph.MIC,
                isPulsing = !isQuestionLocked && !isEvaluating,
                enabled = !isQuestionLocked && !isEvaluating,
                onClick = {
                    if (isQuestionLocked || isEvaluating) return@WordwayPulsingOrb
                    if (isListeningAny) {
                        startOrFinishSpeech()
                    } else if (
                        audioRecorder.hasMicrophoneHardware() &&
                        !audioRecorder.hasAudioPermission()
                    ) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        startOrFinishSpeech()
                    }
                },
                orbSize = 86.dp,
                contentDescription = "Đọc to từ",
            )
        }

        WordwayText(
            text =
                when {
                    isEvaluating -> "Đang kiểm tra phát âm..."
                    isListeningAny -> "Đang nghe... chạm lại để dừng"
                    else -> "Chạm micro để đọc"
                },
            style = WordwayDesign.typography.labelChip,
            color = if (isListeningAny) WordwayColors.ActionOrangePrimary else WordwayColors.InkSecondary,
        )

        if (feedbackIsError && !isQuestionLocked && !isEvaluating) {
            WordwayGhostButton(
                text = "Đánh dấu cần ôn thêm & sang từ tiếp",
                onClick = { onAnswer(question, false) },
            )
        }
    }
}
