import SwiftUI
import WordwayShared

/// Immersive 60-second Arcade Blitz gameplay view matching Android `ArcadeBlitzPlayStage`.
/// Delegates all scoring, streak multiplier, and countdown formatting rules to KMP `WordwayCore`.
struct ArcadeBlitzPlayView: View {
    var store: WordwayStore
    let initialRound: MinigameRound
    let initialBestScore: Int
    var isPaused: Bool = false
    var onLoadNextBatch: () -> MinigameRound
    var onSpeakTerm: (String) -> Void
    var onSubmitAnswer: (MinigameQuestion, Bool) -> Void
    var onStepArcade: (ArcadeBlitzState, String, Bool) -> ArcadeBlitzStepResult
    var onRecordFinalScore: (Int32) -> Void
    var onCelebration: () -> Void
    var onArcadeFinished: (
        _ totalAnswered: Int32,
        _ correctCount: Int32,
        _ elapsedSeconds: Int32,
        _ finalScore: Int32,
        _ beatRecord: Bool
    ) -> Void
    var onRequestExit: (Bool) -> Void

    @State private var round: MinigameRound
    @State private var questionIndex: Int = 0
    @State private var remainingSeconds: Int = Int(ArcadeBlitzState.companion.DEFAULT_DURATION_SECONDS)
    @State private var blitzState: ArcadeBlitzState = Self.freshBlitzState()
    @State private var selectedChoiceId: String? = nil
    @State private var lastPointsDelta: Int32 = 0
    @State private var isLocked: Bool = false
    @State private var hasRecordedFinal: Bool = false
    @State private var advanceTask: Task<Void, Never>? = nil

    private static func freshBlitzState() -> ArcadeBlitzState {
        ArcadeBlitzState(
            score: 0,
            streak: 0,
            maxStreak: 0,
            heartsRemaining: ArcadeBlitzState.companion.DEFAULT_HEARTS,
            correctCount: 0,
            totalAnswered: 0,
            uniqueCorrectCardIds: Set<String>()
        )
    }

    init(
        store: WordwayStore,
        initialRound: MinigameRound,
        initialBestScore: Int,
        isPaused: Bool = false,
        onLoadNextBatch: @escaping () -> MinigameRound,
        onSpeakTerm: @escaping (String) -> Void,
        onSubmitAnswer: @escaping (MinigameQuestion, Bool) -> Void,
        onStepArcade: @escaping (ArcadeBlitzState, String, Bool) -> ArcadeBlitzStepResult,
        onRecordFinalScore: @escaping (Int32) -> Void,
        onCelebration: @escaping () -> Void,
        onArcadeFinished: @escaping (
            _ totalAnswered: Int32,
            _ correctCount: Int32,
            _ elapsedSeconds: Int32,
            _ finalScore: Int32,
            _ beatRecord: Bool
        ) -> Void,
        onRequestExit: @escaping (Bool) -> Void
    ) {
        self.store = store
        self.initialRound = initialRound
        self.initialBestScore = initialBestScore
        self.isPaused = isPaused
        self.onLoadNextBatch = onLoadNextBatch
        self.onSpeakTerm = onSpeakTerm
        self.onSubmitAnswer = onSubmitAnswer
        self.onStepArcade = onStepArcade
        self.onRecordFinalScore = onRecordFinalScore
        self.onCelebration = onCelebration
        self.onArcadeFinished = onArcadeFinished
        self.onRequestExit = onRequestExit
        _round = State(initialValue: initialRound)
    }

    private var isAudioMuted: Bool {
        !store.learnerState.learner.soundEffectsEnabled && !store.learnerState.learner.backgroundMusicEnabled
    }

    private var isFinished: Bool {
        remainingSeconds <= 0 || blitzState.isGameOver
    }

    private var hearts: Int {
        Int(blitzState.heartsRemaining)
    }

    private var score: Int {
        Int(blitzState.score)
    }

    private var multiplier: Int {
        Int(blitzState.currentMultiplier)
    }

    private var liveBest: Int {
        max(initialBestScore, score)
    }

    private var currentQuestion: MinigameQuestion? {
        questionIndex < round.questions.count ? round.questions[questionIndex] : nil
    }

    private func hasRealQuestionPhoto(_ uri: String?) -> Bool {
        guard let trimmed = uri?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty else {
            return false
        }
        return !trimmed.lowercased().hasPrefix("demo://")
    }

    private func recordFinalIfNeeded() {
        guard isFinished && !hasRecordedFinal else { return }
        hasRecordedFinal = true
        advanceTask?.cancel()
        advanceTask = nil
        selectedChoiceId = nil
        isLocked = false
        onRecordFinalScore(blitzState.score)
        let elapsed = max(1, Int(ArcadeBlitzState.companion.DEFAULT_DURATION_SECONDS) - remainingSeconds)
        let beatRecord = blitzState.score > Int32(initialBestScore) && blitzState.score > 0
        onArcadeFinished(
            blitzState.totalAnswered,
            blitzState.correctCount,
            Int32(elapsed),
            blitzState.score,
            beatRecord
        )
    }

    private func handleChoiceTap(_ question: MinigameQuestion, choiceId: String) {
        guard !isLocked && !isPaused && !isFinished else { return }
        isLocked = true
        selectedChoiceId = choiceId
        let isCorrect = choiceId == question.targetCardId
        onSubmitAnswer(question, isCorrect)

        let step = onStepArcade(blitzState, question.targetCardId, isCorrect)
        blitzState = step.state
        lastPointsDelta = step.pointsAwarded

        let hapticsEnabled = store.learnerState.learner.hapticsEnabled
        if step.correct {
            onCelebration()
            store.playCorrectStreakSound(consecutiveCorrect: Int(step.state.streak))
            if !isAudioMuted {
                onSpeakTerm(question.targetTerm)
            }
            WordwayHaptics.success(enabled: hapticsEnabled)
        } else {
            store.playSoundEffect(.wrongSoft)
            WordwayHaptics.error(enabled: hapticsEnabled)
        }

        if isFinished {
            recordFinalIfNeeded()
            return
        }

        let pauseMs: Int = step.correct ? 380 : 780
        advanceTask?.cancel()
        advanceTask = Task {
            try? await Task.sleep(for: .milliseconds(pauseMs))
            guard !Task.isCancelled else { return }
            await MainActor.run {
                selectedChoiceId = nil
                lastPointsDelta = 0
                isLocked = false
                if !blitzState.isGameOver && remainingSeconds > 0 {
                    if questionIndex + 1 < round.questions.count {
                        questionIndex += 1
                    } else {
                        round = onLoadNextBatch()
                        questionIndex = 0
                    }
                }
            }
        }
    }

    var body: some View {
        let maxHearts = Int(ArcadeBlitzState.companion.DEFAULT_HEARTS)
        let totalDuration = max(1.0, Double(ArcadeBlitzState.companion.DEFAULT_DURATION_SECONDS))
        let timerProgress = Double(remainingSeconds) / totalDuration

        VStack(spacing: 12) {
            // 1. Arcade Top HUD
            HStack {
                WordwayIconButton(
                    glyph: .close,
                    size: 42,
                    cornerRadius: 21,
                    faceColor: WordwayColors.surfaceTonal,
                    borderColor: WordwayColors.borderTonal,
                    lipColor: WordwayColors.blobPeach,
                    accessibilityLabelText: "Thoát"
                ) {
                    onRequestExit(isFinished)
                }

                Spacer()

                let urgent = remainingSeconds <= 10 && !isFinished
                Text(MinigameRules.shared.formatCountdown(secondsRemaining: Int32(remainingSeconds)))
                    .font(.custom("Nunito-ExtraBold", size: 20, relativeTo: .title3))
                    .monospacedDigit()
                    .foregroundColor(urgent ? WordwayColors.dangerInk : WordwayColors.inkPrimary)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(urgent ? WordwayColors.dangerSoft : WordwayColors.surfaceElevated)
                    .clipShape(Capsule())
                    .overlay(
                        Capsule().stroke(
                            urgent ? WordwayColors.dangerInk : WordwayColors.actionOrangePrimary,
                            lineWidth: 2
                        )
                    )

                Spacer()

                HStack(spacing: 4) {
                    ForEach(0..<maxHearts, id: \.self) { idx in
                        WordwayIcon(
                            glyph: .heart,
                            tint: idx < hearts ? WordwayColors.dangerInk : WordwayColors.borderCrisp,
                            size: 22,
                            filled: idx < hearts,
                            strokeWidth: 2.4
                        )
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Còn \(hearts) trên \(maxHearts) tim")

                Spacer()

                WordwayIconButton(
                    glyph: .speaker,
                    size: 42,
                    cornerRadius: 21,
                    faceColor: isAudioMuted ? WordwayColors.surfaceMuted : WordwayColors.actionGreenSoft,
                    borderColor: isAudioMuted ? WordwayColors.borderCrisp : WordwayColors.actionGreenPrimary,
                    lipColor: isAudioMuted ? WordwayColors.lipNeutral : WordwayColors.blobSage,
                    tint: isAudioMuted ? WordwayColors.inkTertiary : WordwayColors.pamGoodInk,
                    accessibilityLabelText: isAudioMuted ? "Bật âm thanh" : "Tắt âm thanh"
                ) {
                    let nextEnabled = isAudioMuted
                    store.setAudioPreferences(
                        soundEffectsEnabled: nextEnabled,
                        backgroundMusicEnabled: nextEnabled,
                        hapticsEnabled: store.learnerState.learner.hapticsEnabled
                    )
                }
            }

            // Countdown progress bar
            WordwayProgressBar(
                progress: timerProgress,
                fillColor: remainingSeconds <= 10 ? WordwayColors.dangerPrimary : WordwayColors.brandTangerine,
                height: 9
            )

            // 2. Score & Multiplier Streak Bar
            HStack {
                HStack(spacing: 8) {
                    Text("Điểm \(score)")
                        .font(WordwayFonts.titleMedium)
                        .fontWeight(.heavy)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.actionOrangePrimary)

                    if isLocked && lastPointsDelta > 0 {
                        WordwayPillTag(
                            text: "+\(lastPointsDelta)",
                            background: WordwayColors.actionGreenSoft,
                            foreground: WordwayColors.pamGoodInk,
                            borderColor: WordwayColors.actionGreenPrimary.opacity(0.3)
                        )
                        .transition(.opacity)
                    }
                }

                Spacer()

                HStack(spacing: 8) {
                    if multiplier >= 2 {
                        WordwayPillTag(
                            text: "\(multiplier)x chuỗi",
                            background: WordwayColors.sunGoldSoft,
                            foreground: WordwayColors.inkWarmBrown,
                            borderColor: WordwayColors.sunGold
                        )
                    }
                    Text("Kỷ lục \(liveBest)")
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }
            }

            if let question = currentQuestion {
                let hasPhoto = hasRealQuestionPhoto(question.photoUri)

                // 3. Center Question Spotlight
                Spacer(minLength: 4)

                WordwayCard(
                    cornerRadius: 24,
                    padding: 20,
                    background: WordwayColors.surfaceElevated,
                    borderColor: WordwayColors.borderCrisp,
                    showBottomLip: false
                ) {
                    VStack(spacing: 12) {
                        Text(hasPhoto ? "VẬT NÀY GỌI LÀ GÌ?" : "CHỌN TỪ ĐÚNG CHO NGHĨA")
                            .font(.custom("BeVietnamPro-SemiBold", size: 11, relativeTo: .caption2).weight(.heavy))
                            .tracking(0.6)
                            .foregroundColor(WordwayColors.inkTertiary)

                        if hasPhoto {
                            WordwayPhotoVisual(
                                photoUri: question.photoUri,
                                label: question.targetSense,
                                height: 152,
                                cornerRadius: 78,
                                background: WordwayColors.heroPeachBg
                            )
                            .frame(width: 152, height: 152)
                            .clipShape(Circle())
                            .overlay(
                                Circle().stroke(WordwayColors.brandTangerine, lineWidth: 3)
                            )

                            Text(question.targetSense)
                                .font(WordwayFonts.titleLarge)
                                .fontWeight(.heavy)
                                .foregroundColor(WordwayColors.inkPrimary)
                                .multilineTextAlignment(.center)
                        } else {
                            Text(question.targetSense)
                                .font(WordwayFonts.headlineLarge)
                                .fontWeight(.heavy)
                                .foregroundColor(WordwayColors.inkPrimary)
                                .multilineTextAlignment(.center)
                                .padding(.vertical, 22)
                                .padding(.horizontal, 8)
                        }
                    }
                    .frame(maxWidth: .infinity)
                }

                Spacer(minLength: 4)

                // 4. 2x2 Tactile Answer Grid
                LazyVGrid(
                    columns: [
                        GridItem(.flexible(), spacing: 12),
                        GridItem(.flexible(), spacing: 12)
                    ],
                    spacing: 12
                ) {
                    ForEach(Array(question.choices.prefix(4)), id: \.cardId) { choice in
                        let isSelected = selectedChoiceId == choice.cardId
                        let isCorrectChoice = choice.cardId == question.targetCardId
                        let visualState: MinigameTileVisualState = {
                            if selectedChoiceId != nil && isCorrectChoice {
                                return .correct
                            }
                            if isSelected && !isCorrectChoice {
                                return .wrong
                            }
                            return .idle
                        }()

                        MinigameChoiceTile(
                            visualState: visualState,
                            enabled: !isLocked && !isPaused && !isFinished,
                            shakeTrigger: isSelected && !isCorrectChoice,
                            minHeight: 76
                        ) { inkColor in
                            Text(choice.term)
                                .font(WordwayFonts.titleMedium)
                                .fontWeight(.heavy)
                                .foregroundColor(inkColor)
                                .multilineTextAlignment(.center)
                                .lineLimit(2)
                        } onTap: {
                            handleChoiceTap(question, choiceId: choice.cardId)
                        }
                    }
                }
                .padding(.bottom, 8)
            }
        }
        .task(id: "\(isFinished)|\(isPaused)") {
            if isFinished {
                recordFinalIfNeeded()
                return
            }
            guard !isPaused else { return }
            while !Task.isCancelled && !isFinished && !isPaused {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled && !isPaused && !isFinished else { break }
                if remainingSeconds > 0 {
                    remainingSeconds -= 1
                }
                if isFinished {
                    recordFinalIfNeeded()
                    break
                }
            }
        }
        .onChange(of: isFinished) { _, finished in
            if finished {
                recordFinalIfNeeded()
            }
        }
        .onDisappear {
            advanceTask?.cancel()
            advanceTask = nil
        }
    }
}
