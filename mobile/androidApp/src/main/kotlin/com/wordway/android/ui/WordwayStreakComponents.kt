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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    val longestCount = snapshot.streak.longestCount
    val last7Days = snapshot.heatmapLast30Days.takeLast(7)
    val fallbackLabels = listOf("T2", "T3", "T4", "T5", "T6", "T7", "CN")

    val containerBg = if (todayLearned || streakCount > 0) WordwayColors.HeroPeachBg else WordwayColors.SurfaceElevated
    val borderCol = if (todayLearned || streakCount > 0) WordwayColors.BorderTonal else WordwayColors.BorderCrisp
    val lipCol = if (todayLearned || streakCount > 0) WordwayColors.BlobPeach else WordwayColors.LipNeutral

    WordwayCard(
        modifier = modifier.clickable(onClick = onClick),
        cornerRadius = 24.dp,
        containerColor = containerBg,
        borderColor = borderCol,
        lipColor = lipCol,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = true,
        lipDepth = 4.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(
                            1.5.dp,
                            if (todayLearned) WordwayColors.BrandTangerine else WordwayColors.BorderTonal,
                            CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                WordwayFlameIcon(
                    active = todayLearned || streakCount > 0,
                    modifier = Modifier.size(30.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WordwayText(
                        text = "$streakCount ngày liên tiếp",
                        style = WordwayDesign.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.ExtraBold,
                        color = WordwayColors.InkPrimary,
                    )
                }
                val subtitle =
                    when {
                        todayLearned -> "Đã giữ lửa hôm nay · Kỷ lục $longestCount ngày"
                        streakCount > 0 -> "Học 1 từ hoặc ôn 1 thẻ để nối chuỗi hôm nay!"
                        else -> "Học 1 từ hôm nay để mở chuỗi mới"
                    }
                WordwayText(
                    text = subtitle,
                    style = WordwayDesign.typography.bodySmall,
                    color = if (todayLearned) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            WordwayIcon(
                glyph = WordwayIconGlyph.FORWARD,
                tint = WordwayColors.InkSecondary,
                modifier = Modifier.size(16.dp),
            )
        }

        if (last7Days.isNotEmpty()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(WordwayColors.SurfaceElevated)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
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
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            active && isToday -> WordwayColors.BrandTangerine
                                            active -> WordwayColors.ActionGreenPrimary
                                            isToday -> WordwayColors.HeroPeachBg
                                            else -> WordwayColors.CanvasCream
                                        },
                                    ).then(
                                        if (isToday && !active) {
                                            Modifier.border(1.8.dp, WordwayColors.BrandTangerine, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (active) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.CHECK,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.6.dp,
                                )
                            } else {
                                val dotColor =
                                    if (isToday) WordwayColors.BrandTangerine else WordwayColors.BorderCrisp
                                Box(
                                    modifier =
                                        Modifier
                                            .size(6.dp)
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
                    "Hôm nay: +${snapshot.todaySavedCards} từ mới · ${snapshot.todayRecallsCount} lượt ôn."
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
