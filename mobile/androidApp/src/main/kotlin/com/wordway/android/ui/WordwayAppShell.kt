package com.wordway.android.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidGoogleSignInResult
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.platform.OfflineAiWarmupState
import com.wordway.android.widget.WordwayMomentWidgetStore
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.OnboardingCompletionOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.speech.TtsOrchestrator

enum class WordwayNavTab(
    val shortLabel: String,
) {
    HOME("Trang chủ"),
    LEARN("Học tập"),
    CAMERA("Chụp"),
    MOMENTS("Moments"),
    SETTINGS("Cài đặt"),
}

enum class LearnSubSection(
    val labelVi: String,
) {
    COLLECTION("Bộ thẻ"),
    PLAY("Trò chơi"),
}

object WordwayNavigationPolicy {
    const val DOCKED_BAR_HEIGHT_DP = 64
    const val CAMERA_HERO_BUTTON_SIZE_DP = 54
    const val CAMERA_HERO_PROTRUSION_DP = 17
    const val CAMERA_HERO_ICON_SIZE_DP = 28

    fun isFocalHeroTab(tab: WordwayNavTab): Boolean = tab == WordwayNavTab.CAMERA

    fun visibleBottomTabs(enableMoments: Boolean): List<WordwayNavTab> =
        if (enableMoments) {
            listOf(
                WordwayNavTab.HOME,
                WordwayNavTab.LEARN,
                WordwayNavTab.CAMERA,
                WordwayNavTab.MOMENTS,
                WordwayNavTab.SETTINGS,
            )
        } else {
            listOf(
                WordwayNavTab.HOME,
                WordwayNavTab.LEARN,
                WordwayNavTab.CAMERA,
                WordwayNavTab.SETTINGS,
            )
        }

    fun shouldHideLearnChrome(
        subSection: LearnSubSection,
        isReviewOverlayOpen: Boolean,
        isReviewCelebrating: Boolean,
        isPlayImmersive: Boolean,
    ): Boolean =
        (subSection == LearnSubSection.COLLECTION && (isReviewOverlayOpen || isReviewCelebrating)) ||
            (subSection == LearnSubSection.PLAY && isPlayImmersive)
}

@Composable
fun WordwayAppShell(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    cameraController: AndroidCameraController,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    photoCompressor: AndroidPhotoCompressor,
    stickerProcessor: AndroidMagicTouchStickerProcessor,
    privacyBlurProcessor: AndroidPrivacyBlurProcessor,
    selectedPhotoUri: String?,
    onSelectPhotoUri: (String?) -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onRequestGoogleSignIn: suspend () -> AndroidGoogleSignInResult = {
        AndroidGoogleSignInResult.Unavailable(
            "Đăng nhập Google chưa được cấu hình trên bản dựng này. Hãy dùng Email OTP để tiếp tục.",
        )
    },
    requestedTab: WordwayNavTab? = null,
    onConsumedRequestedTab: () -> Unit = {},
    enableMoments: Boolean = true,
    isCloudConfigured: Boolean = false,
    externalNoticeMessage: String? = null,
    onDismissExternalNotice: () -> Unit = {},
    offlineAiWarmupState: OfflineAiWarmupState = OfflineAiWarmupState.IDLE,
    onPrewarmTtsTerm: suspend (text: String, language: LanguageCode) -> Unit = { _, _ -> },
) {
    val cardsState by core.cards.state.collectAsState()
    val learnerState by core.learner.state.collectAsState()
    val askState by core.ask.state.collectAsState()
    // Camera is the default launch screen for instant Point & Speak without artificial splash delays.
    var activeTab by remember { mutableStateOf(WordwayNavTab.CAMERA) }
    var learnSubSection by remember { mutableStateOf(LearnSubSection.COLLECTION) }
    var isPlayImmersive by remember { mutableStateOf(false) }
    var isReviewCelebrating by remember { mutableStateOf(false) }
    var isReviewOverlayOpen by remember { mutableStateOf(false) }
    var showStreakSheet by remember { mutableStateOf(false) }
    var isCameraBottomBarHidden by remember { mutableStateOf(false) }
    var pendingShareCardId by remember { mutableStateOf<String?>(null) }
    var pendingCreateCard by remember { mutableStateOf(false) }
    var homeDetailCardId by remember { mutableStateOf<String?>(null) }
    val shellProgressSnapshot =
        remember(
            cardsState.activeTrackId,
            cardsState.revision,
            cardsState.dueReviewCount,
            learnerState.streakCount,
            learnerState.learner.totalXp,
            learnerState.activeTrack?.level,
        ) {
            core.cards.progressSnapshot()
        }
    val todayLearned =
        shellProgressSnapshot.todaySavedCards > 0 ||
            shellProgressSnapshot.todayRecallsCount > 0 ||
            (shellProgressSnapshot.heatmapLast30Days.lastOrNull()?.isLearningDay == true)

    val toastController = remember { WordwayToastController() }

    LaunchedEffect(externalNoticeMessage) {
        val msg = externalNoticeMessage?.trim()
        if (!msg.isNullOrEmpty()) {
            toastController.show(msg, WordwayToastKind.SUCCESS)
            onDismissExternalNotice()
        }
    }

    // Hoisted Onboarding draft survives non-destructive pre-onboarding Moments Auth overlay + Back navigation.
    var onboardingDraft by remember(enableMoments) {
        mutableStateOf(
            OnboardingDraftState(
                cameraPermissionGranted = cameraController.hasCameraPermission(),
                micPermissionGranted = speechRecognizer.hasRecordAudioPermission(),
                enableMoments = enableMoments,
            ),
        )
    }
    var playedOnboardingWelcome by remember { mutableStateOf(false) }

    MomentsWidgetSyncEffect(core = core)

    LaunchedEffect(requestedTab, enableMoments) {
        if (requestedTab != null) {
            if (requestedTab == WordwayNavTab.MOMENTS && !enableMoments) {
                onConsumedRequestedTab()
                return@LaunchedEffect
            }
            activeTab = requestedTab
            onConsumedRequestedTab()
        }
    }

    val openSettings: () -> Unit = {
        activeTab = WordwayNavTab.SETTINGS
    }

    val closeReviewOverlay: () -> Unit = {
        isReviewOverlayOpen = false
        isReviewCelebrating = false
    }

    val openLearnSection: (LearnSubSection) -> Unit = { targetSection ->
        closeReviewOverlay()
        if (targetSection != LearnSubSection.PLAY) {
            isPlayImmersive = false
        }
        learnSubSection = targetSection
        activeTab = WordwayNavTab.LEARN
    }

    val openReviewInCollection: () -> Unit = {
        learnSubSection = LearnSubSection.COLLECTION
        isReviewCelebrating = false
        isReviewOverlayOpen = true
        isPlayImmersive = false
        activeTab = WordwayNavTab.LEARN
    }

    LaunchedEffect(activeTab) {
        if (activeTab != WordwayNavTab.LEARN) {
            closeReviewOverlay()
            isPlayImmersive = false
        }
    }

    CompositionLocalProvider(
        LocalWordwayHapticsEnabled provides learnerState.learner.hapticsEnabled,
        LocalWordwayToast provides toastController,
    ) {
        WordwayTheme {
            val needsOnboarding = !learnerState.learner.onboardingCompleted
            val isDarkTop = !needsOnboarding && activeTab == WordwayNavTab.CAMERA
            val view = LocalView.current
            SideEffect {
                val window = (view.context as? Activity)?.window ?: return@SideEffect
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = !isDarkTop
                insetsController.isAppearanceLightNavigationBars = true
            }

            Box(modifier = Modifier.fillMaxSize()) {
                if (needsOnboarding) {
                    BackHandler(enabled = onboardingDraft.showPreOnboardingAuth) {
                        onboardingDraft = OnboardingFlowReducer.dismissPreOnboardingAuth(onboardingDraft)
                    }
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(WordwayColors.CanvasCream)
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .imePadding(),
                    ) {
                        if (onboardingDraft.showPreOnboardingAuth && enableMoments) {
                            MomentsScreen(
                                core = core,
                                ttsOrchestrator = ttsOrchestrator,
                                privacyBlurProcessor = privacyBlurProcessor,
                                onRequestGoogleSignIn = onRequestGoogleSignIn,
                                onBack = {
                                    onboardingDraft = OnboardingFlowReducer.dismissPreOnboardingAuth(onboardingDraft)
                                },
                                onAuthSucceeded = {
                                    when (
                                        val outcome =
                                            OnboardingFlowReducer.completeAfterPreOnboardingAuth(
                                                core = core,
                                                draft = onboardingDraft,
                                            )
                                    ) {
                                        is OnboardingCompletionOutcome.Completed -> {
                                            onboardingDraft =
                                                OnboardingFlowReducer.dismissPreOnboardingAuth(onboardingDraft)
                                            activeTab = WordwayNavTab.MOMENTS
                                        }
                                        is OnboardingCompletionOutcome.Failed -> {
                                            onboardingDraft =
                                                onboardingDraft.copy(
                                                    showPreOnboardingAuth = false,
                                                    errorMessageVi = outcome.messageVi,
                                                )
                                        }
                                    }
                                },
                                onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                            )
                        } else {
                            OnboardingFlowScreen(
                                core = core,
                                cameraController = cameraController,
                                speechRecognizer = speechRecognizer,
                                isCloudConfigured = isCloudConfigured,
                                enableMoments = enableMoments,
                                draft = onboardingDraft,
                                onDraftChange = { onboardingDraft = it },
                                shouldPlayWelcomeAudio = !playedOnboardingWelcome,
                                onWelcomeAudioPlayed = { playedOnboardingWelcome = true },
                                onCompleted = { activeTab = WordwayNavTab.CAMERA },
                                onOpenPreOnboardingAuth = {
                                    onboardingDraft = OnboardingFlowReducer.openPreOnboardingAuth(onboardingDraft)
                                },
                            )
                        }
                    }
                } else {
                    BackHandler(
                        enabled =
                            activeTab == WordwayNavTab.LEARN &&
                                learnSubSection == LearnSubSection.COLLECTION &&
                                (isReviewOverlayOpen || isReviewCelebrating),
                    ) {
                        closeReviewOverlay()
                    }

                    val isLearnFocused =
                        activeTab == WordwayNavTab.LEARN &&
                            WordwayNavigationPolicy.shouldHideLearnChrome(
                                subSection = learnSubSection,
                                isReviewOverlayOpen = isReviewOverlayOpen,
                                isReviewCelebrating = isReviewCelebrating,
                                isPlayImmersive = isPlayImmersive,
                            )
                    val hideBottomBar =
                        isLearnFocused ||
                            (
                                activeTab == WordwayNavTab.CAMERA &&
                                    (askState.showResultOverlay || isCameraBottomBarHidden)
                            )
                    val isDarkCameraOverlay = activeTab == WordwayNavTab.CAMERA
                    val useDarkNavSurface = false

                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(if (isDarkTop) WordwayColors.CameraDark else WordwayColors.CanvasCream),
                    ) {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .statusBarsPadding()
                                    .then(
                                        if (!isDarkCameraOverlay && hideBottomBar) {
                                            Modifier.navigationBarsPadding()
                                        } else {
                                            Modifier
                                        },
                                    ),
                        ) {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                when (activeTab) {
                                    WordwayNavTab.HOME ->
                                        HomeScreen(
                                            core = core,
                                            onOpenReview = openReviewInCollection,
                                            onOpenCollection = { openLearnSection(LearnSubSection.COLLECTION) },
                                            onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                            onOpenStreak = { showStreakSheet = true },
                                            onOpenCard = { cardId -> homeDetailCardId = cardId },
                                        )
                                    WordwayNavTab.LEARN ->
                                        Column(modifier = Modifier.fillMaxSize()) {
                                            if (!isLearnFocused) {
                                                LearnSegmentedHeader(
                                                    core = core,
                                                    selected = learnSubSection,
                                                    streakCount = shellProgressSnapshot.streak.currentCount,
                                                    todayLearned = todayLearned,
                                                    onOpenStreak = { showStreakSheet = true },
                                                    onSelect = { nextSection ->
                                                        if (nextSection != LearnSubSection.COLLECTION) {
                                                            closeReviewOverlay()
                                                        }
                                                        if (nextSection != LearnSubSection.PLAY) {
                                                            isPlayImmersive = false
                                                        }
                                                        learnSubSection = nextSection
                                                    },
                                                    onCreateCard = { pendingCreateCard = true },
                                                )
                                            }
                                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                                when (learnSubSection) {
                                                    LearnSubSection.COLLECTION ->
                                                        if (isReviewOverlayOpen) {
                                                            ReviewScreen(
                                                                core = core,
                                                                ttsOrchestrator = ttsOrchestrator,
                                                                audioRecorder = audioRecorder,
                                                                onOpenCamera = {
                                                                    closeReviewOverlay()
                                                                    activeTab = WordwayNavTab.CAMERA
                                                                },
                                                                onOpenCreateCard = {
                                                                    closeReviewOverlay()
                                                                    pendingCreateCard = true
                                                                },
                                                                onOpenPlay = { openLearnSection(LearnSubSection.PLAY) },
                                                                onCelebrationChanged = { isReviewCelebrating = it },
                                                                onActiveReviewSessionChanged = {},
                                                                onExitReviewSession = closeReviewOverlay,
                                                            )
                                                        } else {
                                                            val consumeCreate = { pendingCreateCard = false }
                                                            val shareHandler: ((String) -> Unit)? =
                                                                if (enableMoments) {
                                                                    { id ->
                                                                        pendingShareCardId = id
                                                                        activeTab = WordwayNavTab.MOMENTS
                                                                    }
                                                                } else {
                                                                    null
                                                                }
                                                            CollectionScreen(
                                                                core = core,
                                                                ttsOrchestrator = ttsOrchestrator,
                                                                photoCompressor = photoCompressor,
                                                                stickerProcessor = stickerProcessor,
                                                                pendingCreateCard = pendingCreateCard,
                                                                onConsumePendingCreateCard = consumeCreate,
                                                                onShareCardToFriends = shareHandler,
                                                                onStartReview = openReviewInCollection,
                                                                onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                                            )
                                                        }
                                                    LearnSubSection.PLAY ->
                                                        ProgressAndPlayScreen(
                                                            core = core,
                                                            ttsOrchestrator = ttsOrchestrator,
                                                            audioRecorder = audioRecorder,
                                                            onImmersiveChanged = { isPlayImmersive = it },
                                                            onOpenSettings = openSettings,
                                                        )
                                                }
                                            }
                                        }
                                    WordwayNavTab.CAMERA ->
                                        AskScreen(
                                            core = core,
                                            cameraController = cameraController,
                                            audioRecorder = audioRecorder,
                                            speechRecognizer = speechRecognizer,
                                            photoCompressor = photoCompressor,
                                            stickerProcessor = stickerProcessor,
                                            isCloudConfigured = isCloudConfigured,
                                            selectedPhotoUri = selectedPhotoUri,
                                            onSelectPhotoUri = onSelectPhotoUri,
                                            onPickGalleryPhoto = onPickGalleryPhoto,
                                            onOpenSettings = openSettings,
                                            onShowError = { msg -> toastController.show(msg, WordwayToastKind.ERROR) },
                                            onHideBottomBarChanged = { isCameraBottomBarHidden = it },
                                            offlineAiWarmupState = offlineAiWarmupState,
                                            onPrewarmTtsTerm = onPrewarmTtsTerm,
                                        )
                                    WordwayNavTab.MOMENTS ->
                                        if (enableMoments) {
                                            MomentsScreen(
                                                core = core,
                                                ttsOrchestrator = ttsOrchestrator,
                                                privacyBlurProcessor = privacyBlurProcessor,
                                                onRequestGoogleSignIn = onRequestGoogleSignIn,
                                                preselectedCardId = pendingShareCardId,
                                                onConsumePreselectedCard = { pendingShareCardId = null },
                                                onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                                streakCount = shellProgressSnapshot.streak.currentCount,
                                                todayLearned = todayLearned,
                                                onOpenStreak = { showStreakSheet = true },
                                            )
                                        } else {
                                            PacksAndSettingsScreen(
                                                core = core,
                                                ttsOrchestrator = ttsOrchestrator,
                                                isCloudConfigured = isCloudConfigured,
                                                onShowError = { msg ->
                                                    toastController.show(msg, WordwayToastKind.ERROR)
                                                },
                                            )
                                        }
                                    WordwayNavTab.SETTINGS ->
                                        PacksAndSettingsScreen(
                                            core = core,
                                            ttsOrchestrator = ttsOrchestrator,
                                            isCloudConfigured = isCloudConfigured,
                                            onShowError = { msg -> toastController.show(msg, WordwayToastKind.ERROR) },
                                        )
                                }
                            }

                            // Reserve exact docked bar height on light tabs so the 10.dp Chụp button stays clickable.
                            val targetReserveHeight =
                                if (!hideBottomBar && !isDarkCameraOverlay) {
                                    (WordwayNavigationPolicy.DOCKED_BAR_HEIGHT_DP + 2).dp
                                } else {
                                    0.dp
                                }
                            val reserveHeight by animateDpAsState(
                                targetValue = targetReserveHeight,
                                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                label = "bottomReserveHeight",
                            )
                            if (reserveHeight > 0.dp) {
                                Spacer(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .navigationBarsPadding()
                                            .height(reserveHeight),
                                )
                            }
                        }

                        // Docked bottom bar (light surface with smooth slide/fade visibility)
                        AnimatedVisibility(
                            visible = !hideBottomBar,
                            enter =
                                slideInVertically(
                                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                ) { it } + fadeIn(animationSpec = tween(durationMillis = 180)),
                            exit =
                                slideOutVertically(
                                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                                ) { it } + fadeOut(animationSpec = tween(durationMillis = 150)),
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) {
                            WordwayBottomBarHost(
                                core = core,
                                activeTab = activeTab,
                                enableMoments = enableMoments,
                                isDarkSurface = useDarkNavSurface,
                                onSelectTab = { nextTab -> activeTab = nextTab },
                            )
                        }

                        // Direct in-place CardDetailSheet host for Home "Vừa học gần đây" cards
                        CardDetailHost(
                            core = core,
                            ttsOrchestrator = ttsOrchestrator,
                            photoCompressor = photoCompressor,
                            stickerProcessor = stickerProcessor,
                            cardId = homeDetailCardId,
                            onDismiss = { homeDetailCardId = null },
                            onShareCardToFriends =
                                if (enableMoments) {
                                    { cardId ->
                                        pendingShareCardId = cardId
                                        activeTab = WordwayNavTab.MOMENTS
                                    }
                                } else {
                                    null
                                },
                            onStatusNotice = { msg, isError ->
                                toastController.show(
                                    msg,
                                    if (isError) WordwayToastKind.ERROR else WordwayToastKind.SUCCESS,
                                )
                            },
                        )

                        if (showStreakSheet) {
                            WordwayStreakDetailSheet(
                                snapshot = shellProgressSnapshot,
                                todayLearned = todayLearned,
                                hasSavedCards = cardsState.savedCardCount > 0,
                                onStartPractice = {
                                    showStreakSheet = false
                                    if (cardsState.savedCardCount > 0) {
                                        openReviewInCollection()
                                    } else {
                                        activeTab = WordwayNavTab.CAMERA
                                    }
                                },
                                onDismissRequest = { showStreakSheet = false },
                            )
                        }
                    }
                }

                WordwayToastHost(
                    controller = toastController,
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun MomentsWidgetSyncEffect(core: WordwayCore) {
    val context = LocalContext.current
    val momentsState by core.moments.state.collectAsState()
    LaunchedEffect(momentsState.latestWidgetMoment) {
        WordwayMomentWidgetStore.syncAndNotify(context, momentsState.latestWidgetMoment)
    }
}

@Composable
private fun WordwayBottomBarHost(
    core: WordwayCore,
    activeTab: WordwayNavTab,
    enableMoments: Boolean,
    isDarkSurface: Boolean,
    onSelectTab: (WordwayNavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardsState by core.cards.state.collectAsState()
    WordwayBottomNavBar(
        activeTab = activeTab,
        dueReviewCount = cardsState.dueReviewCount,
        enableMoments = enableMoments,
        isDarkSurface = isDarkSurface,
        onSelectTab = onSelectTab,
        modifier = modifier,
    )
}

@Composable
private fun LearnSegmentedHeader(
    core: WordwayCore,
    selected: LearnSubSection,
    streakCount: Int,
    todayLearned: Boolean,
    onOpenStreak: () -> Unit,
    onSelect: (LearnSubSection) -> Unit,
    onCreateCard: () -> Unit,
) {
    val cardsState by core.cards.state.collectAsState()
    val learnerState by core.learner.state.collectAsState()
    val activeTrack = learnerState.activeTrack
    val dailyPoints =
        remember(cardsState.activeTrackId, cardsState.revision) {
            core.cards.minigameDailyPoints()
        }
    val subtitleText =
        when {
            selected == LearnSubSection.PLAY -> "Luyện nhớ từ vựng qua trò chơi"
            cardsState.savedCardCount > 0 ->
                "${cardsState.savedCardCount} thẻ · Đã nhớ ${cardsState.masteredCardCount}"
            activeTrack != null ->
                "${WordwayDisplayLabels.targetLanguageNameVi(
                    activeTrack.targetLanguage,
                )} · Trình độ ${WordwayDisplayLabels.levelCode(activeTrack.targetLanguage, activeTrack.level)}"
            else -> "Sổ từ vựng cá nhân"
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(WordwayColors.SunlitCream)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WordwayText(
                        text = "Học tập",
                        style = WordwayDesign.typography.headlineLarge,
                        color = WordwayColors.InkPrimary,
                    )
                    WordwayStreakPill(
                        streakCount = streakCount,
                        todayLearned = todayLearned,
                        onClick = onOpenStreak,
                        compact = true,
                    )
                }
                WordwayText(
                    text = subtitleText,
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }

            when (selected) {
                LearnSubSection.COLLECTION -> {
                    val pillShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier =
                            Modifier
                                .height(44.dp)
                                .semantics { contentDescription = "Tạo thẻ mới" }
                                .clickable(onClick = onCreateCard),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .matchParentSize()
                                    .padding(top = 3.dp)
                                    .clip(pillShape)
                                    .background(WordwayColors.BrandTangerineLip),
                        )
                        Row(
                            modifier =
                                Modifier
                                    .height(41.dp)
                                    .clip(pillShape)
                                    .background(WordwayColors.BrandTangerine)
                                    .border(1.5.dp, WordwayColors.BrandTangerineBorder, pillShape)
                                    .padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.PLUS,
                                tint = WordwayColors.InkPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            WordwayText(
                                text = "Tạo thẻ",
                                style = WordwayDesign.typography.labelButton,
                                color = WordwayColors.InkPrimary,
                            )
                        }
                    }
                }

                LearnSubSection.PLAY ->
                    WordwayPillTag(
                        text = "$dailyPoints/${MinigameRound.DAILY_POINTS_CAP} điểm",
                        icon = WordwayIconGlyph.STAR,
                        background = WordwayColors.SunGoldSoft,
                        contentColor = WordwayColors.InkWarmBrown,
                        borderColor = WordwayColors.SunGold,
                        tabularNums = true,
                    )
            }
        }

        val sections = LearnSubSection.entries
        val options = sections.map { it.labelVi }
        WordwaySegmentedBar(
            options = options,
            selectedIndex = sections.indexOf(selected).coerceAtLeast(0),
            onSelectIndex = { idx -> onSelect(sections[idx]) },
        )
    }
}
