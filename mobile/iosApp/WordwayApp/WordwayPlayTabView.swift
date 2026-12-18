import SwiftUI
import WordwayShared

enum MinigameTileVisualState {
    case idle
    case selected
    case correct
    case wrong
    case matchedDimmed
}

func hasRealMinigamePhoto(_ uri: String?) -> Bool {
    guard let trimmed = uri?.trimmingCharacters(in: .whitespacesAndNewlines),
          !trimmed.isEmpty else {
        return false
    }
    return !trimmed.lowercased().hasPrefix("demo://")
}

struct MinigameChoiceTile<Content: View>: View {
    let visualState: MinigameTileVisualState
    var enabled: Bool = true
    var shakeTrigger: Bool = false
    var minHeight: CGFloat = 64
    var cornerRadius: CGFloat = 18
    var horizontalPadding: CGFloat = 12
    var verticalPadding: CGFloat = 10
    @ViewBuilder let content: (Color) -> Content
    let onTap: () -> Void

    @State private var shakeX: CGFloat = 0
    @State private var isPressed: Bool = false

    private var palette: (face: Color, border: Color, lip: Color, ink: Color, alpha: Double) {
        switch visualState {
        case .idle:
            return (
                WordwayColors.surfaceElevated,
                WordwayColors.borderCrisp,
                WordwayColors.lipNeutral,
                WordwayColors.inkPrimary,
                1.0
            )
        case .selected:
            return (
                WordwayColors.accentBlueSoft,
                WordwayColors.accentBlueInk,
                Color(hex: 0x8AB9F5),
                WordwayColors.accentBlueInk,
                1.0
            )
        case .correct:
            return (
                WordwayColors.actionGreenSoft,
                WordwayColors.actionGreenPrimary,
                WordwayColors.actionGreenPrimary.opacity(0.55),
                WordwayColors.pamGoodInk,
                1.0
            )
        case .wrong:
            return (
                WordwayColors.dangerSoft,
                WordwayColors.dangerPrimary,
                WordwayColors.dangerPrimary.opacity(0.55),
                WordwayColors.dangerInk,
                1.0
            )
        case .matchedDimmed:
            return (
                WordwayColors.actionGreenSoft.opacity(0.68),
                WordwayColors.actionGreenPrimary.opacity(0.32),
                WordwayColors.blobSage.opacity(0.6),
                WordwayColors.pamGoodInk.opacity(0.72),
                0.58
            )
        }
    }

    var body: some View {
        let style = palette
        let lipDepth: CGFloat = 3.5

        Button {
            WordwayHaptics.impact(.light)
            onTap()
        } label: {
            ZStack(alignment: .top) {
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(style.lip)
                    .padding(.top, lipDepth)

                VStack(spacing: 4) {
                    content(style.ink)
                }
                .frame(maxWidth: .infinity, minHeight: minHeight)
                .padding(.horizontal, horizontalPadding)
                .padding(.vertical, verticalPadding)
                .background(style.face)
                .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .stroke(style.border, lineWidth: 2)
                )
                .padding(.bottom, lipDepth)
                .offset(y: (isPressed && enabled) ? (lipDepth - 1.0) : 0)
            }
            .frame(minHeight: minHeight + lipDepth)
            .opacity(style.alpha)
            .offset(x: shakeX)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .simultaneousGesture(
            DragGesture(minimumDistance: 0)
                .onChanged { _ in
                    if enabled && !isPressed {
                        withAnimation(.spring(response: 0.16, dampingFraction: 0.65)) {
                            isPressed = true
                        }
                    }
                }
                .onEnded { _ in
                    withAnimation(.spring(response: 0.18, dampingFraction: 0.65)) {
                        isPressed = false
                    }
                }
        )
        .task(id: shakeTrigger) {
            guard shakeTrigger else {
                shakeX = 0
                return
            }
            let hops: [CGFloat] = [-10, 10, -7, 7, -4, 0]
            for hop in hops {
                guard !Task.isCancelled else { return }
                withAnimation(.linear(duration: 0.048)) {
                    shakeX = hop
                }
                try? await Task.sleep(for: .milliseconds(48))
            }
        }
    }
}

private struct QueuedMinigameStep: Identifiable {
    let id = UUID()
    let question: MinigameQuestion
    let isRetry: Bool
}

private struct PendingMinigameFeedback {
    let isCorrect: Bool
    let pointsAwarded: Int
    let targetTerm: String
    let targetSense: String
    var customHeadlineVi: String? = nil
    var customDetailVi: String? = nil
}

private struct GameCardTheme {
    let cardBg: Color
    let borderColor: Color
    let lipColor: Color
    let badgeInk: Color
    let mascotPose: WordwayMascotPose
}

private struct CenteredFlowLayout: Layout {
    var horizontalSpacing: CGFloat = 8
    var verticalSpacing: CGFloat = 8

    private func computeRows(maxWidth: CGFloat, subviews: Subviews) -> [[(index: Int, size: CGSize)]] {
        var rows: [[(index: Int, size: CGSize)]] = []
        var currentRow: [(index: Int, size: CGSize)] = []
        var currentWidth: CGFloat = 0

        for (index, subview) in subviews.enumerated() {
            let size = subview.sizeThatFits(.unspecified)
            let nextWidth = currentRow.isEmpty ? size.width : currentWidth + horizontalSpacing + size.width
            if !currentRow.isEmpty && nextWidth > maxWidth {
                rows.append(currentRow)
                currentRow = [(index, size)]
                currentWidth = size.width
            } else {
                currentRow.append((index, size))
                currentWidth = nextWidth
            }
        }
        if !currentRow.isEmpty {
            rows.append(currentRow)
        }
        return rows
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? 320
        let rows = computeRows(maxWidth: maxWidth, subviews: subviews)
        var totalHeight: CGFloat = 0
        for (idx, row) in rows.enumerated() {
            let rowHeight = row.map(\.size.height).max() ?? 0
            totalHeight += rowHeight
            if idx < rows.count - 1 {
                totalHeight += verticalSpacing
            }
        }
        return CGSize(width: maxWidth, height: totalHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let rows = computeRows(maxWidth: bounds.width, subviews: subviews)
        var y = bounds.minY
        for row in rows {
            let rowHeight = row.map(\.size.height).max() ?? 0
            let rowContentWidth = row.reduce(CGFloat(0)) { $0 + $1.size.width }
                + CGFloat(max(0, row.count - 1)) * horizontalSpacing
            var x = bounds.minX + max(0, (bounds.width - rowContentWidth) / 2.0)
            for item in row {
                let itemY = y + (rowHeight - item.size.height) / 2.0
                subviews[item.index].place(
                    at: CGPoint(x: x, y: itemY),
                    proposal: ProposedViewSize(width: item.size.width, height: item.size.height)
                )
                x += item.size.width + horizontalSpacing
            }
            y += rowHeight + verticalSpacing
        }
    }
}

struct ProgressPlayTabView: View {
    var store: WordwayStore
    var audioRecorder: IosAudioRecorderAdapter
    var onOpenSettings: () -> Void
    var onStartReview: () -> Void
    var onImmersiveChanged: (Bool) -> Void = { _ in }

    @State private var activeRound: MinigameRound? = nil
    @State private var roundKey: Int = 0
    @State private var questionQueue: [QueuedMinigameStep] = []
    @State private var initialQuestionCount: Int = 1
    @State private var questionIndex: Int = 0
    @State private var resolvedOriginalCount: Int = 0
    @State private var roundCorrectCount: Int = 0
    @State private var retriedCardIds: Set<String> = []
    @State private var streakCount: Int = 0
    @State private var celebrationNonce: Int = 0
    @State private var boardProgressCurrent: Int = 0
    @State private var boardProgressTotal: Int = 1
    @State private var selectedChoiceId: String? = nil
    @State private var scrambleSelectedIndices: [Int] = []
    @State private var pendingFeedback: PendingMinigameFeedback? = nil
    @State private var roundStartedAt: Date = Date()
    @State private var completedSummary: LearningSessionSummary? = nil
    @State private var completedKind: MinigameKind? = nil
    @State private var completedBadgeText: String? = nil
    @State private var completedWasDemo: Bool = false
    @State private var showExitConfirm: Bool = false
    @State private var isSayWordListening: Bool = false

    private func cleanTitle(_ kind: MinigameKind) -> String {
        switch kind {
        case .arcadeBlitz: return "Phản xạ 60s"
        case .matchPhotoTerm: return "Ghép ảnh và từ"
        case .listenAndPick: return "Nghe và chọn ảnh"
        case .sayTheWord: return "Nói đúng từ"
        case .memoryFlip: return "Lật thẻ trí nhớ"
        case .letterScramble: return "Xếp chữ"
        case .fillInTheBlank: return "Điền vào chỗ trống"
        default: return "Săn đồ vật quanh bạn"
        }
    }

    private func gameTheme(_ kind: MinigameKind) -> GameCardTheme {
        switch kind {
        case .arcadeBlitz:
            return GameCardTheme(
                cardBg: WordwayColors.heroPeachBg,
                borderColor: WordwayColors.actionOrangePrimary,
                lipColor: WordwayColors.brandTangerineLip,
                badgeInk: WordwayColors.actionOrangePrimary,
                mascotPose: .arcade
            )
        case .matchPhotoTerm:
            return GameCardTheme(
                cardBg: WordwayColors.heroPeachBg,
                borderColor: WordwayColors.borderTonal,
                lipColor: WordwayColors.blobPeach,
                badgeInk: WordwayColors.actionOrangePrimary,
                mascotPose: .cards
            )
        case .listenAndPick:
            return GameCardTheme(
                cardBg: WordwayColors.actionGreenSoft,
                borderColor: WordwayColors.meadowMid.opacity(0.6),
                lipColor: WordwayColors.blobSage,
                badgeInk: WordwayColors.actionGreenPrimary,
                mascotPose: .headphones
            )
        case .sayTheWord:
            return GameCardTheme(
                cardBg: WordwayColors.accentBlueSoft,
                borderColor: WordwayColors.accentBlueInk.opacity(0.35),
                lipColor: Color(hex: 0xD5E5FF),
                badgeInk: WordwayColors.accentBlueInk,
                mascotPose: .mic
            )
        case .memoryFlip:
            return GameCardTheme(
                cardBg: WordwayColors.sunGoldSoft,
                borderColor: WordwayColors.sunGold.opacity(0.65),
                lipColor: WordwayColors.blobButter,
                badgeInk: WordwayColors.actionOrangeInk,
                mascotPose: .thinking
            )
        case .letterScramble:
            return GameCardTheme(
                cardBg: WordwayColors.lavenderSoft,
                borderColor: WordwayColors.lavenderInk.opacity(0.32),
                lipColor: Color(hex: 0xE0D7FF),
                badgeInk: WordwayColors.lavenderInk,
                mascotPose: .book
            )
        case .fillInTheBlank:
            return GameCardTheme(
                cardBg: Color(hex: 0xF1F8E9),
                borderColor: WordwayColors.meadowMid.opacity(0.55),
                lipColor: WordwayColors.blobSage,
                badgeInk: WordwayColors.pamGoodInk,
                mascotPose: .explore
            )
        default:
            return GameCardTheme(
                cardBg: Color(hex: 0xFFF0E8),
                borderColor: WordwayColors.borderTonal,
                lipColor: WordwayColors.blobPeach,
                badgeInk: WordwayColors.actionOrangePrimary,
                mascotPose: .camera
            )
        }
    }

    private func resetPerStepInputs() {
        selectedChoiceId = nil
        scrambleSelectedIndices = []
    }

    private func stopAllVoiceAndTts() {
        store.stopSpeaking()
        store.core.speechRecognizer.cancel()
        isSayWordListening = false
        store.setMicrophoneDucking(false)
    }

    private func speakTargetTerm(_ term: String) {
        let cleaned = term.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { return }
        store.speakTerm(cleaned)
    }

    private func launchGame(kind: MinigameKind, useDemoCards: Bool) {
        stopAllVoiceAndTts()
        let loaded: MinigameRound? = {
            if kind == .arcadeBlitz {
                return store.startArcadeBlitzRound(maxQuestions: 16)
            }
            if useDemoCards {
                return store.core.cards.startDemoMinigameRound(kind: kind, maxQuestions: 4)
            }
            return store.core.cards.startMinigameRound(kind: kind, maxQuestions: 5)
        }()
        guard let loaded, !loaded.questions.isEmpty else { return }

        roundKey += 1
        activeRound = loaded
        roundStartedAt = Date()
        questionQueue = loaded.questions.map { QueuedMinigameStep(question: $0, isRetry: false) }
        initialQuestionCount = max(1, loaded.questions.count)
        questionIndex = 0
        resolvedOriginalCount = 0
        roundCorrectCount = 0
        retriedCardIds = []
        streakCount = 0
        boardProgressCurrent = 0
        let distinctCards = Set(loaded.questions.map(\.targetCardId)).count
        boardProgressTotal = max(1, distinctCards)
        resetPerStepInputs()
        pendingFeedback = nil
        completedSummary = nil
        completedBadgeText = nil
        completedKind = kind
        completedWasDemo = useDemoCards
        store.playSoundEffect(.tap)
    }

    private func completeMinigameRound(
        kind: MinigameKind,
        totalQuestions: Int32,
        correctCount: Int32,
        elapsedSeconds: Int32? = nil,
        highlightBadge: String? = nil
    ) {
        stopAllVoiceAndTts()
        let resolvedElapsed = elapsedSeconds ?? Int32(max(1, Int(Date().timeIntervalSince(roundStartedAt))))
        completedBadgeText = highlightBadge
        completedSummary = store.core.cards.completeMinigameRound(
            gameTitleVi: cleanTitle(kind),
            totalQuestions: totalQuestions,
            correctCount: correctCount,
            elapsedSeconds: resolvedElapsed
        )
    }

    private func recordQuestionAnswer(step: QueuedMinigameStep, isCorrect: Bool) {
        guard pendingFeedback == nil else { return }
        store.stopSpeaking()
        let question = step.question
        let pointsAwarded: Int
        if !step.isRetry {
            let outcome = store.core.cards.submitMinigameAnswer(question: question, correct: isCorrect)
            pointsAwarded = Int(outcome.pointsAwarded)
            resolvedOriginalCount = min(initialQuestionCount, resolvedOriginalCount + 1)
            if isCorrect {
                roundCorrectCount += 1
            } else if !retriedCardIds.contains(question.targetCardId) {
                retriedCardIds.insert(question.targetCardId)
                questionQueue.append(QueuedMinigameStep(question: question, isRetry: true))
            }
        } else {
            pointsAwarded = 0
        }

        let nextStreak = isCorrect ? streakCount + 1 : 0
        streakCount = nextStreak
        let hapticsEnabled = store.learnerState.learner.hapticsEnabled
        if isCorrect {
            celebrationNonce += 1
            store.playCorrectStreakSound(consecutiveCorrect: nextStreak)
            WordwayHaptics.success(enabled: hapticsEnabled)
        } else {
            store.playSoundEffect(.wrongSoft)
            WordwayHaptics.error(enabled: hapticsEnabled)
        }

        pendingFeedback = PendingMinigameFeedback(
            isCorrect: isCorrect,
            pointsAwarded: pointsAwarded,
            targetTerm: question.targetTerm,
            targetSense: question.targetSense
        )
    }

    private func skipQuestion(round: MinigameRound, step: QueuedMinigameStep) {
        guard pendingFeedback == nil else { return }
        stopAllVoiceAndTts()
        streakCount = 0
        if !step.isRetry {
            resolvedOriginalCount = min(initialQuestionCount, resolvedOriginalCount + 1)
        }
        resetPerStepInputs()
        let nextIndex = questionIndex + 1
        questionIndex = nextIndex
        if nextIndex >= questionQueue.count {
            completeMinigameRound(
                kind: round.kind,
                totalQuestions: Int32(initialQuestionCount),
                correctCount: Int32(roundCorrectCount)
            )
        }
    }

    var body: some View {
        let _ = store.cardsState.revision
        let _ = store.modelPacksState.packs
        let _ = store.learnerState.processingMode
        let _ = store.speechRecognizer.authorizationState
        let _ = store.speechRecognizer.isOnDeviceAvailable
        let activeTargetLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        let activeLanguageCode = LanguageCode.companion.fromIsoCode(isoCode: activeTargetLang.isoCode)
        let asrLocale = WordwayDisplayLabels.shared.speechLocaleTag(language: activeTargetLang)
        let isTargetAsrReady = store.core.speechRecognizer.isAvailable(language: activeLanguageCode)
        let availability = store.core.cards.minigameAvailability(
            osOfflineAsrAvailable: isTargetAsrReady,
            remainingCloudAsks: nil,
            includeObjectHunt: false
        )
        let isImmersive = activeRound != nil || completedSummary != nil
        let isBgmActive = activeRound != nil && completedSummary == nil

        ZStack {
            WordwayColors.canvasCream.ignoresSafeArea()

            if let summary = completedSummary {
                WordwayCompletionCelebrationView(
                    store: store,
                    summary: summary,
                    primaryButtonTitle: "Tiếp tục",
                    secondaryButtonTitle: completedKind.map { "Chơi lại \(cleanTitle($0))" },
                    onSecondaryAction: completedKind.map { kind in
                        { launchGame(kind: kind, useDemoCards: completedWasDemo) }
                    },
                    highlightBadgeText: completedBadgeText,
                    onContinue: {
                        completedSummary = nil
                        completedBadgeText = nil
                        activeRound = nil
                        streakCount = 0
                        resetPerStepInputs()
                    }
                )
            } else if let round = activeRound {
                if round.kind == .arcadeBlitz {
                    ArcadeBlitzPlayView(
                        store: store,
                        initialRound: round,
                        initialBestScore: Int(store.learnerState.activeTrack?.arcadeBestScore ?? 0),
                        isPaused: showExitConfirm,
                        onLoadNextBatch: {
                            store.startArcadeBlitzRound(maxQuestions: 16)
                        },
                        onSpeakTerm: { term in
                            speakTargetTerm(term)
                        },
                        onSubmitAnswer: { question, correct in
                            _ = store.core.cards.submitMinigameAnswer(question: question, correct: correct)
                        },
                        onStepArcade: { state, cardId, correct in
                            store.core.cards.stepArcadeBlitz(state: state, cardId: cardId, correct: correct)
                        },
                        onRecordFinalScore: { finalScore in
                            store.recordArcadeBlitzScore(finalScore)
                        },
                        onCelebration: {
                            celebrationNonce += 1
                        },
                        onArcadeFinished: { totalAnswered, correctCount, elapsedSeconds, finalScore, beatRecord in
                            let badge: String? = {
                                if beatRecord {
                                    return "Kỷ lục mới: \(finalScore) điểm"
                                }
                                if finalScore > 0 {
                                    return "Tổng điểm: \(finalScore)"
                                }
                                return nil
                            }()
                            completeMinigameRound(
                                kind: .arcadeBlitz,
                                totalQuestions: totalAnswered,
                                correctCount: correctCount,
                                elapsedSeconds: elapsedSeconds,
                                highlightBadge: badge
                            )
                        },
                        onRequestExit: { isFinished in
                            if isFinished {
                                activeRound = nil
                            } else {
                                showExitConfirm = true
                            }
                        }
                    )
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 16)
                } else {
                    let currentStep = questionIndex < questionQueue.count ? questionQueue[questionIndex] : nil
                    let isBoardGame = round.kind == .matchPhotoTerm || round.kind == .memoryFlip
                    let topCurrentStep = isBoardGame ? boardProgressCurrent : resolvedOriginalCount
                    let topTotalSteps = max(1, isBoardGame ? boardProgressTotal : initialQuestionCount)
                    let topProgress = Double(topCurrentStep) / Double(topTotalSteps)

                    let scrambleLetters: [String] = {
                        guard let q = currentStep?.question else { return [] }
                        return MinigameRules.shared.letterScrambleTiles(question: q)
                    }()
                    let scrambleEvaluation: LetterScrambleEvaluation? = {
                        guard let q = currentStep?.question, round.kind == .letterScramble else { return nil }
                        let boxed = scrambleSelectedIndices.map { KotlinInt(value: Int32($0)) }
                        return store.core.cards.evaluateLetterScramble(
                            tiles: scrambleLetters,
                            targetTerm: q.targetTerm,
                            selectedIndices: boxed
                        )
                    }()

                    VStack(spacing: 0) {
                        MinigameLessonTopBar(
                            progress: topProgress,
                            currentStep: topCurrentStep,
                            totalSteps: topTotalSteps,
                            streakCount: streakCount
                        ) {
                            showExitConfirm = true
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)

                        ScrollView {
                            VStack(spacing: 16) {
                                if isBoardGame {
                                    if round.kind == .matchPhotoTerm {
                                        PairMatchBoardArena(
                                            store: store,
                                            round: round,
                                            roundKey: roundKey,
                                            onSpeakTerm: { term in speakTargetTerm(term) },
                                            onCelebrate: { celebrationNonce += 1 },
                                            onProgressChanged: { matched, total, nextStreak in
                                                boardProgressCurrent = matched
                                                boardProgressTotal = max(1, total)
                                                streakCount = nextStreak
                                            },
                                            onBoardCompleted: { totalPairs, cleanFirstTryCount in
                                                initialQuestionCount = max(1, totalPairs)
                                                roundCorrectCount = cleanFirstTryCount
                                                pendingFeedback = PendingMinigameFeedback(
                                                    isCorrect: true,
                                                    pointsAwarded: 0,
                                                    targetTerm: "",
                                                    targetSense: "",
                                                    customHeadlineVi: "Xuất sắc! Hoàn thành bảng ghép!",
                                                    customDetailVi: "Ghép đúng \(cleanFirstTryCount)/\(totalPairs) cặp ngay lần đầu."
                                                )
                                            }
                                        )
                                    } else {
                                        MemoryFlipBoardArena(
                                            store: store,
                                            round: round,
                                            roundKey: roundKey,
                                            onSpeakTerm: { term in speakTargetTerm(term) },
                                            onCelebrate: { celebrationNonce += 1 },
                                            onProgressChanged: { matched, total, nextStreak in
                                                boardProgressCurrent = matched
                                                boardProgressTotal = max(1, total)
                                                streakCount = nextStreak
                                            },
                                            onBoardCompleted: { totalPairs, cleanFirstTryCount in
                                                initialQuestionCount = max(1, totalPairs)
                                                roundCorrectCount = cleanFirstTryCount
                                                pendingFeedback = PendingMinigameFeedback(
                                                    isCorrect: true,
                                                    pointsAwarded: 0,
                                                    targetTerm: "",
                                                    targetSense: "",
                                                    customHeadlineVi: "Tuyệt vời! Đã lật hết thẻ!",
                                                    customDetailVi: "Ghi nhớ chính xác \(cleanFirstTryCount)/\(totalPairs) cặp ngay lần đầu."
                                                )
                                            }
                                        )
                                    }
                                } else if let step = currentStep {
                                    let q = step.question
                                    let isSpeaking = store.isUtteranceActive(
                                        text: q.targetTerm,
                                        language: activeLanguageCode
                                    )
                                    let isLocked = pendingFeedback != nil

                                    switch round.kind {
                                    case .listenAndPick:
                                        ListenAndPickArena(
                                            question: q,
                                            roundKey: roundKey,
                                            questionStepKey: questionIndex,
                                            isRetry: step.isRetry,
                                            isQuestionLocked: isLocked,
                                            selectedChoiceId: selectedChoiceId,
                                            isSpeaking: isSpeaking,
                                            onSelectChoice: { id in
                                                selectedChoiceId = id
                                                store.playSoundEffect(.tap)
                                            },
                                            onSpeak: {
                                                speakTargetTerm(q.targetTerm)
                                            }
                                        )

                                    case .letterScramble:
                                        if let scrambleEvaluation {
                                            LetterScrambleArena(
                                                question: q,
                                                letters: scrambleLetters,
                                                selectedIndices: scrambleSelectedIndices,
                                                evaluation: scrambleEvaluation,
                                                isRetry: step.isRetry,
                                                isQuestionLocked: isLocked,
                                                isSpeaking: isSpeaking,
                                                onSelectedIndicesChange: { next in
                                                    scrambleSelectedIndices = next
                                                    store.playSoundEffect(.tap)
                                                },
                                                onPrefixHint: { tiles, targetTerm, indices in
                                                    let boxed = indices.map { KotlinInt(value: Int32($0)) }
                                                    return store.core.cards.letterScramblePrefixHint(
                                                        tiles: tiles,
                                                        targetTerm: targetTerm,
                                                        selectedIndices: boxed
                                                    ).map { Int($0.int32Value) }
                                                },
                                                onSpeak: {
                                                    speakTargetTerm(q.targetTerm)
                                                }
                                            )
                                        }

                                    case .fillInTheBlank:
                                        FillInTheBlankArena(
                                            question: q,
                                            isRetry: step.isRetry,
                                            isQuestionLocked: isLocked,
                                            selectedChoiceId: selectedChoiceId,
                                            isSpeaking: isSpeaking,
                                            onSelectChoice: { id in
                                                selectedChoiceId = id
                                                store.playSoundEffect(.tap)
                                                if let picked = q.choices.first(where: { $0.cardId == id }) {
                                                    speakTargetTerm(picked.term)
                                                }
                                            },
                                            onSpeak: {
                                                speakTargetTerm(q.targetTerm)
                                            }
                                        )

                                    case .sayTheWord:
                                        SayTheWordArena(
                                            store: store,
                                            audioRecorder: audioRecorder,
                                            question: q,
                                            roundKey: roundKey,
                                            questionStepKey: questionIndex,
                                            isRetry: step.isRetry,
                                            targetLanguage: activeTargetLang,
                                            isQuestionLocked: isLocked,
                                            isSpeaking: isSpeaking,
                                            onListeningChanged: { active in
                                                isSayWordListening = active
                                            },
                                            onOpenSettings: onOpenSettings,
                                            onSpeak: {
                                                speakTargetTerm(q.targetTerm)
                                            },
                                            onAnswer: { answeredQ, passed in
                                                if step.question.targetCardId == answeredQ.targetCardId {
                                                    recordQuestionAnswer(step: step, isCorrect: passed)
                                                }
                                            }
                                        )

                                    default:
                                        EmptyView()
                                    }
                                }
                            }
                            .padding(.horizontal, 16)
                            .padding(.top, 6)
                            .padding(.bottom, 12)
                        }
                        .frame(maxHeight: .infinity)

                        if let feedback = pendingFeedback {
                            MinigameStickyFeedbackTray(
                                feedback: feedback,
                                onSpeakTerm: feedback.targetTerm.isEmpty
                                    ? nil
                                    : { speakTargetTerm(feedback.targetTerm) },
                                onContinue: {
                                    store.playSoundEffect(.tap)
                                    WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                    pendingFeedback = nil
                                    if isBoardGame {
                                        completeMinigameRound(
                                            kind: round.kind,
                                            totalQuestions: Int32(initialQuestionCount),
                                            correctCount: Int32(roundCorrectCount)
                                        )
                                    } else {
                                        resetPerStepInputs()
                                        let nextIndex = questionIndex + 1
                                        questionIndex = nextIndex
                                        if nextIndex >= questionQueue.count {
                                            completeMinigameRound(
                                                kind: round.kind,
                                                totalQuestions: Int32(initialQuestionCount),
                                                correctCount: Int32(roundCorrectCount)
                                            )
                                        }
                                    }
                                }
                            )
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                        } else if !isBoardGame, let step = currentStep {
                            switch round.kind {
                            case .listenAndPick, .fillInTheBlank:
                                MinigameBottomCheckDock(
                                    canCheck: selectedChoiceId != nil,
                                    isQuestionLocked: false,
                                    skipLabel: round.kind == .listenAndPick ? "Không thể nghe lúc này" : "Bỏ qua",
                                    onSkip: { skipQuestion(round: round, step: step) },
                                    onCheck: {
                                        guard let picked = selectedChoiceId else { return }
                                        recordQuestionAnswer(
                                            step: step,
                                            isCorrect: picked == step.question.targetCardId
                                        )
                                    }
                                )

                            case .letterScramble:
                                MinigameBottomCheckDock(
                                    canCheck: scrambleEvaluation?.isComplete == true,
                                    isQuestionLocked: false,
                                    skipLabel: "Bỏ qua",
                                    onSkip: { skipQuestion(round: round, step: step) },
                                    onCheck: {
                                        guard let eval = scrambleEvaluation else { return }
                                        recordQuestionAnswer(step: step, isCorrect: eval.isCorrect)
                                    }
                                )

                            case .sayTheWord:
                                WordwayGhostButton(text: "Không thể nói lúc này") {
                                    skipQuestion(round: round, step: step)
                                }
                                .padding(.vertical, 12)
                                .frame(maxWidth: .infinity)
                                .background(WordwayColors.canvasCream)

                            default:
                                Spacer().frame(height: 10)
                            }
                        }
                    }
                }
            } else {
                // Play Hub: Review Hero Card + Unified Minigame Hero Cards (including Phản xạ 60s)
                ScrollView {
                    VStack(spacing: 14) {
                        ReviewSessionHeroCard(
                            dueCount: Int(store.cardsState.dueReviewCount),
                            savedCount: Int(store.cardsState.savedCardCount),
                            onStartReview: onStartReview
                        )

                        ForEach(availability, id: \.kind) { entry in
                            let bestScore = entry.kind == .arcadeBlitz
                                ? Int(store.learnerState.activeTrack?.arcadeBestScore ?? 0)
                                : 0
                            MinigameHeroCard(
                                entry: entry,
                                title: cleanTitle(entry.kind),
                                theme: gameTheme(entry.kind),
                                bestScore: bestScore,
                                onStart: { useDemo in
                                    launchGame(kind: entry.kind, useDemoCards: useDemo)
                                },
                                onOpenSettings: onOpenSettings
                            )
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 6)
                    .padding(.bottom, 116)
                }
            }

            WordwayCelebrationBurst(triggerKey: celebrationNonce)

            if showExitConfirm && activeRound != nil {
                WordwayDialogOverlay(
                    title: "Thoát ván chơi?",
                    message: "Tiến độ các câu đã làm vẫn được lưu.",
                    confirmText: "Thoát ván",
                    confirmTone: .burntOrange,
                    dismissText: "Chơi tiếp",
                    badgePose: .waveBye,
                    headerTint: WordwayColors.heroPeachBg,
                    onConfirm: {
                        showExitConfirm = false
                        stopAllVoiceAndTts()
                        activeRound = nil
                        pendingFeedback = nil
                        streakCount = 0
                        resetPerStepInputs()
                    },
                    onDismiss: {
                        showExitConfirm = false
                    }
                )
            }
        }
        .onAppear {
            store.speechRecognizer.refreshAvailability(localeIdentifier: asrLocale)
            onImmersiveChanged(isImmersive)
            store.setBackgroundMusicActive(isBgmActive)
        }
        .onChange(of: asrLocale) { _, nextLocale in
            store.speechRecognizer.refreshAvailability(localeIdentifier: nextLocale)
        }
        .onChange(of: isImmersive) { _, immersive in
            onImmersiveChanged(immersive)
        }
        .onChange(of: isBgmActive) { _, active in
            store.setBackgroundMusicActive(active)
        }
        .onChange(of: isSayWordListening) { _, listening in
            store.setMicrophoneDucking(listening)
        }
        .onDisappear {
            stopAllVoiceAndTts()
            store.setBackgroundMusicActive(false)
            onImmersiveChanged(false)
        }
    }
}

private struct ReviewSessionHeroCard: View {
    let dueCount: Int
    let savedCount: Int
    let onStartReview: () -> Void

    var body: some View {
        let hasDue = dueCount > 0
        let cardBg = hasDue ? WordwayColors.actionGreenSoft : WordwayColors.surfaceElevated
        let borderColor = hasDue ? WordwayColors.actionGreenPrimary.opacity(0.55) : WordwayColors.borderCrisp
        let lipColor = hasDue ? WordwayColors.blobSage : WordwayColors.lipNeutral

        WordwayCard(
            cornerRadius: 22,
            padding: 18,
            background: cardBg,
            borderColor: borderColor,
            showBottomLip: true,
            lipColor: lipColor,
            lipDepth: 4
        ) {
            HStack(spacing: 8) {
                WordwayPillTag(
                    text: hasDue ? "\(dueCount) thẻ đến hạn" : "Đã ôn xong hôm nay",
                    icon: hasDue ? .clock : .check,
                    background: WordwayColors.surfaceElevated,
                    foreground: hasDue ? WordwayColors.pamGoodInk : WordwayColors.inkSecondary,
                    borderColor: hasDue ? WordwayColors.actionGreenPrimary.opacity(0.35) : WordwayColors.borderCrisp
                )
                WordwayPillTag(
                    text: "\(savedCount) thẻ",
                    icon: .library,
                    background: WordwayColors.surfaceElevated,
                    foreground: WordwayColors.inkWarmBrown,
                    borderColor: WordwayColors.borderTonal
                )
                Spacer()
            }

            HStack(spacing: 12) {
                WordwayMascotView(
                    pose: .book,
                    height: 72,
                    animated: hasDue,
                    showShadow: false
                )
                VStack(alignment: .leading, spacing: 4) {
                    Text("Ôn tập thẻ nhớ")
                        .font(WordwayFonts.headlineSmall)
                        .fontWeight(.heavy)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text(
                        hasDue
                            ? "Ôn lại các từ sắp quên để ghi nhớ dài lâu."
                            : "Lật nhanh bộ thẻ hoặc mở luyện tập tự do."
                    )
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            Spacer().frame(height: 2)

            WordwayPrimaryButton(
                text: hasDue ? "Bắt đầu ôn tập (\(dueCount))" : "Ôn tập tự do",
                icon: .refresh,
                tone: hasDue ? .success : .tangerine,
                action: onStartReview
            )
        }
    }
}

private struct MinigameHeroCard: View {
    let entry: MinigameAvailability
    let title: String
    let theme: GameCardTheme
    let bestScore: Int
    let onStart: (Bool) -> Void
    let onOpenSettings: () -> Void

    var body: some View {
        let actionIsSettings = !entry.isAvailable && entry.lockReason == .offlineAsrUnavailable

        WordwayCard(
            cornerRadius: 22,
            padding: 18,
            background: theme.cardBg,
            borderColor: theme.borderColor,
            showBottomLip: true,
            lipColor: theme.lipColor,
            lipDepth: 4
        ) {
            WordwayWrapLayout(horizontalSpacing: 8, verticalSpacing: 6) {
                if actionIsSettings {
                    WordwayPillTag(
                        text: "Cần bật Nhận giọng",
                        icon: .mic,
                        background: WordwayColors.accentBlueSoft,
                        foreground: WordwayColors.accentBlueInk,
                        borderColor: WordwayColors.accentBlueInk.opacity(0.30)
                    )
                } else if !entry.isAvailable && entry.canTryWithDemoCards {
                    WordwayPillTag(
                        text: "Chơi thử",
                        icon: .sparkle,
                        background: WordwayColors.sunGoldSoft,
                        foreground: WordwayColors.inkWarmBrown,
                        borderColor: WordwayColors.sunGold
                    )
                } else if !entry.isAvailable {
                    WordwayPillTag(
                        text: "Cần thêm thẻ",
                        icon: .library,
                        background: WordwayColors.surfaceMuted,
                        foreground: WordwayColors.inkSecondary,
                        borderColor: WordwayColors.borderCrisp
                    )
                }

                WordwayPillTag(
                    text: "+10 XP/câu",
                    icon: .star,
                    background: WordwayColors.sunGoldSoft,
                    foreground: WordwayColors.inkWarmBrown,
                    borderColor: WordwayColors.sunGold
                )

                if entry.kind == .arcadeBlitz && bestScore > 0 {
                    WordwayPillTag(
                        text: "Kỷ lục: \(bestScore)",
                        icon: .star,
                        background: WordwayColors.surfaceElevated,
                        foreground: WordwayColors.actionOrangePrimary,
                        borderColor: theme.borderColor
                    )
                }
            }

            HStack(spacing: 12) {
                WordwayMascotView(
                    pose: theme.mascotPose,
                    height: 72,
                    animated: false,
                    showShadow: false
                )
                VStack(alignment: .leading, spacing: 4) {
                    Text(title)
                        .font(WordwayFonts.headlineSmall)
                        .fontWeight(.heavy)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text(WordwayDisplayLabels.shared.minigameSubtitleVi(kind: entry.kind))
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            Spacer().frame(height: 2)

            if actionIsSettings {
                WordwayPrimaryButton(
                    text: "Kiểm tra Apple Speech trong Cài đặt",
                    icon: .settings,
                    tone: .tangerine,
                    action: onOpenSettings
                )
            } else if entry.isAvailable {
                WordwayPrimaryButton(
                    text: "Bắt đầu \(title)",
                    icon: .play,
                    tone: .success
                ) {
                    onStart(false)
                }
            } else if entry.canTryWithDemoCards {
                WordwayPrimaryButton(
                    text: "Chơi thử \(title)",
                    icon: .play,
                    tone: .tangerine
                ) {
                    onStart(true)
                }
            } else {
                WordwayPrimaryButton(
                    text: "Cần thêm thẻ để mở khóa",
                    icon: .library,
                    tone: .tangerine,
                    enabled: false,
                    action: {}
                )
            }
        }
    }
}

private struct MinigameLessonTopBar: View {
    let progress: Double
    let currentStep: Int
    let totalSteps: Int
    let streakCount: Int
    let onRequestExit: () -> Void

    var body: some View {
        let barColor = streakCount >= 3 ? WordwayColors.brandTangerine : WordwayColors.actionGreenPrimary

        HStack(spacing: 10) {
            Button(action: onRequestExit) {
                Circle()
                    .fill(Color.clear)
                    .frame(width: 40, height: 40)
                    .overlay(
                        WordwayIcon(
                            glyph: .close,
                            tint: WordwayColors.inkTertiary,
                            size: 20,
                            strokeWidth: 2.5
                        )
                    )
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Thoát ván chơi")

            VStack(alignment: .leading, spacing: 3) {
                if streakCount >= 3 {
                    Text("CHUỖI \(streakCount) LIÊN TIẾP")
                        .font(.custom("BeVietnamPro-SemiBold", size: 11, relativeTo: .caption2).weight(.heavy))
                        .tracking(0.6)
                        .foregroundColor(WordwayColors.actionOrangePrimary)
                }
                WordwayProgressBar(progress: progress, fillColor: barColor, height: 14)
            }
            .frame(maxWidth: .infinity)

            Text("\(max(0, currentStep))/\(max(1, totalSteps))")
                .font(WordwayFonts.labelChip)
                .monospacedDigit()
                .fontWeight(.heavy)
                .foregroundColor(WordwayColors.inkWarmBrown)
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(WordwayColors.surfaceTonal)
                .clipShape(Capsule())
                .overlay(Capsule().stroke(WordwayColors.borderTonal, lineWidth: 1))
        }
    }
}

private struct MinigameRetryBadge: View {
    var body: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(WordwayColors.actionOrangePrimary)
                .frame(width: 22, height: 22)
                .overlay(
                    WordwayIcon(
                        glyph: .refresh,
                        tint: WordwayColors.inkOnDark,
                        size: 13,
                        strokeWidth: 2.4
                    )
                )
            Text("ÔN LẠI CÂU VỪA SAI")
                .font(.custom("BeVietnamPro-SemiBold", size: 12, relativeTo: .caption).weight(.heavy))
                .tracking(0.5)
                .foregroundColor(WordwayColors.actionOrangePrimary)
        }
    }
}

private struct MinigameBottomCheckDock: View {
    let canCheck: Bool
    let isQuestionLocked: Bool
    var skipLabel: String? = nil
    var onSkip: (() -> Void)? = nil
    let onCheck: () -> Void

    var body: some View {
        VStack(spacing: 8) {
            if let skipLabel = skipLabel?.trimmingCharacters(in: .whitespacesAndNewlines),
               !skipLabel.isEmpty,
               let onSkip,
               !isQuestionLocked {
                Button(action: onSkip) {
                    Text(skipLabel.uppercased())
                        .font(.custom("BeVietnamPro-SemiBold", size: 12, relativeTo: .caption).weight(.heavy))
                        .tracking(0.6)
                        .foregroundColor(WordwayColors.inkTertiary)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 6)
                }
                .buttonStyle(.plain)
            }

            WordwayPrimaryButton(
                text: "Kiểm tra",
                icon: .check,
                tone: .success,
                enabled: canCheck && !isQuestionLocked,
                action: onCheck
            )
        }
        .padding(.horizontal, 16)
        .padding(.top, 6)
        .padding(.bottom, 14)
        .background(WordwayColors.canvasCream)
    }
}

private struct MinigameStickyFeedbackTray: View {
    let feedback: PendingMinigameFeedback
    var onSpeakTerm: (() -> Void)? = nil
    let onContinue: () -> Void

    var body: some View {
        let trayBg = feedback.isCorrect ? WordwayColors.actionGreenSoft : WordwayColors.dangerSoft
        let topBorder = feedback.isCorrect
            ? WordwayColors.actionGreenPrimary.opacity(0.35)
            : WordwayColors.dangerPrimary.opacity(0.35)
        let headlineInk = feedback.isCorrect ? WordwayColors.pamGoodInk : WordwayColors.dangerInk
        let badgeBg = feedback.isCorrect ? WordwayColors.actionGreenPrimary : WordwayColors.dangerPrimary
        let headlineText = feedback.customHeadlineVi ?? (feedback.isCorrect ? "Đúng rồi!" : "Chưa chính xác")

        VStack(spacing: 0) {
            Rectangle()
                .fill(topBorder)
                .frame(height: 2)

            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 10) {
                    HStack(spacing: 10) {
                        Circle()
                            .fill(badgeBg)
                            .frame(width: 30, height: 30)
                            .overlay(
                                WordwayIcon(
                                    glyph: feedback.isCorrect ? .check : .close,
                                    tint: WordwayColors.inkOnDark,
                                    size: 16,
                                    strokeWidth: 2.6
                                )
                            )
                        Text(headlineText)
                            .font(WordwayFonts.headlineSmall)
                            .foregroundColor(headlineInk)
                            .lineLimit(2)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)

                    HStack(spacing: 8) {
                        if feedback.isCorrect && feedback.pointsAwarded > 0 {
                            WordwayPillTag(
                                text: "+\(feedback.pointsAwarded) XP",
                                icon: .star,
                                background: WordwayColors.surfaceElevated,
                                foreground: WordwayColors.pamGoodInk,
                                borderColor: WordwayColors.actionGreenPrimary.opacity(0.30)
                            )
                        }
                        if let onSpeakTerm {
                            WordwayIconButton(
                                glyph: .speaker,
                                size: 38,
                                cornerRadius: 12,
                                faceColor: WordwayColors.surfaceElevated,
                                borderColor: topBorder,
                                lipColor: topBorder,
                                tint: headlineInk,
                                accessibilityLabelText: "Nghe lại đáp án",
                                action: onSpeakTerm
                            )
                        }
                    }
                }

                let detail: String? = {
                    if let custom = feedback.customDetailVi {
                        return custom
                    }
                    if feedback.isCorrect {
                        guard !feedback.targetTerm.isEmpty else { return nil }
                        return feedback.targetSense.isEmpty
                            ? feedback.targetTerm
                            : "\(feedback.targetTerm) — \(feedback.targetSense)"
                    }
                    return "Đáp án đúng: \(feedback.targetTerm) (\(feedback.targetSense))"
                }()
                if let detail, !detail.isEmpty {
                    Text(detail)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(feedback.isCorrect ? WordwayColors.pamGoodInk : WordwayColors.inkPrimary)
                }

                WordwayPrimaryButton(
                    text: "Tiếp tục",
                    icon: .forward,
                    tone: feedback.isCorrect ? .success : .danger,
                    action: onContinue
                )
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 16)
        }
        .background(trayBg)
    }
}

private struct PairMatchBoardArena: View {
    var store: WordwayStore
    let round: MinigameRound
    let roundKey: Int
    var onSpeakTerm: (String) -> Void
    var onCelebrate: () -> Void
    var onProgressChanged: (_ matched: Int, _ total: Int, _ streak: Int) -> Void
    var onBoardCompleted: (_ totalPairs: Int, _ cleanFirstTryCount: Int) -> Void

    @State private var board: PairMatchBoard = PairMatchBoard(leftItems: [], rightItems: [])
    @State private var selectedLeftId: String? = nil
    @State private var selectedRightId: String? = nil
    @State private var matchedCardIds: Set<String> = []
    @State private var missedCardIds: Set<String> = []
    @State private var flashMatchId: String? = nil
    @State private var wrongPair: (left: String, right: String)? = nil
    @State private var pairStreak: Int = 0
    @State private var boardDone: Bool = false

    private func rebuildBoard() {
        let nextBoard = MinigameRules.shared.buildPairMatchBoard(
            questions: round.questions,
            seed: Int32(roundKey)
        )
        board = nextBoard
        selectedLeftId = nil
        selectedRightId = nil
        matchedCardIds = []
        missedCardIds = []
        flashMatchId = nil
        wrongPair = nil
        pairStreak = 0
        boardDone = false
        onProgressChanged(0, nextBoard.leftItems.count, 0)
    }

    private func evaluatePairSelection(leftId: String, rightId: String) {
        let hapticsEnabled = store.learnerState.learner.hapticsEnabled
        let questionByCardId = Dictionary(uniqueKeysWithValues: round.questions.map { ($0.targetCardId, $0) })
        let totalPairs = board.leftItems.count

        if leftId == rightId {
            let nextMatched = matchedCardIds.union([leftId])
            let cleanFirstTry = !missedCardIds.contains(leftId)
            let nextStreak = cleanFirstTry ? pairStreak + 1 : pairStreak
            matchedCardIds = nextMatched
            flashMatchId = leftId
            selectedLeftId = nil
            selectedRightId = nil
            pairStreak = nextStreak

            store.playCorrectStreakSound(consecutiveCorrect: nextStreak)
            WordwayHaptics.success(enabled: hapticsEnabled)
            if let q = questionByCardId[leftId] {
                onSpeakTerm(q.targetTerm)
                _ = store.core.cards.submitMinigameAnswer(question: q, correct: cleanFirstTry)
                if cleanFirstTry {
                    onCelebrate()
                }
            }
            onProgressChanged(nextMatched.count, totalPairs, nextStreak)

            Task {
                try? await Task.sleep(for: .milliseconds(260))
                await MainActor.run {
                    if flashMatchId == leftId {
                        flashMatchId = nil
                    }
                }
            }

            if nextMatched.count >= totalPairs && !boardDone {
                boardDone = true
                let cleanCount = board.leftItems.filter { !missedCardIds.contains($0.cardId) }.count
                Task {
                    try? await Task.sleep(for: .milliseconds(360))
                    await MainActor.run {
                        onBoardCompleted(totalPairs, cleanCount)
                    }
                }
            }
        } else {
            missedCardIds.insert(leftId)
            missedCardIds.insert(rightId)
            pairStreak = 0
            wrongPair = (left: leftId, right: rightId)
            store.playSoundEffect(.wrongSoft)
            WordwayHaptics.error(enabled: hapticsEnabled)
            onProgressChanged(matchedCardIds.count, totalPairs, 0)

            Task {
                try? await Task.sleep(for: .milliseconds(480))
                await MainActor.run {
                    if wrongPair?.left == leftId && wrongPair?.right == rightId {
                        wrongPair = nil
                        selectedLeftId = nil
                        selectedRightId = nil
                    }
                }
            }
        }
    }

    private func handleLeftTap(_ cardId: String) {
        guard !boardDone, wrongPair == nil, !matchedCardIds.contains(cardId) else { return }
        if selectedLeftId == cardId {
            selectedLeftId = nil
            return
        }
        selectedLeftId = cardId
        if let activeRight = selectedRightId {
            evaluatePairSelection(leftId: cardId, rightId: activeRight)
        }
    }

    private func handleRightTap(_ cardId: String) {
        guard !boardDone, wrongPair == nil, !matchedCardIds.contains(cardId) else { return }
        if selectedRightId == cardId {
            selectedRightId = nil
            return
        }
        selectedRightId = cardId
        if let activeLeft = selectedLeftId {
            evaluatePairSelection(leftId: activeLeft, rightId: cardId)
        } else if let q = round.questions.first(where: { $0.targetCardId == cardId }) {
            onSpeakTerm(q.targetTerm)
        }
    }

    var body: some View {
        let totalPairs = board.leftItems.count
        let boardHasAnyPhoto = board.leftItems.contains { hasRealMinigamePhoto($0.photoUri) }
        let rowMinHeight: CGFloat = boardHasAnyPhoto ? 104 : 72

        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Ghép ảnh và từ")
                    .font(WordwayFonts.headlineSmall)
                    .fontWeight(.heavy)
                    .foregroundColor(WordwayColors.inkPrimary)
                Spacer()
                Text("\(matchedCardIds.count)/\(totalPairs) cặp")
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .fontWeight(.bold)
                    .foregroundColor(WordwayColors.actionOrangeInk)
            }

            HStack(spacing: 10) {
                HStack(spacing: 6) {
                    Circle().fill(WordwayColors.brandTangerine).frame(width: 8, height: 8)
                    Text(boardHasAnyPhoto ? "Ảnh & Nghĩa" : "Nghĩa")
                        .font(WordwayFonts.labelNav)
                        .fontWeight(.bold)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 6) {
                    Circle().fill(WordwayColors.accentBlueInk).frame(width: 8, height: 8)
                    Text("Từ vựng")
                        .font(WordwayFonts.labelNav)
                        .fontWeight(.bold)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 4)

            VStack(spacing: 10) {
                ForEach(0..<totalPairs, id: \.self) { rowIdx in
                    let left = board.leftItems[rowIdx]
                    let right = board.rightItems[rowIdx]

                    let leftMatched = matchedCardIds.contains(left.cardId)
                    let leftWrong = wrongPair?.left == left.cardId
                    let leftSelected = selectedLeftId == left.cardId
                    let leftState: MinigameTileVisualState = {
                        if flashMatchId == left.cardId { return .correct }
                        if leftMatched { return .matchedDimmed }
                        if leftWrong { return .wrong }
                        if leftSelected { return .selected }
                        return .idle
                    }()

                    let rightMatched = matchedCardIds.contains(right.cardId)
                    let rightWrong = wrongPair?.right == right.cardId
                    let rightSelected = selectedRightId == right.cardId
                    let rightState: MinigameTileVisualState = {
                        if flashMatchId == right.cardId { return .correct }
                        if rightMatched { return .matchedDimmed }
                        if rightWrong { return .wrong }
                        if rightSelected { return .selected }
                        return .idle
                    }()

                    let showLeftPhoto = hasRealMinigamePhoto(left.photoUri)

                    HStack(spacing: 10) {
                        MinigameChoiceTile(
                            visualState: leftState,
                            enabled: !leftMatched && !boardDone && wrongPair == nil,
                            shakeTrigger: leftWrong,
                            minHeight: rowMinHeight,
                            horizontalPadding: 10,
                            verticalPadding: 8
                        ) { inkColor in
                            if showLeftPhoto {
                                ZStack(alignment: .topTrailing) {
                                    WordwayPhotoVisual(
                                        photoUri: left.photoUri,
                                        label: left.sense,
                                        height: 54,
                                        cornerRadius: 10
                                    )
                                    .frame(maxWidth: .infinity)
                                    .frame(height: 54)

                                    if leftMatched {
                                        Circle()
                                            .fill(WordwayColors.actionGreenPrimary)
                                            .frame(width: 18, height: 18)
                                            .overlay(
                                                WordwayIcon(
                                                    glyph: .check,
                                                    tint: WordwayColors.inkOnDark,
                                                    size: 11,
                                                    strokeWidth: 2.6
                                                )
                                            )
                                            .padding(4)
                                    }
                                }
                                Text(left.sense)
                                    .font(WordwayFonts.labelChip)
                                    .fontWeight(.bold)
                                    .foregroundColor(inkColor)
                                    .multilineTextAlignment(.center)
                                    .lineLimit(2)
                            } else {
                                HStack(spacing: 5) {
                                    if leftMatched {
                                        WordwayIcon(
                                            glyph: .check,
                                            tint: WordwayColors.pamGoodInk,
                                            size: 14,
                                            strokeWidth: 2.6
                                        )
                                    }
                                    Text(left.sense)
                                        .font(WordwayFonts.titleSmall)
                                        .fontWeight(.bold)
                                        .foregroundColor(inkColor)
                                        .multilineTextAlignment(.center)
                                        .lineLimit(2)
                                }
                            }
                        } onTap: {
                            handleLeftTap(left.cardId)
                        }
                        .scaleEffect(leftSelected ? 1.025 : 1.0)
                        .animation(.spring(response: 0.22, dampingFraction: 0.65), value: leftSelected)

                        MinigameChoiceTile(
                            visualState: rightState,
                            enabled: !rightMatched && !boardDone && wrongPair == nil,
                            shakeTrigger: rightWrong,
                            minHeight: rowMinHeight,
                            horizontalPadding: 10,
                            verticalPadding: 8
                        ) { inkColor in
                            HStack(spacing: 6) {
                                if rightMatched {
                                    WordwayIcon(
                                        glyph: .check,
                                        tint: WordwayColors.pamGoodInk,
                                        size: 15,
                                        strokeWidth: 2.6
                                    )
                                } else {
                                    WordwayIcon(
                                        glyph: .speaker,
                                        tint: inkColor.opacity(0.65),
                                        size: 14
                                    )
                                }
                                Text(right.term)
                                    .font(WordwayFonts.titleMedium)
                                    .fontWeight(.heavy)
                                    .foregroundColor(inkColor)
                                    .multilineTextAlignment(.center)
                                    .lineLimit(2)
                            }
                        } onTap: {
                            handleRightTap(right.cardId)
                        }
                        .scaleEffect(rightSelected ? 1.025 : 1.0)
                        .animation(.spring(response: 0.22, dampingFraction: 0.65), value: rightSelected)
                    }
                }
            }
        }
        .onAppear {
            rebuildBoard()
        }
        .onChange(of: roundKey) { _, _ in
            rebuildBoard()
        }
    }
}

private struct MemoryFlipBoardArena: View {
    var store: WordwayStore
    let round: MinigameRound
    let roundKey: Int
    var onSpeakTerm: (String) -> Void
    var onCelebrate: () -> Void
    var onProgressChanged: (_ matched: Int, _ total: Int, _ streak: Int) -> Void
    var onBoardCompleted: (_ totalPairs: Int, _ cleanFirstTryCount: Int) -> Void

    @State private var tiles: [MemoryFlipTile] = []
    @State private var flippedTileIds: [String] = []
    @State private var matchedCardIds: Set<String> = []
    @State private var missedCardIds: Set<String> = []
    @State private var mismatchTileIds: Set<String> = []
    @State private var flipCount: Int = 0
    @State private var pairStreak: Int = 0
    @State private var peekRemaining: Bool = true
    @State private var isPeeking: Bool = false
    @State private var boardDone: Bool = false
    @State private var resolutionTask: Task<Void, Never>? = nil

    private func rebuildBoard() {
        resolutionTask?.cancel()
        resolutionTask = nil
        let nextTiles = MinigameRules.shared.buildMemoryFlipBoard(
            questions: round.questions,
            seed: Int32(roundKey)
        )
        tiles = nextTiles
        flippedTileIds = []
        matchedCardIds = []
        missedCardIds = []
        mismatchTileIds = []
        flipCount = 0
        pairStreak = 0
        peekRemaining = true
        isPeeking = false
        boardDone = false
        let distinctPairs = Set(nextTiles.map(\.cardId)).count
        onProgressChanged(0, distinctPairs, 0)
    }

    private func handleFlip(_ tile: MemoryFlipTile) {
        guard !boardDone,
              !isPeeking,
              flippedTileIds.count < 2,
              !flippedTileIds.contains(tile.tileId),
              !matchedCardIds.contains(tile.cardId) else {
            return
        }
        store.playSoundEffect(.tap)
        flipCount += 1
        let updatedFlips = flippedTileIds + [tile.tileId]
        flippedTileIds = updatedFlips
        if tile.side == MemoryTileSide.term {
            onSpeakTerm(tile.term)
        }
        guard updatedFlips.count == 2 else { return }

        guard let first = tiles.first(where: { $0.tileId == updatedFlips[0] }),
              let second = tiles.first(where: { $0.tileId == updatedFlips[1] }) else {
            flippedTileIds = []
            return
        }

        let totalPairs = Set(tiles.map(\.cardId)).count
        let hapticsEnabled = store.learnerState.learner.hapticsEnabled
        let questionByCardId = Dictionary(uniqueKeysWithValues: round.questions.map { ($0.targetCardId, $0) })

        resolutionTask?.cancel()
        resolutionTask = Task {
            if first.cardId == second.cardId && first.side != second.side {
                try? await Task.sleep(for: .milliseconds(200))
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    let nextMatched = matchedCardIds.union([first.cardId])
                    let cleanFirstTry = !missedCardIds.contains(first.cardId)
                    let nextStreak = cleanFirstTry ? pairStreak + 1 : pairStreak
                    matchedCardIds = nextMatched
                    flippedTileIds = []
                    pairStreak = nextStreak

                    store.playCorrectStreakSound(consecutiveCorrect: nextStreak)
                    WordwayHaptics.success(enabled: hapticsEnabled)
                    onSpeakTerm(first.term)
                    if let q = questionByCardId[first.cardId] {
                        _ = store.core.cards.submitMinigameAnswer(question: q, correct: cleanFirstTry)
                        if cleanFirstTry {
                            onCelebrate()
                        }
                    }
                    onProgressChanged(nextMatched.count, totalPairs, nextStreak)

                    if nextMatched.count >= totalPairs && !boardDone {
                        boardDone = true
                        let cleanCount = Set(tiles.map(\.cardId)).filter { !missedCardIds.contains($0) }.count
                        onBoardCompleted(totalPairs, cleanCount)
                    }
                }
            } else {
                await MainActor.run {
                    mismatchTileIds = [first.tileId, second.tileId]
                    missedCardIds.insert(first.cardId)
                    missedCardIds.insert(second.cardId)
                    pairStreak = 0
                    store.playSoundEffect(.wrongSoft)
                    WordwayHaptics.error(enabled: hapticsEnabled)
                    onProgressChanged(matchedCardIds.count, totalPairs, 0)
                }
                try? await Task.sleep(for: .milliseconds(680))
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    mismatchTileIds = []
                    flippedTileIds = []
                }
            }
        }
    }

    var body: some View {
        let totalPairs = Set(tiles.map(\.cardId)).count

        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Lật thẻ tìm cặp khớp")
                        .font(WordwayFonts.headlineSmall)
                        .fontWeight(.heavy)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text("Đã ghép \(matchedCardIds.count)/\(totalPairs) cặp · \(flipCount) lượt lật")
                        .font(WordwayFonts.bodySmall)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                let canPeek = peekRemaining && !isPeeking && flippedTileIds.isEmpty && !boardDone
                let chipText = isPeeking ? "Đang mở..." : (peekRemaining ? "Xem nhanh" : "Đã dùng")
                WordwayTonalChip(
                    text: chipText,
                    icon: .hint,
                    selected: isPeeking || peekRemaining,
                    selectedBg: isPeeking
                        ? WordwayColors.surfaceWarmActive
                        : (peekRemaining ? WordwayColors.sunGoldSoft : WordwayColors.surfaceMuted),
                    selectedInk: isPeeking
                        ? WordwayColors.actionOrangeInk
                        : (peekRemaining ? WordwayColors.inkWarmBrown : WordwayColors.inkTertiary),
                    unselectedBg: WordwayColors.surfaceMuted,
                    action: canPeek ? {
                        peekRemaining = false
                        isPeeking = true
                    } : nil
                )
            }

            LazyVGrid(
                columns: [
                    GridItem(.flexible(), spacing: 10),
                    GridItem(.flexible(), spacing: 10)
                ],
                spacing: 10
            ) {
                ForEach(Array(tiles.enumerated()), id: \.element.tileId) { idx, tile in
                    let isMatched = matchedCardIds.contains(tile.cardId)
                    let isFlipped = flippedTileIds.contains(tile.tileId)
                    let isFaceUp = isMatched || isFlipped || isPeeking
                    let isWrong = mismatchTileIds.contains(tile.tileId)

                    if !isFaceUp {
                        WordwayOrangeCardBack(winkingVariant: idx) {
                            handleFlip(tile)
                        }
                        .frame(maxWidth: .infinity)
                        .frame(height: 126)
                        .scaleEffect(0.985)
                    } else {
                        let visualState: MinigameTileVisualState = {
                            if isMatched { return .correct }
                            if isWrong { return .wrong }
                            return .selected
                        }()
                        let showPhoto = tile.side == MemoryTileSide.photoSense && hasRealMinigamePhoto(tile.photoUri)

                        MinigameChoiceTile(
                            visualState: visualState,
                            enabled: false,
                            shakeTrigger: isWrong,
                            minHeight: 122,
                            horizontalPadding: 10,
                            verticalPadding: 10
                        ) { inkColor in
                            HStack {
                                Text(tile.side == MemoryTileSide.term ? "TỪ VỰNG" : "NGHĨA")
                                    .font(.custom("BeVietnamPro-SemiBold", size: 10, relativeTo: .caption2).weight(.heavy))
                                    .tracking(0.5)
                                    .foregroundColor(
                                        tile.side == MemoryTileSide.term
                                            ? WordwayColors.actionOrangePrimary
                                            : WordwayColors.accentBlueInk
                                    )
                                Spacer()
                                if isMatched {
                                    WordwayIcon(
                                        glyph: .check,
                                        tint: WordwayColors.pamGoodInk,
                                        size: 14,
                                        strokeWidth: 2.6
                                    )
                                }
                            }

                            if showPhoto {
                                WordwayPhotoVisual(
                                    photoUri: tile.photoUri,
                                    label: tile.sense,
                                    height: 56,
                                    cornerRadius: 10
                                )
                                .frame(maxWidth: .infinity)
                                .frame(height: 56)
                            }

                            Text(tile.side == MemoryTileSide.term ? tile.term : tile.sense)
                                .font(tile.side == MemoryTileSide.term ? WordwayFonts.titleMedium : WordwayFonts.titleSmall)
                                .fontWeight(.heavy)
                                .foregroundColor(inkColor)
                                .multilineTextAlignment(.center)
                                .lineLimit(2)
                        } onTap: {}
                    }
                }
            }
        }
        .onAppear {
            rebuildBoard()
        }
        .onChange(of: roundKey) { _, _ in
            rebuildBoard()
        }
        .task(id: isPeeking) {
            guard isPeeking else { return }
            try? await Task.sleep(for: .milliseconds(1200))
            if !Task.isCancelled {
                isPeeking = false
            }
        }
        .onDisappear {
            resolutionTask?.cancel()
            resolutionTask = nil
        }
    }
}

private struct ListenAndPickArena: View {
    let question: MinigameQuestion
    let roundKey: Int
    let questionStepKey: Int
    let isRetry: Bool
    let isQuestionLocked: Bool
    let selectedChoiceId: String?
    let isSpeaking: Bool
    let onSelectChoice: (String) -> Void
    let onSpeak: () -> Void

    var body: some View {
        let hasAnyRealPhoto = question.choices.contains { hasRealMinigamePhoto($0.photoUri) }
        let cardMinHeight: CGFloat = hasAnyRealPhoto ? 142 : 104

        VStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 6) {
                if isRetry {
                    MinigameRetryBadge()
                }
                Text("Nghe và chọn ảnh đúng")
                    .font(WordwayFonts.headlineSmall)
                    .fontWeight(.heavy)
                    .foregroundColor(WordwayColors.inkPrimary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            VStack(spacing: 6) {
                Button {
                    WordwayHaptics.selection()
                    onSpeak()
                } label: {
                    ZStack(alignment: .top) {
                        RoundedRectangle(cornerRadius: 24, style: .continuous)
                            .fill(Color(hex: 0x154983))
                            .frame(width: 86, height: 86)
                            .offset(y: 5)

                        RoundedRectangle(cornerRadius: 24, style: .continuous)
                            .fill(WordwayColors.accentBlueInk)
                            .frame(width: 86, height: 86)
                            .overlay(
                                RoundedRectangle(cornerRadius: 24, style: .continuous)
                                    .stroke(
                                        isSpeaking ? WordwayColors.sunGold : Color(hex: 0x3E84D1),
                                        lineWidth: 2
                                    )
                            )
                            .overlay(
                                WordwayIcon(
                                    glyph: .speaker,
                                    tint: WordwayColors.inkOnDark,
                                    size: 38,
                                    strokeWidth: 2.5
                                )
                            )
                    }
                    .frame(width: 86, height: 91)
                    .scaleEffect(isSpeaking ? 1.04 : 1.0)
                    .animation(.spring(response: 0.25, dampingFraction: 0.55), value: isSpeaking)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Nghe phát âm")

                Text(isSpeaking ? "Đang phát..." : "Chạm để nghe lại")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(isSpeaking ? WordwayColors.accentBlueInk : WordwayColors.inkTertiary)
            }

            LazyVGrid(
                columns: [
                    GridItem(.flexible(), spacing: 12),
                    GridItem(.flexible(), spacing: 12)
                ],
                spacing: 12
            ) {
                ForEach(Array(question.choices.prefix(4)), id: \.cardId) { choice in
                    let isSelected = selectedChoiceId == choice.cardId
                    let isTarget = choice.cardId == question.targetCardId
                    let state: MinigameTileVisualState = {
                        if isQuestionLocked && isTarget { return .correct }
                        if isQuestionLocked && isSelected && !isTarget { return .wrong }
                        if isSelected { return .selected }
                        return .idle
                    }()

                    MinigameChoiceTile(
                        visualState: state,
                        enabled: !isQuestionLocked,
                        shakeTrigger: isQuestionLocked && isSelected && !isTarget,
                        minHeight: cardMinHeight,
                        horizontalPadding: 12,
                        verticalPadding: 12
                    ) { inkColor in
                        if hasRealMinigamePhoto(choice.photoUri) {
                            WordwayPhotoVisual(
                                photoUri: choice.photoUri,
                                label: choice.sense,
                                height: 84,
                                cornerRadius: 12
                            )
                            .frame(maxWidth: .infinity)
                            .frame(height: 84)
                        }
                        Text(choice.sense)
                            .font(WordwayFonts.titleMedium)
                            .fontWeight(.bold)
                            .foregroundColor(inkColor)
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                    } onTap: {
                        onSelectChoice(choice.cardId)
                    }
                }
            }
        }
        .task(id: "\(roundKey)|\(questionStepKey)|\(question.targetCardId)") {
            try? await Task.sleep(for: .milliseconds(220))
            guard !Task.isCancelled, !isQuestionLocked else { return }
            onSpeak()
        }
    }
}

private struct LetterScrambleArena: View {
    let question: MinigameQuestion
    let letters: [String]
    let selectedIndices: [Int]
    let evaluation: LetterScrambleEvaluation
    let isRetry: Bool
    let isQuestionLocked: Bool
    let isSpeaking: Bool
    let onSelectedIndicesChange: ([Int]) -> Void
    let onPrefixHint: (_ tiles: [String], _ targetTerm: String, _ selectedIndices: [Int]) -> [Int]
    let onSpeak: () -> Void

    var body: some View {
        let wordLengths = MinigameRules.shared
            .letterScrambleWordLengths(targetTerm: question.targetTerm)
            .map { Int($0.int32Value) }
        let expectedLength = max(1, evaluation.expectedAnswer.count)
        let groups = wordLengths.isEmpty ? [expectedLength] : wordLengths
        let maxWordLength = groups.max() ?? expectedLength
        let slotSpec: (w: CGFloat, h: CGFloat, font: Font) = {
            if maxWordLength <= 6 { return (42, 46, WordwayFonts.titleMedium) }
            if maxWordLength <= 8 { return (36, 42, WordwayFonts.titleSmall) }
            if maxWordLength <= 10 { return (31, 38, WordwayFonts.bodyMedium) }
            return (27, 36, WordwayFonts.labelChip)
        }()
        let slotGap: CGFloat = maxWordLength >= 9 ? 4 : 6
        let hasSelection = !selectedIndices.isEmpty

        VStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 6) {
                if isRetry {
                    MinigameRetryBadge()
                }
                Text("Xếp chữ thành từ đúng")
                    .font(WordwayFonts.headlineSmall)
                    .fontWeight(.heavy)
                    .foregroundColor(WordwayColors.inkPrimary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            WordwayCard(
                cornerRadius: 22,
                padding: 14,
                background: WordwayColors.surfaceElevated,
                borderColor: WordwayColors.borderCrisp,
                showBottomLip: false
            ) {
                HStack(spacing: 12) {
                    if hasRealMinigamePhoto(question.photoUri) {
                        WordwayPhotoVisual(
                            photoUri: question.photoUri,
                            label: question.targetSense,
                            height: 60,
                            cornerRadius: 14
                        )
                        .frame(width: 60, height: 60)
                    }

                    Text(question.targetSense)
                        .font(WordwayFonts.headlineSmall)
                        .fontWeight(.heavy)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .frame(maxWidth: .infinity, alignment: .leading)

                    WordwayIconButton(
                        glyph: .speaker,
                        size: 44,
                        cornerRadius: 14,
                        faceColor: isSpeaking ? WordwayColors.accentBlueSoft : WordwayColors.surfaceTonal,
                        borderColor: isSpeaking ? WordwayColors.accentBlueInk : WordwayColors.borderTonal,
                        lipColor: isSpeaking ? Color(hex: 0x8AB9F5) : WordwayColors.lipNeutral,
                        tint: isSpeaking ? WordwayColors.accentBlueInk : WordwayColors.actionOrangePrimary,
                        isActive: isSpeaking,
                        accessibilityLabelText: "Nghe gợi ý phát âm",
                        action: onSpeak
                    )
                }
            }

            // Dedicated tactile answer tray with dynamic single-line per-word slot groups
            VStack(spacing: 12) {
                let offsets: [Int] = {
                    var list: [Int] = []
                    var running = 0
                    for len in groups {
                        list.append(running)
                        running += len
                    }
                    return list
                }()

                CenteredFlowLayout(horizontalSpacing: 12, verticalSpacing: 10) {
                    ForEach(Array(groups.enumerated()), id: \.offset) { groupIdx, wordLen in
                        let startOffset = offsets[groupIdx]
                        CenteredFlowLayout(horizontalSpacing: slotGap, verticalSpacing: 6) {
                            ForEach(0..<wordLen, id: \.self) { localIdx in
                                let slotIndex = startOffset + localIdx
                                let pickedTileIdx = slotIndex < selectedIndices.count ? selectedIndices[slotIndex] : nil
                                let charText = pickedTileIdx.flatMap { idx in
                                    idx < letters.count ? letters[idx].uppercased() : nil
                                } ?? ""
                                let filled = pickedTileIdx != nil
                                let isCursor = slotIndex == selectedIndices.count && !isQuestionLocked

                                let slotBg: Color = {
                                    if isQuestionLocked && evaluation.isCorrect { return WordwayColors.actionGreenSoft }
                                    if isQuestionLocked && !evaluation.isCorrect { return WordwayColors.dangerSoft }
                                    if filled { return WordwayColors.surfaceElevated }
                                    if isCursor { return WordwayColors.heroPeachBg }
                                    return WordwayColors.surfaceElevated.opacity(0.65)
                                }()
                                let slotBorder: Color = {
                                    if isQuestionLocked && evaluation.isCorrect { return WordwayColors.actionGreenPrimary }
                                    if isQuestionLocked && !evaluation.isCorrect { return WordwayColors.dangerPrimary }
                                    if filled { return WordwayColors.accentBlueInk }
                                    if isCursor { return WordwayColors.brandTangerine }
                                    return WordwayColors.borderTonal
                                }()
                                let slotLip: Color = {
                                    if isQuestionLocked && evaluation.isCorrect {
                                        return WordwayColors.actionGreenPrimary.opacity(0.45)
                                    }
                                    if isQuestionLocked && !evaluation.isCorrect {
                                        return WordwayColors.dangerPrimary.opacity(0.45)
                                    }
                                    return Color(hex: 0x8AB9F5)
                                }()
                                let slotInk: Color = {
                                    if isQuestionLocked && evaluation.isCorrect { return WordwayColors.pamGoodInk }
                                    if isQuestionLocked && !evaluation.isCorrect { return WordwayColors.dangerInk }
                                    return WordwayColors.inkPrimary
                                }()

                                Button {
                                    guard filled && !isQuestionLocked else { return }
                                    var updated = selectedIndices
                                    updated.remove(at: slotIndex)
                                    onSelectedIndicesChange(updated)
                                } label: {
                                    ZStack(alignment: .top) {
                                        if filled {
                                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                                .fill(slotLip)
                                                .padding(.top, 2)
                                        }
                                        ZStack {
                                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                                .fill(slotBg)
                                            if filled {
                                                Text(charText)
                                                    .font(slotSpec.font)
                                                    .fontWeight(.heavy)
                                                    .foregroundColor(slotInk)
                                            } else if isCursor {
                                                VStack {
                                                    Spacer()
                                                    Capsule()
                                                        .fill(WordwayColors.brandTangerine)
                                                        .frame(width: slotSpec.w * 0.45, height: 2.5)
                                                        .padding(.bottom, 7)
                                                }
                                            }
                                        }
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                                .stroke(slotBorder, lineWidth: (filled || isCursor) ? 2 : 1.5)
                                        )
                                        .padding(.bottom, filled ? 2 : 0)
                                    }
                                    .frame(width: slotSpec.w, height: slotSpec.h)
                                }
                                .buttonStyle(.plain)
                                .disabled(!filled || isQuestionLocked)
                            }
                        }
                    }
                }

                HStack {
                    WordwayTonalChip(
                        text: "Gợi ý",
                        icon: .hint,
                        selected: !isQuestionLocked,
                        selectedBg: WordwayColors.sunGoldSoft,
                        selectedInk: WordwayColors.inkWarmBrown,
                        unselectedBg: WordwayColors.surfaceMuted,
                        action: isQuestionLocked ? nil : {
                            onSelectedIndicesChange(onPrefixHint(letters, question.targetTerm, selectedIndices))
                        }
                    )

                    Spacer()

                    HStack(spacing: 8) {
                        let toolsEnabled = !isQuestionLocked && hasSelection
                        WordwayIconButton(
                            glyph: .back,
                            size: 38,
                            cornerRadius: 12,
                            faceColor: toolsEnabled ? WordwayColors.surfaceElevated : WordwayColors.surfaceMuted,
                            borderColor: toolsEnabled ? WordwayColors.borderCrisp : WordwayColors.borderTonal,
                            lipColor: toolsEnabled ? WordwayColors.lipNeutral : WordwayColors.borderTonal,
                            tint: toolsEnabled ? WordwayColors.inkPrimary : WordwayColors.inkTertiary,
                            enabled: toolsEnabled,
                            accessibilityLabelText: "Xóa 1 chữ"
                        ) {
                            onSelectedIndicesChange(Array(selectedIndices.dropLast()))
                        }
                        WordwayIconButton(
                            glyph: .refresh,
                            size: 38,
                            cornerRadius: 12,
                            faceColor: toolsEnabled ? WordwayColors.surfaceElevated : WordwayColors.surfaceMuted,
                            borderColor: toolsEnabled ? WordwayColors.borderCrisp : WordwayColors.borderTonal,
                            lipColor: toolsEnabled ? WordwayColors.lipNeutral : WordwayColors.borderTonal,
                            tint: toolsEnabled ? WordwayColors.actionOrangeInk : WordwayColors.inkTertiary,
                            enabled: toolsEnabled,
                            accessibilityLabelText: "Xếp lại từ đầu"
                        ) {
                            onSelectedIndicesChange([])
                        }
                    }
                }
            }
            .padding(14)
            .background(WordwayColors.surfaceTonal)
            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
            )

            // Tactile 3D letter bank leaving crisp recessed sockets when placed
            CenteredFlowLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                ForEach(Array(letters.enumerated()), id: \.offset) { tileIdx, letter in
                    let used = selectedIndices.contains(tileIdx)
                    if used {
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .fill(WordwayColors.surfaceTrack)
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                            )
                            .padding(.top, 3.5)
                            .frame(width: 46, height: 50)
                    } else {
                        Button {
                            guard !isQuestionLocked && selectedIndices.count < expectedLength else { return }
                            onSelectedIndicesChange(selectedIndices + [tileIdx])
                        } label: {
                            ZStack(alignment: .top) {
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(WordwayColors.lipNeutral)
                                    .padding(.top, 3.5)
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(WordwayColors.surfaceElevated)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                                            .stroke(WordwayColors.borderCrisp, lineWidth: 2)
                                    )
                                    .overlay(
                                        Text(letter.uppercased())
                                            .font(WordwayFonts.titleMedium)
                                            .fontWeight(.heavy)
                                            .foregroundColor(WordwayColors.inkPrimary)
                                    )
                                    .padding(.bottom, 3.5)
                            }
                            .frame(width: 46, height: 50)
                        }
                        .buttonStyle(.plain)
                        .disabled(isQuestionLocked || selectedIndices.count >= expectedLength)
                    }
                }
            }
            .frame(maxWidth: .infinity)
        }
    }
}

private struct FillInTheBlankArena: View {
    let question: MinigameQuestion
    let isRetry: Bool
    let isQuestionLocked: Bool
    let selectedChoiceId: String?
    let isSpeaking: Bool
    let onSelectChoice: (String) -> Void
    let onSpeak: () -> Void

    private func buildHighlightedSentence(
        rawSentence: String,
        displayChoice: String?,
        blankInk: Color,
        blankBg: Color
    ) -> AttributedString {
        let marker = "____"
        let parts = rawSentence.components(separatedBy: marker)
        var result = AttributedString()
        for (idx, segment) in parts.enumerated() {
            var segAttr = AttributedString(segment)
            segAttr.foregroundColor = WordwayColors.inkPrimary
            result.append(segAttr)
            if idx < parts.count - 1 {
                let display = displayChoice ?? "________"
                var blankAttr = AttributedString(" \(display) ")
                blankAttr.foregroundColor = blankInk
                blankAttr.backgroundColor = blankBg
                blankAttr.font = Font.custom("Nunito-ExtraBold", size: 19, relativeTo: .title3)
                result.append(blankAttr)
            }
        }
        return result
    }

    var body: some View {
        let selectedChoice = question.choices.first { $0.cardId == selectedChoiceId }
        let selectedIsTarget = selectedChoice?.cardId == question.targetCardId
        let rawSentence: String = {
            if let blank = question.blankSentence?.trimmingCharacters(in: .whitespacesAndNewlines),
               !blank.isEmpty {
                return blank
            }
            return "____ (\(question.targetSense))"
        }()

        let blankStyle: (bg: Color, ink: Color) = {
            if isQuestionLocked && selectedIsTarget {
                return (WordwayColors.actionGreenSoft, WordwayColors.pamGoodInk)
            }
            if isQuestionLocked && selectedChoice != nil {
                return (WordwayColors.dangerSoft, WordwayColors.dangerInk)
            }
            if selectedChoice != nil {
                return (WordwayColors.accentBlueSoft, WordwayColors.accentBlueInk)
            }
            return (WordwayColors.surfaceTrack, WordwayColors.inkTertiary)
        }()

        VStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 6) {
                if isRetry {
                    MinigameRetryBadge()
                }
                Text("Điền từ vào chỗ trống")
                    .font(WordwayFonts.headlineSmall)
                    .fontWeight(.heavy)
                    .foregroundColor(WordwayColors.inkPrimary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            WordwayCard(
                cornerRadius: 22,
                padding: 18,
                background: WordwayColors.surfaceElevated,
                borderColor: WordwayColors.borderCrisp,
                showBottomLip: false
            ) {
                HStack(alignment: .top, spacing: 12) {
                    if hasRealMinigamePhoto(question.photoUri) {
                        WordwayPhotoVisual(
                            photoUri: question.photoUri,
                            label: question.targetSense,
                            height: 64,
                            cornerRadius: 14
                        )
                        .frame(width: 64, height: 64)
                    }

                    Text(
                        buildHighlightedSentence(
                            rawSentence: rawSentence,
                            displayChoice: selectedChoice?.term,
                            blankInk: blankStyle.ink,
                            blankBg: blankStyle.bg
                        )
                    )
                    .font(WordwayFonts.titleLarge)
                    .frame(maxWidth: .infinity, alignment: .leading)

                    WordwayIconButton(
                        glyph: .speaker,
                        size: 42,
                        cornerRadius: 14,
                        faceColor: isSpeaking ? WordwayColors.accentBlueSoft : WordwayColors.surfaceTonal,
                        borderColor: isSpeaking ? WordwayColors.accentBlueInk : WordwayColors.borderTonal,
                        lipColor: isSpeaking ? Color(hex: 0x8AB9F5) : WordwayColors.lipNeutral,
                        tint: isSpeaking ? WordwayColors.accentBlueInk : WordwayColors.actionOrangePrimary,
                        isActive: isSpeaking,
                        accessibilityLabelText: "Nghe từ",
                        action: onSpeak
                    )
                }

                if !question.targetSense.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    WordwayDivider()
                    Text("Nghĩa gợi ý: \(question.targetSense)")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
            }

            LazyVGrid(
                columns: [
                    GridItem(.flexible(), spacing: 12),
                    GridItem(.flexible(), spacing: 12)
                ],
                spacing: 12
            ) {
                ForEach(Array(question.choices.prefix(4)), id: \.cardId) { choice in
                    let isSelected = selectedChoiceId == choice.cardId
                    let isTarget = choice.cardId == question.targetCardId
                    let state: MinigameTileVisualState = {
                        if isQuestionLocked && isTarget { return .correct }
                        if isQuestionLocked && isSelected && !isTarget { return .wrong }
                        if isSelected { return .selected }
                        return .idle
                    }()

                    MinigameChoiceTile(
                        visualState: state,
                        enabled: !isQuestionLocked,
                        shakeTrigger: isQuestionLocked && isSelected && !isTarget,
                        minHeight: 64,
                        horizontalPadding: 12,
                        verticalPadding: 12
                    ) { inkColor in
                        Text(choice.term)
                            .font(WordwayFonts.titleMedium)
                            .fontWeight(.heavy)
                            .foregroundColor(inkColor)
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                    } onTap: {
                        onSelectChoice(choice.cardId)
                    }
                }
            }
        }
    }
}

private struct SayTheWordArena: View {
    var store: WordwayStore
    var audioRecorder: IosAudioRecorderAdapter
    let question: MinigameQuestion
    let roundKey: Int
    let questionStepKey: Int
    let isRetry: Bool
    let targetLanguage: TargetLanguageCode
    let isQuestionLocked: Bool
    let isSpeaking: Bool
    let onListeningChanged: (Bool) -> Void
    let onOpenSettings: () -> Void
    let onSpeak: () -> Void
    let onAnswer: (MinigameQuestion, Bool) -> Void

    @State private var isAsrListening: Bool = false
    @State private var asrPartialTranscript: String = ""
    @State private var feedbackNotice: String? = nil
    @State private var feedbackIsError: Bool = false
    @State private var asrUnavailable: Bool = false
    @State private var asrListenTask: Task<Void, Never>? = nil

    private var stateKey: String {
        "\(roundKey)_\(questionStepKey)_\(question.targetCardId)"
    }

    private func cancelAsrListening() {
        asrListenTask?.cancel()
        asrListenTask = nil
        store.core.speechRecognizer.cancel()
        isAsrListening = false
        asrPartialTranscript = ""
        onListeningChanged(false)
    }

    private func startAsrCheck() {
        let localeTag = WordwayDisplayLabels.shared.speechLocaleTag(language: targetLanguage)
        asrListenTask?.cancel()
        asrPartialTranscript = ""
        asrUnavailable = false
        feedbackNotice = nil
        feedbackIsError = false
        isAsrListening = true
        onListeningChanged(true)

        asrListenTask = Task {
            defer {
                Task { @MainActor in
                    isAsrListening = false
                    asrPartialTranscript = ""
                    onListeningChanged(false)
                }
            }
            do {
                let result = try await store.core.speechRecognizer.listenOnce(
                    languageTag: localeTag,
                    onPartial: { partial in
                        Task { @MainActor in
                            asrPartialTranscript = partial
                        }
                    },
                    onRmsChanged: { _ in }
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    switch onEnum(of: result) {
                    case .transcript(let transcriptObj):
                        let transcript = transcriptObj.text.trimmingCharacters(in: .whitespacesAndNewlines)
                        if transcript.isEmpty {
                            feedbackIsError = true
                            feedbackNotice = "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '\(question.targetTerm)'."
                        } else if WordCheckEvaluator.shared.evaluate(
                            expectedTerm: question.targetTerm,
                            spokenTranscript: transcript,
                            targetLanguage: targetLanguage
                        ).matched {
                            feedbackIsError = false
                            feedbackNotice = "Chuẩn rồi! Bạn vừa đọc: \"\(transcript)\""
                            if !isQuestionLocked {
                                onAnswer(question, true)
                            }
                        } else {
                            feedbackIsError = true
                            feedbackNotice = "Bạn vừa đọc: \"\(transcript)\", chưa khớp '\(question.targetTerm)'. Hãy nghe mẫu rồi thử đọc lại!"
                        }
                    case .unavailable:
                        feedbackIsError = true
                        asrUnavailable = true
                        feedbackNotice = "Apple Speech chưa sẵn sàng trên thiết bị cho ngôn ngữ này. Kiểm tra quyền trong Cài đặt hoặc bỏ qua."
                    case .failed(let failed):
                        let reason = failed.reason.trimmingCharacters(in: .whitespacesAndNewlines)
                        feedbackIsError = true
                        if reason.localizedCaseInsensitiveContains("Cài đặt")
                            || reason.localizedCaseInsensitiveContains("quyền")
                            || reason.localizedCaseInsensitiveContains("sẵn sàng") {
                            asrUnavailable = true
                        }
                        feedbackNotice = reason.isEmpty
                            ? "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '\(question.targetTerm)'."
                            : reason
                    case .cancelled:
                        break
                    }
                }
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    feedbackIsError = true
                    feedbackNotice = "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '\(question.targetTerm)'."
                }
            }
        }
    }

    private func verifyPermissionsAndStartSpeech() {
        let languageCode = LanguageCode.companion.fromIsoCode(isoCode: targetLanguage.isoCode)
        let localeTag = WordwayDisplayLabels.shared.speechLocaleTag(language: targetLanguage)
        store.speechRecognizer.refreshAvailability(localeIdentifier: localeTag)

        if audioRecorder.availability == .permissionRequired {
            audioRecorder.requestPermission { granted in
                Task { @MainActor in
                    if granted {
                        verifySpeechAuthAndStart(languageCode: languageCode)
                    } else {
                        feedbackIsError = true
                        asrUnavailable = true
                        feedbackNotice = "Cần quyền Micro để nhận diện giọng đọc của bạn."
                    }
                }
            }
            return
        }

        if audioRecorder.availability == .denied || audioRecorder.availability == .unavailable {
            feedbackIsError = true
            asrUnavailable = true
            feedbackNotice = "Cần cấp quyền Micro trong Cài đặt iPhone để luyện nói."
            return
        }

        verifySpeechAuthAndStart(languageCode: languageCode)
    }

    private func verifySpeechAuthAndStart(languageCode: LanguageCode) {
        switch store.speechRecognizer.authorizationState {
        case .notDetermined:
            store.speechRecognizer.requestAuthorization { granted in
                Task { @MainActor in
                    if granted {
                        checkAvailabilityAndStart(languageCode: languageCode)
                    } else {
                        feedbackIsError = true
                        asrUnavailable = true
                        feedbackNotice = "Cần bật quyền Nhận dạng giọng nói để kiểm tra phát âm."
                    }
                }
            }
        case .denied:
            feedbackIsError = true
            asrUnavailable = true
            feedbackNotice = "Quyền Nhận dạng giọng nói đang tắt. Hãy bật trong Cài đặt iPhone hoặc bỏ qua."
        case .authorized, .unavailable:
            checkAvailabilityAndStart(languageCode: languageCode)
        }
    }

    private func checkAvailabilityAndStart(languageCode: LanguageCode) {
        guard store.core.speechRecognizer.isAvailable(language: languageCode) else {
            let langName = WordwayDisplayLabels.shared.targetLanguageNameVi(language: targetLanguage)
            feedbackIsError = true
            asrUnavailable = true
            feedbackNotice = "Apple Speech chưa sẵn sàng cho \(langName) trên thiết bị. Kiểm tra Cài đặt hoặc bỏ qua."
            return
        }
        startAsrCheck()
    }

    private func handleMicTap() {
        guard !isQuestionLocked else { return }
        if isAsrListening {
            store.core.speechRecognizer.stopListening()
            return
        }
        verifyPermissionsAndStartSpeech()
    }

    var body: some View {
        let rmsLevel = store.speechRecognizer.normalizedRmsLevel

        VStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 6) {
                if isRetry {
                    MinigameRetryBadge()
                }
                Text("Nói đúng từ này")
                    .font(WordwayFonts.headlineSmall)
                    .fontWeight(.heavy)
                    .foregroundColor(WordwayColors.inkPrimary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            WordwayCard(
                cornerRadius: 24,
                padding: 18,
                background: WordwayColors.surfaceElevated,
                borderColor: WordwayColors.borderCrisp,
                showBottomLip: false
            ) {
                if hasRealMinigamePhoto(question.photoUri) {
                    WordwayPhotoVisual(
                        photoUri: question.photoUri,
                        label: question.targetSense,
                        height: 124,
                        cornerRadius: 16
                    )
                    .frame(maxWidth: .infinity)
                    .frame(height: 124)
                }

                HStack(spacing: 12) {
                    WordwayIconButton(
                        glyph: .speaker,
                        size: 48,
                        cornerRadius: 14,
                        faceColor: isSpeaking ? WordwayColors.accentBlueSoft : WordwayColors.surfaceTonal,
                        borderColor: isSpeaking ? WordwayColors.accentBlueInk : WordwayColors.borderTonal,
                        lipColor: isSpeaking ? Color(hex: 0x8AB9F5) : WordwayColors.lipNeutral,
                        tint: isSpeaking ? WordwayColors.accentBlueInk : WordwayColors.actionOrangePrimary,
                        isActive: isSpeaking,
                        accessibilityLabelText: "Nghe mẫu",
                        action: onSpeak
                    )

                    VStack(alignment: .leading, spacing: 2) {
                        Text(question.targetTerm)
                            .font(WordwayFonts.headlineSmall)
                            .fontWeight(.heavy)
                            .foregroundColor(WordwayColors.inkPrimary)
                        if !question.targetSense.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            Text(question.targetSense)
                                .font(WordwayFonts.bodyMedium)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }

            if isAsrListening {
                let liveText = asrPartialTranscript.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? "Đang nghe... hãy đọc to '\(question.targetTerm)'"
                    : asrPartialTranscript

                VStack(alignment: .leading, spacing: 8) {
                    Text(liveText)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkOnDark)
                        .lineLimit(2)

                    HStack(spacing: 12) {
                        Button {
                            cancelAsrListening()
                        } label: {
                            Circle()
                                .fill(Color.white.opacity(0.16))
                                .frame(width: 36, height: 36)
                                .overlay(
                                    WordwayIcon(
                                        glyph: .close,
                                        tint: WordwayColors.inkOnDark,
                                        size: 18
                                    )
                                )
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Hủy nhận giọng")

                        WordwayLiveVoiceWaveformBar(amplitude: rmsLevel, height: 34)
                            .frame(maxWidth: .infinity)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .background(WordwayColors.inkPrimary.opacity(0.90))
                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.2)
                )
            }

            if !isQuestionLocked && !isAsrListening {
                if let msg = feedbackNotice {
                    WordwayNoticeBanner(text: msg, isError: feedbackIsError)
                }
                if asrUnavailable {
                    WordwaySecondaryButton(
                        text: "Mở Cài đặt",
                        icon: .settings,
                        compact: true,
                        action: onOpenSettings
                    )
                }
            }

            Button {
                WordwayHaptics.impact(.medium)
                handleMicTap()
            } label: {
                let circleBg: Color = {
                    if isQuestionLocked { return WordwayColors.surfaceMuted }
                    return isAsrListening ? WordwayColors.actionGreenPrimary : WordwayColors.actionOrangePrimary
                }()
                let borderCol = isAsrListening ? WordwayColors.actionGreenSoft : WordwayColors.surfaceElevated
                Circle()
                    .fill(circleBg)
                    .frame(width: 78, height: 78)
                    .overlay(
                        Circle().stroke(borderCol, lineWidth: 3)
                    )
                    .overlay(
                        WordwayIcon(
                            glyph: .mic,
                            tint: isQuestionLocked ? WordwayColors.inkTertiary : WordwayColors.inkOnDark,
                            size: 32
                        )
                    )
            }
            .buttonStyle(.plain)
            .disabled(isQuestionLocked)
            .scaleEffect(isAsrListening ? 1.0 + Double(rmsLevel) * 0.10 : 1.0)
            .animation(.easeOut(duration: 0.12), value: rmsLevel)
            .accessibilityLabel(isAsrListening ? "Dừng nghe" : "Chạm để nói")
            .padding(.top, 4)

            Text(isAsrListening ? "Đang nghe... chạm lại để dừng" : "Chạm để nói")
                .font(WordwayFonts.labelChip)
                .foregroundColor(isAsrListening ? WordwayColors.actionGreenPrimary : WordwayColors.inkSecondary)

            if feedbackIsError && !isQuestionLocked && !isAsrListening {
                WordwayGhostButton(text: "Đánh dấu cần ôn thêm & sang từ tiếp") {
                    onAnswer(question, false)
                }
            }
        }
        .onChange(of: stateKey) { _, _ in
            cancelAsrListening()
            feedbackNotice = nil
            feedbackIsError = false
            asrUnavailable = false
        }
        .onDisappear {
            cancelAsrListening()
        }
    }
}
