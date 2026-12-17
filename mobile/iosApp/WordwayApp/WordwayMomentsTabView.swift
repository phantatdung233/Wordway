import SwiftUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

private enum MomentsFeedSection: String, CaseIterable, Identifiable {
    case circle = "Bạn bè"
    case discover = "Khám phá"

    var id: String { rawValue }
}

private func senseAndPhoneticLine(sense: String, phonetic: String) -> String {
    let cleanSense = sense.trimmingCharacters(in: .whitespacesAndNewlines)
    let cleanPhonetic = phonetic.trimmingCharacters(in: .whitespacesAndNewlines)
    if cleanPhonetic.isEmpty {
        return cleanSense
    }
    if cleanSense.isEmpty {
        return cleanPhonetic
    }
    return "\(cleanSense) · \(cleanPhonetic)"
}

private func interpolateColor(_ from: Color, _ to: Color, fraction: Double) -> Color {
    let t = min(1.0, max(0.0, fraction))
    #if canImport(UIKit)
    var r1: CGFloat = 0
    var g1: CGFloat = 0
    var b1: CGFloat = 0
    var a1: CGFloat = 0
    var r2: CGFloat = 0
    var g2: CGFloat = 0
    var b2: CGFloat = 0
    var a2: CGFloat = 0
    if UIColor(from).getRed(&r1, green: &g1, blue: &b1, alpha: &a1),
       UIColor(to).getRed(&r2, green: &g2, blue: &b2, alpha: &a2) {
        return Color(
            red: Double(r1 + (r2 - r1) * t),
            green: Double(g1 + (g2 - g1) * t),
            blue: Double(b1 + (b2 - b1) * t),
            opacity: Double(a1 + (a2 - a1) * t)
        )
    }
    #endif
    return t >= 0.5 ? to : from
}

private enum MomentsActiveSheet {
    case none
    case send
    case friends
    case settings
}

private enum MomentsAuthProviderBadgeKind {
    case apple
    case google
}

/// Photo-first, minimal-chrome Moments experience mirroring Android `MomentsScreen.kt` (ADR-0012):
/// - Main screen focuses purely on visual vocabulary Moments & Discover swipe decks.
/// - Unified 1-screen canvas-first auth (Email OTP at top + `"— hoặc —"` + equal-prominence
///   white Google 4-color "G" & dark Apple buttons per Apple Guideline 4.8), reused both in
///   the Moments tab and as the non-destructive pre-onboarding full-screen overlay (`onBack`).
/// - Composer, friend-invite, sent-history, Discover-toggle, and delete-account controls
///   live inside on-demand bottom sheets (`Gửi Moment`, `Vòng bạn bè`, `Cài đặt Moments`).
struct MomentsTabView: View {
    var store: WordwayStore
    var pendingShareCardId: String? = nil
    var onConsumedPendingShareCardId: () -> Void = {}
    var onOpenCamera: () -> Void = {}
    var onOpenStreak: () -> Void = {}
    var onBack: (() -> Void)? = nil
    var onAuthSucceeded: (() -> Void)? = nil
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @State private var section: MomentsFeedSection = .circle
    @State private var activeSheet: MomentsActiveSheet = .none

    // Unified Email OTP & Native OAuth Auth State
    @State private var emailInput: String = ""
    @State private var otpCodeInput: String = ""
    @State private var activeOtpChallengeId: String? = nil
    @State private var otpEmailSentTo: String? = nil
    @State private var otpCooldownSeconds: Int = 0
    @State private var otpCooldownTask: Task<Void, Never>? = nil
    @State private var otpStatusNotice: String? = nil
    @State private var isAuthBusy: Bool = false
    @State private var authErrorMessage: String? = nil

    // Filter + Swipe Decks + Composer + Safety
    @State private var filterFriendId: String? = nil
    @State private var skippedCircleIds: Set<String> = []
    @State private var hasNudgedDiscover: Bool = false
    @State private var inviteCodeInput: String = ""
    @State private var copiedInviteCode: String? = nil
    @State private var publishToDiscover: Bool = false
    @State private var selectedCardId: String? = nil
    @State private var selectedFriendIds: Set<String> = []
    @State private var selectedTtl: DirectMomentTtl = .days7
    @State private var applyPrivacyBlur: Bool = true
    @State private var showAdvancedSendOptions: Bool = false
    @State private var safetyActionMoment: CachedMoment? = nil
    @State private var showDeleteAccountConfirm: Bool = false

    private var anySheetOpen: Bool {
        activeSheet != .none
            || safetyActionMoment != nil
            || showDeleteAccountConfirm
            || store.momentsState.missingTrackRequirement != nil
    }

    private func openPendingShareIfReady(account: MomentsAccountState) {
        guard onBack == nil, account.isSignedIn, let cardId = pendingShareCardId, !cardId.isEmpty else {
            return
        }
        selectedCardId = cardId
        publishToDiscover = false
        showAdvancedSendOptions = false
        if selectedFriendIds.isEmpty,
           store.momentsState.circleFriends.count == 1,
           let only = store.momentsState.circleFriends.first {
            selectedFriendIds = [only.accountId]
        }
        activeSheet = .send
        onConsumedPendingShareCardId()
    }

    var body: some View {
        let _ = store.cardsState.revision
        let account = store.momentsState.account
        let showUnifiedAuthCanvas = !account.isSignedIn || onBack != nil
        let eligibleCards = store.core.cards.momentEligibleCards(publicOnly: publishToDiscover)
        let visibleInbox: [CachedMoment] = {
            guard let fid = filterFriendId else { return store.momentsState.inboxMoments }
            return store.momentsState.inboxMoments.filter { $0.senderAccountId == fid }
        }()
        let activeCircleDeck = visibleInbox.filter { !skippedCircleIds.contains($0.momentId) }
        let todayIso = store.core.currentLocalDateIso()
        let todayLearned = store.learnerState.streak.lastLearningDay == todayIso
        let streakCount = Int(store.learnerState.streakCount)

        ZStack {
            (showUnifiedAuthCanvas ? WordwayColors.canvasCream : WordwayColors.sunlitCream).ignoresSafeArea()

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    // 1. Compact Header (signed-in Moments feed)
                    if !showUnifiedAuthCanvas {
                        HStack(spacing: 10) {
                            HStack(spacing: 8) {
                                Text("Moments")
                                    .font(.custom("Nunito-ExtraBold", size: 28, relativeTo: .largeTitle))
                                    .foregroundColor(WordwayColors.inkPrimary)
                                WordwayStreakPill(
                                    streakCount: streakCount,
                                    todayLearned: todayLearned,
                                    compact: true,
                                    action: onOpenStreak
                                )
                            }

                            Spacer()

                            HStack(spacing: 8) {
                                if !store.momentsState.circleFriends.isEmpty {
                                    Button {
                                        WordwayHaptics.selection()
                                        activeSheet = .friends
                                    } label: {
                                        HStack(spacing: 6) {
                                            WordwayIcon(
                                                glyph: .heart,
                                                tint: WordwayColors.actionOrangePrimary,
                                                size: 15
                                            )
                                            Text("\(account.circleCount)/\(account.circleLimit) bạn")
                                                .font(WordwayFonts.labelChip)
                                                .monospacedDigit()
                                                .foregroundColor(WordwayColors.inkPrimary)
                                        }
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 8)
                                        .frame(minHeight: 44)
                                        .background(WordwayColors.surfaceElevated)
                                        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 20, style: .continuous)
                                                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                                        )
                                    }
                                    .buttonStyle(.plain)
                                    .accessibilityLabel("Quản lý vòng bạn bè")
                                }

                                WordwayIconButton(
                                    glyph: .settings,
                                    size: 44,
                                    cornerRadius: 14,
                                    accessibilityLabelText: "Cài đặt Moments"
                                ) {
                                    activeSheet = .settings
                                }
                            }
                        }
                    }

                    if !showUnifiedAuthCanvas, let notice = store.statusNotice {
                        WordwayNoticeBanner(text: notice, actionLabel: "Đóng") {
                            store.statusNotice = nil
                        }
                    }

                    if showUnifiedAuthCanvas {
                        unifiedAuthCanvas()
                    } else {
                        WordwaySegmentedBar(
                            options: MomentsFeedSection.allCases.map(\.rawValue),
                            selectedIndex: section == .circle ? 0 : 1,
                            onSelectIndex: { idx in
                                section = idx == 0 ? .circle : .discover
                            }
                        )

                        if !store.momentsState.pendingSends.isEmpty {
                            WordwayNoticeBanner(
                                text: "\(store.momentsState.pendingSends.count) thẻ đang chờ gửi khi có mạng",
                                actionLabel: "Thử lại"
                            ) {
                                store.retryPendingMoments()
                            }
                        }

                        if section == .circle {
                            if !store.momentsState.circleFriends.isEmpty {
                                HStack(spacing: 8) {
                                    ScrollView(.horizontal, showsIndicators: false) {
                                        HStack(spacing: 8) {
                                            WordwayTonalChip(text: "Tất cả", selected: filterFriendId == nil) {
                                                filterFriendId = nil
                                            }
                                            ForEach(store.momentsState.circleFriends, id: \.accountId) { friend in
                                                WordwayTonalChip(
                                                    text: friend.displayName,
                                                    selected: filterFriendId == friend.accountId
                                                ) {
                                                    filterFriendId = friend.accountId
                                                }
                                            }
                                        }
                                    }
                                    WordwayIconButton(
                                        glyph: .refresh,
                                        size: 44,
                                        cornerRadius: 12,
                                        accessibilityLabelText: "Làm mới"
                                    ) {
                                        store.refreshMoments()
                                    }
                                }
                            }

                            if visibleInbox.isEmpty {
                                emptyFeedCard(hasEligibleCards: !eligibleCards.isEmpty)
                            } else if let topMoment = activeCircleDeck.first {
                                let topLang = LanguageCode.companion.fromIsoCode(
                                    isoCode: topMoment.targetLanguage.isoCode
                                )
                                CircleSwipeDeck(
                                    moment: topMoment,
                                    remainingCount: activeCircleDeck.count,
                                    hapticsEnabled: store.learnerState.learner.hapticsEnabled,
                                    isSpeaking: store.isUtteranceActive(
                                        text: topMoment.term,
                                        language: topLang
                                    ),
                                    onSpeak: {
                                        store.speakText(topMoment.term, language: topLang)
                                    },
                                    onSaveAndAdvance: {
                                        if !topMoment.savedLocally {
                                            store.saveReceivedMoment(momentId: topMoment.momentId)
                                        }
                                        skippedCircleIds.insert(topMoment.momentId)
                                    },
                                    onSkip: {
                                        skippedCircleIds.insert(topMoment.momentId)
                                    },
                                    onOpenSafety: {
                                        safetyActionMoment = topMoment
                                    }
                                )
                            } else {
                                WordwayCard(cornerRadius: 24, padding: 20, showBottomLip: true) {
                                    VStack(spacing: 10) {
                                        WordwayMascotView(
                                            pose: .friends,
                                            height: 96,
                                            animated: true,
                                            showShadow: false
                                        )
                                        Text("Bạn đã lướt hết thẻ từ bạn bè")
                                            .font(WordwayFonts.titleMedium)
                                            .multilineTextAlignment(.center)
                                        WordwayPrimaryButton(
                                            text: "Xem lại từ đầu",
                                            icon: .refresh,
                                            tone: .tangerine,
                                            compact: true
                                        ) {
                                            skippedCircleIds = []
                                        }
                                    }
                                    .frame(maxWidth: .infinity)
                                }
                            }
                        } else {
                            // Discover tab — pure Tinder card stack
                            if !account.discoverEnabled {
                                discoverOptInCard()
                            } else if let topItem = store.momentsState.discoverFeed.first {
                                let topLang = LanguageCode.companion.fromIsoCode(
                                    isoCode: topItem.targetLanguage.isoCode
                                )
                                let nextItem = store.momentsState.discoverFeed.dropFirst().first
                                DiscoverCardStackView(
                                    item: topItem,
                                    nextItem: nextItem,
                                    remainingCount: store.momentsState.discoverFeed.count,
                                    shouldPeekNudge: !hasNudgedDiscover,
                                    onPeekNudgeFinished: { hasNudgedDiscover = true },
                                    hapticsEnabled: store.learnerState.learner.hapticsEnabled,
                                    isSpeaking: store.isUtteranceActive(
                                        text: topItem.term,
                                        language: topLang
                                    ),
                                    onSpeak: {
                                        store.speakText(topItem.term, language: topLang)
                                    },
                                    onSave: { store.saveDiscoverMoment(momentId: topItem.momentId) },
                                    onNext: { store.markDiscoverSeen(momentId: topItem.momentId) },
                                    onRefresh: { store.refreshDiscoverFeed() },
                                    onReport: { store.reportDiscoverMoment(momentId: topItem.momentId) }
                                )
                                .id("discover-stack-\(topItem.momentId)")
                            } else {
                                WordwayCard(cornerRadius: 24, padding: 20, showBottomLip: true) {
                                    VStack(spacing: 10) {
                                        WordwayMascotView(
                                            pose: .explore,
                                            height: 104,
                                            animated: true,
                                            showShadow: false
                                        )
                                        Text(store.momentsState.discoverExhaustedNoticeVi ?? "Bạn đã xem hết thẻ mới hôm nay")
                                            .font(WordwayFonts.titleMedium)
                                            .multilineTextAlignment(.center)
                                        WordwayPrimaryButton(
                                            text: "Tải thêm thẻ mới",
                                            icon: .refresh,
                                            tone: .tangerine,
                                            compact: true
                                        ) {
                                            store.refreshDiscoverFeed()
                                        }
                                    }
                                    .frame(maxWidth: .infinity)
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, showUnifiedAuthCanvas ? 20 : 16)
                .padding(.top, 14)
                .padding(.bottom, !showUnifiedAuthCanvas && section == .circle ? 154 : (onBack != nil ? 36 : 92))
            }

            // Floating compact "Gửi thẻ" CTA shown when browsing received moments
            if !showUnifiedAuthCanvas && section == .circle && !visibleInbox.isEmpty {
                VStack {
                    Spacer()
                    HStack {
                        Spacer()
                        WordwayPrimaryButton(text: "Gửi thẻ", icon: .share, tone: .burntOrange, compact: true) {
                            publishToDiscover = false
                            showAdvancedSendOptions = false
                            if selectedFriendIds.isEmpty, store.momentsState.circleFriends.count == 1,
                               let only = store.momentsState.circleFriends.first {
                                selectedFriendIds = [only.accountId]
                            }
                            activeSheet = .send
                        }
                        .frame(width: 152)
                        .padding(.trailing, 18)
                        .padding(.bottom, 82)
                    }
                }
            }

            // Sheets
            if activeSheet == .send {
                sendMomentSheet(eligibleCards: eligibleCards)
            }
            if activeSheet == .friends {
                circleFriendsSheet(account: account)
            }
            if activeSheet == .settings {
                momentsSettingsSheet(account: account)
            }
            if let safetyMoment = safetyActionMoment {
                safetySheet(for: safetyMoment)
            }
            if showDeleteAccountConfirm {
                WordwayDialogOverlay(
                    title: "Xóa tài khoản Moments?",
                    message: "Tài khoản và các thẻ đã gửi trên Moments sẽ bị xóa. Bộ thẻ trên máy vẫn giữ nguyên.",
                    confirmText: "Xóa tài khoản",
                    confirmTone: .burntOrange,
                    dismissText: "Giữ lại",
                    badgePose: .waveBye,
                    headerTint: WordwayColors.dangerSoft,
                    onConfirm: {
                        showDeleteAccountConfirm = false
                        store.deleteMomentsAccount()
                    },
                    onDismiss: { showDeleteAccountConfirm = false }
                )
            }
            if let missingReq = store.momentsState.missingTrackRequirement {
                let langName = WordwayDisplayLabels.shared.targetLanguageNameVi(language: missingReq.targetLanguage)
                WordwayDialogOverlay(
                    title: "Thêm \(langName)?",
                    message: "Tạo bộ thẻ \(langName) và lưu thẻ này ngay?",
                    confirmText: "Thêm & lưu",
                    confirmTone: .success,
                    dismissText: "Để sau",
                    badgePose: .book,
                    headerTint: WordwayColors.heroMintBg,
                    onConfirm: { store.saveReceivedMoment(momentId: missingReq.momentId, createMissingTrack: true) },
                    onDismiss: { store.core.moments.dismissMissingTrackRequirement() }
                )
            }
        }
        .onAppear {
            openPendingShareIfReady(account: account)
        }
        .onChange(of: filterFriendId) { _, _ in
            skippedCircleIds = []
        }
        .onChange(of: pendingShareCardId) { _, _ in
            openPendingShareIfReady(account: store.momentsState.account)
        }
        .onChange(of: store.momentsState.account.isSignedIn) { _, isSignedIn in
            if isSignedIn {
                openPendingShareIfReady(account: store.momentsState.account)
            }
        }
        .onChange(of: anySheetOpen) { _, open in
            onSheetPresentedChanged(open)
        }
        .onDisappear {
            otpCooldownTask?.cancel()
            otpCooldownTask = nil
        }
    }

    @ViewBuilder
    private func emptyFeedCard(hasEligibleCards: Bool) -> some View {
        WordwayCard(
            cornerRadius: 26,
            padding: 22,
            background: WordwayColors.heroPeachBg,
            borderColor: WordwayColors.borderTonal,
            showBottomLip: true,
            lipColor: WordwayColors.blobPeach
        ) {
            VStack(spacing: 12) {
                WordwayMascotView(pose: .friends, height: 116, animated: false, showShadow: true, showSparkles: false)
                if filterFriendId != nil {
                    Text("Bạn này chưa gửi thẻ nào").font(WordwayFonts.titleLarge)
                    WordwaySecondaryButton(text: "Xem tất cả bạn bè", compact: true) { filterFriendId = nil }
                } else if store.momentsState.circleFriends.isEmpty {
                    Text("Học từ cùng nhóm bạn thân").font(WordwayFonts.titleLarge)
                    Text("Mời tối đa 20 bạn để chia sẻ ảnh từ vựng.")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)
                    WordwayPrimaryButton(text: "Mời bạn đầu tiên", icon: .plus, tone: .burntOrange) {
                        activeSheet = .friends
                    }
                } else {
                    let firstName = store.momentsState.circleFriends.first?.displayName ?? "bạn thân"
                    Text("Chưa có Moment mới").font(WordwayFonts.titleLarge)
                    Text("Gửi 1 thẻ từ vựng đầu tiên cho \(firstName) nhé!")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)
                    if hasEligibleCards {
                        WordwayPrimaryButton(text: "Gửi thẻ cho \(firstName)", icon: .share, tone: .burntOrange) {
                            publishToDiscover = false
                            activeSheet = .send
                        }
                    } else {
                        WordwayPrimaryButton(text: "Chụp vật đầu tiên", icon: .camera, tone: .burntOrange, action: onOpenCamera)
                    }
                }
            }
            .frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private func discoverOptInCard() -> some View {
        WordwayCard(
            cornerRadius: 26,
            padding: 22,
            background: WordwayColors.heroMintBg,
            borderColor: WordwayColors.actionGreenPrimary.opacity(0.32),
            showBottomLip: true,
            lipColor: WordwayColors.blobSage
        ) {
            VStack(spacing: 12) {
                WordwayMascotView(pose: .explore, height: 116, animated: false, showShadow: true, showSparkles: false)
                Text("Khám phá từ vựng đời thực").font(WordwayFonts.titleLarge)
                Text("Xem thẻ từ cộng đồng và lưu về máy. Bộ thẻ của bạn luôn riêng tư.")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.center)
                WordwayPrimaryButton(text: "Bật Khám phá", icon: .heart, tone: .success) {
                    store.setDiscoverEnabled(true)
                }
            }
            .frame(maxWidth: .infinity)
        }
    }

    // MARK: - Sheets

    @ViewBuilder
    private func sendMomentSheet(eligibleCards: [Card]) -> some View {
        let activeCardId = selectedCardId ?? eligibleCards.first?.id
        let canSend = !store.isProcessingPrivacyBlur && activeCardId != nil && (publishToDiscover || !selectedFriendIds.isEmpty)

        WordwayBottomSheetOverlay(
            title: "Gửi Moment",
            subtitle: "Chia sẻ thẻ kèm ảnh chụp",
            badgeIcon: .share,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { activeSheet = .none }
        ) {
            WordwaySegmentedBar(
                options: ["Bạn thân", "Khám phá"],
                selectedIndex: publishToDiscover ? 1 : 0,
                onSelectIndex: { idx in
                    publishToDiscover = idx == 1
                    if publishToDiscover { applyPrivacyBlur = true }
                }
            )

            Text("Chọn thẻ từ vựng").font(WordwayFonts.titleSmall)
            if eligibleCards.isEmpty {
                WordwaySecondaryButton(text: "Mở Camera chụp ngay", icon: .camera, compact: true) {
                    activeSheet = .none
                    onOpenCamera()
                }
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        ForEach(eligibleCards.prefix(10), id: \.id) { card in
                            let picked = activeCardId == card.id
                            Button { selectedCardId = card.id } label: {
                                VStack(spacing: 6) {
                                    WordwayPhotoVisual(photoUri: card.coverPhoto?.uri, label: card.term, height: 64, cornerRadius: 10)
                                    Text(card.term)
                                        .font(WordwayFonts.labelChip)
                                        .foregroundColor(picked ? WordwayColors.actionOrangeInk : WordwayColors.inkPrimary)
                                        .lineLimit(1)
                                }
                                .frame(width: 96)
                                .padding(8)
                                .background(picked ? WordwayColors.heroPeachBg : WordwayColors.surfaceElevated)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .stroke(picked ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp, lineWidth: picked ? 2 : 1.5)
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }

            if !publishToDiscover {
                Text("Gửi tới").font(WordwayFonts.titleSmall)
                if store.momentsState.circleFriends.isEmpty {
                    WordwaySecondaryButton(text: "Mời bạn thân vào Vòng bạn bè", icon: .plus, compact: true) {
                        activeSheet = .friends
                    }
                } else {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(store.momentsState.circleFriends, id: \.accountId) { friend in
                                let picked = selectedFriendIds.contains(friend.accountId)
                                WordwayTonalChip(text: friend.displayName, icon: picked ? .check : nil, selected: picked) {
                                    if picked { selectedFriendIds.remove(friend.accountId) }
                                    else { selectedFriendIds.insert(friend.accountId) }
                                }
                            }
                        }
                    }
                }

                let ttlVi = WordwayDisplayLabels.shared.directMomentTtlVi(ttl: selectedTtl)
                let blurVi = applyPrivacyBlur ? "Làm mờ mặt/biển số" : "Không làm mờ"
                Button { showAdvancedSendOptions.toggle() } label: {
                    HStack {
                        Text("Tùy chọn: \(ttlVi) · \(blurVi)")
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkSecondary)
                        Spacer()
                        WordwayIcon(glyph: showAdvancedSendOptions ? .chevronUp : .chevronDown, tint: WordwayColors.inkSecondary, size: 15)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(WordwayColors.canvasCream)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(WordwayColors.borderCrisp, lineWidth: 1))
                }
                .buttonStyle(.plain)

                if showAdvancedSendOptions {
                    HStack(spacing: 8) {
                        WordwayTonalChip(
                            text: WordwayDisplayLabels.shared.directMomentTtlVi(ttl: .hours24),
                            selected: selectedTtl == .hours24
                        ) { selectedTtl = .hours24 }
                        WordwayTonalChip(
                            text: WordwayDisplayLabels.shared.directMomentTtlVi(ttl: .days7),
                            selected: selectedTtl == .days7
                        ) { selectedTtl = .days7 }
                        WordwayTonalChip(
                            text: WordwayDisplayLabels.shared.directMomentTtlVi(ttl: .days30),
                            selected: selectedTtl == .days30
                        ) { selectedTtl = .days30 }
                    }
                    HStack {
                        Text("Làm mờ khuôn mặt & biển số").font(WordwayFonts.bodySmall)
                        Spacer()
                        WordwayToggle(
                            isOn: $applyPrivacyBlur,
                            accessibilityLabelText: "Làm mờ khuôn mặt và biển số"
                        )
                    }
                }
            } else {
                Text("Tự động làm mờ khuôn mặt & biển số trước khi đăng.")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            }
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                WordwayPrimaryButton(
                    text: store.isProcessingPrivacyBlur
                        ? "Đang xử lý làm mờ ảnh..."
                        : (publishToDiscover ? "Đăng lên Khám phá" : "Gửi ngay"),
                    icon: .share,
                    tone: .success,
                    enabled: canSend
                ) {
                    if let cid = activeCardId {
                        if publishToDiscover {
                            store.publishPublicMoment(cardId: cid)
                        } else {
                            store.sendDirectMoment(
                                cardId: cid,
                                recipientIds: Array(selectedFriendIds),
                                ttl: selectedTtl,
                                applyBlur: applyPrivacyBlur
                            )
                        }
                        activeSheet = .none
                    }
                }
                .padding(16)
            }
        }
    }

    @ViewBuilder
    private func circleFriendsSheet(account: MomentsAccountState) -> some View {
        WordwayBottomSheetOverlay(
            title: "Vòng bạn bè (\(account.circleCount)/\(account.circleLimit))",
            subtitle: "Kết nối bằng mã mời",
            badgeIcon: .heart,
            headerTint: WordwayColors.heroMintBg,
            onDismiss: { activeSheet = .none }
        ) {
            WordwayPrimaryButton(text: "Tạo mã mời mới", icon: .plus, tone: .tangerine, compact: true) {
                copiedInviteCode = nil
                store.createFriendInvite()
            }
            if let code = store.momentsState.latestInvite?.inviteCode {
                WordwayNoticeBanner(
                    text: "Mã mời của bạn: \(code)",
                    actionLabel: copiedInviteCode == code ? "Đã chép" : "Sao chép"
                ) {
                    #if canImport(UIKit)
                    UIPasteboard.general.string = code
                    #endif
                    WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
                    copiedInviteCode = code
                }
            }
            HStack(alignment: .bottom, spacing: 8) {
                WordwayTextField(label: "Nhập mã mời bạn", placeholder: "Nhập mã mời từ bạn bè", text: $inviteCodeInput)
                WordwayPrimaryButton(
                    text: "Kết bạn",
                    tone: .success,
                    compact: true,
                    enabled: !inviteCodeInput.trimmingCharacters(in: .whitespaces).isEmpty
                ) {
                    store.acceptFriendInvite(code: inviteCodeInput)
                    inviteCodeInput = ""
                }
                .frame(width: 104)
            }
            if store.momentsState.circleFriends.isEmpty {
                Text("Gửi hoặc nhập mã mời để thêm bạn.")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            } else {
                WordwayDivider()
                ForEach(store.momentsState.circleFriends, id: \.accountId) { friend in
                    HStack {
                        Text(friend.displayName).font(WordwayFonts.titleSmall)
                        Spacer()
                        WordwayGhostButton(text: "Hủy bạn", isDanger: true) {
                            store.removeCircleFriend(accountId: friend.accountId)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(WordwayColors.canvasCream)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
            }
        } footerContent: {
            EmptyView()
        }
    }

    @ViewBuilder
    private func momentsSettingsSheet(account: MomentsAccountState) -> some View {
        let displayName = account.displayName ?? "Tài khoản Moments"
        let sentMoments = store.momentsState.sentMoments

        WordwayBottomSheetOverlay(
            title: "Cài đặt Moments",
            subtitle: nil,
            badgeIcon: .settings,
            headerTint: WordwayColors.surfaceTonal,
            onDismiss: { activeSheet = .none }
        ) {
            // 1. Compact Profile Card
            WordwayCard(
                cornerRadius: 18,
                padding: 14,
                background: WordwayColors.heroPeachBg,
                borderColor: WordwayColors.borderTonal,
                showBottomLip: false
            ) {
                HStack(spacing: 12) {
                    Circle()
                        .fill(WordwayColors.actionOrangePrimary)
                        .frame(width: 40, height: 40)
                        .overlay(
                            Text(WordwayUiTextFormatters.shared.monogramInitialFor(label: displayName))
                                .font(WordwayFonts.titleMedium)
                                .fontWeight(.heavy)
                                .foregroundColor(WordwayColors.inkOnDark)
                        )
                    VStack(alignment: .leading, spacing: 2) {
                        Text(displayName)
                            .font(WordwayFonts.titleMedium)
                            .foregroundColor(WordwayColors.inkPrimary)
                            .lineLimit(1)
                        Text("\(account.circleCount)/\(account.circleLimit) bạn thân")
                            .font(WordwayFonts.labelNav)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }

            // 2. Essential Controls Card
            WordwayCard(
                cornerRadius: 18,
                padding: 14,
                background: WordwayColors.surfaceElevated,
                borderColor: WordwayColors.borderCrisp,
                showBottomLip: false
            ) {
                HStack {
                    Text("Khám phá cộng đồng")
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    WordwayToggle(
                        isOn: Binding(
                            get: { account.discoverEnabled },
                            set: { store.setDiscoverEnabled($0) }
                        ),
                        accessibilityLabelText: "Khám phá cộng đồng"
                    )
                }

                WordwayDivider()

                Button {
                    WordwayHaptics.selection()
                    store.refreshMoments()
                } label: {
                    HStack(spacing: 12) {
                        WordwayIcon(glyph: .refresh, tint: WordwayColors.actionGreenPrimary, size: 18)
                        Text("Đồng bộ ngay")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkPrimary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        WordwayIcon(glyph: .chevronRight, tint: WordwayColors.inkTertiary, size: 16)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }

            // 3. Sent Moments Card (only shown when non-empty, up to 6)
            if !sentMoments.isEmpty {
                Text("Thẻ đã gửi (\(sentMoments.count))")
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.inkSecondary)

                WordwayCard(
                    cornerRadius: 18,
                    padding: 14,
                    background: WordwayColors.surfaceElevated,
                    borderColor: WordwayColors.borderCrisp,
                    showBottomLip: false
                ) {
                    let visibleSent = Array(sentMoments.prefix(6))
                    ForEach(Array(visibleSent.enumerated()), id: \.element.moment.momentId) { idx, sent in
                        HStack(spacing: 10) {
                            WordwayPhotoVisual(
                                photoUri: sent.moment.photoUrl,
                                label: sent.moment.term,
                                height: 40,
                                cornerRadius: 10
                            )
                            .frame(width: 40, height: 40)

                            VStack(alignment: .leading, spacing: 1) {
                                Text(sent.moment.term)
                                    .font(WordwayFonts.titleSmall)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .lineLimit(1)
                                Text("\(sent.saveCount) lưu")
                                    .font(WordwayFonts.labelNav)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkSecondary)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            WordwayGhostButton(text: "Thu hồi", isDanger: true) {
                                store.withdrawMoment(momentId: sent.moment.momentId)
                            }
                        }
                        if idx < visibleSent.count - 1 {
                            WordwayDivider()
                        }
                    }
                }
            }

            // 4. Account Actions Card
            WordwayCard(
                cornerRadius: 18,
                padding: 14,
                background: WordwayColors.surfaceElevated,
                borderColor: WordwayColors.borderCrisp,
                showBottomLip: false
            ) {
                Button {
                    activeSheet = .none
                    Task {
                        await store.signOutMomentsAccount()
                    }
                } label: {
                    HStack(spacing: 12) {
                        WordwayIcon(glyph: .back, tint: WordwayColors.inkSecondary, size: 18)
                        Text("Đăng xuất Moments")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkPrimary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        WordwayIcon(glyph: .chevronRight, tint: WordwayColors.inkTertiary, size: 16)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)

                WordwayDivider()

                Button {
                    activeSheet = .none
                    showDeleteAccountConfirm = true
                } label: {
                    HStack(spacing: 12) {
                        WordwayIcon(glyph: .trash, tint: WordwayColors.dangerInk, size: 18)
                        Text("Xóa tài khoản Moments")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.dangerInk)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        } footerContent: {
            EmptyView()
        }
    }

    @ViewBuilder
    private func safetySheet(for target: CachedMoment) -> some View {
        WordwayBottomSheetOverlay(
            title: "Tùy chọn an toàn",
            subtitle: "Thẻ '\(target.term)' từ \(target.senderDisplayName)",
            badgeIcon: .flag,
            headerTint: WordwayColors.surfaceTonal,
            onDismiss: { safetyActionMoment = nil }
        ) {
            WordwaySecondaryButton(text: "Báo cáo nội dung không phù hợp", icon: .flag, compact: true) {
                safetyActionMoment = nil
                store.reportMoment(momentId: target.momentId)
            }
            if let senderId = target.senderAccountId {
                WordwayGhostButton(text: "Chặn \(target.senderDisplayName)", isDanger: true) {
                    safetyActionMoment = nil
                    store.blockSender(accountId: senderId, displayName: target.senderDisplayName)
                }
            }
        } footerContent: {
            EmptyView()
        }
    }

    @ViewBuilder
    private func unifiedAuthCanvas() -> some View {
        let trimmedEmail = emailInput.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanedCode = otpCodeInput.trimmingCharacters(in: .whitespacesAndNewlines)
        let isSixDigitCode = cleanedCode.count == 6 && cleanedCode.allSatisfy(\.isNumber)

        VStack(alignment: .leading, spacing: 14) {
            if let onBack {
                HStack {
                    WordwayIconButton(
                        glyph: .back,
                        size: 44,
                        cornerRadius: 14,
                        accessibilityLabelText: "Quay lại"
                    ) {
                        store.playSoundEffect(.tap)
                        onBack()
                    }
                    Spacer()
                }
            }

            // 1. Clean full-canvas Hero (zero nested card frame)
            VStack(spacing: 8) {
                WordwayMascotView(pose: .friends, height: 88, animated: true, showShadow: false)
                Text("Đăng nhập hoặc tạo Moments")
                    .font(WordwayFonts.headlineSmall)
                    .foregroundColor(WordwayColors.inkPrimary)
                    .multilineTextAlignment(.center)
                Text("Kết nối vòng bạn bè và chia sẻ thẻ từ vựng.")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 8)
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 4)

            if let authError = authErrorMessage {
                WordwayNoticeBanner(text: authError, isError: true)
            }

            // 2. Email OTP immediately visible at top
            VStack(alignment: .leading, spacing: 10) {
                Text("Tiếp tục bằng Email OTP")
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)

                HStack(alignment: .bottom, spacing: 8) {
                    WordwayTextField(
                        label: "Email của bạn",
                        placeholder: "ban@example.com",
                        text: $emailInput,
                        clearable: true,
                        emailInput: true
                    )
                    .onChange(of: emailInput) { _, newValue in
                        let normalized = newValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        if let sentTo = otpEmailSentTo, sentTo != normalized {
                            activeOtpChallengeId = nil
                            otpEmailSentTo = nil
                            otpStatusNotice = nil
                        }
                    }

                    if otpCooldownSeconds > 0 {
                        WordwaySecondaryButton(
                            text: "\(otpCooldownSeconds)s",
                            compact: true,
                            enabled: false
                        ) {}
                        .monospacedDigit()
                        .frame(width: 104)
                    } else {
                        WordwaySecondaryButton(
                            text: activeOtpChallengeId == nil ? "Gửi mã" : "Gửi lại",
                            compact: true,
                            enabled: !isAuthBusy && !trimmedEmail.isEmpty
                        ) {
                            Task { await runRequestEmailOtp() }
                        }
                        .frame(width: 104)
                    }
                }

                if let otpStatusNotice {
                    Text(otpStatusNotice)
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.pamGoodInk)
                        .monospacedDigit()
                }

                #if DEBUG
                if store.endpointConfig.momentsBaseUrl == nil {
                    Text("Bản thử nghiệm cục bộ: mã OTP mặc định là 123456.")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .monospacedDigit()
                }
                #endif

                WordwayTextField(
                    label: "Mã xác thực 6 số",
                    placeholder: "123456",
                    text: $otpCodeInput,
                    clearable: true,
                    numericOnly: true,
                    monospacedDigits: true,
                    maxLength: 6
                )

                WordwayPrimaryButton(
                    text: isAuthBusy ? "Đang xác thực..." : "Tiếp tục",
                    icon: .check,
                    tone: .burntOrange,
                    enabled: !isAuthBusy && !trimmedEmail.isEmpty && isSixDigitCode
                ) {
                    Task { await runSubmitEmailOtp() }
                }
            }

            // 3. Horizontal divider
            Text("— hoặc —")
                .font(WordwayFonts.labelChip)
                .foregroundColor(WordwayColors.inkTertiary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 2)

            // 4. Equal-prominence Social Sign-In buttons (Apple Guideline 4.8)
            VStack(spacing: 10) {
                MomentsAuthProviderButton(
                    title: isAuthBusy ? "Đang xác thực..." : "Tiếp tục với Google",
                    badge: .google,
                    faceColor: Color.white,
                    lipColor: WordwayColors.lipNeutral,
                    borderColor: WordwayColors.borderCrisp,
                    inkColor: WordwayColors.inkPrimary,
                    enabled: !isAuthBusy
                ) {
                    Task { await runGoogleAuth() }
                }

                MomentsAuthProviderButton(
                    title: isAuthBusy ? "Đang xác thực..." : "Tiếp tục với Apple",
                    badge: .apple,
                    faceColor: WordwayColors.cameraDark,
                    lipColor: WordwayColors.lipInk,
                    borderColor: WordwayColors.cameraDark,
                    inkColor: WordwayColors.inkOnDark,
                    enabled: !isAuthBusy
                ) {
                    Task { await runAppleAuth() }
                }
            }
        }
        .padding(.horizontal, 4)
    }

    @MainActor
    private func runAppleAuth() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil

        isAuthBusy = true
        defer { isAuthBusy = false }

        let nativeOutcome = await store.authenticateWithApple()
        await finishNativeOAuth(provider: .apple, nativeOutcome: nativeOutcome)
    }

    @MainActor
    private func runGoogleAuth() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil

        isAuthBusy = true
        defer { isAuthBusy = false }

        let nativeOutcome = await store.authenticateWithGoogle()
        await finishNativeOAuth(provider: .google, nativeOutcome: nativeOutcome)
    }

    @MainActor
    private func finishNativeOAuth(
        provider: MomentAuthProvider,
        nativeOutcome: IosNativeAuthResult
    ) async {
        switch nativeOutcome {
        case .success(let idToken, let rawNonce, let appleDisplayName):
            do {
                let authOutcome = try await store.signInWithProvider(
                    provider: provider,
                    providerToken: idToken,
                    providerNonce: rawNonce,
                    displayName: appleDisplayName
                )
                handleMomentsAuthOutcome(authOutcome)
            } catch {
                authErrorMessage = "Không thể kết nối tài khoản Moments lúc này. Vui lòng thử lại."
            }
        case .cancelled:
            break
        case .unavailable(let messageVi), .failed(let messageVi):
            authErrorMessage = messageVi
        }
    }

    @MainActor
    private func runRequestEmailOtp() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil

        isAuthBusy = true
        defer { isAuthBusy = false }

        let trimmedEmail = emailInput.trimmingCharacters(in: .whitespacesAndNewlines)
        do {
            let outcome = try await store.requestMomentsEmailOtp(email: trimmedEmail)
            switch onEnum(of: outcome) {
            case .sent(let sent):
                activeOtpChallengeId = sent.challengeId
                otpEmailSentTo = trimmedEmail
                otpStatusNotice = "Đã gửi mã 6 số tới \(trimmedEmail)."
                startOtpCooldown(seconds: 60)
            case .rateLimited(let limited):
                authErrorMessage = limited.messageVi
                startOtpCooldown(seconds: max(1, limited.retryAfterSeconds?.intValue ?? 60))
            case .failed(let failed):
                authErrorMessage = failed.messageVi
            }
        } catch {
            authErrorMessage = "Không thể gửi mã xác thực qua email lúc này. Vui lòng kiểm tra mạng và thử lại."
        }
    }

    @MainActor
    private func runSubmitEmailOtp() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil

        let targetEmail = (otpEmailSentTo ?? emailInput).trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanedCode = otpCodeInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !targetEmail.isEmpty, cleanedCode.count == 6, cleanedCode.allSatisfy(\.isNumber) else {
            authErrorMessage = "Vui lòng nhập đầy đủ mã xác thực gồm 6 chữ số."
            return
        }

        isAuthBusy = true
        defer { isAuthBusy = false }

        let encodedOtpToken = store.core.moments.encodeEmailOtpToken(
            email: targetEmail,
            code: cleanedCode,
            challengeId: activeOtpChallengeId
        )

        do {
            let authOutcome = try await store.signInWithProvider(
                provider: .emailOtp,
                providerToken: encodedOtpToken,
                providerNonce: nil,
                displayName: nil
            )
            handleMomentsAuthOutcome(authOutcome)
        } catch {
            authErrorMessage = "Không thể kết nối tài khoản Moments lúc này. Vui lòng thử lại."
        }
    }

    @MainActor
    private func handleMomentsAuthOutcome(_ outcome: MomentsAccountOutcome) {
        switch onEnum(of: outcome) {
        case .connected:
            authErrorMessage = nil
            otpStatusNotice = nil
            otpCodeInput = ""
            activeOtpChallengeId = nil
            otpEmailSentTo = nil
            otpCooldownTask?.cancel()
            otpCooldownTask = nil
            otpCooldownSeconds = 0
            onAuthSucceeded?()
        case .accountNotFound(let notFound):
            authErrorMessage = notFound.messageVi
        case .accountAlreadyExists(let exists):
            authErrorMessage = exists.messageVi
        case .rateLimited(let limited):
            authErrorMessage = limited.messageVi
            if let seconds = limited.retryAfterSeconds?.intValue, seconds > 0 {
                startOtpCooldown(seconds: seconds)
            }
        case .unauthorized(let unauthorized):
            authErrorMessage = unauthorized.messageVi
        case .failed(let failed):
            authErrorMessage = failed.messageVi
        }
    }

    @MainActor
    private func startOtpCooldown(seconds: Int) {
        otpCooldownTask?.cancel()
        otpCooldownSeconds = max(0, seconds)
        guard otpCooldownSeconds > 0 else { return }
        otpCooldownTask = Task { @MainActor in
            while !Task.isCancelled && otpCooldownSeconds > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard !Task.isCancelled else { break }
                if otpCooldownSeconds > 0 {
                    otpCooldownSeconds -= 1
                }
            }
        }
    }
}

private struct CircleSwipeDeck: View {
    let moment: CachedMoment
    let remainingCount: Int
    let hapticsEnabled: Bool
    var isSpeaking: Bool = false
    let onSpeak: () -> Void
    let onSaveAndAdvance: () -> Void
    let onSkip: () -> Void
    let onOpenSafety: () -> Void

    @State private var offsetX: CGFloat = 0
    @State private var isCommitting: Bool = false

    private let cardHeight: CGFloat = 352
    private let threshold: CGFloat = 108

    private func resetDrag() {
        withAnimation(.spring(response: 0.34, dampingFraction: 0.72)) {
            offsetX = 0
        }
    }

    var body: some View {
        let rightAlpha = min(1.0, max(0.0, (Double(offsetX) - 24.0) / Double(threshold - 24.0)))
        let leftAlpha = min(1.0, max(0.0, (Double(-offsetX) - 24.0) / Double(threshold - 24.0)))
        let rotationDeg = min(14.0, max(-14.0, Double(offsetX) / 24.0))

        VStack(spacing: 12) {
            ZStack(alignment: .top) {
                if remainingCount >= 3 {
                    RoundedRectangle(cornerRadius: 26, style: .continuous)
                        .fill(WordwayColors.stackPeekBack)
                        .overlay(
                            RoundedRectangle(cornerRadius: 26, style: .continuous)
                                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                        )
                        .frame(height: cardHeight)
                        .padding(.horizontal, 24)
                        .padding(.top, 20)
                }

                if remainingCount >= 2 {
                    RoundedRectangle(cornerRadius: 26, style: .continuous)
                        .fill(WordwayColors.stackPeekMid)
                        .overlay(
                            RoundedRectangle(cornerRadius: 26, style: .continuous)
                                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                        )
                        .frame(height: cardHeight)
                        .padding(.horizontal, 12)
                        .padding(.top, 10)
                }

                ZStack {
                    WordwayPhotoVisual(
                        photoUri: moment.photoUrl,
                        label: moment.term,
                        height: cardHeight,
                        cornerRadius: 26,
                        background: WordwayColors.surfaceTonal,
                        withBottomScrim: true
                    )

                    VStack {
                        HStack {
                            HStack(spacing: 6) {
                                Text(moment.senderDisplayName)
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkOnDark)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 6)
                                    .background(WordwayColors.cameraGlass)
                                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                                            .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1)
                                    )

                                WordwayPillTag(
                                    text: moment.targetLanguage.isoCode.uppercased(),
                                    background: WordwayColors.cameraGlass,
                                    foreground: WordwayColors.inkOnDark,
                                    borderColor: WordwayColors.cameraGlassStroke
                                )

                                if moment.savedLocally {
                                    WordwayPillTag(
                                        text: "Đã lưu",
                                        icon: .check,
                                        background: WordwayColors.actionGreenSoft,
                                        foreground: WordwayColors.pamGoodInk,
                                        borderColor: nil
                                    )
                                }
                            }

                            Spacer()

                            Button(action: onOpenSafety) {
                                Circle()
                                    .fill(WordwayColors.cameraGlass)
                                    .frame(width: 44, height: 44)
                                    .overlay(
                                        Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1)
                                    )
                                    .overlay(
                                        WordwayIcon(
                                            glyph: .flag,
                                            tint: WordwayColors.inkOnDark.opacity(0.86),
                                            size: 16
                                        )
                                    )
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Tùy chọn an toàn và báo cáo")
                        }

                        Spacer()

                        HStack(alignment: .bottom, spacing: 10) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(moment.term)
                                    .font(WordwayFonts.headlineLarge)
                                    .foregroundColor(WordwayColors.inkOnDark)
                                Text(senseAndPhoneticLine(sense: moment.sense, phonetic: moment.phonetic))
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkOnDark.opacity(0.92))
                                    .lineLimit(2)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            Button(action: onSpeak) {
                                Circle()
                                    .fill(WordwayColors.brandTangerine)
                                    .frame(width: 44, height: 44)
                                    .overlay(
                                        Circle().stroke(WordwayColors.surfaceElevated, lineWidth: 2)
                                    )
                                    .overlay(
                                        WordwaySpeakerGlyph(
                                            isActive: isSpeaking,
                                            tint: WordwayColors.inkPrimary,
                                            iconSize: 20
                                        )
                                    )
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Nghe phát âm từ")
                        }
                    }
                    .padding(14)

                    // Tilted swipe stamps
                    if rightAlpha > 0.02 {
                        VStack {
                            HStack {
                                Text(moment.savedLocally ? "ĐÃ LƯU" : "LƯU THẺ")
                                    .font(WordwayFonts.titleMedium)
                                    .fontWeight(.heavy)
                                    .foregroundColor(WordwayColors.pamGoodInk)
                                    .padding(.horizontal, 14)
                                    .padding(.vertical, 6)
                                    .background(WordwayColors.actionGreenSoft.opacity(0.92))
                                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                                            .stroke(WordwayColors.actionGreenPrimary, lineWidth: 2.5)
                                    )
                                    .rotationEffect(.degrees(-12))
                                    .opacity(rightAlpha)
                                    .padding(.leading, 24)
                                    .padding(.top, 70)
                                Spacer()
                            }
                            Spacer()
                        }
                        .allowsHitTesting(false)
                    }

                    if leftAlpha > 0.02 {
                        VStack {
                            HStack {
                                Spacer()
                                Text("TIẾP THEO")
                                    .font(WordwayFonts.titleMedium)
                                    .fontWeight(.heavy)
                                    .foregroundColor(WordwayColors.dangerInk)
                                    .padding(.horizontal, 14)
                                    .padding(.vertical, 6)
                                    .background(WordwayColors.dangerSoft.opacity(0.92))
                                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                                            .stroke(WordwayColors.dangerPrimary, lineWidth: 2.5)
                                    )
                                    .rotationEffect(.degrees(12))
                                    .opacity(leftAlpha)
                                    .padding(.trailing, 24)
                                    .padding(.top, 70)
                            }
                            Spacer()
                        }
                        .allowsHitTesting(false)
                    }
                }
                .frame(height: cardHeight)
                .clipShape(RoundedRectangle(cornerRadius: 26, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 26, style: .continuous)
                        .stroke(WordwayColors.borderCrisp, lineWidth: 2)
                )
                .offset(x: offsetX)
                .rotationEffect(.degrees(rotationDeg))
                .gesture(
                    DragGesture(minimumDistance: 12)
                        .onChanged { value in
                            guard !isCommitting else { return }
                            offsetX = value.translation.width
                        }
                        .onEnded { value in
                            guard !isCommitting else { return }
                            let currentX = value.translation.width
                            if currentX >= threshold {
                                isCommitting = true
                                WordwayHaptics.success(enabled: hapticsEnabled)
                                withAnimation(.easeOut(duration: 0.19)) {
                                    offsetX = 480
                                }
                                Task {
                                    try? await Task.sleep(for: .milliseconds(195))
                                    await MainActor.run {
                                        onSaveAndAdvance()
                                    }
                                }
                            } else if currentX <= -threshold {
                                isCommitting = true
                                WordwayHaptics.selection(enabled: hapticsEnabled)
                                withAnimation(.easeOut(duration: 0.19)) {
                                    offsetX = -480
                                }
                                Task {
                                    try? await Task.sleep(for: .milliseconds(195))
                                    await MainActor.run {
                                        onSkip()
                                    }
                                }
                            } else {
                                resetDrag()
                            }
                        }
                )
            }

            SwipeHintBar(remainingCount: remainingCount, leftLabel: "thẻ tiếp")
        }
        .onChange(of: moment.momentId) { _, _ in
            offsetX = 0
            isCommitting = false
        }
    }
}

private struct SwipeHintBar: View {
    let remainingCount: Int
    let leftLabel: String

    var body: some View {
        HStack {
            Text("Quẹt trái \(leftLabel), quẹt phải lưu thẻ")
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkSecondary)
            Spacer()
            Text("1/\(remainingCount)")
                .font(WordwayFonts.labelChip)
                .monospacedDigit()
                .fontWeight(.bold)
                .foregroundColor(WordwayColors.actionOrangeInk)
        }
        .padding(.horizontal, 6)
    }
}

/// Equal-prominence stacked auth button matching Wordway Tactile Crisp 50pt + 4pt lip geometry
/// so Sign in with Apple, Google Sign-In, and Email OTP carry identical visual weight (Apple Guideline 4.8).
private struct MomentsAuthProviderButton: View {
    let title: String
    let badge: MomentsAuthProviderBadgeKind
    let faceColor: Color
    let lipColor: Color
    let borderColor: Color
    let inkColor: Color
    var enabled: Bool = true
    let action: () -> Void

    var body: some View {
        let resolvedFace = enabled ? faceColor : WordwayColors.surfaceMuted
        let resolvedLip = enabled ? lipColor : WordwayColors.lipNeutral
        let resolvedBorder = enabled ? borderColor : WordwayColors.borderCrisp
        let resolvedInk = enabled ? inkColor : WordwayColors.inkTertiary

        Button {
            WordwayHaptics.impact(.medium)
            action()
        } label: {
            HStack(spacing: 10) {
                MomentsAuthProviderBadge(kind: badge, tint: resolvedInk)
                Text(title)
                    .font(WordwayFonts.labelButton)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(
            WordwayTactileButtonStyle(
                faceColor: resolvedFace,
                lipColor: resolvedLip,
                inkColor: resolvedInk,
                borderColor: resolvedBorder,
                borderWidth: 1.5,
                height: 50,
                lipDepth: 4
            )
        )
        .disabled(!enabled)
    }
}

private struct MomentsAuthProviderBadge: View {
    let kind: MomentsAuthProviderBadgeKind
    let tint: Color

    var body: some View {
        Group {
            switch kind {
            case .apple:
                Image(systemName: "apple.logo")
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundColor(tint)
            case .google:
                WordwayGoogleLogoIcon(size: 20)
            }
        }
        .frame(width: 20, height: 20)
    }
}

private struct DiscoverCardStackView: View {
    let item: DiscoverMoment
    var nextItem: DiscoverMoment? = nil
    let remainingCount: Int
    var shouldPeekNudge: Bool = false
    var onPeekNudgeFinished: () -> Void = {}
    var hapticsEnabled: Bool = true
    var isSpeaking: Bool = false
    let onSpeak: () -> Void
    let onSave: () -> Void
    let onNext: () -> Void
    let onRefresh: () -> Void
    let onReport: () -> Void

    @State private var offsetX: CGFloat = 0
    @State private var isCommitting: Bool = false
    @State private var crossedThresholdHaptic: Bool = false
    @State private var userInteracted: Bool = false

    private let cardHeight: CGFloat = 368
    private let threshold: CGFloat = 108

    private func triggerFling(save: Bool) {
        guard !isCommitting else { return }
        userInteracted = true
        onPeekNudgeFinished()
        isCommitting = true
        if save {
            WordwayHaptics.success(enabled: hapticsEnabled)
        } else {
            WordwayHaptics.selection(enabled: hapticsEnabled)
        }
        withAnimation(.easeOut(duration: 0.23)) {
            offsetX = save ? 520 : -520
        }
        Task {
            try? await Task.sleep(for: .milliseconds(235))
            await MainActor.run {
                if save {
                    onSave()
                } else {
                    onNext()
                }
            }
        }
    }

    var body: some View {
        let sourceBadge = item.isOfficialSeed ? "Từ Wordway" : item.senderDisplayName
        let dragProgress = min(1.0, max(-1.0, Double(offsetX / threshold)))
        let rightProgress = max(0.0, dragProgress)
        let leftProgress = max(0.0, -dragProgress)
        let absProgress = abs(dragProgress)

        let dynamicBorder: Color = {
            if rightProgress > 0.04 {
                return interpolateColor(WordwayColors.borderCrisp, WordwayColors.actionGreenPrimary, fraction: rightProgress)
            }
            if leftProgress > 0.04 {
                return interpolateColor(WordwayColors.borderCrisp, WordwayColors.dangerPrimary, fraction: leftProgress)
            }
            return WordwayColors.borderCrisp
        }()

        VStack(spacing: 16) {
            ZStack(alignment: .top) {
                // Layer 3 back card lifts dynamically
                if remainingCount >= 3 {
                    let backScale = 0.89 + 0.05 * absProgress
                    let backOffsetY = 22.0 - 11.0 * absProgress
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .fill(WordwayColors.stackPeekBack)
                        .overlay(
                            RoundedRectangle(cornerRadius: 28, style: .continuous)
                                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                        )
                        .frame(height: cardHeight)
                        .scaleEffect(backScale)
                        .offset(y: backOffsetY)
                }

                // Layer 2 next card preview rises smoothly
                if remainingCount >= 2 {
                    let midScale = 0.945 + 0.055 * absProgress
                    let midOffsetY = 11.0 * (1.0 - absProgress)
                    let midAlpha = 0.82 + 0.18 * absProgress
                    ZStack(alignment: .bottomLeading) {
                        if let nextItem {
                            WordwayPhotoVisual(
                                photoUri: nextItem.photoUrl,
                                label: nextItem.topic,
                                height: cardHeight,
                                cornerRadius: 28,
                                background: WordwayColors.stackPeekMid,
                                withBottomScrim: true
                            )
                            VStack(alignment: .leading, spacing: 2) {
                                Text(nextItem.term)
                                    .font(WordwayFonts.headlineSmall)
                                    .foregroundColor(WordwayColors.inkOnDark.opacity(0.9))
                                let nextSense = nextItem.sense.trimmingCharacters(in: .whitespacesAndNewlines)
                                if !nextSense.isEmpty {
                                    Text(nextSense)
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkOnDark.opacity(0.78))
                                }
                            }
                            .padding(18)
                        } else {
                            RoundedRectangle(cornerRadius: 28, style: .continuous)
                                .fill(WordwayColors.stackPeekMid)
                        }
                    }
                    .frame(height: cardHeight)
                    .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 28, style: .continuous)
                            .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                    )
                    .scaleEffect(midScale)
                    .offset(y: midOffsetY)
                    .opacity(midAlpha)
                }

                // Active top Discover swipe card
                ZStack {
                    WordwayPhotoVisual(
                        photoUri: item.photoUrl,
                        label: item.topic,
                        height: cardHeight,
                        cornerRadius: 28,
                        background: WordwayColors.surfaceTonal,
                        withBottomScrim: true
                    )

                    VStack {
                        HStack {
                            HStack(spacing: 6) {
                                Text(sourceBadge)
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkOnDark)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 7)
                                    .background(WordwayColors.cameraGlass)
                                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                                            .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1)
                                    )

                                WordwayPillTag(
                                    text: item.targetLanguage.isoCode.uppercased(),
                                    background: WordwayColors.cameraGlass,
                                    foreground: WordwayColors.inkOnDark,
                                    borderColor: WordwayColors.cameraGlassStroke
                                )
                            }

                            Spacer()

                            HStack(spacing: 8) {
                                Button(action: onRefresh) {
                                    Circle()
                                        .fill(WordwayColors.cameraGlass)
                                        .frame(width: 44, height: 44)
                                        .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                                        .overlay(
                                            WordwayIcon(glyph: .refresh, tint: WordwayColors.inkOnDark, size: 18)
                                        )
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Làm mới Khám phá")

                                Button(action: onReport) {
                                    Circle()
                                        .fill(WordwayColors.cameraGlass)
                                        .frame(width: 44, height: 44)
                                        .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                                        .overlay(
                                            WordwayIcon(glyph: .flag, tint: WordwayColors.inkOnDark, size: 18)
                                        )
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Báo cáo thẻ")
                            }
                        }

                        Spacer()

                        HStack(alignment: .bottom, spacing: 10) {
                            VStack(alignment: .leading, spacing: 4) {
                                if !item.topic.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    Text(item.topic)
                                        .font(WordwayFonts.labelNav)
                                        .foregroundColor(WordwayColors.inkOnDark.opacity(0.92))
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 3)
                                        .background(WordwayColors.cameraGlass)
                                        .clipShape(Capsule())
                                }
                                Text(item.term)
                                    .font(WordwayFonts.headlineLarge)
                                    .foregroundColor(WordwayColors.inkOnDark)
                                Text(senseAndPhoneticLine(sense: item.sense, phonetic: item.phonetic))
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkOnDark.opacity(0.92))
                                    .lineLimit(2)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            Button(action: onSpeak) {
                                Circle()
                                    .fill(WordwayColors.brandTangerine)
                                    .frame(width: 46, height: 46)
                                    .overlay(
                                        Circle().stroke(WordwayColors.surfaceElevated, lineWidth: 2)
                                    )
                                    .overlay(
                                        WordwaySpeakerGlyph(
                                            isActive: isSpeaking,
                                            tint: WordwayColors.inkPrimary,
                                            iconSize: 20
                                        )
                                    )
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Nghe phát âm từ")
                        }
                    }
                    .padding(16)

                    if rightProgress > 0.02 {
                        LinearGradient(
                            colors: [
                                WordwayColors.actionGreenPrimary.opacity(0.44 * rightProgress),
                                WordwayColors.actionGreenPrimary.opacity(0.14 * rightProgress)
                            ],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .allowsHitTesting(false)

                        SwipeDirectionMedallion(
                            glyph: .bookmark,
                            filled: true,
                            tintColor: WordwayColors.actionGreenPrimary,
                            progress: rightProgress,
                            tiltDegrees: -8
                        )
                    }

                    if leftProgress > 0.02 {
                        LinearGradient(
                            colors: [
                                WordwayColors.dangerPrimary.opacity(0.14 * leftProgress),
                                WordwayColors.dangerPrimary.opacity(0.42 * leftProgress)
                            ],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .allowsHitTesting(false)

                        SwipeDirectionMedallion(
                            glyph: .close,
                            filled: false,
                            tintColor: WordwayColors.dangerPrimary,
                            progress: leftProgress,
                            tiltDegrees: 8
                        )
                    }
                }
                .frame(height: cardHeight)
                .background(WordwayColors.surfaceElevated)
                .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .stroke(dynamicBorder, lineWidth: 2)
                )
                .offset(x: offsetX, y: abs(offsetX) * 0.045)
                .rotationEffect(.degrees(min(16.0, max(-16.0, Double(offsetX) / 21.0))))
                .gesture(
                    DragGesture(minimumDistance: 10)
                        .onChanged { value in
                            guard !isCommitting else { return }
                            userInteracted = true
                            onPeekNudgeFinished()
                            let nextX = value.translation.width
                            let nowCrossed = abs(nextX) >= threshold
                            if nowCrossed && !crossedThresholdHaptic {
                                crossedThresholdHaptic = true
                                WordwayHaptics.selection(enabled: hapticsEnabled)
                            } else if !nowCrossed {
                                crossedThresholdHaptic = false
                            }
                            offsetX = nextX
                        }
                        .onEnded { value in
                            guard !isCommitting else { return }
                            let currentX = value.translation.width
                            if currentX >= threshold {
                                triggerFling(save: true)
                            } else if currentX <= -threshold {
                                triggerFling(save: false)
                            } else {
                                crossedThresholdHaptic = false
                                withAnimation(.spring(response: 0.34, dampingFraction: 0.72)) {
                                    offsetX = 0
                                }
                            }
                        }
                )
            }

            DiscoverNonTextActionDock(
                remainingCount: remainingCount,
                leftProgress: leftProgress,
                rightProgress: rightProgress,
                onSkipTap: { triggerFling(save: false) },
                onSaveTap: { triggerFling(save: true) }
            )
        }
        .task(id: "\(item.momentId)|\(shouldPeekNudge)") {
            guard shouldPeekNudge && !isCommitting else { return }
            try? await Task.sleep(for: .milliseconds(450))
            guard !Task.isCancelled && !userInteracted && !isCommitting else { return }
            withAnimation(.easeInOut(duration: 0.21)) {
                offsetX = 30
            }
            try? await Task.sleep(for: .milliseconds(210))
            guard !Task.isCancelled && !userInteracted && !isCommitting else { return }
            withAnimation(.easeInOut(duration: 0.26)) {
                offsetX = -24
            }
            try? await Task.sleep(for: .milliseconds(260))
            guard !Task.isCancelled && !userInteracted && !isCommitting else { return }
            withAnimation(.spring(response: 0.34, dampingFraction: 0.72)) {
                offsetX = 0
            }
            onPeekNudgeFinished()
        }
    }
}

private struct SwipeDirectionMedallion: View {
    let glyph: WordwayIconGlyph
    let filled: Bool
    let tintColor: Color
    let progress: Double
    let tiltDegrees: Double

    var body: some View {
        let scale = 0.58 + 0.54 * progress
        let alpha = min(1.0, max(0.0, progress * 1.25))
        let rotation = tiltDegrees * (1.0 - progress * 0.35)

        ZStack {
            Circle()
                .fill(tintColor.opacity(0.25))
                .frame(width: 92, height: 92)
            Circle()
                .fill(tintColor)
                .frame(width: 72, height: 72)
                .overlay(Circle().stroke(WordwayColors.inkOnDark, lineWidth: 3))
                .overlay(
                    WordwayIcon(
                        glyph: glyph,
                        tint: WordwayColors.inkOnDark,
                        size: 34,
                        filled: filled,
                        strokeWidth: 3
                    )
                )
        }
        .scaleEffect(scale)
        .opacity(alpha)
        .rotationEffect(.degrees(rotation))
        .allowsHitTesting(false)
    }
}

private struct DiscoverNonTextActionDock: View {
    let remainingCount: Int
    let leftProgress: Double
    let rightProgress: Double
    let onSkipTap: () -> Void
    let onSaveTap: () -> Void

    var body: some View {
        HStack {
            Spacer()
            HStack(spacing: 6) {
                WordwayIcon(
                    glyph: .back,
                    tint: WordwayColors.dangerPrimary.opacity(0.45 + 0.55 * leftProgress),
                    size: 18,
                    strokeWidth: 2.6
                )
                .scaleEffect(1.0 + 0.18 * leftProgress)

                DiscoverCircleSwipeButton(
                    glyph: .close,
                    filledOnActive: false,
                    activeColor: WordwayColors.dangerPrimary,
                    lipIdleColor: WordwayColors.dangerPrimary.opacity(0.28),
                    progress: leftProgress,
                    accessibilityLabelText: "Bỏ qua thẻ",
                    action: onSkipTap
                )
            }

            Spacer()

            Text("1/\(remainingCount)")
                .font(WordwayFonts.labelChip)
                .monospacedDigit()
                .fontWeight(.heavy)
                .foregroundColor(WordwayColors.actionOrangeInk)
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
                .background(WordwayColors.surfaceTonal)
                .clipShape(Capsule())
                .overlay(Capsule().stroke(WordwayColors.borderTonal, lineWidth: 1.5))

            Spacer()

            HStack(spacing: 6) {
                DiscoverCircleSwipeButton(
                    glyph: .bookmark,
                    filledOnActive: true,
                    activeColor: WordwayColors.actionGreenPrimary,
                    lipIdleColor: WordwayColors.actionGreenPrimary.opacity(0.28),
                    progress: rightProgress,
                    accessibilityLabelText: "Lưu thẻ",
                    action: onSaveTap
                )

                WordwayIcon(
                    glyph: .forward,
                    tint: WordwayColors.actionGreenPrimary.opacity(0.45 + 0.55 * rightProgress),
                    size: 18,
                    strokeWidth: 2.6
                )
                .scaleEffect(1.0 + 0.18 * rightProgress)
            }
            Spacer()
        }
        .padding(.horizontal, 8)
    }
}

private struct DiscoverCircleSwipeButton: View {
    let glyph: WordwayIconGlyph
    let filledOnActive: Bool
    let activeColor: Color
    let lipIdleColor: Color
    let progress: Double
    let accessibilityLabelText: String
    let action: () -> Void

    var body: some View {
        let scale = 1.0 + 0.20 * progress
        let faceColor = interpolateColor(WordwayColors.surfaceElevated, activeColor, fraction: progress)
        let borderColor = interpolateColor(activeColor.opacity(0.48), activeColor, fraction: progress)
        let lipColor = interpolateColor(lipIdleColor, activeColor.opacity(0.72), fraction: progress)
        let iconColor = interpolateColor(activeColor, WordwayColors.inkOnDark, fraction: progress)

        Button(action: action) {
            ZStack(alignment: .top) {
                Circle()
                    .fill(lipColor)
                    .frame(width: 60, height: 60)
                    .offset(y: 4)

                Circle()
                    .fill(faceColor)
                    .frame(width: 60, height: 60)
                    .overlay(Circle().stroke(borderColor, lineWidth: 2))
                    .overlay(
                        WordwayIcon(
                            glyph: glyph,
                            tint: iconColor,
                            size: 26,
                            filled: filledOnActive && progress > 0.18,
                            strokeWidth: 2.6
                        )
                    )
            }
            .frame(width: 60, height: 64)
            .scaleEffect(scale)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibilityLabelText)
    }
}
