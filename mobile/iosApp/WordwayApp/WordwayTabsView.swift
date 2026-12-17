import SwiftUI
import WordwayShared

private enum LearnHubSection: Int, CaseIterable, Identifiable {
    case collection = 0
    case play = 1

    var id: Int { rawValue }

    var titleVi: String {
        switch self {
        case .collection: return "Bộ thẻ"
        case .play: return "Ôn tập"
        }
    }
}

struct WordwayRootView: View {
    var store: WordwayStore
    @State private var activeTab: WordwayNavTab = .camera
    @State private var learnSection: LearnHubSection = .collection
    @State private var onboardingFlow: IosPreOnboardingAuthFlow = IosPreOnboardingAuthFlow(
        draft: IosOnboardingDraft(enableMoments: WordwayEndpointConfig.isMomentsFeatureEnabled())
    )
    @State private var isPlayImmersive: Bool = false
    @State private var isReviewCelebrating: Bool = false
    @State private var isReviewOverlayOpen: Bool = false
    @State private var showStreakSheet: Bool = false
    @State private var isCameraSheetOpen: Bool = false
    @State private var isCameraKeyboardVisible: Bool = false
    @State private var isModalSheetPresented: Bool = false
    @State private var showCreateCardSheet: Bool = false
    @State private var activeDetailCardId: String? = nil
    @State private var isCardDetailModalOpen: Bool = false
    @State private var cardNoticeMessage: String? = nil
    @State private var pendingMomentCardId: String? = nil
    @State private var zoomedPhoto: (uri: String, label: String, subtitle: String?)? = nil
    private let enableMoments: Bool = WordwayEndpointConfig.isMomentsFeatureEnabled()

    private func openSettings() {
        activeTab = .settings
    }

    private func openReviewSession() {
        learnSection = .play
        isReviewCelebrating = false
        isReviewOverlayOpen = true
        isPlayImmersive = false
        activeTab = .learn
    }

    private func finishOnboardingToMoments() {
        let draft = onboardingFlow.draft
        let ok = store.completeOnboarding(
            targetLanguage: draft.domainTargetLanguage,
            level: .a1,
            persona: draft.domainPersona,
            dailyGoalMinutes: 10
        )
        guard ok else { return }
        onboardingFlow = onboardingFlow.dismissAuthOverlay()
        store.playSoundEffect(.lessonFanfare)
        WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
        activeTab = .moments
    }

    private var activeToast: (payload: WordwayToastPayload, dismiss: () -> Void)? {
        if let errorMsg = store.lastErrorMessage?.trimmingCharacters(in: .whitespacesAndNewlines),
           !errorMsg.isEmpty {
            return (
                WordwayToastPayload(text: errorMsg, isError: true, actionLabel: "Đóng"),
                { store.dismissError() }
            )
        }
        if let cardNotice = cardNoticeMessage?.trimmingCharacters(in: .whitespacesAndNewlines),
           !cardNotice.isEmpty {
            return (
                WordwayToastPayload(text: cardNotice, isError: false, actionLabel: nil),
                { cardNoticeMessage = nil }
            )
        }
        if let statusNotice = store.statusNotice?.trimmingCharacters(in: .whitespacesAndNewlines),
           !statusNotice.isEmpty {
            return (
                WordwayToastPayload(text: statusNotice, isError: false, actionLabel: nil),
                { store.statusNotice = nil }
            )
        }
        return nil
    }

    var body: some View {
        let _ = store.cardsState.revision
        let _ = store.cardsState.activeTrackId
        let _ = store.cardsState.dueReviewCount
        let _ = store.learnerState.streak
        let _ = store.learnerState.learner.totalXp
        let _ = store.learnerState.activeTrack?.level
        let _ = store.learnerState.activeTrack?.targetLanguage
        let shellProgressSnapshot = store.core.cards.progressSnapshot()
        let todayLearned = shellProgressSnapshot.todaySavedCards > 0
            || shellProgressSnapshot.todayRecallsCount > 0
            || (shellProgressSnapshot.heatmapLast30Days.last?.isLearningDay == true)

        let isOnboardingPending = !store.learnerState.learner.onboardingCompleted
        // Derive dark-stage synchronously from activeTab == .camera so the bottom bar
        // never flashes light for 1 frame during sheet/overlay transitions (`ADR-0014`).
        let isCameraTabActive = !isOnboardingPending && activeTab == .camera
        let isCameraResultVisible = store.askState.showResultOverlay || isCameraSheetOpen
        let hideCameraBottomBar = activeTab == .camera
            && IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: isCameraResultVisible,
                isKeyboardVisible: isCameraKeyboardVisible,
                isSheetOpen: isModalSheetPresented
            )
        let hideLearnChrome = activeTab == .learn
            && learnSection == .play
            && (isReviewOverlayOpen || isReviewCelebrating || isPlayImmersive)
        let shouldHideBottomNav = hideLearnChrome
            || isModalSheetPresented
            || activeDetailCardId != nil
            || isCardDetailModalOpen
            || hideCameraBottomBar
            || zoomedPhoto != nil
            || showStreakSheet
        let currentToast = activeToast

        ZStack(alignment: .bottom) {
            (isCameraTabActive ? WordwayColors.cameraDark : WordwayColors.canvasCream)
                .ignoresSafeArea()

            if isOnboardingPending {
                ZStack {
                    WordwayOnboardingView(
                        store: store,
                        draft: $onboardingFlow.draft,
                        enableMoments: enableMoments,
                        isAuthOverlayPresented: onboardingFlow.isAuthOverlayPresented,
                        onFinished: {
                            onboardingFlow = onboardingFlow.dismissAuthOverlay()
                            activeTab = .camera
                        },
                        onOpenPreOnboardingAuth: {
                            withAnimation(.easeInOut(duration: 0.22)) {
                                onboardingFlow = onboardingFlow.openAuthOverlay()
                            }
                        }
                    )

                    if onboardingFlow.isAuthOverlayPresented {
                        MomentsTabView(
                            store: store,
                            onBack: {
                                withAnimation(.easeInOut(duration: 0.22)) {
                                    onboardingFlow = onboardingFlow.dismissAuthOverlay()
                                }
                            },
                            onAuthSucceeded: {
                                finishOnboardingToMoments()
                            }
                        )
                        .transition(.move(edge: .trailing).combined(with: .opacity))
                    }
                }
            } else {
                Group {
                    switch activeTab {
                    case .home:
                        HomeTabView(
                            store: store,
                            onOpenReview: { openReviewSession() },
                            onOpenCollection: {
                                isReviewOverlayOpen = false
                                isReviewCelebrating = false
                                isPlayImmersive = false
                                learnSection = .collection
                                activeTab = .learn
                            },
                            onSelectCard: { card in
                                activeDetailCardId = card.id
                            },
                            onOpenCamera: { activeTab = .camera },
                            onOpenStreak: { showStreakSheet = true },
                            onSheetPresentedChanged: { isModalSheetPresented = $0 }
                        )

                    case .learn:
                        VStack(spacing: 0) {
                            if !hideLearnChrome {
                                LearnHubHeader(
                                    selected: $learnSection,
                                    streakCount: Int(shellProgressSnapshot.streak.currentCount),
                                    todayLearned: todayLearned,
                                    dailyPoints: Int(store.core.cards.minigameDailyPoints()),
                                    onOpenStreak: { showStreakSheet = true },
                                    onCreateCard: { showCreateCardSheet = true }
                                )
                            }

                            switch learnSection {
                            case .collection:
                                CollectionTabView(
                                    store: store,
                                    showManualForm: $showCreateCardSheet,
                                    onSelectCard: { card in
                                        activeDetailCardId = card.id
                                    },
                                    onOpenCamera: { activeTab = .camera },
                                    onSheetPresentedChanged: { isModalSheetPresented = $0 }
                                )

                            case .play:
                                if isReviewOverlayOpen {
                                    ReviewTabView(
                                        store: store,
                                        audioRecorder: store.audioRecorder,
                                        onOpenCamera: {
                                            isReviewOverlayOpen = false
                                            isReviewCelebrating = false
                                            activeTab = .camera
                                        },
                                        onOpenCreateCard: {
                                            isReviewOverlayOpen = false
                                            isReviewCelebrating = false
                                            learnSection = .collection
                                            showCreateCardSheet = true
                                        },
                                        onOpenPlay: {
                                            isReviewOverlayOpen = false
                                            isReviewCelebrating = false
                                        },
                                        onCelebrationChanged: { isReviewCelebrating = $0 },
                                        onFocusedSessionChanged: { _ in },
                                        onExitReview: {
                                            isReviewOverlayOpen = false
                                            isReviewCelebrating = false
                                        }
                                    )
                                } else {
                                    ProgressPlayTabView(
                                        store: store,
                                        audioRecorder: store.audioRecorder,
                                        onOpenSettings: { openSettings() },
                                        onStartReview: {
                                            isReviewCelebrating = false
                                            isReviewOverlayOpen = true
                                        },
                                        onImmersiveChanged: { isPlayImmersive = $0 }
                                    )
                                }
                            }
                        }

                    case .camera:
                        AskTabView(
                            store: store,
                            cameraController: store.cameraController,
                            audioRecorder: store.audioRecorder,
                            speechRecognizer: store.speechRecognizer,
                            onOpenSettings: { openSettings() },
                            onResultsSheetOpenChanged: { isCameraSheetOpen = $0 },
                            onKeyboardVisibleChanged: { isCameraKeyboardVisible = $0 },
                            onSheetPresentedChanged: { isModalSheetPresented = $0 }
                        )

                    case .moments:
                        if enableMoments {
                            MomentsTabView(
                                store: store,
                                pendingShareCardId: pendingMomentCardId,
                                onConsumedPendingShareCardId: { pendingMomentCardId = nil },
                                onOpenCamera: { activeTab = .camera },
                                onOpenStreak: { showStreakSheet = true },
                                onSheetPresentedChanged: { isModalSheetPresented = $0 }
                            )
                        } else {
                            PacksSettingsTabView(
                                store: store,
                                onSheetPresentedChanged: { isModalSheetPresented = $0 }
                            )
                        }

                    case .settings:
                        PacksSettingsTabView(
                            store: store,
                            onSheetPresentedChanged: { isModalSheetPresented = $0 }
                        )
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                Group {
                    if !shouldHideBottomNav {
                        WordwayBottomTabBar(
                            activeTab: $activeTab,
                            dueReviewCount: Int(store.cardsState.dueReviewCount),
                            enableMoments: enableMoments,
                            isDarkStage: isCameraTabActive
                        )
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
                .animation(.easeInOut(duration: 0.22), value: shouldHideBottomNav)

                WordwayCardDetailOverlay(
                    store: store,
                    enableMoments: enableMoments,
                    detailCardId: $activeDetailCardId,
                    onShareCardToMoments: { cardId in
                        pendingMomentCardId = cardId
                        activeTab = .moments
                    },
                    onInspectPhoto: { uri, label, subtitle in
                        zoomedPhoto = (uri: uri, label: label, subtitle: subtitle)
                    },
                    onNotice: { message in
                        cardNoticeMessage = message
                    },
                    onModalPresentedChanged: { open in
                        isCardDetailModalOpen = open
                    }
                )

                if showStreakSheet {
                    WordwayStreakDetailSheet(
                        snapshot: shellProgressSnapshot,
                        hasSavedCards: store.cardsState.savedCardCount > 0,
                        todayLearned: todayLearned,
                        onStartAction: {
                            showStreakSheet = false
                            if store.cardsState.savedCardCount > 0 {
                                openReviewSession()
                            } else {
                                activeTab = .camera
                            }
                        },
                        onDismiss: { showStreakSheet = false }
                    )
                }

                if let photo = zoomedPhoto {
                    WordwayPhotoZoomLightbox(
                        photoUri: photo.uri,
                        label: photo.label,
                        subtitle: photo.subtitle
                    ) {
                        zoomedPhoto = nil
                    }
                }
            }

            WordwayToastOverlay(
                payload: currentToast?.payload,
                onAction: currentToast?.payload.actionLabel == nil ? nil : {},
                onDismiss: {
                    currentToast?.dismiss()
                }
            )
        }
        .onChange(of: activeTab) { _, nextTab in
            if nextTab != .learn {
                isReviewOverlayOpen = false
                isReviewCelebrating = false
                isPlayImmersive = false
            }
            if nextTab != .camera {
                isCameraKeyboardVisible = false
            }
        }
        .onChange(of: learnSection) { _, nextSection in
            if nextSection != .play {
                isReviewOverlayOpen = false
                isReviewCelebrating = false
                isPlayImmersive = false
            }
        }
    }
}

private struct LearnHubHeader: View {
    @Binding var selected: LearnHubSection
    let streakCount: Int
    let todayLearned: Bool
    let dailyPoints: Int
    var onOpenStreak: () -> Void
    var onCreateCard: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .center) {
                HStack(spacing: 8) {
                    Text("Học tập")
                        .font(WordwayFonts.headlineLarge)
                        .foregroundColor(WordwayColors.inkPrimary)

                    WordwayStreakPill(
                        streakCount: streakCount,
                        todayLearned: todayLearned,
                        compact: true,
                        action: onOpenStreak
                    )
                }

                Spacer()

                switch selected {
                case .collection:
                    Button {
                        WordwayHaptics.selection()
                        onCreateCard()
                    } label: {
                        HStack(spacing: 5) {
                            WordwayIcon(glyph: .plus, tint: WordwayColors.actionOrangeInk, size: 16)
                            Text("Tạo thẻ")
                                .font(WordwayFonts.labelChip.weight(.bold))
                                .foregroundColor(WordwayColors.actionOrangeInk)
                        }
                        .padding(.horizontal, 13)
                        .frame(height: 42)
                        .background(WordwayColors.surfaceElevated)
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 14, style: .continuous)
                                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                        )
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Tạo thẻ mới")

                case .play:
                    WordwayPillTag(
                        text: "\(dailyPoints)/\(MinigameRound.companion.DAILY_POINTS_CAP) điểm",
                        icon: .star,
                        background: WordwayColors.sunGoldSoft,
                        foreground: WordwayColors.inkWarmBrown,
                        borderColor: WordwayColors.sunGold
                    )
                }
            }

            WordwaySegmentedBar(
                options: [
                    LearnHubSection.collection.titleVi,
                    LearnHubSection.play.titleVi,
                ],
                selectedIndex: selected.rawValue,
                onSelectIndex: { idx in
                    if let next = LearnHubSection(rawValue: idx) {
                        selected = next
                    }
                }
            )
        }
        .padding(.horizontal, 16)
        .padding(.top, 12)
        .padding(.bottom, 8)
        .background(WordwayColors.canvasCream)
    }
}
