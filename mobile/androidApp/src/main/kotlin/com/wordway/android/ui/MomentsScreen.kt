package com.wordway.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidGoogleSignInResult
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.android.platform.PrivacyBlurOutcome
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.core.BlockSenderActionOutcome
import com.wordway.shared.core.CircleFriendOutcome
import com.wordway.shared.core.DeleteMomentsAccountOutcome
import com.wordway.shared.core.DirectMomentSendOutcome
import com.wordway.shared.core.DiscoverFeedOutcome
import com.wordway.shared.core.DiscoverToggleOutcome
import com.wordway.shared.core.EmailOtpChallengeOutcome
import com.wordway.shared.core.FriendInviteOutcome
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.MomentReportOutcome
import com.wordway.shared.core.MomentsAccountOutcome
import com.wordway.shared.core.MomentsActionOutcome
import com.wordway.shared.core.MomentsInboxOutcome
import com.wordway.shared.core.PublishPublicMomentOutcome
import com.wordway.shared.core.RetryPendingMomentsOutcome
import com.wordway.shared.core.SaveDiscoverActionOutcome
import com.wordway.shared.core.SaveReceivedMomentOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.WordwayUiTextFormatters
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.moments.CachedMoment
import com.wordway.shared.core.moments.CircleFriend
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.DiscoverMoment
import com.wordway.shared.core.moments.MomentModerationStatus
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.MomentVisibility
import com.wordway.shared.core.moments.SeenMomentReason
import com.wordway.shared.core.moments.SentMomentItem
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private enum class MomentsSection(
    val labelVi: String,
) {
    CIRCLE("Bạn bè"),
    DISCOVER("Khám phá"),
}

private enum class MomentsSheet {
    NONE,
    SEND,
    FRIENDS,
    SETTINGS,
}

@Composable
fun MomentsScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    privacyBlurProcessor: AndroidPrivacyBlurProcessor,
    onRequestGoogleSignIn: suspend () -> AndroidGoogleSignInResult = {
        AndroidGoogleSignInResult.Unavailable(
            "Đăng nhập Google chưa được cấu hình trên bản dựng này. Hãy dùng Email OTP để tiếp tục.",
        )
    },
    preselectedCardId: String? = null,
    onConsumePreselectedCard: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    onAuthSucceeded: (() -> Unit)? = null,
    onOpenCamera: () -> Unit = {},
    streakCount: Int = 0,
    todayLearned: Boolean = false,
    onOpenStreak: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val toast = LocalWordwayToast.current
    val learnerState by core.learner.state.collectAsState()
    val hapticsEnabled = learnerState.learner.hapticsEnabled
    val momentsState by core.moments.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val ttsState by ttsOrchestrator.state.collectAsState()
    val account = momentsState.account
    var section by remember { mutableStateOf(MomentsSection.CIRCLE) }
    var activeSheet by remember { mutableStateOf(MomentsSheet.NONE) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isProcessingPrivacyBlur by remember { mutableStateOf(false) }

    LaunchedEffect(statusBanner) {
        val msg = statusBanner ?: return@LaunchedEffect
        val isError =
            msg.startsWith("Không") ||
                msg.startsWith("Lỗi") ||
                msg.startsWith("Chưa") ||
                msg.startsWith("Thất bại")
        toast.show(
            message = msg,
            kind = if (isError) WordwayToastKind.ERROR else WordwayToastKind.SUCCESS,
        )
        statusBanner = null
    }

    // Unified single-screen auth state (shown only when !account.isSignedIn)
    var otpEmail by remember { mutableStateOf("") }
    var otpCode by remember { mutableStateOf("") }
    var otpChallengeId by remember { mutableStateOf<String?>(null) }
    var otpSent by remember { mutableStateOf(false) }
    var otpResendCooldownSeconds by remember { mutableIntStateOf(0) }
    var isAuthBusy by remember { mutableStateOf(false) }
    var authNotice by remember { mutableStateOf<MomentsAuthNotice?>(null) }

    LaunchedEffect(otpResendCooldownSeconds) {
        if (otpResendCooldownSeconds > 0) {
            delay(1_000L)
            otpResendCooldownSeconds = (otpResendCooldownSeconds - 1).coerceAtLeast(0)
        }
    }

    fun handleAccountOutcome(outcome: MomentsAccountOutcome) {
        when (outcome) {
            is MomentsAccountOutcome.Connected -> {
                otpEmail = ""
                otpCode = ""
                otpChallengeId = null
                otpSent = false
                otpResendCooldownSeconds = 0
                authNotice = null
                statusBanner = "Đã kết nối Moments cho ${outcome.account.displayName}."
                onAuthSucceeded?.invoke()
            }
            is MomentsAccountOutcome.RateLimited -> {
                outcome.retryAfterSeconds?.takeIf { it > 0 }?.let { seconds ->
                    otpResendCooldownSeconds = maxOf(otpResendCooldownSeconds, seconds)
                }
                authNotice = MomentsAuthCoordinator.noticeForAccountOutcome(outcome)
            }
            is MomentsAccountOutcome.AccountNotFound,
            is MomentsAccountOutcome.AccountAlreadyExists,
            is MomentsAccountOutcome.Unauthorized,
            is MomentsAccountOutcome.Failed,
            -> {
                authNotice = MomentsAuthCoordinator.noticeForAccountOutcome(outcome)
            }
        }
    }

    // Feed filter + composer state
    var filterFriendId by remember { mutableStateOf<String?>(null) }
    var hasNudgedDiscover by remember { mutableStateOf(false) }
    var inviteCodeInput by remember { mutableStateOf("") }
    var shareVisibility by remember { mutableStateOf(MomentVisibility.DIRECT) }
    var selectedCardId by remember(preselectedCardId) { mutableStateOf(preselectedCardId) }
    var selectedFriendIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedTtl by remember { mutableStateOf(DirectMomentTtl.DAYS_7) }
    var applyPrivacyBlur by remember { mutableStateOf(true) }
    var showAdvancedSendOptions by remember { mutableStateOf(false) }
    var safetyActionMoment by remember { mutableStateOf<CachedMoment?>(null) }
    var showDeleteAccountConfirm by remember { mutableStateOf(false) }

    val eligibleCards =
        remember(cardsState.activeTrackId, cardsState.revision, shareVisibility) {
            core.cards.momentEligibleCards(publicOnly = shareVisibility == MomentVisibility.PUBLIC)
        }

    // Auto-open Send sheet when deep-linked from Collection ("Gửi Moments")
    LaunchedEffect(preselectedCardId, account.isSignedIn) {
        if (preselectedCardId != null && account.isSignedIn) {
            selectedCardId = preselectedCardId
            shareVisibility = MomentVisibility.DIRECT
            activeSheet = MomentsSheet.SEND
            onConsumePreselectedCard()
        }
    }

    LaunchedEffect(eligibleCards, preselectedCardId) {
        val preferred = preselectedCardId?.takeIf { id -> eligibleCards.any { it.id == id } }
        when {
            preferred != null -> selectedCardId = preferred
            selectedCardId == null || eligibleCards.none { it.id == selectedCardId } ->
                selectedCardId = eligibleCards.firstOrNull()?.id
        }
    }

    // Smart default: auto-select friend if user only has 1 friend so sending is 1-tap
    LaunchedEffect(momentsState.circleFriends) {
        val validIds = momentsState.circleFriends.map { it.accountId }.toSet()
        val pruned = selectedFriendIds.intersect(validIds)
        selectedFriendIds =
            if (pruned.isEmpty() && momentsState.circleFriends.size == 1) {
                setOf(momentsState.circleFriends.first().accountId)
            } else {
                pruned
            }
        if (filterFriendId != null && filterFriendId !in validIds) {
            filterFriendId = null
        }
    }

    LaunchedEffect(account.isSignedIn) {
        if (account.isSignedIn) {
            core.moments.refreshInbox()
            core.moments.listSentMoments()
            if (account.discoverEnabled && momentsState.discoverFeed.isEmpty()) {
                core.moments.refreshDiscoverFeed()
            }
        }
    }

    fun syncMoments() {
        scope.launch {
            val inboxRes = core.moments.refreshInbox()
            core.moments.listSentMoments()
            statusBanner =
                when (inboxRes) {
                    is MomentsInboxOutcome.Loaded -> "Đã đồng bộ Moments mới nhất."
                    is MomentsInboxOutcome.Failed -> inboxRes.messageVi
                }
        }
    }

    val visibleInboxMoments =
        remember(momentsState.inboxMoments, filterFriendId) {
            val fid = filterFriendId
            if (fid == null) {
                momentsState.inboxMoments
            } else {
                momentsState.inboxMoments.filter { it.senderAccountId == fid }
            }
        }
    var skippedCircleIds by remember(filterFriendId) { mutableStateOf<Set<String>>(emptySet()) }
    val activeCircleDeck =
        remember(visibleInboxMoments, skippedCircleIds) {
            visibleInboxMoments.filterNot { it.momentId in skippedCircleIds }
        }

    val isUnauthenticatedCanvas = !account.isSignedIn
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(if (isUnauthenticatedCanvas) WordwayColors.CanvasCream else WordwayColors.SunlitCream),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding =
                PaddingValues(
                    start = if (isUnauthenticatedCanvas) 20.dp else 16.dp,
                    end = if (isUnauthenticatedCanvas) 20.dp else 16.dp,
                    top = 14.dp,
                    bottom = if (account.isSignedIn && section == MomentsSection.CIRCLE) 96.dp else 28.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Compact Header (shown when signed in; unauthenticated auth canvas renders its own hero)
            if (!isUnauthenticatedCanvas) {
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
                            WordwayText(
                                text = "Moments",
                                style = WordwayDesign.typography.headlineLarge.copy(fontSize = 28.sp),
                                color = WordwayColors.InkPrimary,
                            )
                            WordwayStreakPill(
                                streakCount = streakCount,
                                todayLearned = todayLearned,
                                onClick = onOpenStreak,
                                compact = true,
                            )
                        }
                        if (account.isSignedIn) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (momentsState.circleFriends.isNotEmpty()) {
                                    // Circle Friends management pill (only shown once circle has friends)
                                    Box(
                                        modifier =
                                            Modifier
                                                .heightIn(min = 44.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(WordwayColors.SurfaceElevated)
                                                .border(
                                                    1.5.dp,
                                                    WordwayColors.BorderCrisp,
                                                    RoundedCornerShape(20.dp),
                                                ).semantics { contentDescription = "Quản lý vòng bạn bè" }
                                                .clickable { activeSheet = MomentsSheet.FRIENDS }
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            WordwayIcon(
                                                glyph = WordwayIconGlyph.HEART,
                                                tint = WordwayColors.ActionOrangePrimary,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            WordwayText(
                                                text = "${account.circleCount}/${account.circleLimit} bạn",
                                                style =
                                                    WordwayDesign.typography.labelChip.copy(
                                                        fontFeatureSettings = "tnum",
                                                    ),
                                                color = WordwayColors.InkPrimary,
                                            )
                                        }
                                    }
                                }
                                // Compact Settings icon button (tucks away Discover toggle, Sent history, Delete account)
                                WordwayIconButton(
                                    glyph = WordwayIconGlyph.SETTINGS,
                                    onClick = { activeSheet = MomentsSheet.SETTINGS },
                                    size = 44.dp,
                                    cornerRadius = 14.dp,
                                    contentDescription = "Cài đặt Moments",
                                )
                            }
                        }
                    }
                }
            }

            if (!account.isSignedIn) {
                item {
                    MomentsAuthCanvas(
                        state =
                            MomentsUnifiedAuthState(
                                otpEmail = otpEmail,
                                otpCode = otpCode,
                                otpSent = otpSent,
                                otpResendCooldownSeconds = otpResendCooldownSeconds,
                                isAuthBusy = isAuthBusy,
                                authNotice = authNotice,
                            ),
                        actions =
                            MomentsUnifiedAuthActions(
                                onBack = onBack,
                                onDismissAuthNotice = { authNotice = null },
                                onContinueWithGoogle = {
                                    if (isAuthBusy) return@MomentsUnifiedAuthActions
                                    scope.launch {
                                        isAuthBusy = true
                                        authNotice = null
                                        try {
                                            when (
                                                val res =
                                                    MomentsAuthCoordinator.submitGoogle(
                                                        core = core,
                                                        requestGoogleSignIn = onRequestGoogleSignIn,
                                                    )
                                            ) {
                                                MomentsGoogleFlowResult.Cancelled -> Unit
                                                is MomentsGoogleFlowResult.ProviderError ->
                                                    authNotice =
                                                        MomentsAuthNotice(messageVi = res.messageVi, isError = true)
                                                is MomentsGoogleFlowResult.AccountOutcome ->
                                                    handleAccountOutcome(res.outcome)
                                            }
                                        } finally {
                                            isAuthBusy = false
                                        }
                                    }
                                },
                                onOtpEmailChange = { nextEmail ->
                                    if (nextEmail.trim() != otpEmail.trim()) {
                                        otpChallengeId = null
                                        otpSent = false
                                    }
                                    otpEmail = nextEmail
                                },
                                onOtpCodeChange = { raw -> otpCode = raw.filter { it.isDigit() }.take(6) },
                                onRequestEmailOtp = {
                                    if (isAuthBusy || otpResendCooldownSeconds > 0) {
                                        return@MomentsUnifiedAuthActions
                                    }
                                    scope.launch {
                                        isAuthBusy = true
                                        authNotice = null
                                        try {
                                            when (
                                                val res =
                                                    MomentsAuthCoordinator.requestEmailOtp(
                                                        core = core,
                                                        email = otpEmail,
                                                    )
                                            ) {
                                                is MomentsEmailOtpRequestResult.InvalidInput ->
                                                    authNotice =
                                                        MomentsAuthNotice(messageVi = res.messageVi, isError = true)
                                                is MomentsEmailOtpRequestResult.ChallengeOutcome ->
                                                    when (val outcome = res.outcome) {
                                                        is EmailOtpChallengeOutcome.Sent -> {
                                                            otpChallengeId = outcome.challengeId
                                                            otpSent = true
                                                            otpResendCooldownSeconds = 60
                                                            authNotice =
                                                                MomentsAuthNotice(
                                                                    messageVi =
                                                                        "Đã gửi mã 6 số tới ${otpEmail.trim()}. " +
                                                                            "Hãy kiểm tra hộp thư.",
                                                                    isError = false,
                                                                )
                                                        }
                                                        is EmailOtpChallengeOutcome.RateLimited -> {
                                                            val retrySec =
                                                                outcome.retryAfterSeconds?.takeIf { it > 0 }
                                                            if (retrySec != null) {
                                                                otpResendCooldownSeconds =
                                                                    maxOf(otpResendCooldownSeconds, retrySec)
                                                            }
                                                            authNotice =
                                                                MomentsAuthNotice(
                                                                    messageVi = outcome.messageVi,
                                                                    isError = true,
                                                                )
                                                        }
                                                        is EmailOtpChallengeOutcome.Failed ->
                                                            authNotice =
                                                                MomentsAuthNotice(
                                                                    messageVi = outcome.messageVi,
                                                                    isError = true,
                                                                )
                                                    }
                                            }
                                        } finally {
                                            isAuthBusy = false
                                        }
                                    }
                                },
                                onSubmitEmailOtp = {
                                    if (isAuthBusy) return@MomentsUnifiedAuthActions
                                    scope.launch {
                                        isAuthBusy = true
                                        authNotice = null
                                        try {
                                            when (
                                                val res =
                                                    MomentsAuthCoordinator.submitEmailOtp(
                                                        core = core,
                                                        email = otpEmail,
                                                        code = otpCode,
                                                        challengeId = otpChallengeId,
                                                    )
                                            ) {
                                                is MomentsEmailOtpSubmitResult.InvalidInput ->
                                                    authNotice =
                                                        MomentsAuthNotice(messageVi = res.messageVi, isError = true)
                                                is MomentsEmailOtpSubmitResult.AccountOutcome ->
                                                    handleAccountOutcome(res.outcome)
                                            }
                                        } finally {
                                            isAuthBusy = false
                                        }
                                    }
                                },
                            ),
                    )
                }
            } else {
                // 2. Clean 2-tab Segmented Bar (Bạn bè | Khám phá)
                item {
                    WordwaySegmentedBar(
                        options = MomentsSection.entries.map { it.labelVi },
                        selectedIndex = if (section == MomentsSection.CIRCLE) 0 else 1,
                        onSelectIndex = { idx ->
                            section = if (idx == 0) MomentsSection.CIRCLE else MomentsSection.DISCOVER
                        },
                    )
                }

                if (momentsState.pendingSends.isNotEmpty()) {
                    item {
                        val pendingShape = RoundedCornerShape(16.dp)
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(pendingShape)
                                    .background(WordwayColors.SurfaceElevated)
                                    .border(1.2.dp, WordwayColors.BorderCrisp, pendingShape)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayText(
                                text = "${momentsState.pendingSends.size} thẻ đang chờ gửi khi có mạng",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            WordwayTonalChip(
                                text = "Thử lại",
                                selected = true,
                                onClick = {
                                    scope.launch {
                                        when (val res = core.moments.retryPendingMoments()) {
                                            is RetryPendingMomentsOutcome.Drained ->
                                                statusBanner = "Đã gửi lại ${res.result.sentCount} thẻ."
                                            is RetryPendingMomentsOutcome.Failed ->
                                                statusBanner = res.messageVi
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                if (section == MomentsSection.CIRCLE) {
                    // 3. Compact horizontal friend avatar filter strip (shown once circle has friends)
                    if (momentsState.circleFriends.isNotEmpty()) {
                        item {
                            FriendFilterStrip(
                                friends = momentsState.circleFriends,
                                selectedFriendId = filterFriendId,
                                onSelectFriend = { filterFriendId = it },
                                onSync = { syncMoments() },
                            )
                        }
                    }

                    // 4. Tinder-style Swipeable Photo-first Moments Deck
                    if (visibleInboxMoments.isEmpty()) {
                        item {
                            MomentsEmptyFeedCard(
                                friends = momentsState.circleFriends,
                                hasFilter = filterFriendId != null,
                                hasEligibleCards = eligibleCards.isNotEmpty(),
                                onClearFilter = { filterFriendId = null },
                                onInviteFriends = { activeSheet = MomentsSheet.FRIENDS },
                                onOpenSendSheet = {
                                    shareVisibility = MomentVisibility.DIRECT
                                    activeSheet = MomentsSheet.SEND
                                },
                                onOpenCamera = onOpenCamera,
                            )
                        }
                    } else if (activeCircleDeck.isEmpty()) {
                        item {
                            WordwayCard(
                                cornerRadius = 24.dp,
                                contentPadding = PaddingValues(20.dp),
                                showBottomLip = true,
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    WordwayMascotView(
                                        pose = WordwayMascotPose.FRIENDS,
                                        height = 96.dp,
                                        animated = true,
                                        showShadow = false,
                                    )
                                    WordwayText(
                                        text = "Bạn đã lướt hết thẻ từ bạn bè",
                                        style = WordwayDesign.typography.titleMedium,
                                        textAlign = TextAlign.Center,
                                    )
                                    WordwayPrimaryButton(
                                        text = "Xem lại từ đầu",
                                        icon = WordwayIconGlyph.REFRESH,
                                        tone = WordwayButtonTone.TANGERINE,
                                        compact = true,
                                        onClick = { skippedCircleIds = emptySet() },
                                    )
                                }
                            }
                        }
                    } else {
                        val topMoment = activeCircleDeck.first()
                        item(key = "circle-deck-${topMoment.momentId}") {
                            val momentLang = LanguageCode.fromIsoCode(topMoment.targetLanguage.isoCode)
                            CircleSwipeDeck(
                                moment = topMoment,
                                remainingCount = activeCircleDeck.size,
                                hapticsEnabled = hapticsEnabled,
                                isSpeaking =
                                    isTtsUtteranceActive(
                                        ttsState = ttsState,
                                        text = topMoment.term,
                                        language = momentLang,
                                    ),
                                onSpeak = {
                                    scope.launch { ttsOrchestrator.speakText(topMoment.term, momentLang) }
                                },
                                onSaveAndAdvance = {
                                    if (!topMoment.savedLocally) {
                                        scope.launch {
                                            when (
                                                val res =
                                                    core.moments.saveReceivedMomentAsCard(
                                                        momentId = topMoment.momentId,
                                                        createMissingTrack = false,
                                                    )
                                            ) {
                                                is SaveReceivedMomentOutcome.Saved ->
                                                    statusBanner = "Đã lưu thẻ '${res.card.term}'."
                                                is SaveReceivedMomentOutcome.DuplicateFound ->
                                                    statusBanner = "Thẻ đã có trong Bộ sưu tập."
                                                is SaveReceivedMomentOutcome.TrackRequired -> Unit
                                                is SaveReceivedMomentOutcome.Failed ->
                                                    statusBanner = res.messageVi
                                            }
                                        }
                                    }
                                    skippedCircleIds = skippedCircleIds + topMoment.momentId
                                },
                                onSkip = {
                                    skippedCircleIds = skippedCircleIds + topMoment.momentId
                                },
                                onOpenSafety = { safetyActionMoment = topMoment },
                            )
                        }
                    }
                } else {
                    // DISCOVER TAB — pure card stack, zero settings clutter on top!
                    if (!account.discoverEnabled) {
                        item {
                            DiscoverOptInEmptyCard(
                                onEnableDiscover = {
                                    scope.launch {
                                        when (val res = core.moments.setDiscoverEnabled(true)) {
                                            is DiscoverToggleOutcome.Updated -> {
                                                statusBanner =
                                                    when (val feedRes = core.moments.refreshDiscoverFeed()) {
                                                        is DiscoverFeedOutcome.Loaded ->
                                                            "Đã bật Khám phá (${feedRes.feedState.items.size} thẻ)."
                                                        is DiscoverFeedOutcome.Failed ->
                                                            feedRes.messageVi
                                                    }
                                            }
                                            is DiscoverToggleOutcome.Failed ->
                                                statusBanner = res.messageVi
                                        }
                                    }
                                },
                            )
                        }
                    } else if (momentsState.discoverFeed.isEmpty()) {
                        item {
                            WordwayCard(
                                cornerRadius = 24.dp,
                                contentPadding = PaddingValues(20.dp),
                                showBottomLip = true,
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    WordwayMascotView(
                                        pose = WordwayMascotPose.EXPLORE,
                                        height = 104.dp,
                                        animated = true,
                                        showShadow = false,
                                    )
                                    WordwayText(
                                        text =
                                            momentsState.discoverExhaustedNoticeVi
                                                ?: "Bạn đã xem hết thẻ mới hôm nay",
                                        style = WordwayDesign.typography.titleMedium,
                                        textAlign = TextAlign.Center,
                                    )
                                    WordwayPrimaryButton(
                                        text = "Tải thêm thẻ mới",
                                        icon = WordwayIconGlyph.REFRESH,
                                        tone = WordwayButtonTone.TANGERINE,
                                        compact = true,
                                        onClick = {
                                            scope.launch {
                                                statusBanner =
                                                    when (val feedRes = core.moments.refreshDiscoverFeed()) {
                                                        is DiscoverFeedOutcome.Loaded ->
                                                            "Đã tải ${feedRes.feedState.items.size} thẻ mới."
                                                        is DiscoverFeedOutcome.Failed ->
                                                            feedRes.messageVi
                                                    }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        val topItem = momentsState.discoverFeed.first()
                        val nextItem = momentsState.discoverFeed.getOrNull(1)
                        item(key = "discover-stack-${topItem.momentId}") {
                            val topLang = LanguageCode.fromIsoCode(topItem.targetLanguage.isoCode)
                            DiscoverCardStack(
                                item = topItem,
                                nextItem = nextItem,
                                remainingCount = momentsState.discoverFeed.size,
                                shouldPeekNudge = !hasNudgedDiscover,
                                onPeekNudgeFinished = { hasNudgedDiscover = true },
                                isSpeaking =
                                    isTtsUtteranceActive(
                                        ttsState = ttsState,
                                        text = topItem.term,
                                        language = topLang,
                                    ),
                                onSpeak = {
                                    scope.launch { ttsOrchestrator.speakText(topItem.term, topLang) }
                                },
                                onSave = {
                                    scope.launch {
                                        when (val res = core.moments.saveDiscoverMomentAsCard(topItem.momentId)) {
                                            is SaveDiscoverActionOutcome.Saved ->
                                                statusBanner = "Đã lưu thẻ '${res.card.term}'."
                                            is SaveDiscoverActionOutcome.DuplicateFound ->
                                                statusBanner = "Thẻ đã có trong Bộ sưu tập."
                                            is SaveDiscoverActionOutcome.MomentGone ->
                                                statusBanner = res.noticeVi
                                            is SaveDiscoverActionOutcome.Failed ->
                                                statusBanner = res.messageVi
                                        }
                                    }
                                },
                                onNext = {
                                    core.moments.markDiscoverMomentSeen(
                                        momentId = topItem.momentId,
                                        reason = SeenMomentReason.VIEWED,
                                    )
                                },
                                onRefresh = {
                                    scope.launch {
                                        statusBanner =
                                            when (val feedRes = core.moments.refreshDiscoverFeed()) {
                                                is DiscoverFeedOutcome.Loaded ->
                                                    "Đã làm mới (${feedRes.feedState.items.size} thẻ)."
                                                is DiscoverFeedOutcome.Failed ->
                                                    feedRes.messageVi
                                            }
                                    }
                                },
                                onReport = {
                                    scope.launch {
                                        when (
                                            val res =
                                                core.moments.reportDiscoverMoment(
                                                    momentId = topItem.momentId,
                                                    reason = MomentReportReason.NON_LEARNING_CONTENT,
                                                )
                                        ) {
                                            is MomentReportOutcome.Reported ->
                                                statusBanner = "Đã báo cáo và ẩn thẻ khỏi Khám phá."
                                            is MomentReportOutcome.Failed ->
                                                statusBanner = res.messageVi
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        // 5. Floating Compact Pill CTA ("Gửi thẻ") shown when browsing received moments
        if (account.isSignedIn &&
            section == MomentsSection.CIRCLE &&
            visibleInboxMoments.isNotEmpty()
        ) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 18.dp, bottom = 18.dp),
            ) {
                WordwayPrimaryButton(
                    text = "Gửi thẻ",
                    icon = WordwayIconGlyph.SHARE,
                    tone = WordwayButtonTone.BURNT_ORANGE,
                    compact = true,
                    modifier = Modifier.width(152.dp),
                    onClick = {
                        shareVisibility = MomentVisibility.DIRECT
                        showAdvancedSendOptions = false
                        activeSheet = MomentsSheet.SEND
                    },
                )
            }
        }
    }

    // SHEET A: Send Moment Composer Sheet
    if (activeSheet == MomentsSheet.SEND) {
        SendMomentSheet(
            eligibleCards = eligibleCards,
            friends = momentsState.circleFriends,
            shareVisibility = shareVisibility,
            selectedCardId = selectedCardId,
            selectedFriendIds = selectedFriendIds,
            selectedTtl = selectedTtl,
            applyPrivacyBlur = applyPrivacyBlur,
            showAdvancedOptions = showAdvancedSendOptions,
            isProcessingPrivacyBlur = isProcessingPrivacyBlur,
            onDismiss = { activeSheet = MomentsSheet.NONE },
            onSelectVisibility = { next ->
                shareVisibility = next
                if (next == MomentVisibility.PUBLIC) applyPrivacyBlur = true
            },
            onSelectCard = { selectedCardId = it },
            onToggleFriend = { fid ->
                selectedFriendIds =
                    if (fid in selectedFriendIds) selectedFriendIds - fid else selectedFriendIds + fid
            },
            onSelectTtl = { selectedTtl = it },
            onToggleBlur = { applyPrivacyBlur = it },
            onToggleAdvanced = { showAdvancedSendOptions = !showAdvancedSendOptions },
            onOpenFriendsSheet = { activeSheet = MomentsSheet.FRIENDS },
            onOpenCamera = {
                activeSheet = MomentsSheet.NONE
                onOpenCamera()
            },
            onSubmit = {
                val cardId = selectedCardId ?: return@SendMomentSheet
                val sourceCard = eligibleCards.firstOrNull { it.id == cardId }
                val shouldBlur = applyPrivacyBlur || shareVisibility == MomentVisibility.PUBLIC
                scope.launch {
                    isProcessingPrivacyBlur = true
                    val blurOutcome =
                        try {
                            privacyBlurProcessor.prepareMomentPhoto(
                                sourceUriString = sourceCard?.coverPhoto?.uri,
                                fallbackCardId = cardId,
                                applyPrivacyBlur = shouldBlur,
                            )
                        } finally {
                            isProcessingPrivacyBlur = false
                        }
                    val blurResult =
                        when (blurOutcome) {
                            is PrivacyBlurOutcome.Failed -> {
                                statusBanner = blurOutcome.messageVi
                                return@launch
                            }
                            is PrivacyBlurOutcome.Ready -> blurOutcome
                        }
                    if (blurResult.usedDemoFallback) {
                        statusBanner =
                            "Không tìm thấy ảnh gốc trên máy để xử lý bảo mật. Hãy chọn thẻ có ảnh chụp thật."
                        return@launch
                    }
                    val blurSummary =
                        if (shouldBlur && blurResult.totalRegionsBlurred > 0) {
                            " (đã làm mờ ${blurResult.facesDetected} khuôn mặt, ${blurResult.platesDetected} biển số)"
                        } else {
                            ""
                        }
                    if (shareVisibility == MomentVisibility.PUBLIC) {
                        when (val res = core.moments.publishPublicMoment(cardId, blurResult.payload)) {
                            is PublishPublicMomentOutcome.Published -> {
                                statusBanner =
                                    when (res.moment.moderationStatus) {
                                        MomentModerationStatus.APPROVED ->
                                            "Đã đăng thẻ lên Khám phá$blurSummary."
                                        MomentModerationStatus.PENDING ->
                                            "Thẻ đang chờ kiểm duyệt tự động$blurSummary."
                                        MomentModerationStatus.REJECTED,
                                        MomentModerationStatus.HIDDEN,
                                        -> "Chưa được duyệt: ${res.moment.rejectionReason ?: ""}"
                                    }
                                core.moments.listSentMoments()
                                activeSheet = MomentsSheet.NONE
                            }
                            is PublishPublicMomentOutcome.Failed ->
                                statusBanner = res.messageVi
                        }
                    } else {
                        when (
                            val res =
                                core.moments.sendDirectMoment(
                                    cardId = cardId,
                                    photo = blurResult.payload,
                                    recipientAccountIds = selectedFriendIds.toList(),
                                    ttl = selectedTtl,
                                )
                        ) {
                            is DirectMomentSendOutcome.Sent -> {
                                statusBanner = "Đã gửi thẻ tới bạn thân$blurSummary."
                                core.moments.listSentMoments()
                                activeSheet = MomentsSheet.NONE
                            }
                            is DirectMomentSendOutcome.QueuedOffline -> {
                                statusBanner = "Đang ngoại tuyến. Thẻ sẽ tự gửi khi có mạng."
                                core.moments.listSentMoments()
                                activeSheet = MomentsSheet.NONE
                            }
                            is DirectMomentSendOutcome.Failed ->
                                statusBanner = res.messageVi
                        }
                    }
                }
            },
        )
    }

    // SHEET B: Circle Friends Management Sheet (Invite code + Add + Remove)
    if (activeSheet == MomentsSheet.FRIENDS) {
        CircleFriendsSheet(
            circleCount = account.circleCount,
            circleLimit = account.circleLimit,
            friends = momentsState.circleFriends,
            latestInviteCode = momentsState.latestInvite?.inviteCode,
            inviteCodeInput = inviteCodeInput,
            onInviteInputChange = { inviteCodeInput = it },
            onCreateInvite = {
                scope.launch {
                    when (val res = core.moments.createFriendInvite()) {
                        is FriendInviteOutcome.Created -> {
                            statusBanner = "Mã mời của bạn: ${res.invite.inviteCode}"
                        }
                        is FriendInviteOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onAcceptInvite = {
                scope.launch {
                    when (val res = core.moments.acceptFriendInvite(inviteCodeInput)) {
                        is CircleFriendOutcome.Added -> {
                            inviteCodeInput = ""
                            selectedFriendIds = selectedFriendIds + res.friend.accountId
                            core.moments.refreshInbox()
                            statusBanner = "Đã kết bạn 2 chiều với ${res.friend.displayName}."
                        }
                        is CircleFriendOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onRemoveFriend = { friend ->
                scope.launch {
                    when (val res = core.moments.removeCircleFriend(friend.accountId)) {
                        is MomentsActionOutcome.Succeeded -> {
                            selectedFriendIds = selectedFriendIds - friend.accountId
                            statusBanner = "Đã hủy kết bạn với ${friend.displayName}."
                        }
                        is MomentsActionOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onDismiss = { activeSheet = MomentsSheet.NONE },
        )
    }

    // SHEET C: Moments Settings, Sent History & Account Controls
    if (activeSheet == MomentsSheet.SETTINGS) {
        MomentsSettingsSheet(
            displayName = account.displayName ?: "Tài khoản Moments",
            circleCount = account.circleCount,
            circleLimit = account.circleLimit,
            discoverEnabled = account.discoverEnabled,
            sentMoments = momentsState.sentMoments,
            onToggleDiscover = { enabled ->
                scope.launch {
                    when (val res = core.moments.setDiscoverEnabled(enabled)) {
                        is DiscoverToggleOutcome.Updated -> {
                            if (res.enabled) {
                                core.moments.refreshDiscoverFeed()
                                statusBanner = "Đã bật Khám phá cộng đồng."
                            } else {
                                statusBanner = "Đã tắt Khám phá cộng đồng."
                            }
                        }
                        is DiscoverToggleOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onSync = { syncMoments() },
            onWithdrawMoment = { momentId ->
                scope.launch {
                    when (val res = core.moments.withdrawMoment(momentId)) {
                        is MomentsActionOutcome.Succeeded -> {
                            core.moments.listSentMoments()
                            statusBanner = "Đã thu hồi thẻ đã gửi."
                        }
                        is MomentsActionOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onSignOut = {
                activeSheet = MomentsSheet.NONE
                scope.launch {
                    core.moments.signOut()
                    selectedFriendIds = emptySet()
                    filterFriendId = null
                    authNotice = null
                    statusBanner =
                        "Đã đăng xuất Moments. Bộ thẻ từ vựng và chuỗi ngày học ngoại tuyến của bạn vẫn giữ nguyên."
                }
            },
            onRequestDeleteAccount = {
                activeSheet = MomentsSheet.NONE
                showDeleteAccountConfirm = true
            },
            onDismiss = { activeSheet = MomentsSheet.NONE },
        )
    }

    // Safety Sheet for individual received Moment (Report / Block)
    safetyActionMoment?.let { target ->
        WordwayBottomSheet(
            title = "Tùy chọn an toàn",
            subtitle = "Thẻ '${target.term}' từ ${target.senderDisplayName}",
            badgeIcon = WordwayIconGlyph.FLAG,
            headerTint = WordwayColors.SurfaceTonal,
            onDismissRequest = { safetyActionMoment = null },
        ) {
            WordwaySecondaryButton(
                text = "Báo cáo nội dung không phù hợp",
                icon = WordwayIconGlyph.FLAG,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val mId = target.momentId
                    safetyActionMoment = null
                    scope.launch {
                        when (
                            val res =
                                core.moments.reportMoment(
                                    momentId = mId,
                                    reason = MomentReportReason.NON_LEARNING_CONTENT,
                                )
                        ) {
                            is MomentReportOutcome.Reported -> statusBanner = "Đã gửi báo cáo."
                            is MomentReportOutcome.Failed -> statusBanner = res.messageVi
                        }
                    }
                },
            )
            target.senderAccountId?.let { senderId ->
                WordwayGhostButton(
                    text = "Chặn ${target.senderDisplayName}",
                    isDanger = true,
                    onClick = {
                        val name = target.senderDisplayName
                        safetyActionMoment = null
                        scope.launch {
                            when (val res = core.moments.blockSender(senderId, name)) {
                                is BlockSenderActionOutcome.Blocked ->
                                    statusBanner =
                                        "Đã chặn $name và ẩn danh ${res.outcome.savedCardsAnonymized} thẻ đã lưu."
                                is BlockSenderActionOutcome.Failed ->
                                    statusBanner = res.messageVi
                            }
                        }
                    },
                )
            }
        }
    }

    // Confirmation dialog before deleting Moments account
    if (showDeleteAccountConfirm) {
        WordwayDialog(
            title = "Xóa tài khoản Moments?",
            onDismissRequest = { showDeleteAccountConfirm = false },
            confirmText = "Xóa tài khoản",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = {
                showDeleteAccountConfirm = false
                scope.launch {
                    when (val res = core.moments.deleteAccount()) {
                        is DeleteMomentsAccountOutcome.Deleted -> {
                            selectedFriendIds = emptySet()
                            filterFriendId = null
                            statusBanner =
                                "Đã xóa tài khoản Moments. Bộ thẻ học ngoại tuyến của bạn vẫn giữ nguyên."
                        }
                        is DeleteMomentsAccountOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            dismissText = "Giữ lại",
            badgePose = WordwayMascotPose.WAVE_BYE,
            headerTint = WordwayColors.DangerSoft,
        ) {
            WordwayText(
                text = "Xóa tài khoản và thẻ đã gửi qua Moments. Bộ thẻ trên máy không bị ảnh hưởng.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }

    momentsState.missingTrackRequirement?.let { req ->
        val missingLangName = WordwayDisplayLabels.targetLanguageNameVi(req.targetLanguage)
        WordwayDialog(
            title = "Thêm $missingLangName?",
            onDismissRequest = { core.moments.dismissMissingTrackRequirement() },
            confirmText = "Thêm & lưu",
            confirmTone = WordwayButtonTone.SUCCESS,
            onConfirm = {
                core.moments.dismissMissingTrackRequirement()
                scope.launch {
                    when (
                        val res =
                            core.moments.saveReceivedMomentAsCard(
                                req.momentId,
                                createMissingTrack = true,
                            )
                    ) {
                        is SaveReceivedMomentOutcome.Saved ->
                            statusBanner = "Đã thêm $missingLangName và lưu thẻ."
                        is SaveReceivedMomentOutcome.DuplicateFound ->
                            statusBanner = "Thẻ đã có trong Bộ sưu tập."
                        is SaveReceivedMomentOutcome.TrackRequired -> Unit
                        is SaveReceivedMomentOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            dismissText = "Để sau",
            badgePose = WordwayMascotPose.BOOK,
            headerTint = WordwayColors.HeroMintBg,
        ) {
            WordwayText(
                text =
                    "Thẻ này thuộc $missingLangName mà bạn chưa bật học. " +
                        "Wordway sẽ tạo bộ thẻ riêng cho ngôn ngữ này và lưu thẻ ngay.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun FriendFilterStrip(
    friends: List<CircleFriend>,
    selectedFriendId: String?,
    onSelectFriend: (String?) -> Unit,
    onSync: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayTonalChip(
                text = "Tất cả",
                selected = selectedFriendId == null,
                onClick = { onSelectFriend(null) },
            )
            friends.forEach { friend ->
                WordwayTonalChip(
                    text = friend.displayName,
                    selected = selectedFriendId == friend.accountId,
                    onClick = { onSelectFriend(friend.accountId) },
                )
            }
        }
        WordwayIconButton(
            glyph = WordwayIconGlyph.REFRESH,
            onClick = onSync,
            size = 44.dp,
            cornerRadius = 12.dp,
            contentDescription = "Làm mới",
        )
    }
}

@Composable
private fun CircleSwipeDeck(
    moment: CachedMoment,
    remainingCount: Int,
    hapticsEnabled: Boolean,
    isSpeaking: Boolean,
    onSpeak: () -> Unit,
    onSaveAndAdvance: () -> Unit,
    onSkip: () -> Unit,
    onOpenSafety: () -> Unit,
) {
    val cardShape = RoundedCornerShape(26.dp)
    val deckShape = RoundedCornerShape(26.dp)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (remainingCount >= 3) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                            .padding(top = 20.dp)
                            .height(352.dp)
                            .clip(deckShape)
                            .background(WordwayColors.StackPeekBack)
                            .border(1.5.dp, WordwayColors.BorderCrisp, deckShape),
                )
            }
            if (remainingCount >= 2) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(top = 10.dp)
                            .height(352.dp)
                            .clip(deckShape)
                            .background(WordwayColors.StackPeekMid)
                            .border(1.5.dp, WordwayColors.BorderCrisp, deckShape),
                )
            }

            SwipeableMomentCard(
                cardKey = moment.momentId,
                rightStampText = if (moment.savedLocally) "ĐÃ LƯU" else "LƯU THẺ",
                leftStampText = "TIẾP THEO",
                hapticsEnabled = hapticsEnabled,
                onSwipeRight = onSaveAndAdvance,
                onSwipeLeft = onSkip,
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(352.dp)
                            .clip(cardShape)
                            .background(WordwayColors.SurfaceTonal)
                            .border(2.dp, WordwayColors.BorderCrisp, cardShape),
                ) {
                    WordwayPhotoVisual(
                        photoUri = moment.photoUrl,
                        label = moment.term,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 26.dp,
                        containerColor = WordwayColors.SurfaceTonal,
                        withBottomScrim = true,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp).align(Alignment.TopCenter),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(WordwayColors.CameraGlass)
                                        .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(16.dp))
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                WordwayText(
                                    text = moment.senderDisplayName,
                                    style = WordwayDesign.typography.labelChip,
                                    color = WordwayColors.InkOnDark,
                                )
                            }
                            WordwayPillTag(
                                text = moment.targetLanguage.isoCode.uppercase(),
                                background = WordwayColors.CameraGlass,
                                contentColor = WordwayColors.InkOnDark,
                                borderColor = WordwayColors.CameraGlassStroke,
                            )
                            if (moment.savedLocally) {
                                WordwayPillTag(
                                    text = "Đã lưu",
                                    icon = WordwayIconGlyph.CHECK,
                                    background = WordwayColors.ActionGreenSoft,
                                    contentColor = WordwayColors.PamGoodInk,
                                    borderColor = null,
                                )
                            }
                        }

                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.CameraGlass)
                                    .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                                    .semantics { contentDescription = "Tùy chọn an toàn và báo cáo" }
                                    .clickable(onClick = onOpenSafety),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.FLAG,
                                tint = WordwayColors.InkOnDark.copy(alpha = 0.86f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp).align(Alignment.BottomCenter),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            WordwayText(
                                text = moment.term,
                                style = WordwayDesign.typography.headlineLarge,
                                color = WordwayColors.InkOnDark,
                            )
                            WordwayText(
                                text = formatSenseAndPhonetic(moment.sense, moment.phonetic),
                                style = WordwayDesign.typography.bodyMedium,
                                color = WordwayColors.InkOnDark.copy(alpha = 0.92f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.BrandTangerine)
                                    .border(2.dp, WordwayColors.SurfaceElevated, CircleShape)
                                    .semantics { contentDescription = "Nghe phát âm từ" }
                                    .clickable(onClick = onSpeak),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwaySpeakerGlyph(
                                isActive = isSpeaking,
                                tint = WordwayColors.InkPrimary,
                                iconSize = 20.dp,
                            )
                        }
                    }
                }
            }
        }

        SwipeHintBar(remainingCount = remainingCount, leftLabel = "thẻ tiếp")
    }
}

@Composable
private fun SwipeHintBar(
    remainingCount: Int,
    leftLabel: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayText(
            text = "Quẹt trái $leftLabel, quẹt phải lưu thẻ",
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkSecondary,
        )
        WordwayText(
            text = "1/$remainingCount",
            style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
            color = WordwayColors.ActionOrangeInk,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SwipeableMomentCard(
    cardKey: String,
    rightStampText: String,
    leftStampText: String,
    hapticsEnabled: Boolean,
    onSwipeRight: () -> Unit,
    onSwipeLeft: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val density = LocalDensity.current
    val offsetX = remember(cardKey) { Animatable(0f) }
    val thresholdPx = with(density) { 108.dp.toPx() }
    var isCommitting by remember(cardKey) { mutableStateOf(false) }

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    translationX = offsetX.value
                    rotationZ = (offsetX.value / 24f).coerceIn(-14f, 14f)
                }.pointerInput(cardKey) {
                    detectHorizontalDragGestures(
                        onDragCancel = {
                            if (!isCommitting) {
                                scope.launch {
                                    offsetX.animateTo(
                                        0f,
                                        spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                }
                            }
                        },
                        onDragEnd = {
                            if (isCommitting) return@detectHorizontalDragGestures
                            val currentX = offsetX.value
                            when {
                                currentX >= thresholdPx -> {
                                    isCommitting = true
                                    WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                    scope.launch {
                                        offsetX.animateTo(1200f, tween(190))
                                        onSwipeRight()
                                    }
                                }
                                currentX <= -thresholdPx -> {
                                    isCommitting = true
                                    WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                                    scope.launch {
                                        offsetX.animateTo(-1200f, tween(190))
                                        onSwipeLeft()
                                    }
                                }
                                else -> {
                                    scope.launch {
                                        offsetX.animateTo(
                                            0f,
                                            spring(
                                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                        )
                                    }
                                }
                            }
                        },
                    ) { change, dragAmount ->
                        if (isCommitting) return@detectHorizontalDragGestures
                        if (abs(dragAmount) > 0f) {
                            change.consume()
                            scope.launch {
                                offsetX.snapTo(offsetX.value + dragAmount)
                            }
                        }
                    }
                },
    ) {
        content()

        val rightAlpha = ((offsetX.value - 24f) / (thresholdPx - 24f)).coerceIn(0f, 1f)
        if (rightAlpha > 0.02f) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 24.dp, top = 70.dp)
                        .alpha(rightAlpha)
                        .graphicsLayer { rotationZ = -12f }
                        .clip(RoundedCornerShape(12.dp))
                        .background(WordwayColors.ActionGreenSoft.copy(alpha = 0.92f))
                        .border(2.5.dp, WordwayColors.ActionGreenPrimary, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                WordwayText(
                    text = rightStampText,
                    style = WordwayDesign.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = WordwayColors.PamGoodInk,
                )
            }
        }

        val leftAlpha = ((-offsetX.value - 24f) / (thresholdPx - 24f)).coerceIn(0f, 1f)
        if (leftAlpha > 0.02f) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 24.dp, top = 70.dp)
                        .alpha(leftAlpha)
                        .graphicsLayer { rotationZ = 12f }
                        .clip(RoundedCornerShape(12.dp))
                        .background(WordwayColors.DangerSoft.copy(alpha = 0.92f))
                        .border(2.5.dp, WordwayColors.DangerPrimary, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                WordwayText(
                    text = leftStampText,
                    style = WordwayDesign.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = WordwayColors.DangerInk,
                )
            }
        }
    }
}

@Composable
private fun MomentsEmptyFeedCard(
    friends: List<CircleFriend>,
    hasFilter: Boolean,
    hasEligibleCards: Boolean,
    onClearFilter: () -> Unit,
    onInviteFriends: () -> Unit,
    onOpenSendSheet: () -> Unit,
    onOpenCamera: () -> Unit,
) {
    WordwayCard(
        cornerRadius = 26.dp,
        containerColor = WordwayColors.HeroPeachBg,
        borderColor = WordwayColors.BorderTonal,
        lipColor = WordwayColors.BlobPeach,
        contentPadding = PaddingValues(22.dp),
        showBottomLip = true,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.FRIENDS,
                height = 116.dp,
                animated = true,
                showShadow = true,
                showSparkles = false,
            )
            when {
                hasFilter -> {
                    WordwayText(
                        text = "Bạn này chưa gửi thẻ nào",
                        style = WordwayDesign.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    WordwaySecondaryButton(
                        text = "Xem tất cả bạn bè",
                        compact = true,
                        onClick = onClearFilter,
                    )
                }
                friends.isEmpty() -> {
                    WordwayText(
                        text = "Học từ cùng nhóm bạn thân",
                        style = WordwayDesign.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    WordwayText(
                        text =
                            "Mời tối đa 20 người bạn để chia sẻ ảnh từ vựng ngay trên màn hình chính.",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                        textAlign = TextAlign.Center,
                    )
                    WordwayPrimaryButton(
                        text = "Mời bạn đầu tiên",
                        icon = WordwayIconGlyph.PLUS,
                        tone = WordwayButtonTone.BURNT_ORANGE,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onInviteFriends,
                    )
                }
                else -> {
                    val firstName = friends.first().displayName
                    WordwayText(
                        text = "Chưa có Moment mới",
                        style = WordwayDesign.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    WordwayText(
                        text =
                            "Hãy mở màn bằng cách gửi 1 thẻ từ vựng kèm ảnh chụp cho $firstName nhé!",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                        textAlign = TextAlign.Center,
                    )
                    if (hasEligibleCards) {
                        WordwayPrimaryButton(
                            text = "Gửi thẻ cho $firstName",
                            icon = WordwayIconGlyph.SHARE,
                            tone = WordwayButtonTone.BURNT_ORANGE,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = onOpenSendSheet,
                        )
                    } else {
                        WordwayPrimaryButton(
                            text = "Chụp vật đầu tiên",
                            icon = WordwayIconGlyph.CAMERA,
                            tone = WordwayButtonTone.BURNT_ORANGE,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = onOpenCamera,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverOptInEmptyCard(onEnableDiscover: () -> Unit) {
    WordwayCard(
        cornerRadius = 26.dp,
        containerColor = WordwayColors.HeroMintBg,
        borderColor = WordwayColors.ActionGreenPrimary.copy(alpha = 0.32f),
        lipColor = WordwayColors.BlobSage,
        contentPadding = PaddingValues(22.dp),
        showBottomLip = true,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.EXPLORE,
                height = 116.dp,
                animated = true,
                showShadow = true,
                showSparkles = false,
            )
            WordwayText(
                text = "Khám phá từ vựng đời thực",
                style = WordwayDesign.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            WordwayText(
                text = "Xem và lưu thẻ từ cộng đồng. Bộ thẻ của bạn luôn riêng tư.",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
                textAlign = TextAlign.Center,
            )
            WordwayPrimaryButton(
                text = "Bật Khám phá",
                icon = WordwayIconGlyph.HEART,
                tone = WordwayButtonTone.SUCCESS,
                modifier = Modifier.fillMaxWidth(),
                onClick = onEnableDiscover,
            )
        }
    }
}

@Composable
private fun SendMomentSheet(
    eligibleCards: List<Card>,
    friends: List<CircleFriend>,
    shareVisibility: MomentVisibility,
    selectedCardId: String?,
    selectedFriendIds: Set<String>,
    selectedTtl: DirectMomentTtl,
    applyPrivacyBlur: Boolean,
    showAdvancedOptions: Boolean,
    isProcessingPrivacyBlur: Boolean,
    onDismiss: () -> Unit,
    onSelectVisibility: (MomentVisibility) -> Unit,
    onSelectCard: (String) -> Unit,
    onToggleFriend: (String) -> Unit,
    onSelectTtl: (DirectMomentTtl) -> Unit,
    onToggleBlur: (Boolean) -> Unit,
    onToggleAdvanced: () -> Unit,
    onOpenFriendsSheet: () -> Unit,
    onOpenCamera: () -> Unit,
    onSubmit: () -> Unit,
) {
    val canSubmit =
        !isProcessingPrivacyBlur &&
            selectedCardId != null &&
            (shareVisibility == MomentVisibility.PUBLIC || selectedFriendIds.isNotEmpty())

    WordwayBottomSheet(
        title = "Gửi Moment",
        subtitle = "Chia sẻ thẻ từ vựng kèm ảnh chụp thực tế",
        badgeIcon = WordwayIconGlyph.SHARE,
        headerTint = WordwayColors.HeroPeachBg,
        onDismissRequest = onDismiss,
        footer = {
            WordwayPrimaryButton(
                text =
                    when {
                        isProcessingPrivacyBlur -> "Đang xử lý làm mờ ảnh..."
                        shareVisibility == MomentVisibility.PUBLIC -> "Đăng lên Khám phá"
                        else -> "Gửi ngay"
                    },
                icon = WordwayIconGlyph.SHARE,
                tone = WordwayButtonTone.SUCCESS,
                enabled = canSubmit,
                modifier = Modifier.fillMaxWidth(),
                onClick = onSubmit,
            )
        },
    ) {
        // 1. Destination pill switcher
        WordwaySegmentedBar(
            options = listOf("Bạn thân", "Khám phá"),
            selectedIndex = if (shareVisibility == MomentVisibility.DIRECT) 0 else 1,
            onSelectIndex = { idx ->
                onSelectVisibility(if (idx == 0) MomentVisibility.DIRECT else MomentVisibility.PUBLIC)
            },
        )

        // 2. Visual Card Picker (thumbnail + term)
        WordwayText(
            text = "Chọn thẻ từ vựng",
            style = WordwayDesign.typography.titleSmall,
        )
        if (eligibleCards.isEmpty()) {
            WordwayCard(cornerRadius = 16.dp, contentPadding = PaddingValues(14.dp)) {
                WordwayText(
                    text =
                        if (shareVisibility == MomentVisibility.PUBLIC) {
                            "Chỉ thẻ chụp từ Camera mới đăng được lên Khám phá."
                        } else {
                            "Chưa có thẻ nào. Hãy chụp vật đầu tiên nhé."
                        },
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
                WordwaySecondaryButton(
                    text = "Mở Camera chụp ngay",
                    icon = WordwayIconGlyph.CAMERA,
                    compact = true,
                    onClick = onOpenCamera,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                eligibleCards.take(10).forEach { card ->
                    val picked = selectedCardId == card.id
                    val shape = RoundedCornerShape(16.dp)
                    Column(
                        modifier =
                            Modifier
                                .width(104.dp)
                                .clip(shape)
                                .background(
                                    if (picked) WordwayColors.HeroPeachBg else WordwayColors.SurfaceElevated,
                                ).border(
                                    width = if (picked) 2.dp else 1.5.dp,
                                    color =
                                        if (picked) {
                                            WordwayColors.ActionOrangePrimary
                                        } else {
                                            WordwayColors.BorderCrisp
                                        },
                                    shape = shape,
                                ).clickable { onSelectCard(card.id) }
                                .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        WordwayPhotoVisual(
                            photoUri = card.coverPhoto?.uri,
                            label = card.term,
                            cornerRadius = 10.dp,
                            modifier = Modifier.fillMaxWidth().height(64.dp),
                        )
                        WordwayText(
                            text = card.term,
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = if (picked) WordwayColors.ActionOrangeInk else WordwayColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 3. Recipients (Direct only)
        if (shareVisibility == MomentVisibility.DIRECT) {
            WordwayText(
                text = "Gửi tới",
                style = WordwayDesign.typography.titleSmall,
            )
            if (friends.isEmpty()) {
                WordwaySecondaryButton(
                    text = "Mời bạn thân vào Vòng bạn bè",
                    icon = WordwayIconGlyph.PLUS,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onOpenFriendsSheet,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    friends.forEach { friend ->
                        val picked = friend.accountId in selectedFriendIds
                        WordwayTonalChip(
                            text = friend.displayName,
                            icon = if (picked) WordwayIconGlyph.CHECK else null,
                            selected = picked,
                            onClick = { onToggleFriend(friend.accountId) },
                        )
                    }
                }
            }

            // 4. Compact expandable summary for TTL & Privacy Blur
            val ttlVi = WordwayDisplayLabels.directMomentTtlVi(selectedTtl)
            val blurVi = if (applyPrivacyBlur) "Làm mờ mặt/biển số" else "Không làm mờ"
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.CanvasCream)
                        .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                        .clickable(onClick = onToggleAdvanced)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayText(
                    text = "Tùy chọn: $ttlVi, $blurVi",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkSecondary,
                )
                WordwayIcon(
                    glyph = if (showAdvancedOptions) WordwayIconGlyph.CHEVRON_UP else WordwayIconGlyph.CHEVRON_DOWN,
                    tint = WordwayColors.InkSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }

            if (showAdvancedOptions) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DirectMomentTtl.entries.forEach { ttl ->
                            WordwayTonalChip(
                                text = WordwayDisplayLabels.directMomentTtlVi(ttl),
                                selected = selectedTtl == ttl,
                                onClick = { onSelectTtl(ttl) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Làm mờ khuôn mặt & biển số",
                            style = WordwayDesign.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        WordwayToggle(
                            checked = applyPrivacyBlur,
                            onCheckedChange = onToggleBlur,
                        )
                    }
                }
            }
        } else {
            WordwayText(
                text = "Tự động làm mờ khuôn mặt & biển số trước khi đăng.",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun CircleFriendsSheet(
    circleCount: Int,
    circleLimit: Int,
    friends: List<CircleFriend>,
    latestInviteCode: String?,
    inviteCodeInput: String,
    onInviteInputChange: (String) -> Unit,
    onCreateInvite: () -> Unit,
    onAcceptInvite: () -> Unit,
    onRemoveFriend: (CircleFriend) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val toast = LocalWordwayToast.current
    val hapticsEnabled = LocalWordwayHapticsEnabled.current
    var copiedCode by remember(latestInviteCode) { mutableStateOf(false) }

    LaunchedEffect(copiedCode) {
        if (copiedCode) {
            delay(2_000L)
            copiedCode = false
        }
    }

    fun copyInviteCode(code: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Wordway invite code", code))
        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
        copiedCode = true
        toast.show("Đã sao chép mã mời $code", WordwayToastKind.SUCCESS)
    }

    WordwayBottomSheet(
        title = "Vòng bạn bè ($circleCount/$circleLimit)",
        subtitle = "Kết nối bằng mã mời để chia sẻ ảnh từ vựng",
        badgeIcon = WordwayIconGlyph.PLUS,
        headerTint = WordwayColors.HeroMintBg,
        onDismissRequest = onDismiss,
    ) {
        WordwayPrimaryButton(
            text = "Tạo mã mời mới",
            icon = WordwayIconGlyph.PLUS,
            tone = WordwayButtonTone.TANGERINE,
            compact = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = onCreateInvite,
        )

        latestInviteCode?.let { code ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(WordwayColors.HeroPeachBg)
                        .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(16.dp))
                        .clickable { copyInviteCode(code) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    WordwayText(
                        text = "Mã mời của bạn",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.InkSecondary,
                    )
                    WordwayText(
                        text = code,
                        style = WordwayDesign.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.ExtraBold,
                        color = WordwayColors.ActionOrangeInk,
                    )
                }
                val copyBg =
                    if (copiedCode) WordwayColors.ActionGreenSoft else WordwayColors.SurfaceElevated
                val copyBorder =
                    if (copiedCode) WordwayColors.ActionGreenPrimary else WordwayColors.BorderTonal
                val copyInk =
                    if (copiedCode) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk
                Row(
                    modifier =
                        Modifier
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(copyBg)
                            .border(1.2.dp, copyBorder, RoundedCornerShape(12.dp))
                            .semantics { contentDescription = "Sao chép mã mời" }
                            .clickable { copyInviteCode(code) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayIcon(
                        glyph = if (copiedCode) WordwayIconGlyph.CHECK else WordwayIconGlyph.COPY,
                        tint = copyInk,
                        modifier = Modifier.size(16.dp),
                    )
                    WordwayText(
                        text = if (copiedCode) "Đã chép" else "Sao chép",
                        style = WordwayDesign.typography.labelChip,
                        fontWeight = FontWeight.Bold,
                        color = copyInk,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            WordwayTextField(
                value = inviteCodeInput,
                onValueChange = onInviteInputChange,
                label = "Nhập mã mời bạn",
                placeholder = "Nhập mã mời từ bạn bè",
                modifier = Modifier.weight(1f),
            )
            WordwayPrimaryButton(
                text = "Kết bạn",
                tone = WordwayButtonTone.SUCCESS,
                compact = true,
                enabled = inviteCodeInput.isNotBlank(),
                modifier = Modifier.width(104.dp),
                onClick = onAcceptInvite,
            )
        }

        if (friends.isEmpty()) {
            WordwayText(
                text = "Chia sẻ mã mời của bạn hoặc nhập mã của bạn bè để kết nối vòng tròn.",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
        } else {
            WordwayDivider()
            friends.forEach { friend ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(WordwayColors.CanvasCream)
                            .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayText(friend.displayName, style = WordwayDesign.typography.titleSmall)
                    WordwayGhostButton(
                        text = "Hủy bạn",
                        isDanger = true,
                        onClick = { onRemoveFriend(friend) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MomentsSettingsSheet(
    displayName: String,
    circleCount: Int,
    circleLimit: Int,
    discoverEnabled: Boolean,
    sentMoments: List<SentMomentItem>,
    onToggleDiscover: (Boolean) -> Unit,
    onSync: () -> Unit,
    onWithdrawMoment: (String) -> Unit,
    onSignOut: () -> Unit,
    onRequestDeleteAccount: () -> Unit,
    onDismiss: () -> Unit,
) {
    WordwayBottomSheet(
        title = "Cài đặt Moments",
        subtitle = "Vòng bạn bè, đồng bộ & tài khoản",
        badgeIcon = WordwayIconGlyph.SETTINGS,
        headerTint = WordwayColors.SurfaceTonal,
        onDismissRequest = onDismiss,
    ) {
        // 1. Account Summary Card
        WordwayCard(
            cornerRadius = 18.dp,
            containerColor = WordwayColors.HeroPeachBg,
            borderColor = WordwayColors.BorderTonal,
            contentPadding = PaddingValues(14.dp),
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
                            .background(WordwayColors.ActionOrangePrimary),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayText(
                        text = WordwayUiTextFormatters.monogramInitialFor(displayName),
                        style = WordwayDesign.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = WordwayColors.InkOnDark,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    WordwayText(
                        text = displayName,
                        style = WordwayDesign.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    WordwayText(
                        text = "$circleCount/$circleLimit bạn thân",
                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                }
                WordwayPillTag(
                    text = "Đang bật",
                    icon = WordwayIconGlyph.CHECK,
                    background = WordwayColors.ActionGreenSoft,
                    contentColor = WordwayColors.PamGoodInk,
                    borderColor = null,
                )
            }
        }

        // 2. Privacy & Sync Section
        WordwayText(
            text = "Quyền riêng tư & đồng bộ",
            style = WordwayDesign.typography.labelChip,
            color = WordwayColors.InkSecondary,
        )
        WordwayCard(
            cornerRadius = 18.dp,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WordwayText("Khám phá cộng đồng", style = WordwayDesign.typography.titleSmall)
                    WordwayText(
                        text = "Xem và chia sẻ thẻ công khai",
                        style = WordwayDesign.typography.labelNav,
                        color = WordwayColors.InkSecondary,
                    )
                }
                Spacer(Modifier.width(10.dp))
                WordwayToggle(checked = discoverEnabled, onCheckedChange = onToggleDiscover)
            }

            WordwayDivider()

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onSync)
                        .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(WordwayColors.HeroMintBg),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.REFRESH,
                        tint = WordwayColors.ActionGreenPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WordwayText("Đồng bộ hộp thư & widget", style = WordwayDesign.typography.titleSmall)
                    WordwayText(
                        text = "Cập nhật thẻ bạn bè mới nhất",
                        style = WordwayDesign.typography.labelNav,
                        color = WordwayColors.InkSecondary,
                    )
                }
                WordwayIcon(
                    glyph = WordwayIconGlyph.FORWARD,
                    tint = WordwayColors.InkTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        // 3. Sent Moments Section
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayText(
                text = "Thẻ đã gửi",
                style = WordwayDesign.typography.labelChip,
                color = WordwayColors.InkSecondary,
            )
            WordwayPillTag(
                text = "${sentMoments.size}",
                background = WordwayColors.SurfaceTonal,
                contentColor = WordwayColors.ActionOrangeInk,
                borderColor = WordwayColors.BorderTonal,
                tabularNums = true,
            )
        }
        if (sentMoments.isEmpty()) {
            WordwayCard(
                cornerRadius = 18.dp,
                containerColor = WordwayColors.CanvasCream,
                contentPadding = PaddingValues(14.dp),
            ) {
                WordwayText(
                    text = "Bạn chưa gửi thẻ Moments nào.",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        } else {
            WordwayCard(
                cornerRadius = 18.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                val visibleSent = sentMoments.take(6)
                visibleSent.forEachIndexed { idx, sent ->
                    val visibilityLabel =
                        if (sent.moment.visibility == MomentVisibility.PUBLIC) {
                            "Khám phá"
                        } else {
                            "Bạn thân"
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayPhotoVisual(
                            photoUri = sent.moment.photoUrl,
                            label = sent.moment.term,
                            modifier = Modifier.size(44.dp),
                            cornerRadius = 12.dp,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            WordwayText(
                                text = sent.moment.term,
                                style = WordwayDesign.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            WordwayText(
                                text = "${sent.saveCount} lượt lưu ($visibilityLabel)",
                                style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                        }
                        Box(
                            modifier =
                                Modifier
                                    .heightIn(min = 44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(WordwayColors.DangerSoft)
                                    .clickable { onWithdrawMoment(sent.moment.momentId) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayText(
                                text = "Thu hồi",
                                style = WordwayDesign.typography.labelChip,
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.DangerInk,
                            )
                        }
                    }
                    if (idx < visibleSent.lastIndex) {
                        WordwayDivider()
                    }
                }
            }
        }

        // 4. Account Management Section
        WordwayText(
            text = "Tài khoản",
            style = WordwayDesign.typography.labelChip,
            color = WordwayColors.InkSecondary,
        )
        WordwayCard(
            cornerRadius = 18.dp,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onSignOut)
                        .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(WordwayColors.SurfaceTonal),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.BACK,
                        tint = WordwayColors.InkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WordwayText("Đăng xuất Moments", style = WordwayDesign.typography.titleSmall)
                    WordwayText(
                        text = "Bộ thẻ ngoại tuyến vẫn giữ nguyên",
                        style = WordwayDesign.typography.labelNav,
                        color = WordwayColors.InkSecondary,
                    )
                }
                WordwayIcon(
                    glyph = WordwayIconGlyph.FORWARD,
                    tint = WordwayColors.InkTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }

            WordwayDivider()

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onRequestDeleteAccount)
                        .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(WordwayColors.DangerSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.TRASH,
                        tint = WordwayColors.DangerInk,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WordwayText(
                        text = "Xóa tài khoản Moments",
                        style = WordwayDesign.typography.titleSmall,
                        color = WordwayColors.DangerInk,
                    )
                    WordwayText(
                        text = "Xóa vĩnh viễn tài khoản và dữ liệu Moments",
                        style = WordwayDesign.typography.labelNav,
                        color = WordwayColors.InkSecondary,
                    )
                }
            }
        }
    }
}

private data class MomentsUnifiedAuthState(
    val otpEmail: String,
    val otpCode: String,
    val otpSent: Boolean,
    val otpResendCooldownSeconds: Int,
    val isAuthBusy: Boolean,
    val authNotice: MomentsAuthNotice?,
)

private data class MomentsUnifiedAuthActions(
    val onBack: (() -> Unit)?,
    val onDismissAuthNotice: () -> Unit,
    val onContinueWithGoogle: () -> Unit,
    val onOtpEmailChange: (String) -> Unit,
    val onOtpCodeChange: (String) -> Unit,
    val onRequestEmailOtp: () -> Unit,
    val onSubmitEmailOtp: () -> Unit,
)

@Composable
private fun MomentsAuthCanvas(
    state: MomentsUnifiedAuthState,
    actions: MomentsUnifiedAuthActions,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        actions.onBack?.let { backAction ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayIconButton(
                    glyph = WordwayIconGlyph.BACK,
                    onClick = backAction,
                    size = 44.dp,
                    cornerRadius = 14.dp,
                    contentDescription = "Quay lại",
                )
            }
        }

        // Clean full-canvas hero header (single unified auth screen per ADR-0012)
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.FRIENDS,
                height = 88.dp,
                animated = true,
                showShadow = false,
            )
            WordwayText(
                text = "Đăng nhập hoặc tạo Moments",
                style = WordwayDesign.typography.headlineSmall,
                color = WordwayColors.InkPrimary,
                textAlign = TextAlign.Center,
            )
            WordwayText(
                text = "Kết nối vòng bạn bè và chia sẻ thẻ từ vựng.",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
                textAlign = TextAlign.Center,
            )
        }

        state.authNotice?.let { notice ->
            WordwayInlineFeedback(
                text = notice.messageVi,
                isError = notice.isError,
                modifier = Modifier.clickable(onClick = actions.onDismissAuthNotice),
            )
        }

        // Email OTP immediately visible at top (zero extra toggle)
        WordwayText(
            text = "Tiếp tục bằng Email OTP",
            style = WordwayDesign.typography.titleSmall,
            color = WordwayColors.InkPrimary,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            WordwayTextField(
                value = state.otpEmail,
                onValueChange = actions.onOtpEmailChange,
                label = "Email của bạn",
                placeholder = "minh@example.com",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.weight(1f),
            )
            val sendOtpLabel =
                when {
                    state.otpResendCooldownSeconds > 0 -> "${state.otpResendCooldownSeconds}s"
                    state.otpSent -> "Gửi lại"
                    else -> "Gửi mã"
                }
            WordwaySecondaryButton(
                text = sendOtpLabel,
                enabled = !state.isAuthBusy && state.otpResendCooldownSeconds == 0,
                compact = false,
                modifier = Modifier.width(108.dp),
                onClick = actions.onRequestEmailOtp,
            )
        }

        WordwayTextField(
            value = state.otpCode,
            onValueChange = actions.onOtpCodeChange,
            label = "Mã xác thực 6 số",
            placeholder = "Nhập 6 chữ số từ email",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            tabularNums = true,
        )

        WordwayPrimaryButton(
            text = if (state.isAuthBusy) "Đang xác thực..." else "Tiếp tục",
            tone = WordwayButtonTone.BURNT_ORANGE,
            enabled = !state.isAuthBusy,
            modifier = Modifier.fillMaxWidth(),
            onClick = actions.onSubmitEmailOtp,
        )

        // Crisp horizontal "— hoặc —" divider
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(modifier = Modifier.weight(1f).height(1.dp).background(WordwayColors.BorderCrisp))
            WordwayText(
                text = "hoặc",
                style = WordwayDesign.typography.labelChip,
                color = WordwayColors.InkTertiary,
            )
            Box(modifier = Modifier.weight(1f).height(1.dp).background(WordwayColors.BorderCrisp))
        }

        // Separated crisp white 3D tactile Google Sign-In button with authentic 4-color "G" vector
        WordwayGoogleSignInButton(
            text = if (state.isAuthBusy) "Đang xác thực..." else "Tiếp tục với Google",
            enabled = !state.isAuthBusy,
            modifier = Modifier.fillMaxWidth(),
            onClick = actions.onContinueWithGoogle,
        )
    }
}

@Composable
private fun DiscoverCardStack(
    item: DiscoverMoment,
    nextItem: DiscoverMoment? = null,
    remainingCount: Int,
    shouldPeekNudge: Boolean = false,
    onPeekNudgeFinished: () -> Unit = {},
    isSpeaking: Boolean = false,
    onSpeak: () -> Unit,
    onSave: () -> Unit,
    onNext: () -> Unit,
    onRefresh: () -> Unit,
    onReport: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val density = LocalDensity.current
    val hapticsEnabled = LocalWordwayHapticsEnabled.current
    val sourceBadge = if (item.isOfficialSeed) "Từ Wordway" else item.senderDisplayName
    val deckShape = RoundedCornerShape(28.dp)

    val cardHeight = 368.dp
    val offsetX = remember(item.momentId) { Animatable(0f) }
    val thresholdPx = with(density) { 108.dp.toPx() }
    var isCommitting by remember(item.momentId) { mutableStateOf(false) }
    var crossedThresholdHaptic by remember(item.momentId) { mutableStateOf(false) }
    var userInteracted by remember(item.momentId) { mutableStateOf(false) }

    val dragProgress = (offsetX.value / thresholdPx).coerceIn(-1f, 1f)
    val rightProgress = dragProgress.coerceAtLeast(0f)
    val leftProgress = (-dragProgress).coerceAtLeast(0f)
    val absProgress = abs(dragProgress)

    // One-time subtle directional peek on opening Discover so swipe behavior is learned purely visually
    LaunchedEffect(item.momentId, shouldPeekNudge) {
        if (!shouldPeekNudge || isCommitting) return@LaunchedEffect
        delay(450L)
        if (userInteracted || isCommitting) return@LaunchedEffect
        val rightNudge = with(density) { 30.dp.toPx() }
        val leftNudge = with(density) { -24.dp.toPx() }
        offsetX.animateTo(rightNudge, tween(210))
        if (!userInteracted && !isCommitting) {
            offsetX.animateTo(leftNudge, tween(260))
        }
        if (!userInteracted && !isCommitting) {
            offsetX.animateTo(
                0f,
                spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
            )
            onPeekNudgeFinished()
        }
    }

    fun triggerFling(save: Boolean) {
        if (isCommitting) return
        userInteracted = true
        onPeekNudgeFinished()
        isCommitting = true
        if (save) {
            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
        } else {
            WordwayAndroidHaptics.performTap(view, hapticsEnabled)
        }
        scope.launch {
            offsetX.animateTo(if (save) 1280f else -1280f, tween(230))
            if (save) onSave() else onNext()
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Back layer 3 lifts dynamically when swiping
            if (remainingCount >= 3) {
                val backScale = 0.89f + 0.05f * absProgress
                val backOffsetY = with(density) { (22.dp - 11.dp * absProgress).toPx() }
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(cardHeight)
                            .graphicsLayer {
                                scaleX = backScale
                                scaleY = backScale
                                translationY = backOffsetY
                            }.clip(deckShape)
                            .background(WordwayColors.StackPeekBack)
                            .border(1.5.dp, WordwayColors.BorderCrisp, deckShape),
                )
            }

            // Underlying next card previews real upcoming moment and rises smoothly during drag
            if (remainingCount >= 2) {
                val midScale = 0.945f + 0.055f * absProgress
                val midOffsetY = with(density) { (11.dp * (1f - absProgress)).toPx() }
                val midAlpha = 0.82f + 0.18f * absProgress
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(cardHeight)
                            .graphicsLayer {
                                scaleX = midScale
                                scaleY = midScale
                                translationY = midOffsetY
                                alpha = midAlpha
                            }.clip(deckShape)
                            .background(WordwayColors.StackPeekMid)
                            .border(1.5.dp, WordwayColors.BorderCrisp, deckShape),
                ) {
                    if (nextItem != null) {
                        WordwayPhotoVisual(
                            photoUri = nextItem.photoUrl,
                            label = nextItem.topic,
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 28.dp,
                            containerColor = WordwayColors.StackPeekMid,
                            withBottomScrim = true,
                        )
                        Column(
                            modifier =
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            WordwayText(
                                text = nextItem.term,
                                style = WordwayDesign.typography.headlineSmall,
                                color = WordwayColors.InkOnDark.copy(alpha = 0.9f),
                            )
                            nextItem.sense.takeIf { it.isNotBlank() }?.let { nextSense ->
                                WordwayText(
                                    text = nextSense,
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkOnDark.copy(alpha = 0.78f),
                                )
                            }
                        }
                    }
                }
            }

            // Active top Discover swipe card with rich directional glow, arc follow, and center iconic emblem
            val dynamicBorder =
                when {
                    rightProgress > 0.04f ->
                        lerp(WordwayColors.BorderCrisp, WordwayColors.ActionGreenPrimary, rightProgress)
                    leftProgress > 0.04f ->
                        lerp(WordwayColors.BorderCrisp, WordwayColors.DangerPrimary, leftProgress)
                    else -> WordwayColors.BorderCrisp
                }

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(cardHeight)
                        .graphicsLayer {
                            translationX = offsetX.value
                            translationY = abs(offsetX.value) * 0.045f
                            rotationZ = (offsetX.value / 21f).coerceIn(-16f, 16f)
                        }.pointerInput(item.momentId) {
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    userInteracted = true
                                    onPeekNudgeFinished()
                                    scope.launch { offsetX.stop() }
                                    crossedThresholdHaptic = abs(offsetX.value) >= thresholdPx
                                },
                                onDragCancel = {
                                    if (!isCommitting) {
                                        crossedThresholdHaptic = false
                                        scope.launch {
                                            offsetX.animateTo(
                                                0f,
                                                spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                            )
                                        }
                                    }
                                },
                                onDragEnd = {
                                    if (isCommitting) return@detectHorizontalDragGestures
                                    val currentX = offsetX.value
                                    when {
                                        currentX >= thresholdPx -> triggerFling(save = true)
                                        currentX <= -thresholdPx -> triggerFling(save = false)
                                        else -> {
                                            crossedThresholdHaptic = false
                                            scope.launch {
                                                offsetX.animateTo(
                                                    0f,
                                                    spring(
                                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                                        stiffness = Spring.StiffnessMediumLow,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                },
                            ) { change, dragAmount ->
                                if (isCommitting) return@detectHorizontalDragGestures
                                if (abs(dragAmount) > 0f) {
                                    change.consume()
                                    val nextX = offsetX.value + dragAmount
                                    val nowCrossed = abs(nextX) >= thresholdPx
                                    if (nowCrossed && !crossedThresholdHaptic) {
                                        crossedThresholdHaptic = true
                                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                                    } else if (!nowCrossed) {
                                        crossedThresholdHaptic = false
                                    }
                                    scope.launch {
                                        offsetX.snapTo(nextX)
                                    }
                                }
                            }
                        }.clip(deckShape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(2.dp, dynamicBorder, deckShape),
            ) {
                WordwayPhotoVisual(
                    photoUri = item.photoUrl,
                    label = item.topic,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 28.dp,
                    containerColor = WordwayColors.SurfaceTonal,
                    withBottomScrim = true,
                )

                // Top glass source + language pills & Refresh/Report icons
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp).align(Alignment.TopCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(WordwayColors.CameraGlass)
                                    .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(16.dp))
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            WordwayText(
                                text = sourceBadge,
                                style = WordwayDesign.typography.labelChip,
                                color = WordwayColors.InkOnDark,
                            )
                        }
                        WordwayPillTag(
                            text = item.targetLanguage.isoCode.uppercase(),
                            background = WordwayColors.CameraGlass,
                            contentColor = WordwayColors.InkOnDark,
                            borderColor = WordwayColors.CameraGlassStroke,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.CameraGlass)
                                    .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                                    .semantics { contentDescription = "Làm mới Khám phá" }
                                    .clickable(onClick = onRefresh),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.REFRESH,
                                tint = WordwayColors.InkOnDark,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.CameraGlass)
                                    .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                                    .semantics { contentDescription = "Báo cáo thẻ" }
                                    .clickable(onClick = onReport),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.FLAG,
                                tint = WordwayColors.InkOnDark,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                // Bottom vocabulary overlay & Speaker CTA
                Row(
                    modifier = Modifier.fillMaxWidth().padding(18.dp).align(Alignment.BottomCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (item.topic.isNotBlank()) {
                            Box(
                                modifier =
                                    Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(WordwayColors.CameraGlass)
                                        .padding(horizontal = 10.dp, vertical = 3.dp),
                            ) {
                                WordwayText(
                                    text = item.topic,
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.InkOnDark.copy(alpha = 0.92f),
                                )
                            }
                        }
                        WordwayText(
                            text = item.term,
                            style = WordwayDesign.typography.headlineLarge,
                            color = WordwayColors.InkOnDark,
                        )
                        WordwayText(
                            text = formatSenseAndPhonetic(item.sense, item.phonetic),
                            style = WordwayDesign.typography.bodyMedium,
                            color = WordwayColors.InkOnDark.copy(alpha = 0.92f),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(
                        modifier =
                            Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.BrandTangerine)
                                .border(2.dp, WordwayColors.SurfaceElevated, CircleShape)
                                .semantics { contentDescription = "Nghe phát âm từ" }
                                .clickable(onClick = onSpeak),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwaySpeakerGlyph(
                            isActive = isSpeaking,
                            tint = WordwayColors.InkPrimary,
                            iconSize = 20.dp,
                        )
                    }
                }

                // Directional color wash + centered iconic medallion during swipe (zero text stamps)
                if (rightProgress > 0.02f) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.horizontalGradient(
                                        colors =
                                            listOf(
                                                WordwayColors.ActionGreenPrimary.copy(alpha = 0.44f * rightProgress),
                                                WordwayColors.ActionGreenPrimary.copy(alpha = 0.14f * rightProgress),
                                            ),
                                    ),
                                ),
                    )
                    SwipeDirectionMedallion(
                        glyph = WordwayIconGlyph.BOOKMARK,
                        filled = true,
                        tintColor = WordwayColors.ActionGreenPrimary,
                        progress = rightProgress,
                        tiltDegrees = -8f,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                if (leftProgress > 0.02f) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.horizontalGradient(
                                        colors =
                                            listOf(
                                                WordwayColors.DangerPrimary.copy(alpha = 0.14f * leftProgress),
                                                WordwayColors.DangerPrimary.copy(alpha = 0.42f * leftProgress),
                                            ),
                                    ),
                                ),
                    )
                    SwipeDirectionMedallion(
                        glyph = WordwayIconGlyph.CLOSE,
                        filled = false,
                        tintColor = WordwayColors.DangerPrimary,
                        progress = leftProgress,
                        tiltDegrees = 8f,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }

        // Purely visual non-text directional action dock: ← (Skip ✕)   1/N   (Bookmark) →
        DiscoverNonTextActionDock(
            remainingCount = remainingCount,
            leftProgress = leftProgress,
            rightProgress = rightProgress,
            onSkipTap = { triggerFling(save = false) },
            onSaveTap = { triggerFling(save = true) },
        )
    }
}

@Composable
private fun SwipeDirectionMedallion(
    glyph: WordwayIconGlyph,
    filled: Boolean,
    tintColor: Color,
    progress: Float,
    tiltDegrees: Float,
    modifier: Modifier = Modifier,
) {
    val scale = 0.58f + 0.54f * progress
    Box(
        modifier =
            modifier
                .size(92.dp)
                .scale(scale)
                .alpha((progress * 1.25f).coerceIn(0f, 1f))
                .graphicsLayer { rotationZ = tiltDegrees * (1f - progress * 0.35f) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(tintColor.copy(alpha = 0.25f)),
        )
        Box(
            modifier =
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(tintColor)
                    .border(3.dp, WordwayColors.InkOnDark, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = glyph,
                tint = WordwayColors.InkOnDark,
                filled = filled,
                modifier = Modifier.size(34.dp),
                strokeWidth = 3.dp,
            )
        }
    }
}

@Composable
private fun DiscoverNonTextActionDock(
    remainingCount: Int,
    leftProgress: Float,
    rightProgress: Float,
    onSkipTap: () -> Unit,
    onSaveTap: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left cluster: chevron cue + tactile 3D Skip (X) button synced with left swipe
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.BACK,
                tint = WordwayColors.DangerPrimary.copy(alpha = 0.45f + 0.55f * leftProgress),
                modifier =
                    Modifier
                        .size(18.dp)
                        .scale(1f + 0.18f * leftProgress),
                strokeWidth = 2.6.dp,
            )
            DiscoverCircleSwipeButton(
                glyph = WordwayIconGlyph.CLOSE,
                filledOnActive = false,
                activeColor = WordwayColors.DangerPrimary,
                lipIdleColor = WordwayColors.DangerPrimary.copy(alpha = 0.28f),
                progress = leftProgress,
                contentDescription = "Bỏ qua thẻ",
                onClick = onSkipTap,
            )
        }

        // Pure numeric counter (zero text words)
        Box(
            modifier =
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(WordwayColors.SurfaceTonal)
                    .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(999.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            WordwayText(
                text = "1/$remainingCount",
                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.ActionOrangeInk,
            )
        }

        // Right cluster: tactile 3D Save (Bookmark) button + chevron cue synced with right swipe
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DiscoverCircleSwipeButton(
                glyph = WordwayIconGlyph.BOOKMARK,
                filledOnActive = true,
                activeColor = WordwayColors.ActionGreenPrimary,
                lipIdleColor = WordwayColors.ActionGreenPrimary.copy(alpha = 0.28f),
                progress = rightProgress,
                contentDescription = "Lưu thẻ",
                onClick = onSaveTap,
            )
            WordwayIcon(
                glyph = WordwayIconGlyph.FORWARD,
                tint = WordwayColors.ActionGreenPrimary.copy(alpha = 0.45f + 0.55f * rightProgress),
                modifier =
                    Modifier
                        .size(18.dp)
                        .scale(1f + 0.18f * rightProgress),
                strokeWidth = 2.6.dp,
            )
        }
    }
}

@Composable
private fun DiscoverCircleSwipeButton(
    glyph: WordwayIconGlyph,
    filledOnActive: Boolean,
    activeColor: Color,
    lipIdleColor: Color,
    progress: Float,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val scale = 1f + 0.20f * progress
    val faceColor = lerp(WordwayColors.SurfaceElevated, activeColor, progress)
    val borderColor = lerp(activeColor.copy(alpha = 0.48f), activeColor, progress)
    val lipColor = lerp(lipIdleColor, activeColor.copy(alpha = 0.72f), progress)
    val iconColor = lerp(activeColor, WordwayColors.InkOnDark, progress)
    val lipDepth = 4.dp

    Box(
        modifier =
            Modifier
                .size(width = 60.dp, height = 60.dp + lipDepth)
                .scale(scale)
                .semantics { this.contentDescription = contentDescription }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .size(60.dp)
                    .align(Alignment.BottomCenter)
                    .clip(CircleShape)
                    .background(lipColor),
        )
        Box(
            modifier =
                Modifier
                    .size(60.dp)
                    .align(Alignment.TopCenter)
                    .clip(CircleShape)
                    .background(faceColor)
                    .border(2.dp, borderColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = glyph,
                tint = iconColor,
                filled = filledOnActive && progress > 0.18f,
                modifier = Modifier.size(26.dp),
                strokeWidth = 2.6.dp,
            )
        }
    }
}
