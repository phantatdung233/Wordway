package com.wordway.android.ui

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wordway.android.R
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.progress.HeatmapCell
import com.wordway.shared.core.progress.ProgressSnapshot

@Composable
fun WordwayStreakPill(
    streakCount: Int,
    todayLearned: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val isLit = todayLearned || streakCount > 0
    val shape = RoundedCornerShape(999.dp)
    val bg =
        when {
            todayLearned -> WordwayColors.HeroPeachBg
            streakCount > 0 -> WordwayColors.SunGoldSoft
            else -> WordwayColors.SurfaceElevated
        }
    val border =
        when {
            todayLearned -> WordwayColors.BrandTangerine
            streakCount > 0 -> WordwayColors.SunGold
            else -> WordwayColors.BorderCrisp
        }
    val ink =
        when {
            todayLearned -> WordwayColors.ActionOrangeInk
            streakCount > 0 -> WordwayColors.InkWarmBrown
            else -> WordwayColors.InkSecondary
        }

    Row(
        modifier =
            modifier
                .heightIn(min = 38.dp)
                .clip(shape)
                .background(bg)
                .border(1.5.dp, border, shape)
                .clickable(onClick = onClick)
                .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        WordwayFlameIcon(
            active = isLit,
            modifier = Modifier.size(16.dp),
        )
        WordwayText(
            text = if (compact) "$streakCount" else "$streakCount ngày",
            style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun WordwayStreakHeroCard(
    snapshot: ProgressSnapshot,
    todayLearned: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val streakCount = snapshot.streak.currentCount
    val last7Days = snapshot.heatmapLast30Days.takeLast(7)
    val fallbackLabels = listOf("T2", "T3", "T4", "T5", "T6", "T7", "CN")

    val borderCol =
        if (todayLearned) WordwayColors.BrandTangerine.copy(alpha = 0.55f) else WordwayColors.BorderCrisp

    WordwayCard(
        modifier = modifier.clickable(onClick = onClick),
        cornerRadius = 22.dp,
        containerColor = WordwayColors.SurfaceElevated,
        borderColor = borderCol,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = false,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(WordwayColors.HeroPeachBg)
                        .border(
                            1.5.dp,
                            if (todayLearned) WordwayColors.BrandTangerine else WordwayColors.BorderTonal,
                            CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                WordwayFlameIcon(
                    active = todayLearned || streakCount > 0,
                    modifier = Modifier.size(26.dp),
                )
            }
            WordwayText(
                text = "$streakCount ngày liên tiếp",
                style = WordwayDesign.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.InkPrimary,
                modifier = Modifier.weight(1f),
            )
            WordwayIcon(
                glyph = WordwayIconGlyph.CHEVRON_RIGHT,
                tint = WordwayColors.InkTertiary,
                modifier = Modifier.size(16.dp),
            )
        }

        if (last7Days.isNotEmpty()) {
            WordwayDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                last7Days.forEachIndexed { idx, cell ->
                    val isToday = idx == last7Days.lastIndex
                    val active = cell.isLearningDay || (isToday && todayLearned)
                    val label =
                        WordwayDisplayLabels
                            .weekdayLabelVi(cell.localDay)
                            .ifEmpty { fallbackLabels.getOrElse(idx) { "N" } }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            active && isToday -> WordwayColors.HeroPeachBg
                                            active -> WordwayColors.HeroMintBg
                                            isToday -> WordwayColors.HeroPeachBg
                                            else -> WordwayColors.CanvasCream
                                        },
                                    ).border(
                                        width =
                                            when {
                                                isToday && active -> 2.dp
                                                isToday -> 1.8.dp
                                                active -> 1.5.dp
                                                else -> 1.dp
                                            },
                                        color =
                                            when {
                                                isToday -> WordwayColors.BrandTangerine
                                                active -> WordwayColors.ActionGreenPrimary
                                                else -> WordwayColors.BorderCrisp
                                            },
                                        shape = CircleShape,
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (active) {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_launcher_foreground),
                                    contentDescription =
                                        if (isToday) "Bé Cam đã giữ lửa hôm nay" else "Bé Cam đã học",
                                    contentScale = ContentScale.Fit,
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .graphicsLayer(scaleX = 1.55f, scaleY = 1.55f),
                                )
                            } else {
                                val dotColor =
                                    if (isToday) WordwayColors.BrandTangerine else WordwayColors.BorderCrisp
                                Box(
                                    modifier =
                                        Modifier
                                            .size(if (isToday) 7.dp else 6.dp)
                                            .clip(CircleShape)
                                            .background(dotColor),
                                )
                            }
                        }
                        WordwayText(
                            text = if (isToday) "Nay" else label,
                            style = WordwayDesign.typography.labelNav,
                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                            color = if (isToday) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun WordwayStreakDetailSheet(
    snapshot: ProgressSnapshot,
    todayLearned: Boolean,
    hasSavedCards: Boolean,
    onStartPractice: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val activeDays30 =
        snapshot.heatmapLast30Days.count { cell ->
            cell.isLearningDay
        }

    WordwayBottomSheet(
        title = "Chuỗi học tập",
        subtitle = "Học mỗi ngày để ghi nhớ từ vựng bền vững",
        badgeIcon = WordwayIconGlyph.STAR,
        headerTint = WordwayColors.HeroPeachBg,
        onDismissRequest = onDismissRequest,
        footer = {
            WordwayPrimaryButton(
                text =
                    when {
                        !hasSavedCards -> "Mở camera học từ đầu tiên"
                        todayLearned -> "Ôn tập thêm hôm nay"
                        else -> "Ôn tập giữ chuỗi ngay"
                    },
                icon = if (hasSavedCards) WordwayIconGlyph.CHECK else WordwayIconGlyph.CAMERA,
                tone = WordwayButtonTone.TANGERINE,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = onStartPractice,
            )
        },
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(WordwayColors.CanvasCream)
                    .border(1.2.dp, WordwayColors.BorderCrisp, RoundedCornerShape(18.dp))
                    .padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StreakSummaryCol(
                value = "${snapshot.streak.currentCount}",
                label = "Chuỗi hiện tại",
                accent = WordwayColors.ActionOrangePrimary,
            )
            StreakSummaryCol(
                value = "${snapshot.streak.longestCount}",
                label = "Kỷ lục",
                accent = WordwayColors.ActionGreenPrimary,
            )
            StreakSummaryCol(
                value = "$activeDays30/30",
                label = "Ngày có học",
                accent = WordwayColors.InkPrimary,
            )
        }

        WordwayInlineFeedback(
            text =
                if (todayLearned) {
                    "Hôm nay: thêm ${snapshot.todaySavedCards} từ mới, ${snapshot.todayRecallsCount} lượt ôn."
                } else {
                    "Hôm nay chưa có hoạt động — lưu 1 từ mới hoặc ôn 1 thẻ để giữ chuỗi."
                },
        )

        WordwayText(
            text = "30 ngày gần nhất",
            style = WordwayDesign.typography.titleSmall,
        )
        StreakCalendarGrid(cells = snapshot.heatmapLast30Days, todayLearned = todayLearned)
    }
}

@Composable
private fun StreakSummaryCol(
    value: String,
    label: String,
    accent: Color,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        WordwayText(
            text = value,
            style = WordwayDesign.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.ExtraBold,
            color = accent,
        )
        WordwayText(
            text = label,
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkSecondary,
        )
    }
}

@Composable
fun StreakCalendarGrid(
    cells: List<HeatmapCell>,
    todayLearned: Boolean,
    columns: Int = 6,
    modifier: Modifier = Modifier,
) {
    val rows = cells.chunked(columns)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        rows.forEachIndexed { rowIdx, rowCells ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowCells.forEachIndexed { colIdx, cell ->
                    val isLast = rowIdx == rows.lastIndex && colIdx == rowCells.lastIndex
                    val total = cell.cardsSaved + cell.recallsCompleted
                    val active = cell.isLearningDay || (isLast && todayLearned)
                    val bg =
                        when {
                            active && total >= 5 -> WordwayColors.ActionGreenPrimary
                            active -> WordwayColors.BrandTangerine
                            isLast -> WordwayColors.HeroPeachBg
                            else -> WordwayColors.CanvasCream
                        }
                    val borderColor =
                        when {
                            isLast -> WordwayColors.ActionOrangePrimary
                            active -> bg
                            else -> WordwayColors.BorderCrisp
                        }
                    val dayText =
                        cell.localDay
                            .takeLast(2)
                            .trimStart('0')
                            .ifEmpty { cell.localDay.takeLast(2) }
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(bg)
                                .border(if (isLast) 1.8.dp else 1.dp, borderColor, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayText(
                            text = dayText,
                            style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                            fontWeight = if (isLast || active) FontWeight.Bold else FontWeight.Medium,
                            color =
                                when {
                                    active && total >= 5 -> Color.White
                                    active -> WordwayColors.InkPrimary
                                    else -> WordwayColors.InkSecondary
                                },
                        )
                    }
                }
                repeat(columns - rowCells.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
