import SwiftUI
import WordwayShared

/// Home dashboard matching Android `HomeScreen.kt` 1:1 (Wordmark + Language Switcher,
/// Streak Hero Card, flat Learning Progress card, Recent Vocabulary 3-column grid,
/// and Personal Milestones XP card with dynamic action CTA).
struct HomeTabView: View {
    var store: WordwayStore
    var onOpenReview: () -> Void
    var onOpenCollection: () -> Void
    var onSelectCard: (Card) -> Void = { _ in }
    var onOpenCamera: () -> Void
    var onOpenStreak: () -> Void = {}
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @State private var showLanguageSheet: Bool = false
    @State private var chartVisible: Bool = false

    var body: some View {
        let _ = store.cardsState.revision
        let _ = store.cardsState.activeTrackId
        let _ = store.cardsState.dueReviewCount
        let _ = store.learnerState.streak
        let _ = store.learnerState.learner.totalXp
        let _ = store.learnerState.activeTrack?.level
        let _ = store.learnerState.activeTrack?.targetLanguage
        let _ = store.askState.completedResponse?.responseId
        let _ = store.askState.phase

        let snap = store.core.cards.progressSnapshot()
        let recentCards = Array(
            store.core.cards.collection(
                filter: CollectionFilter(tripId: nil, topicId: nil, mastery: nil, completeness: nil)
            ).prefix(6)
        )
        let todayLearned = snap.todaySavedCards > 0
            || snap.todayRecallsCount > 0
            || (snap.heatmapLast30Days.last?.isLearningDay == true)
        let weeklyBarCells = Array(snap.heatmapLast30Days.suffix(7))
        let activeLanguage = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        let hapticsEnabled = store.learnerState.learner.hapticsEnabled
        let dueCount = Int(store.cardsState.dueReviewCount)

        ZStack {
            WordwayColors.canvasCream.ignoresSafeArea()

            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    // Header: Wordmark + Tappable Language Switcher Capsule
                    HStack(alignment: .center) {
                        WordwayWordmark(fontSize: 24, showRays: false, showOrangeEmblem: true)
                        Spacer()
                        Button {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            showLanguageSheet = true
                        } label: {
                            HStack(spacing: 6) {
                                WordwayLanguageFlagIcon(
                                    isoCode: activeLanguage.isoCode,
                                    width: 24,
                                    height: 16
                                )
                                Text(activeLanguage.isoCode.uppercased())
                                    .font(WordwayFonts.labelChip.weight(.bold))
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkPrimary)
                                WordwayIcon(glyph: .chevronDown, tint: WordwayColors.inkSecondary, size: 14)
                            }
                            .padding(.horizontal, 11)
                            .padding(.vertical, 6)
                            .frame(minHeight: 38)
                            .background(WordwayColors.surfaceElevated)
                            .clipShape(Capsule())
                            .overlay(Capsule().stroke(WordwayColors.borderCrisp, lineWidth: 1.5))
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Đổi ngôn ngữ học")
                    }

                    // Prominent Streak Hero Card with 7-day Bé Cam tracker
                    WordwayStreakHeroCard(
                        snapshot: snap,
                        todayLearned: todayLearned,
                        action: onOpenStreak
                    )

                    // Flat Learning Progress Card
                    WordwayCard(
                        cornerRadius: 22,
                        padding: 16,
                        background: WordwayColors.surfaceElevated,
                        borderColor: WordwayColors.borderCrisp,
                        showBottomLip: false
                    ) {
                        HStack(spacing: 10) {
                            WordwayCalendarBadge(size: 32)
                            Text("Tiến độ học")
                                .font(WordwayFonts.titleLarge)
                                .foregroundColor(WordwayColors.inkPrimary)
                        }

                        WordwayDivider()

                        // 3-stat mastery breakdown directly on card surface
                        HStack(spacing: 0) {
                            HomeProgressStatWell(
                                value: "\(snap.savedCardsTotal)",
                                label: "Tổng thẻ",
                                accent: WordwayColors.inkPrimary
                            )
                            Rectangle()
                                .fill(WordwayColors.borderCrisp)
                                .frame(width: 1, height: 34)
                            HomeProgressStatWell(
                                value: "\(snap.masteredCardsCount)",
                                label: "Đã nhớ",
                                accent: WordwayColors.actionGreenPrimary
                            )
                            Rectangle()
                                .fill(WordwayColors.borderCrisp)
                                .frame(width: 1, height: 34)
                            HomeProgressStatWell(
                                value: "\(snap.learningCardsCount)",
                                label: "Đang học",
                                accent: WordwayColors.actionOrangePrimary
                            )
                        }
                        .padding(.vertical, 2)

                        WordwayDivider()

                        // 2-column section: 7 ngày học + Hôm nay summary
                        HStack(alignment: .center, spacing: 12) {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("7 ngày học")
                                    .font(WordwayFonts.labelChip.weight(.bold))
                                    .foregroundColor(WordwayColors.inkPrimary)
                                HomeWeeklyBarsChart(cells: weeklyBarCells, animateIn: chartVisible)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            Rectangle()
                                .fill(WordwayColors.borderCrisp)
                                .frame(width: 1, height: 108)

                            VStack(alignment: .leading, spacing: 8) {
                                Text("Hôm nay")
                                    .font(WordwayFonts.labelChip.weight(.bold))
                                    .foregroundColor(WordwayColors.inkPrimary)

                                HomeTodayStatRow(
                                    label: "Từ mới",
                                    value: "+\(snap.todaySavedCards)",
                                    valueColor: WordwayColors.actionOrangeInk
                                )
                                HomeTodayStatRow(
                                    label: "Lượt ôn",
                                    value: "\(snap.todayRecallsCount)",
                                    valueColor: WordwayColors.pamGoodInk
                                )
                                HomeTodayStatRow(
                                    label: "Đến hạn",
                                    value: "\(dueCount)",
                                    valueColor: dueCount > 0 ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary
                                )

                                HStack(spacing: 5) {
                                    if todayLearned {
                                        WordwayIcon(
                                            glyph: .check,
                                            tint: WordwayColors.pamGoodInk,
                                            size: 13,
                                            strokeWidth: 2.6
                                        )
                                    }
                                    Text(todayLearned ? "Đã học hôm nay" : "Chưa học hôm nay")
                                        .font(WordwayFonts.labelNav.weight(todayLearned ? .semibold : .medium))
                                        .foregroundColor(todayLearned ? WordwayColors.pamGoodInk : WordwayColors.inkSecondary)
                                        .lineLimit(1)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }

                    // Recent Vocabulary Header
                    HStack {
                        Text("Vừa học gần đây")
                            .font(WordwayFonts.titleLarge)
                            .foregroundColor(WordwayColors.inkPrimary)
                        Spacer()
                        WordwayGhostButton(
                            text: "Xem tất cả",
                            icon: .chevronRight,
                            action: onOpenCollection
                        )
                    }

                    if recentCards.isEmpty {
                        WordwayCard(
                            cornerRadius: 24,
                            padding: 20,
                            background: WordwayColors.surfaceElevated,
                            showBottomLip: true
                        ) {
                            VStack(spacing: 10) {
                                WordwayMascotView(
                                    pose: .camera,
                                    height: 108,
                                    animated: true,
                                    showShadow: true,
                                    showSparkles: false
                                )
                                Text("Chụp vật đầu tiên quanh bạn nhé!")
                                    .font(WordwayFonts.titleMedium)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .multilineTextAlignment(.center)
                                Text("Chụp đồ vật quanh bạn để tạo thẻ từ vựng kèm ảnh.")
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(WordwayColors.inkSecondary)
                                    .multilineTextAlignment(.center)
                                WordwayPrimaryButton(
                                    text: "Mở camera hỏi ngay",
                                    icon: .camera,
                                    tone: .burntOrange,
                                    action: onOpenCamera
                                )
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else {
                        LazyVGrid(
                            columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: 3),
                            spacing: 12
                        ) {
                            ForEach(recentCards, id: \.id) { card in
                                HomeRecentCardTile(card: card) {
                                    WordwayHaptics.selection(enabled: hapticsEnabled)
                                    onSelectCard(card)
                                }
                            }
                        }
                    }

                    // Personal Milestones & XP Card
                    let xp = snap.xpProgress
                    WordwayCard(
                        cornerRadius: 22,
                        padding: 16,
                        background: WordwayColors.surfaceElevated,
                        borderColor: WordwayColors.borderCrisp,
                        showBottomLip: false
                    ) {
                        HStack {
                            Text("Cột mốc cá nhân")
                                .font(WordwayFonts.titleLarge)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Spacer()
                            WordwayPillTag(
                                text: "Cấp \(xp.level)",
                                icon: .star,
                                background: WordwayColors.sunGoldSoft,
                                foreground: WordwayColors.inkWarmBrown,
                                borderColor: WordwayColors.sunGold
                            )
                        }

                        // Level-free XP banner
                        HStack(spacing: 12) {
                            ZStack {
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(WordwayColors.sunGoldSoft)
                                    .frame(width: 48, height: 48)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                                            .stroke(WordwayColors.sunGold, lineWidth: 1.5)
                                    )
                                VStack(spacing: 0) {
                                    WordwayIcon(
                                        glyph: .star,
                                        tint: WordwayColors.actionOrangePrimary,
                                        size: 16,
                                        filled: true
                                    )
                                    Text("\(xp.level)")
                                        .font(WordwayFonts.labelChip.weight(.heavy))
                                        .monospacedDigit()
                                        .foregroundColor(WordwayColors.inkWarmBrown)
                                }
                            }

                            VStack(alignment: .leading, spacing: 6) {
                                HStack {
                                    Text("Tiến tới Cấp \(xp.level + 1)")
                                        .font(WordwayFonts.titleSmall.weight(.bold))
                                        .monospacedDigit()
                                        .foregroundColor(WordwayColors.inkPrimary)
                                    Spacer()
                                    Text("\(xp.xpIntoCurrentLevel)/\(xp.xpRequiredForNextLevel) XP")
                                        .font(WordwayFonts.labelChip.weight(.bold))
                                        .monospacedDigit()
                                        .foregroundColor(WordwayColors.actionOrangeInk)
                                }
                                WordwayProgressBar(
                                    progress: Double(xp.progressFraction),
                                    fillColor: WordwayColors.brandTangerine,
                                    height: 12
                                )
                            }
                        }
                        .padding(14)
                        .background(WordwayColors.heroPeachBg)
                        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 18, style: .continuous)
                                .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                        )

                        VStack(spacing: 10) {
                            ForEach(snap.milestones, id: \.id) { milestone in
                                MilestoneQuestCard(milestone: milestone) {
                                    WordwayHaptics.selection(enabled: hapticsEnabled)
                                    switch milestone.id {
                                    case .savedCards:
                                        onOpenCamera()
                                    case .streakDays:
                                        onOpenStreak()
                                    case .completedRecalls:
                                        onOpenReview()
                                    }
                                }
                            }
                        }

                        if dueCount > 0 {
                            WordwayPrimaryButton(
                                text: "Ôn ngay \(dueCount) thẻ (+10 XP/lượt)",
                                icon: .play,
                                tone: .success,
                                action: onOpenReview
                            )
                        } else {
                            WordwayPrimaryButton(
                                text: "Chụp học từ mới (+15 XP)",
                                icon: .camera,
                                tone: .tangerine,
                                action: onOpenCamera
                            )
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 16)
                .padding(.bottom, 96)
            }

            if showLanguageSheet {
                WordwayBottomSheetOverlay(
                    title: "Ngôn ngữ đang học",
                    subtitle: "Chọn ngôn ngữ bạn muốn học",
                    badgeIcon: .globe,
                    headerTint: WordwayColors.heroPeachBg,
                    onDismiss: { showLanguageSheet = false }
                ) {
                    VStack(spacing: 10) {
                        ForEach(WordwayDisplayLabels.shared.supportedV1TargetLanguages, id: \.isoCode) { lang in
                            let selected = lang == activeLanguage
                            let rowBg = selected ? WordwayColors.heroPeachBg : WordwayColors.canvasCream
                            let rowBorder = selected ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp

                            Button {
                                store.playSoundEffect(.tap)
                                WordwayHaptics.selection(enabled: hapticsEnabled)
                                store.stopSpeaking()
                                let existing = store.learnerState.tracks.first(where: { $0.targetLanguage == lang })
                                let outcome: TrackMutationOutcome = {
                                    if let existing {
                                        return store.core.learner.switchActiveTrack(trackId: existing.id)
                                    }
                                    return store.core.learner.createTrack(
                                        targetLanguage: lang,
                                        level: Level.a1,
                                        dailyReviewCap: WordwayCore.companion.DEFAULT_DAILY_REVIEW_CAP,
                                        activate: true
                                    )
                                }()
                                switch onEnum(of: outcome) {
                                case .succeeded:
                                    showLanguageSheet = false
                                case .failed(let failed):
                                    store.lastErrorMessage = failed.messageVi
                                }
                            } label: {
                                HStack(spacing: 12) {
                                    WordwayLanguageFlagIcon(isoCode: lang.isoCode, width: 30, height: 20)
                                    VStack(alignment: .leading, spacing: 1) {
                                        Text(WordwayDisplayLabels.shared.targetLanguageNameVi(language: lang))
                                            .font(WordwayFonts.titleSmall.weight(selected ? .heavy : .bold))
                                            .foregroundColor(WordwayColors.inkPrimary)
                                        Text(lang.isoCode.uppercased())
                                            .font(WordwayFonts.labelNav)
                                            .foregroundColor(WordwayColors.inkSecondary)
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)

                                    if selected {
                                        WordwayIcon(
                                            glyph: .check,
                                            tint: WordwayColors.actionOrangePrimary,
                                            size: 20,
                                            strokeWidth: 2.6
                                        )
                                    }
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 12)
                                .frame(minHeight: 52)
                                .background(rowBg)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .stroke(rowBorder, lineWidth: 1.5)
                                )
                            }
                            .buttonStyle(.plain)
                            .accessibilityAddTraits(selected ? .isSelected : [])
                        }
                    }
                } footerContent: {
                    EmptyView()
                }
            }
        }
        .onAppear {
            withAnimation(.easeOut(duration: 0.45)) {
                chartVisible = true
            }
        }
        .onChange(of: showLanguageSheet) { _, presented in
            onSheetPresentedChanged(presented)
        }
        .onDisappear {
            onSheetPresentedChanged(false)
        }
    }
}

private struct HomeProgressStatWell: View {
    let value: String
    let label: String
    let accent: Color

    var body: some View {
        VStack(spacing: 2) {
            Text(value)
                .font(WordwayFonts.headlineSmall)
                .monospacedDigit()
                .foregroundColor(accent)
            Text(label)
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkSecondary)
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 6)
    }
}

private struct HomeTodayStatRow: View {
    let label: String
    let value: String
    let valueColor: Color

    var body: some View {
        HStack {
            Text(label)
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkSecondary)
            Spacer(minLength: 4)
            Text(value)
                .font(WordwayFonts.labelChip.weight(.bold))
                .monospacedDigit()
                .foregroundColor(valueColor)
        }
    }
}

private struct HomeWeeklyBarsChart: View {
    let cells: [HeatmapCell]
    let animateIn: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let fallbackLabels = ["T2", "T3", "T4", "T5", "T6", "T7", "CN"]
        let paddedCells: [HeatmapCell?] = {
            if cells.count >= 7 { return Array(cells.suffix(7)).map { Optional($0) } }
            return Array(repeating: nil, count: 7 - cells.count) + cells.map { Optional($0) }
        }()
        let counts: [Int] = paddedCells.map { cell in
            cell.map { Int($0.recallsCompleted + $0.cardsSaved) } ?? 0
        }
        let labels: [String] = paddedCells.enumerated().map { idx, cell in
            if let day = cell?.localDay {
                let lbl = WordwayDisplayLabels.shared.weekdayLabelVi(isoLocalDate: day)
                if !lbl.isEmpty { return lbl }
            }
            return fallbackLabels[idx]
        }
        let maxVal = max(1, counts.max() ?? 1)

        HStack(alignment: .bottom, spacing: 0) {
            ForEach(0..<7, id: \.self) { idx in
                let value = counts[idx]
                let isToday = idx == 6
                let targetFraction = value == 0
                    ? 0.16
                    : (0.32 + 0.68 * (Double(value) / Double(maxVal)))
                let animFraction = (animateIn || reduceMotion) ? targetFraction : 0.12
                let barColor: Color = {
                    if value > 0 && isToday { return WordwayColors.brandTangerine }
                    if value > 0 { return WordwayColors.actionGreenPrimary }
                    if isToday { return WordwayColors.blobPeach }
                    return WordwayColors.borderCrisp
                }()

                VStack(spacing: 0) {
                    if value > 0 {
                        Text("\(value)")
                            .font(WordwayFonts.labelNav)
                            .monospacedDigit()
                            .foregroundColor(isToday ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                            .padding(.bottom, 2)
                    }
                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                        .fill(barColor)
                        .frame(width: 14, height: CGFloat(44.0 * animFraction))
                        .animation(
                            reduceMotion ? nil : .easeOut(duration: 0.45).delay(Double(idx) * 0.045),
                            value: animateIn
                        )
                    Text(isToday ? "Nay" : labels[idx])
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(isToday ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                        .padding(.top, 4)
                }
                .frame(maxWidth: .infinity)
            }
        }
        .frame(height: 86, alignment: .bottom)
    }
}

private struct HomeRecentCardTile: View {
    let card: Card
    let action: () -> Void

    var body: some View {
        let masteryColor: Color = {
            switch card.mastery {
            case .mastered: return WordwayColors.actionGreenPrimary
            case .learning: return WordwayColors.actionOrangePrimary
            case .theNew: return WordwayColors.inkTertiary
            }
        }()

        Button(action: action) {
            VStack(alignment: .leading, spacing: 6) {
                WordwayPhotoVisual(
                    photoUri: card.coverPhoto?.uri,
                    label: card.term,
                    height: 68,
                    cornerRadius: 10
                )
                Text(card.term)
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)
                    .lineLimit(1)
                HStack(spacing: 4) {
                    Circle()
                        .fill(masteryColor)
                        .frame(width: 6, height: 6)
                    Text(card.sense ?? "Chưa có nghĩa")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .lineLimit(1)
                }
            }
            .padding(8)
            .background(WordwayColors.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
            )
        }
        .buttonStyle(.plain)
    }
}

private struct MilestoneQuestCard: View {
    let milestone: PersonalMilestone
    let action: () -> Void

    var body: some View {
        let spec: (
            glyph: WordwayIconGlyph,
            barColor: Color,
            badgeBg: Color,
            badgeTint: Color,
            accentInk: Color
        ) = {
            if milestone.unlocked {
                return (
                    .check,
                    WordwayColors.actionGreenPrimary,
                    WordwayColors.actionGreenSoft,
                    WordwayColors.pamGoodInk,
                    WordwayColors.pamGoodInk
                )
            }
            switch milestone.id {
            case .savedCards:
                return (
                    .bookmark,
                    WordwayColors.brandTangerine,
                    WordwayColors.heroPeachBg,
                    WordwayColors.actionOrangePrimary,
                    WordwayColors.actionOrangeInk
                )
            case .streakDays:
                return (
                    .sparkle,
                    WordwayColors.sunGold,
                    WordwayColors.sunGoldSoft,
                    WordwayColors.inkWarmBrown,
                    WordwayColors.inkWarmBrown
                )
            case .completedRecalls:
                return (
                    .play,
                    WordwayColors.accentBlueInk,
                    WordwayColors.accentBlueSoft,
                    WordwayColors.accentBlueInk,
                    WordwayColors.accentBlueInk
                )
            }
        }()

        let containerBg = milestone.unlocked ? WordwayColors.actionGreenSoft : WordwayColors.surfaceElevated
        let borderCol = milestone.unlocked
            ? WordwayColors.actionGreenPrimary.opacity(0.45)
            : WordwayColors.borderCrisp

        Button(action: action) {
            HStack(spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(spec.badgeBg)
                        .frame(width: 42, height: 42)
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .stroke(spec.accentInk.opacity(0.25), lineWidth: 1)
                        )
                    WordwayIcon(
                        glyph: spec.glyph,
                        tint: spec.badgeTint,
                        size: 20,
                        filled: true
                    )
                }

                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text(milestone.titleVi)
                            .font(WordwayFonts.bodyMedium.weight(.bold))
                            .foregroundColor(WordwayColors.inkPrimary)
                            .lineLimit(1)
                        Spacer(minLength: 8)
                        Text("\(milestone.currentValue)/\(milestone.targetValue)")
                            .font(WordwayFonts.labelChip.weight(.heavy))
                            .monospacedDigit()
                            .foregroundColor(spec.accentInk)
                    }
                    WordwayProgressBar(
                        progress: Double(milestone.progressFraction),
                        fillColor: spec.barColor,
                        height: 9
                    )
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 12)
            .background(containerBg)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(borderCol, lineWidth: 1.5)
            )
        }
        .buttonStyle(.plain)
    }
}
