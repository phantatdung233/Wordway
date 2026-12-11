package com.wordway.android.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.progress.HeatmapCell

@Composable
fun HomeScreen(
    core: WordwayCore,
    onOpenReview: () -> Unit,
    onOpenCollection: () -> Unit,
    onOpenCamera: () -> Unit,
    onOpenStreak: () -> Unit = {},
    onOpenCard: (String) -> Unit = { onOpenCollection() },
) {
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val askState by core.ask.state.collectAsState()

    val snapshot =
        remember(
            cardsState.activeTrackId,
            cardsState.revision,
            cardsState.dueReviewCount,
            learnerState.streakCount,
            learnerState.learner.totalXp,
            learnerState.activeTrack?.level,
            askState.completedResponse?.responseId,
            askState.phase,
        ) {
            core.cards.progressSnapshot()
        }
    val recentCards =
        remember(cardsState.activeTrackId, cardsState.revision) {
            core.cards.collection(CollectionFilter()).take(6)
        }

    val todayLearned =
        snapshot.todaySavedCards > 0 ||
            snapshot.todayRecallsCount > 0 ||
            (snapshot.heatmapLast30Days.lastOrNull()?.isLearningDay == true)
    val weeklyBarCells = snapshot.heatmapLast30Days.takeLast(7)
    var chartVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { chartVisible = true }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CanvasCream)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                val activeLanguage = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayWordmark(
                        fontSize = 24.sp,
                        showOrangeEmblem = true,
                        showRays = false,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WordwayLanguageFlagIcon(
                                language = activeLanguage,
                                modifier = Modifier.size(width = 26.dp, height = 18.dp),
                            )
                            WordwayText(
                                text = activeLanguage.isoCode.uppercase(),
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.InkPrimary,
                            )
                        }
                        WordwayPillTag(
                            text = "Cấp ${snapshot.xpProgress.level}",
                            background = WordwayColors.HeroPeachBg,
                            contentColor = WordwayColors.ActionOrangeInk,
                            borderColor = null,
                            tabularNums = true,
                        )
                    }
                }
            }

            // Prominent Streak Hero Card with 7-day flame tracker (tap for 30-day calendar detail)
            item {
                WordwayStreakHeroCard(
                    snapshot = snapshot,
                    todayLearned = todayLearned,
                    onClick = onOpenStreak,
                )
            }

            // Clean flattened progress card (single container layer, separated by dividers)
            item {
                WordwayCard(
                    cornerRadius = 22.dp,
                    containerColor = WordwayColors.SurfaceElevated,
                    borderColor = WordwayColors.BorderCrisp,
                    contentPadding = PaddingValues(16.dp),
                    showBottomLip = false,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WordwayCalendarBadge(modifier = Modifier.size(32.dp))
                        WordwayText(
                            text = "Tiến độ học",
                            style = WordwayDesign.typography.titleLarge,
                        )
                    }

                    WordwayDivider()

                    // 3-stat mastery breakdown directly on card surface (Tổng thẻ, Đã nhớ, Đang học)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProgressStatWell(
                            value = snapshot.savedCardsTotal.toString(),
                            label = "Tổng thẻ",
                            accent = WordwayColors.InkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .width(1.dp)
                                    .height(34.dp)
                                    .background(WordwayColors.BorderCrisp),
                        )
                        ProgressStatWell(
                            value = snapshot.masteredCardsCount.toString(),
                            label = "Đã nhớ",
                            accent = WordwayColors.ActionGreenPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .width(1.dp)
                                    .height(34.dp)
                                    .background(WordwayColors.BorderCrisp),
                        )
                        ProgressStatWell(
                            value = snapshot.learningCardsCount.toString(),
                            label = "Đang học",
                            accent = WordwayColors.ActionOrangePrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    WordwayDivider()

                    // 2-column section: 7 ngày học (vertical bars) + Hôm nay summary panel
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1.2f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WordwayText(
                                text = "7 ngày học",
                                style = WordwayDesign.typography.labelChip,
                                fontWeight = FontWeight.Bold,
                            )
                            WeeklyBarsChart(cells = weeklyBarCells, animateIn = chartVisible)
                        }

                        Box(
                            modifier =
                                Modifier
                                    .width(1.dp)
                                    .height(108.dp)
                                    .background(WordwayColors.BorderCrisp),
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WordwayText(
                                text = "Hôm nay",
                                style = WordwayDesign.typography.labelChip,
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.InkPrimary,
                            )
                            TodayStatRow(
                                label = "Từ mới",
                                value = "+${snapshot.todaySavedCards}",
                                valueColor = WordwayColors.ActionOrangeInk,
                            )
                            TodayStatRow(
                                label = "Lượt ôn",
                                value = snapshot.todayRecallsCount.toString(),
                                valueColor = WordwayColors.PamGoodInk,
                            )
                            TodayStatRow(
                                label = "Đến hạn",
                                value = cardsState.dueReviewCount.toString(),
                                valueColor =
                                    if (cardsState.dueReviewCount > 0) {
                                        WordwayColors.ActionOrangeInk
                                    } else {
                                        WordwayColors.InkSecondary
                                    },
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (todayLearned) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.CHECK,
                                        tint = WordwayColors.PamGoodInk,
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 2.6.dp,
                                    )
                                }
                                WordwayText(
                                    text = if (todayLearned) "Đã học hôm nay" else "Chưa học hôm nay",
                                    style = WordwayDesign.typography.labelNav,
                                    fontWeight = if (todayLearned) FontWeight.SemiBold else FontWeight.Medium,
                                    color =
                                        if (todayLearned) {
                                            WordwayColors.PamGoodInk
                                        } else {
                                            WordwayColors.InkSecondary
                                        },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    WordwayPrimaryButton(
                        text = "Ôn ngay",
                        onClick = onOpenReview,
                        tone = WordwayButtonTone.TANGERINE,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayText(
                        text = "Vừa học gần đây",
                        style = WordwayDesign.typography.titleLarge,
                    )
                    WordwayGhostButton(
                        text = "Xem tất cả",
                        icon = WordwayIconGlyph.CHEVRON_RIGHT,
                        onClick = onOpenCollection,
                    )
                }
            }

            if (recentCards.isEmpty()) {
                item {
                    WordwayCard(
                        cornerRadius = 24.dp,
                        containerColor = WordwayColors.SurfaceElevated,
                        contentPadding = PaddingValues(20.dp),
                        showBottomLip = true,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WordwayMascotView(
                                pose = WordwayMascotPose.CAMERA,
                                height = 108.dp,
                                animated = true,
                                showShadow = true,
                                showSparkles = false,
                            )
                            WordwayText(
                                text = "Chụp vật đầu tiên quanh bạn nhé!",
                                style = WordwayDesign.typography.titleMedium,
                            )
                            WordwayText(
                                text = "Chụp đồ vật quanh bạn để tạo thẻ từ vựng kèm ảnh.",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                            WordwayPrimaryButton(
                                text = "Mở camera hỏi ngay",
                                icon = WordwayIconGlyph.CAMERA,
                                onClick = onOpenCamera,
                                tone = WordwayButtonTone.BURNT_ORANGE,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            } else {
                item {
                    val rows = recentCards.chunked(3)
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        rows.forEach { rowCards ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                rowCards.forEach { card ->
                                    RecentCardGridTile(
                                        card = card,
                                        onClick = { onOpenCard(card.id) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(3 - rowCards.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            item {
                val xp = snapshot.xpProgress
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Cột mốc cá nhân",
                            style = WordwayDesign.typography.titleLarge,
                        )
                        WordwayPillTag(
                            text = "Cấp ${xp.level}",
                            icon = WordwayIconGlyph.STAR,
                            background = WordwayColors.SunGoldSoft,
                            contentColor = WordwayColors.InkWarmBrown,
                            borderColor = WordwayColors.SunGold,
                            tabularNums = true,
                        )
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayText(
                                text = "Tổng ${xp.totalXp} XP",
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                            WordwayText(
                                text = "${xp.xpIntoCurrentLevel}/${xp.xpRequiredForNextLevel} XP",
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.ActionOrangeInk,
                            )
                        }
                        WordwayProgressBar(
                            progress = xp.progressFraction,
                            fillColor = WordwayColors.BrandTangerine,
                            height = 12.dp,
                        )
                    }

                    WordwayDivider()

                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        snapshot.milestones.forEachIndexed { idx, m ->
                            val statusColor =
                                if (m.unlocked) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (m.unlocked) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(20.dp)
                                                        .clip(CircleShape)
                                                        .background(WordwayColors.ActionGreenPrimary),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                WordwayIcon(
                                                    glyph = WordwayIconGlyph.CHECK,
                                                    tint = WordwayColors.InkOnDark,
                                                    modifier = Modifier.size(12.dp),
                                                    strokeWidth = 2.6.dp,
                                                )
                                            }
                                        } else {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(20.dp)
                                                        .clip(CircleShape)
                                                        .background(WordwayColors.SurfaceTonal)
                                                        .border(1.5.dp, WordwayColors.BorderTonal, CircleShape),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                WordwayIcon(
                                                    glyph = WordwayIconGlyph.STAR,
                                                    tint = WordwayColors.ActionOrangePrimary,
                                                    modifier = Modifier.size(11.dp),
                                                )
                                            }
                                        }
                                        WordwayText(
                                            text = m.titleVi,
                                            style = WordwayDesign.typography.bodyMedium,
                                            fontWeight = if (m.unlocked) FontWeight.Bold else FontWeight.SemiBold,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    WordwayText(
                                        text = "${m.currentValue}/${m.targetValue}",
                                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                        fontWeight = FontWeight.Bold,
                                        color = statusColor,
                                    )
                                }
                                WordwayProgressBar(
                                    progress = m.progressFraction,
                                    fillColor =
                                        if (m.unlocked) {
                                            WordwayColors.ActionGreenPrimary
                                        } else {
                                            WordwayColors.BrandTangerine
                                        },
                                    height = 10.dp,
                                )
                            }
                            if (idx < snapshot.milestones.lastIndex) {
                                WordwayDivider()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressStatWell(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    badge: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.padding(horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            WordwayText(
                text = value,
                style = WordwayDesign.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                color = accent,
            )
            badge?.invoke()
        }
        WordwayText(
            text = label,
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun TodayStatRow(
    label: String,
    value: String,
    valueColor: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayText(
            text = label,
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkSecondary,
        )
        WordwayText(
            text = value,
            style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = valueColor,
        )
    }
}

@Composable
private fun WeeklyBarsChart(
    cells: List<HeatmapCell>,
    animateIn: Boolean = true,
) {
    val last7Cells = cells.takeLast(7)
    val fallbackLabels = listOf("T2", "T3", "T4", "T5", "T6", "T7", "CN")
    val entries =
        if (last7Cells.size == 7) {
            last7Cells.mapIndexed { idx, cell ->
                val label =
                    WordwayDisplayLabels
                        .weekdayLabelVi(cell.localDay)
                        .ifEmpty { fallbackLabels[idx] }
                label to (cell.recallsCompleted + cell.cardsSaved)
            }
        } else {
            val padCount = 7 - last7Cells.size
            val padded = List(padCount) { i -> fallbackLabels[i] to 0 }
            val actual =
                last7Cells.mapIndexed { idx, cell ->
                    val label =
                        WordwayDisplayLabels
                            .weekdayLabelVi(cell.localDay)
                            .ifEmpty { fallbackLabels[(padCount + idx).coerceAtMost(6)] }
                    label to (cell.recallsCompleted + cell.cardsSaved)
                }
            padded + actual
        }
    val maxVal = (entries.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)

    Row(
        modifier = Modifier.fillMaxWidth().height(86.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        entries.forEachIndexed { index, (label, value) ->
            val targetFraction =
                if (value == 0) 0.16f else (0.32f + 0.68f * (value.toFloat() / maxVal.toFloat()))
            val animFraction by animateFloatAsState(
                targetValue = if (animateIn) targetFraction else 0.12f,
                animationSpec = tween(durationMillis = 480 + index * 55, easing = FastOutSlowInEasing),
                label = "bar$index",
            )
            val isToday = index == entries.lastIndex
            val barColor =
                when {
                    value > 0 && isToday -> WordwayColors.BrandTangerine
                    value > 0 -> WordwayColors.ActionGreenPrimary
                    isToday -> WordwayColors.BlobPeach
                    else -> WordwayColors.BorderCrisp
                }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                if (value > 0) {
                    WordwayText(
                        text = "$value",
                        style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                        color = if (isToday) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Box(
                    modifier =
                        Modifier
                            .width(14.dp)
                            .height((44f * animFraction).dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(barColor),
                )
                Spacer(Modifier.height(4.dp))
                WordwayText(
                    text = if (isToday) "Nay" else label,
                    style = WordwayDesign.typography.labelNav,
                    color = if (isToday) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary,
                )
            }
        }
    }
}

@Composable
private fun RecentCardGridTile(
    card: Card,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val masteryColor =
        when (card.mastery) {
            Mastery.MASTERED -> WordwayColors.ActionGreenPrimary
            Mastery.LEARNING -> WordwayColors.ActionOrangePrimary
            Mastery.NEW -> WordwayColors.InkTertiary
        }
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier =
            modifier
                .clip(shape)
                .background(WordwayColors.SurfaceElevated)
                .border(1.5.dp, WordwayColors.BorderCrisp, shape)
                .clickable(onClick = onClick)
                .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        WordwayPhotoVisual(
            photoUri = card.coverPhoto?.uri,
            label = card.term,
            modifier = Modifier.fillMaxWidth().height(68.dp),
            cornerRadius = 10.dp,
        )
        WordwayText(
            text = card.term,
            style = WordwayDesign.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(masteryColor))
            WordwayText(
                text = card.sense ?: "Chưa có nghĩa",
                style = WordwayDesign.typography.labelNav,
                color = WordwayColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
