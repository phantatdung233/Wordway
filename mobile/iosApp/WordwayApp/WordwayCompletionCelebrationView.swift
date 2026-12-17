import SwiftUI
import WordwayShared

/// Duolingo-inspired completion celebration screen for Review sessions and Minigame rounds
/// (Bé Cam CELEBRATION + 12-ray fireworks + inset stat cards + fanfare + 3D CTA).
struct WordwayCompletionCelebrationView: View {
    var store: WordwayStore
    let summary: LearningSessionSummary
    var primaryButtonTitle: String = "Tiếp tục"
    var secondaryButtonTitle: String? = nil
    var onSecondaryAction: (() -> Void)? = nil
    var highlightBadgeText: String? = nil
    var onContinue: () -> Void

    @State private var burstNonce: Int = 0
    @State private var didFireCelebration: Bool = false

    var body: some View {
        ZStack {
            WordwayColors.canvasCream.ignoresSafeArea()

            VStack(spacing: 0) {
                ScrollView {
                    VStack(spacing: 16) {
                        Spacer().frame(height: 10)

                        ZStack {
                            CelebrationFireworkRays()
                            WordwayMascotView(
                                pose: .celebrate,
                                height: 152,
                                animated: true,
                                showShadow: true,
                                showSparkles: false
                            )
                        }
                        .frame(width: 240, height: 188)

                        Text(summary.headlineVi)
                            .font(.custom("Nunito-ExtraBold", size: 27, relativeTo: .title))
                            .foregroundColor(WordwayColors.actionOrangePrimary)
                            .multilineTextAlignment(.center)

                        Text(summary.subtitleVi)
                            .font(WordwayFonts.bodyMedium)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 8)

                        if let badge = highlightBadgeText?.trimmingCharacters(in: .whitespacesAndNewlines),
                           !badge.isEmpty {
                            WordwayPillTag(
                                text: badge,
                                icon: .star,
                                background: WordwayColors.heroPeachBg,
                                foreground: WordwayColors.actionOrangePrimary,
                                borderColor: WordwayColors.brandTangerine
                            )
                        }

                        if summary.streakDays > 0 {
                            WordwayPillTag(
                                text: "Chuỗi \(summary.streakDays) ngày học",
                                icon: .star,
                                background: WordwayColors.sunGoldSoft,
                                foreground: WordwayColors.inkWarmBrown,
                                borderColor: WordwayColors.sunGold
                            )
                        }

                        Spacer().frame(height: 4)

                        // 3 inset stat cards (XP / Thời gian / Chính xác)
                        HStack(spacing: 10) {
                            CelebrationStatCard(
                                capLabel: "XP",
                                valueText: "+\(summary.xpEarned)",
                                capColor: WordwayColors.brandTangerine,
                                capInk: WordwayColors.inkPrimary,
                                valueInk: WordwayColors.actionOrangePrimary,
                                icon: .star
                            )
                            CelebrationStatCard(
                                capLabel: "Thời gian",
                                valueText: WordwayDisplayLabels.shared.formatSessionDuration(
                                    elapsedSeconds: summary.elapsedSeconds
                                ),
                                capColor: WordwayColors.accentBlueInk,
                                capInk: WordwayColors.inkOnDark,
                                valueInk: WordwayColors.accentBlueInk,
                                icon: .clock
                            )
                            CelebrationStatCard(
                                capLabel: "Chính xác",
                                valueText: "\(summary.accuracyPercent)%",
                                capColor: WordwayColors.actionGreenPrimary,
                                capInk: WordwayColors.inkOnDark,
                                valueInk: WordwayColors.actionGreenPrimary,
                                icon: .check
                            )
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 20)
                }

                VStack(spacing: 6) {
                    WordwayPrimaryButton(
                        text: primaryButtonTitle,
                        icon: .forward,
                        tone: .success,
                        action: onContinue
                    )
                    if let secondaryTitle = secondaryButtonTitle?.trimmingCharacters(in: .whitespacesAndNewlines),
                       !secondaryTitle.isEmpty,
                       let secondaryAction = onSecondaryAction {
                        WordwayGhostButton(text: secondaryTitle, action: secondaryAction)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
                .background(WordwayColors.canvasCream)
            }

            WordwayCelebrationBurst(triggerKey: burstNonce)
        }
        .onAppear {
            guard !didFireCelebration else { return }
            didFireCelebration = true
            store.setBackgroundMusicActive(false)
            burstNonce += 1
            store.playSoundEffect(.lessonFanfare)
            WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
        }
    }
}

private struct CelebrationStatCard: View {
    let capLabel: String
    let valueText: String
    let capColor: Color
    let capInk: Color
    let valueInk: Color
    let icon: WordwayIconGlyph

    var body: some View {
        VStack(spacing: 0) {
            Text(capLabel)
                .font(WordwayFonts.labelChip)
                .fontWeight(.heavy)
                .foregroundColor(capInk)
                .lineLimit(1)
                .padding(.vertical, 4)

            HStack(spacing: 4) {
                WordwayIcon(glyph: icon, tint: valueInk, size: 16, filled: true)
                Text(valueText)
                    .font(.custom("Nunito-ExtraBold", size: 19, relativeTo: .title3))
                    .monospacedDigit()
                    .foregroundColor(valueInk)
                    .lineLimit(1)
                    .minimumScaleFactor(0.78)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 14)
            .padding(.horizontal, 6)
            .background(WordwayColors.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .padding(3)
        .background(capColor)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(capColor, lineWidth: 2)
        )
    }
}

private struct CelebrationFireworkRays: View {
    var body: some View {
        Canvas { ctx, size in
            let cx = size.width * 0.5
            let cy = size.height * 0.48
            let innerR = min(size.width, size.height) * 0.34
            let outerR = min(size.width, size.height) * 0.46
            let colors: [Color] = [
                WordwayColors.sunGold,
                WordwayColors.brandTangerine,
                WordwayColors.actionGreenPrimary,
                WordwayColors.accentBlueInk
            ]
            let rayCount = 12
            for i in 0..<rayCount {
                let angle = (2.0 * Double.pi * Double(i) / Double(rayCount)) - Double.pi / 2.0
                let start = CGPoint(x: cx + CGFloat(cos(angle)) * innerR, y: cy + CGFloat(sin(angle)) * innerR)
                let end = CGPoint(x: cx + CGFloat(cos(angle)) * outerR, y: cy + CGFloat(sin(angle)) * outerR)
                var ray = Path()
                ray.move(to: start)
                ray.addLine(to: end)
                ctx.stroke(
                    ray,
                    with: .color(colors[i % colors.count].opacity(0.72)),
                    style: StrokeStyle(lineWidth: 3.2, lineCap: .round)
                )
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}
