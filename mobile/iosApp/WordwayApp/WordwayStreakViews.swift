import SwiftUI
import WordwayShared

/// Compact clickable streak pill shared across `LearnHubHeader` and `MomentsTabView` (ADR-0014).
struct WordwayStreakPill: View {
    let streakCount: Int
    let todayLearned: Bool
    var compact: Bool = false
    let action: () -> Void

    var body: some View {
        let isLit = todayLearned || streakCount > 0
        let bg: Color = {
            if todayLearned { return WordwayColors.heroPeachBg }
            if streakCount > 0 { return WordwayColors.sunGoldSoft }
            return WordwayColors.surfaceElevated
        }()
        let border: Color = {
            if todayLearned { return WordwayColors.brandTangerine }
            if streakCount > 0 { return WordwayColors.sunGold }
            return WordwayColors.borderCrisp
        }()
        let ink: Color = {
            if todayLearned { return WordwayColors.actionOrangeInk }
            if streakCount > 0 { return WordwayColors.inkWarmBrown }
            return WordwayColors.inkSecondary
        }()

        Button {
            WordwayHaptics.selection()
            action()
        } label: {
            HStack(spacing: 5) {
                WordwayFlameIcon(active: isLit, size: 16)
                Text(compact ? "\(streakCount)" : "\(streakCount) ngày")
                    .font(WordwayFonts.labelChip.weight(.bold))
                    .monospacedDigit()
                    .foregroundColor(ink)
                    .lineLimit(1)
            }
            .padding(.horizontal, 11)
            .padding(.vertical, 6)
            .frame(minHeight: 38)
            .background(bg)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(border, lineWidth: 1.5))
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Chuỗi \(streakCount) ngày học")
    }
}

/// Prominent 7-day Bé Cam streak tracker hero card on Home (tap for 30-day calendar detail).
struct WordwayStreakHeroCard: View {
    let snapshot: ProgressSnapshot
    let todayLearned: Bool
    let action: () -> Void

    var body: some View {
        let streakCount = Int(snapshot.streak.currentCount)
        let last7Days = Array(snapshot.heatmapLast30Days.suffix(7))
        let fallbackLabels = ["T2", "T3", "T4", "T5", "T6", "T7", "CN"]
        let borderCol = todayLearned
            ? WordwayColors.brandTangerine.opacity(0.55)
            : WordwayColors.borderCrisp

        Button {
            WordwayHaptics.selection()
            action()
        } label: {
            WordwayCard(
                cornerRadius: 22,
                padding: 16,
                background: WordwayColors.surfaceElevated,
                borderColor: borderCol,
                showBottomLip: false
            ) {
                HStack(spacing: 12) {
                    ZStack {
                        Circle()
                            .fill(WordwayColors.heroPeachBg)
                            .frame(width: 44, height: 44)
                            .overlay(
                                Circle().stroke(
                                    todayLearned ? WordwayColors.brandTangerine : WordwayColors.borderTonal,
                                    lineWidth: 1.5
                                )
                            )
                        WordwayFlameIcon(active: todayLearned || streakCount > 0, size: 26)
                    }

                    Text("\(streakCount) ngày liên tiếp")
                        .font(WordwayFonts.headlineSmall.weight(.heavy))
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkPrimary)
                        .frame(maxWidth: .infinity, alignment: .leading)

                    WordwayIcon(glyph: .chevronRight, tint: WordwayColors.inkTertiary, size: 16)
                }

                if !last7Days.isEmpty {
                    WordwayDivider()
                    HStack(spacing: 0) {
                        ForEach(Array(last7Days.enumerated()), id: \.offset) { idx, cell in
                            let isToday = idx == last7Days.count - 1
                            let active = cell.isLearningDay || (isToday && todayLearned)
                            let rawLabel = WordwayDisplayLabels.shared.weekdayLabelVi(isoLocalDate: cell.localDay)
                            let label = rawLabel.isEmpty ? fallbackLabels[min(idx, fallbackLabels.count - 1)] : rawLabel

                            let circleBg: Color = {
                                if active && isToday { return WordwayColors.heroPeachBg }
                                if active { return WordwayColors.heroMintBg }
                                if isToday { return WordwayColors.heroPeachBg }
                                return WordwayColors.canvasCream
                            }()
                            let circleStrokeWidth: CGFloat = {
                                if isToday && active { return 2.0 }
                                if isToday { return 1.8 }
                                if active { return 1.5 }
                                return 1.0
                            }()
                            let circleStrokeColor: Color = {
                                if isToday { return WordwayColors.brandTangerine }
                                if active { return WordwayColors.actionGreenPrimary }
                                return WordwayColors.borderCrisp
                            }()

                            VStack(spacing: 5) {
                                ZStack {
                                    Circle()
                                        .fill(circleBg)
                                        .frame(width: 34, height: 34)
                                        .overlay(
                                            Circle().stroke(circleStrokeColor, lineWidth: circleStrokeWidth)
                                        )
                                    if active {
                                        WordwayMascotView(
                                            pose: .celebrate,
                                            height: 26,
                                            animated: false,
                                            showShadow: false
                                        )
                                        .frame(width: 28, height: 28)
                                        .clipShape(Circle())
                                    } else {
                                        Circle()
                                            .fill(isToday ? WordwayColors.brandTangerine : WordwayColors.borderCrisp)
                                            .frame(width: isToday ? 7 : 6, height: isToday ? 7 : 6)
                                    }
                                }

                                Text(isToday ? "Nay" : label)
                                    .font(WordwayFonts.labelNav.weight(isToday ? .bold : .medium))
                                    .foregroundColor(isToday ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                            }
                            .frame(maxWidth: .infinity)
                        }
                    }
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Chuỗi \(streakCount) ngày liên tiếp, chạm để xem chi tiết 30 ngày")
    }
}

/// Bottom sheet displaying streak summary metrics, today's activity, and 30-day calendar heatmap.
struct WordwayStreakDetailSheet: View {
    let snapshot: ProgressSnapshot
    let hasSavedCards: Bool
    let todayLearned: Bool
    let onStartAction: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        let activeDays30 = snapshot.heatmapLast30Days.filter { $0.isLearningDay }.count

        WordwayBottomSheetOverlay(
            title: "Chuỗi học tập",
            subtitle: "Học mỗi ngày để ghi nhớ từ vựng bền vững",
            badgeIcon: .star,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: onDismiss
        ) {
            HStack(spacing: 0) {
                StreakSummaryCol(
                    value: "\(snapshot.streak.currentCount)",
                    label: "Chuỗi hiện tại",
                    accent: WordwayColors.actionOrangePrimary
                )
                StreakSummaryCol(
                    value: "\(snapshot.streak.longestCount)",
                    label: "Kỷ lục",
                    accent: WordwayColors.actionGreenPrimary
                )
                StreakSummaryCol(
                    value: "\(activeDays30)/30",
                    label: "Ngày có học",
                    accent: WordwayColors.inkPrimary
                )
            }
            .padding(.vertical, 12)
            .padding(.horizontal, 8)
            .background(WordwayColors.canvasCream)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.2)
            )

            StreakInlineFeedback(
                text: todayLearned
                    ? "Hôm nay: thêm \(snapshot.todaySavedCards) từ mới, \(snapshot.todayRecallsCount) lượt ôn."
                    : "Hôm nay chưa có hoạt động — lưu 1 từ mới hoặc ôn 1 thẻ để giữ chuỗi."
            )

            Text("30 ngày gần nhất")
                .font(WordwayFonts.titleSmall)
                .foregroundColor(WordwayColors.inkPrimary)

            StreakCalendarGrid(cells: snapshot.heatmapLast30Days, todayLearned: todayLearned)
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                WordwayPrimaryButton(
                    text: !hasSavedCards
                        ? "Mở camera học từ đầu tiên"
                        : (todayLearned ? "Ôn tập thêm hôm nay" : "Ôn tập giữ chuỗi ngay"),
                    icon: hasSavedCards ? .check : .camera,
                    tone: .tangerine,
                    compact: true,
                    action: onStartAction
                )
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 6)
            }
        }
    }
}

private struct StreakSummaryCol: View {
    let value: String
    let label: String
    let accent: Color

    var body: some View {
        VStack(spacing: 2) {
            Text(value)
                .font(WordwayFonts.headlineSmall.weight(.heavy))
                .monospacedDigit()
                .foregroundColor(accent)
            Text(label)
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkSecondary)
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity)
    }
}

private struct StreakInlineFeedback: View {
    let text: String

    var body: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(WordwayColors.actionOrangePrimary)
                .frame(width: 7, height: 7)
            Text(text)
                .font(WordwayFonts.bodySmall)
                .monospacedDigit()
                .foregroundColor(WordwayColors.inkSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(WordwayColors.surfaceTonal)
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

private struct StreakCalendarGrid: View {
    let cells: [HeatmapCell]
    let todayLearned: Bool
    var columns: Int = 6

    var body: some View {
        let rows: [[HeatmapCell]] = stride(from: 0, to: cells.count, by: columns).map { start in
            Array(cells[start..<min(start + columns, cells.count)])
        }

        VStack(spacing: 6) {
            ForEach(Array(rows.enumerated()), id: \.offset) { rowIdx, rowCells in
                HStack(spacing: 6) {
                    ForEach(Array(rowCells.enumerated()), id: \.offset) { colIdx, cell in
                        let isLast = rowIdx == rows.count - 1 && colIdx == rowCells.count - 1
                        let total = Int(cell.cardsSaved + cell.recallsCompleted)
                        let active = cell.isLearningDay || (isLast && todayLearned)
                        let bg: Color = {
                            if active && total >= 5 { return WordwayColors.actionGreenPrimary }
                            if active { return WordwayColors.brandTangerine }
                            if isLast { return WordwayColors.heroPeachBg }
                            return WordwayColors.canvasCream
                        }()
                        let borderColor: Color = {
                            if isLast { return WordwayColors.actionOrangePrimary }
                            if active { return bg }
                            return WordwayColors.borderCrisp
                        }()
                        let tail = String(cell.localDay.suffix(2))
                        let stripped = String(tail.drop(while: { $0 == "0" }))
                        let dayText = stripped.isEmpty ? tail : stripped
                        let textColor: Color = {
                            if active && total >= 5 { return Color.white }
                            if active { return WordwayColors.inkPrimary }
                            return WordwayColors.inkSecondary
                        }()

                        ZStack {
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .fill(bg)
                                .overlay(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .stroke(borderColor, lineWidth: isLast ? 1.8 : 1.0)
                                )
                            Text(dayText)
                                .font(WordwayFonts.labelNav.weight((isLast || active) ? .bold : .medium))
                                .monospacedDigit()
                                .foregroundColor(textColor)
                        }
                        .frame(maxWidth: .infinity, minHeight: 32)
                    }

                    if rowCells.count < columns {
                        ForEach(0..<(columns - rowCells.count), id: \.self) { _ in
                            Spacer().frame(maxWidth: .infinity)
                        }
                    }
                }
            }
        }
    }
}
