package com.wordway.android.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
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

    val windowMetric =
        remember(snapshot) {
            snapshot.retentionForWindow(7)
                ?: core.cards.progressRetentionForWindow(7)
        }
    val todayLearned =
        snapshot.todaySavedCards > 0 ||
            snapshot.todayRecallsCount > 0 ||
            (snapshot.heatmapLast30Days.lastOrNull()?.isLearningDay == true)
    val retentionPercent = windowMetric.retentionPercent
    val weeklyBarCells = snapshot.heatmapLast30Days.takeLast(7)
    var chartVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { chartVisible = true }
    val animatedRetention by animateIntAsState(
        targetValue = if (chartVisible) retentionPercent else 0,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "retentionRoll",
    )

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        WordwaySceneryBackdrop(
            showCornerBlobs = true,
            showSparkles = false,
            showMeadowHills = false,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            WordwayWordmark(
                                fontSize = 27.sp,
                                showOrangeEmblem = true,
                                showRays = false,
                            )
                            val trackLabel =
                                learnerState.activeTrack?.let {
                                    "${WordwayDisplayLabels.targetLanguageNameVi(
                                        it.targetLanguage,
                                    )} · ${WordwayDisplayLabels.levelCode(it.targetLanguage, it.level)}"
                                } ?: "Chưa chọn ngôn ngữ học"
                            WordwayText(
                                text = trackLabel,
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                        }
                    }

                    // Top status strip: Track badge | Level badge
                    val trackShortCode =
                        learnerState.activeTrack?.let {
                            WordwayDisplayLabels.trackBadge(it.targetLanguage, it.level)
                        } ?: "EN · A1"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayPillTag(
                            text = trackShortCode,
                            icon = WordwayIconGlyph.GLOBE,
                            background = WordwayColors.SurfaceElevated,
                            contentColor = WordwayColors.InkPrimary,
                            borderColor = WordwayColors.BorderCrisp,
                            tabularNums = true,
                        )
                        WordwayPillTag(
                            text = "Cấp ${snapshot.xpProgress.level}",
                            background = WordwayColors.HeroPeachBg,
                            contentColor = WordwayColors.ActionOrangeInk,
                            borderColor = WordwayColors.BorderTonal,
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

            // Warm-peach hero progress card
            item {
                WordwayCard(
                    cornerRadius = 26.dp,
                    containerColor = WordwayColors.HeroPeachBg,
                    borderColor = WordwayColors.BorderTonal,
                    lipColor = WordwayColors.BlobPeach,
                    contentPadding = PaddingValues(18.dp),
                    showBottomLip = true,
                    lipDepth = 4.dp,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WordwayCalendarBadge(modifier = Modifier.size(34.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                WordwayText(
                                    text = "Tiến độ học",
                                    style = WordwayDesign.typography.titleLarge,
                                )
                                WordwayText(
                                    text =
                                        "Có học ${windowMetric.activeLearningDays}/7 ngày" +
                                            " · +${windowMetric.cardsSavedCount} từ mới",
                                    style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                        }
                        WordwayPillTag(
                            text = "7 ngày",
                            background = WordwayColors.SurfaceElevated,
                            contentColor = WordwayColors.ActionOrangeInk,
                            borderColor = WordwayColors.BorderTonal,
                            tabularNums = true,
                        )
                    }

                    // Today live activity strip
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(WordwayColors.SurfaceElevated)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Hôm nay",
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = WordwayColors.InkPrimary,
                        )
                        WordwayText(
                            text =
                                "+${snapshot.todaySavedCards} từ · " +
                                    "${snapshot.todayRecallsCount} ôn tập · " +
                                    "${cardsState.dueReviewCount} đến hạn",
                            style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                            color = WordwayColors.ActionOrangeInk,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    // Accurate 4-stat mastery breakdown (Tổng / Đã nhớ / Đang học / Mới)
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(WordwayColors.SurfaceElevated)
                                .padding(vertical = 10.dp, horizontal = 4.dp),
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
                        Box(
                            modifier =
                                Modifier
                                    .width(1.dp)
                                    .height(34.dp)
                                    .background(WordwayColors.BorderCrisp),
                        )
                        ProgressStatWell(
                            value = snapshot.newCardsCount.toString(),
                            label = "Mới",
                            accent = WordwayColors.InkSecondary,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // Window-synced Activity Chart + Retention % + Window summary
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(WordwayColors.SurfaceElevated)
                                .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1.15f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                WordwayText(
                                    text = "Hoạt động 7 ngày qua",
                                    style = WordwayDesign.typography.labelChip,
                                    fontWeight = FontWeight.Bold,
                                )
                                WeeklyBarsChart(cells = weeklyBarCells, animateIn = chartVisible)
                            }

                            Box(
                                modifier =
                                    Modifier
                                        .width(1.5.dp)
                                        .height(106.dp)
                                        .background(WordwayColors.BorderCrisp),
                            )

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                WordwayText(
                                    text = "Tỉ lệ nhớ (7 ngày)",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.InkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (windowMetric.totalRecalls > 0) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        WordwayText(
                                            text = "$animatedRetention%",
                                            style =
                                                WordwayDesign.typography.headlineSmall.copy(
                                                    fontSize = 24.sp,
                                                    fontFeatureSettings = "tnum",
                                                ),
                                            fontWeight = FontWeight.ExtraBold,
                                            color = WordwayColors.InkPrimary,
                                            maxLines = 1,
                                            modifier = Modifier.weight(1f),
                                        )
                                        WordwayMascotView(
                                            pose = WordwayMascotPose.BOOK,
                                            height = 42.dp,
                                            animated = true,
                                            showShadow = false,
                                        )
                                    }
                                    WordwayProgressBar(
                                        progress = animatedRetention / 100f,
                                        fillColor = WordwayColors.ActionGreenPrimary,
                                        height = 10.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    WordwayText(
                                        text = "Đúng ${windowMetric.passedRecalls}/${windowMetric.totalRecalls} lượt",
                                        style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                                        color = WordwayColors.PamGoodInk,
                                        maxLines = 1,
                                    )
                                } else {
                                    WordwayText(
                                        text = "Chưa ôn",
                                        style = WordwayDesign.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = WordwayColors.ActionOrangeInk,
                                    )
                                    WordwayText(
                                        text = "Ôn thẻ để đo trí nhớ 7 ngày qua",
                                        style = WordwayDesign.typography.labelNav,
                                        color = WordwayColors.InkSecondary,
                                    )
                                }
                            }
                        }

                        WordwayDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayText(
                                text = "${windowMetric.reviewedCardCount} thẻ đã ôn",
                                style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                            WordwayText(
                                text = "${snapshot.completedAsksCount} lần hỏi AI",
                                style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                            WordwayText(
                                text = "Tổng ${snapshot.totalRecallsCount} lượt ôn",
                                style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                        }
                    }

                    val focusTopics = snapshot.topicBreakdown.take(3)
                    if (focusTopics.isNotEmpty()) {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(WordwayColors.SurfaceElevated)
                                    .clickable(onClick = onOpenReview)
                                    .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WordwayText(
                                    text = "Chủ đề từ vựng",
                                    style = WordwayDesign.typography.titleSmall,
                                )
                                WordwayText(
                                    text = "Thuộc / Tổng",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                            focusTopics.forEach { topic ->
                                val ratio =
                                    if (topic.totalCards > 0) {
                                        topic.masteredCards.toFloat() / topic.totalCards.toFloat()
                                    } else {
                                        0f
                                    }
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        WordwayText(
                                            text = topic.topicName,
                                            style = WordwayDesign.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                                        )
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (topic.dueCards > 0) {
                                                WordwayText(
                                                    text = "${topic.dueCards} đến hạn",
                                                    style =
                                                        WordwayDesign.typography.labelNav.copy(
                                                            fontFeatureSettings = "tnum",
                                                        ),
                                                    fontWeight = FontWeight.Bold,
                                                    color = WordwayColors.ActionOrangeInk,
                                                )
                                            }
                                            WordwayText(
                                                text = "${topic.masteredCards}/${topic.totalCards}",
                                                style =
                                                    WordwayDesign.typography.labelChip.copy(
                                                        fontFeatureSettings = "tnum",
                                                    ),
                                                color = WordwayColors.PamGoodInk,
                                            )
                                        }
                                    }
                                    WordwayProgressBar(
                                        progress = ratio,
                                        fillColor = WordwayColors.ActionGreenPrimary,
                                        height = 6.dp,
                                    )
                                }
                            }
                        }
                    }

                    WordwayPrimaryButton(
                        text =
                            if (cardsState.dueReviewCount > 0) {
                                "Ôn ngay · ${cardsState.dueReviewCount} thẻ"
                            } else {
                                "Mở phiên ôn tập"
                            },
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WordwaySectionStarBadge()
                        WordwayText(
                            text = "Vừa học gần đây",
                            style = WordwayDesign.typography.titleLarge,
                        )
                    }
                    WordwayGhostButton(
                        text = "Xem tất cả",
                        icon = WordwayIconGlyph.FORWARD,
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

                    // Glossy persisted XP Level card (Cấp L · X/Y XP, independent from Track.level)
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(WordwayColors.HeroPeachBg)
                                .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(16.dp))
                                .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayText(
                                text = "Tiến độ XP",
                                style = WordwayDesign.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.InkPrimary,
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
                        val xpTargetLang = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
                        val xpTargetLevelLabel = WordwayDisplayLabels.levelCode(xpTargetLang, snapshot.targetLevel)
                        WordwayText(
                            text = "Tổng ${xp.totalXp} XP · Trình độ mục tiêu $xpTargetLevelLabel",
                            style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                            color = WordwayColors.InkSecondary,
                        )
                    }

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
            val targetFraction = if (value == 0) 0.16f else (0.32f + 0.68f * (value.toFloat() / maxVal.toFloat()))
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
                    text = label,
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
    Box(modifier = modifier.clickable(onClick = onClick)) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .padding(top = 3.dp)
                    .clip(shape)
                    .background(WordwayColors.LipNeutral),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 3.dp)
                    .clip(shape)
                    .background(WordwayColors.SurfaceElevated)
                    .border(1.5.dp, WordwayColors.BorderCrisp, shape)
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
}
