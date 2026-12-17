import SwiftUI
import WordwayShared

private struct ReviewSessionDeckState {
    var cards: [Card]
    var currentIndex: Int = 0
    var decisions: [String: Bool] = [:]
    var committedCardIds: Set<String> = []

    var currentCard: Card? {
        guard currentIndex >= 0, currentIndex < cards.count else { return nil }
        return cards[currentIndex]
    }

    var canGoBack: Bool {
        currentIndex > 0 && !cards.isEmpty
    }

    var isComplete: Bool {
        !cards.isEmpty && currentIndex >= cards.count
    }

    var ratedCount: Int {
        decisions.count
    }

    var passedCount: Int {
        decisions.values.filter { $0 }.count
    }

    func decisionFor(cardId: String) -> Bool? {
        decisions[cardId]
    }

    func rateCurrent(passed: Bool) -> ReviewSessionDeckState {
        guard let card = currentCard else { return self }
        var next = self
        next.decisions[card.id] = passed
        next.currentIndex = min(cards.count, currentIndex + 1)
        return next
    }

    func goBack() -> ReviewSessionDeckState {
        guard canGoBack else { return self }
        var next = self
        next.currentIndex = max(0, currentIndex - 1)
        return next
    }

    func uncommittedDecisions() -> [(cardId: String, passed: Bool)] {
        cards.compactMap { card in
            guard let passed = decisions[card.id],
                  !committedCardIds.contains(card.id) else {
                return nil
            }
            return (cardId: card.id, passed: passed)
        }
    }

    func markCommitted(_ cardIds: Set<String>) -> ReviewSessionDeckState {
        var next = self
        next.committedCardIds.formUnion(cardIds)
        return next
    }
}

private struct ReviewAsymmetricButtonRowLayout: Layout {
    var spacing: CGFloat = 12
    var leftWeight: CGFloat = 1.0
    var rightWeight: CGFloat = 1.65

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let totalWidth = proposal.width ?? 320
        guard subviews.count == 2 else {
            return CGSize(width: totalWidth, height: 54)
        }
        let usableWidth = max(0, totalWidth - spacing)
        let weightSum = max(0.01, leftWeight + rightWeight)
        let leftW = usableWidth * (leftWeight / weightSum)
        let rightW = usableWidth - leftW
        let leftSize = subviews[0].sizeThatFits(ProposedViewSize(width: leftW, height: nil))
        let rightSize = subviews[1].sizeThatFits(ProposedViewSize(width: rightW, height: nil))
        return CGSize(width: totalWidth, height: max(leftSize.height, rightSize.height))
    }

    func placeSubviews(
        in bounds: CGRect,
        proposal: ProposedViewSize,
        subviews: Subviews,
        cache: inout ()
    ) {
        guard subviews.count == 2 else { return }
        let usableWidth = max(0, bounds.width - spacing)
        let weightSum = max(0.01, leftWeight + rightWeight)
        let leftW = usableWidth * (leftWeight / weightSum)
        let rightW = usableWidth - leftW

        subviews[0].place(
            at: CGPoint(x: bounds.minX, y: bounds.midY),
            anchor: .leading,
            proposal: ProposedViewSize(width: leftW, height: bounds.height)
        )
        subviews[1].place(
            at: CGPoint(x: bounds.minX + leftW + spacing, y: bounds.midY),
            anchor: .leading,
            proposal: ProposedViewSize(width: rightW, height: bounds.height)
        )
    }
}

struct ReviewTabView: View {
    var store: WordwayStore
    var audioRecorder: IosAudioRecorderAdapter
    var onOpenCamera: () -> Void
    var onOpenCreateCard: () -> Void
    var onOpenPlay: () -> Void
    var onCelebrationChanged: (Bool) -> Void = { _ in }
    var onFocusedSessionChanged: (Bool) -> Void = { _ in }
    var onExitReview: () -> Void = {}

    @State private var deckState: ReviewSessionDeckState
    @State private var loadedTrackId: String?
    @State private var revealed: Bool = false
    @State private var activePhotoCue: CardPhoto? = nil
    @State private var sessionStartUtcMs: Int64 = 0
    @State private var lastCompletedCount: Int = 0
    @State private var consecutiveCorrectStreak: Int = 0
    @State private var celebrationNonce: Int = 0
    @State private var completedSummary: LearningSessionSummary? = nil
    @State private var pronunciationMessage: String? = nil
    @State private var pamBandFeedback: PronunciationFeedbackBandEvaluated? = nil
    @State private var isRecordingPronunciation: Bool = false
    @State private var pronunciationTimerTask: Task<Void, Never>? = nil

    init(
        store: WordwayStore,
        audioRecorder: IosAudioRecorderAdapter,
        onOpenCamera: @escaping () -> Void,
        onOpenCreateCard: @escaping () -> Void,
        onOpenPlay: @escaping () -> Void,
        onCelebrationChanged: @escaping (Bool) -> Void = { _ in },
        onFocusedSessionChanged: @escaping (Bool) -> Void = { _ in },
        onExitReview: @escaping () -> Void = {}
    ) {
        self.store = store
        self.audioRecorder = audioRecorder
        self.onOpenCamera = onOpenCamera
        self.onOpenCreateCard = onOpenCreateCard
        self.onOpenPlay = onOpenPlay
        self.onCelebrationChanged = onCelebrationChanged
        self.onFocusedSessionChanged = onFocusedSessionChanged
        self.onExitReview = onExitReview
        _deckState = State(initialValue: ReviewSessionDeckState(cards: store.core.cards.reviewQueue(limit: nil)))
        _loadedTrackId = State(initialValue: store.cardsState.activeTrackId)
    }

    private func speakTerm(_ term: String) {
        store.speakTerm(term)
    }

    private func cancelPronunciationCapture() {
        pronunciationTimerTask?.cancel()
        pronunciationTimerTask = nil
        isRecordingPronunciation = false
        store.setMicrophoneDucking(false)
        audioRecorder.cancelAndRelease()
    }

    @discardableResult
    private func flushDecisions(_ targetState: ReviewSessionDeckState) -> ReviewSessionDeckState {
        let pending = targetState.uncommittedDecisions()
        guard !pending.isEmpty else { return targetState }
        var newlyCommitted = Set<String>()
        for entry in pending {
            switch onEnum(of: store.core.cards.recordRecall(
                cardId: entry.cardId,
                source: RecallSource.review,
                passed: entry.passed
            )) {
            case .recorded:
                newlyCommitted.insert(entry.cardId)
            case .failed(let failed):
                if pronunciationMessage == nil {
                    pronunciationMessage = failed.messageVi
                }
            }
        }
        return targetState.markCommitted(newlyCommitted)
    }

    private func handlePronunciationCapture(cardId: String) {
        if isRecordingPronunciation {
            pronunciationTimerTask?.cancel()
            pronunciationTimerTask = nil
            isRecordingPronunciation = false
            store.setMicrophoneDucking(false)
            let rec = audioRecorder.stopRecording()
            guard let uri = rec.audioUri, !uri.isEmpty else {
                pamBandFeedback = nil
                pronunciationMessage = "Chưa nghe rõ. Hãy nói gần micro hơn."
                return
            }
            Task {
                await evaluatePronunciation(cardId: cardId, audioUri: uri)
            }
            return
        }

        if audioRecorder.availability == .permissionRequired {
            audioRecorder.requestPermission { _ in
                Task { @MainActor in
                    beginPronunciationCapture(cardId: cardId)
                }
            }
        } else {
            beginPronunciationCapture(cardId: cardId)
        }
    }

    private func beginPronunciationCapture(cardId: String) {
        let startedLive = audioRecorder.startRecording()
        if startedLive {
            store.setMicrophoneDucking(true)
            isRecordingPronunciation = true
            pronunciationMessage = "Đang ghi âm phát âm... Chạm lại để chấm ngay."
            pronunciationTimerTask?.cancel()
            pronunciationTimerTask = Task {
                try? await Task.sleep(for: .milliseconds(2400))
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    guard isRecordingPronunciation else { return }
                    isRecordingPronunciation = false
                    store.setMicrophoneDucking(false)
                    let rec = audioRecorder.stopRecording()
                    guard let uri = rec.audioUri, !uri.isEmpty else {
                        pamBandFeedback = nil
                        pronunciationMessage = "Chưa nghe rõ. Hãy nói gần micro hơn."
                        return
                    }
                    Task {
                        await evaluatePronunciation(cardId: cardId, audioUri: uri)
                    }
                }
            }
        } else {
            store.setMicrophoneDucking(false)
            pamBandFeedback = nil
            pronunciationMessage = "Không mở được micro để ghi âm. Hãy kiểm tra quyền micro rồi thử lại."
        }
    }

    private func evaluatePronunciation(cardId: String, audioUri: String) async {
        pamBandFeedback = nil
        guard let fb = await store.evaluateCardPronunciation(cardId: cardId, audioUri: audioUri) else {
            pronunciationMessage = "Chưa chấm được phát âm. Thử đọc lại nhé."
            return
        }
        switch onEnum(of: fb) {
        case .bandEvaluated(let bandFb):
            pamBandFeedback = bandFb
            pronunciationMessage = nil
        case .wrongWordSpoken(let wrong):
            pronunciationMessage = wrong.messageVi
        case .audioQualityRejected(let quality):
            pronunciationMessage = quality.messageVi
        case .outOfLexicon(let ool):
            pronunciationMessage = ool.messageVi
        case .languageNotCalibrated(let notCal):
            pronunciationMessage = notCal.messageVi
        case .offlinePamUnavailable(let offline):
            pronunciationMessage = offline.messageVi
        }
    }

    private func resolvePhotoCue(for card: Card?) {
        guard let card else {
            activePhotoCue = nil
            return
        }
        switch onEnum(of: store.core.cards.nextReviewPhoto(cardId: card.id)) {
        case .resolved(let resolved):
            activePhotoCue = resolved.photo
        case .failed:
            activePhotoCue = card.coverPhoto
        }
    }

    private func rateCurrentCard(passed: Bool) {
        guard deckState.currentCard != nil else { return }
        cancelPronunciationCapture()
        if sessionStartUtcMs == 0 {
            sessionStartUtcMs = store.core.currentUtcMs()
        }

        let hapticsEnabled = store.learnerState.learner.hapticsEnabled
        if passed {
            consecutiveCorrectStreak += 1
            celebrationNonce += 1
            store.playCorrectStreakSound(consecutiveCorrect: consecutiveCorrectStreak)
            WordwayHaptics.success(enabled: hapticsEnabled)
        } else {
            consecutiveCorrectStreak = 0
            store.playSoundEffect(.wrongSoft)
            WordwayHaptics.error(enabled: hapticsEnabled)
        }

        let nextState = deckState.rateCurrent(passed: passed)
        if nextState.isComplete {
            let flushedState = flushDecisions(nextState)
            deckState = flushedState
            lastCompletedCount = flushedState.ratedCount
            let elapsedSeconds: Int32 = {
                guard sessionStartUtcMs > 0 else { return 0 }
                let diff = max(Int64(1), (store.core.currentUtcMs() - sessionStartUtcMs) / 1000)
                return Int32(diff)
            }()
            completedSummary = store.core.cards.completeReviewSession(
                reviewedCount: Int32(flushedState.ratedCount),
                passedCount: Int32(flushedState.passedCount),
                elapsedSeconds: elapsedSeconds
            )
            onCelebrationChanged(true)
        } else {
            deckState = nextState
        }
    }

    var body: some View {
        let _ = store.cardsState.revision
        let currentCard = deckState.currentCard
        let capability = store.cardsState.pronunciationCapability
        let totalInSession = max(1, deckState.cards.count)
        let isCelebrating = currentCard == nil && completedSummary != nil
        let isFocusedReviewSession = currentCard != nil && completedSummary == nil
        let cardStepKey = "\(currentCard?.id ?? "none")|\(deckState.currentIndex)"
        let trackRevisionKey = "\(store.cardsState.activeTrackId ?? "none")|\(store.cardsState.revision)"

        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()

            if currentCard == nil, let summary = completedSummary {
                WordwayCompletionCelebrationView(
                    store: store,
                    summary: summary,
                    primaryButtonTitle: "Tiếp tục",
                    onContinue: {
                        completedSummary = nil
                        lastCompletedCount = 0
                        consecutiveCorrectStreak = 0
                        sessionStartUtcMs = 0
                        deckState = ReviewSessionDeckState(
                            cards: store.core.cards.reviewQueue(limit: nil)
                        )
                        onCelebrationChanged(false)
                    }
                )
            } else if let card = currentCard {
                let priorDecision = deckState.decisionFor(cardId: card.id)
                let currentStepNumber = min(totalInSession, deckState.currentIndex + 1)
                let hasCardPhoto = !(activePhotoCue?.uri.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)

                VStack(spacing: 0) {
                    // Focused Duolingo review header: × exit + glossy 3D progress bar + counter
                    HStack(spacing: 12) {
                        WordwayIconButton(
                            glyph: .close,
                            size: 44,
                            cornerRadius: 14,
                            faceColor: WordwayColors.surfaceElevated,
                            borderColor: WordwayColors.borderCrisp,
                            lipColor: WordwayColors.lipNeutral,
                            tint: WordwayColors.inkSecondary,
                            accessibilityLabelText: "Thoát phiên ôn tập"
                        ) {
                            cancelPronunciationCapture()
                            deckState = flushDecisions(deckState)
                            onExitReview()
                        }

                        WordwayProgressBar(
                            progress: Double(deckState.ratedCount) / Double(totalInSession),
                            fillColor: WordwayColors.actionGreenPrimary,
                            height: 14
                        )

                        Text("\(currentStepNumber)/\(totalInSession)")
                            .font(WordwayFonts.labelChip)
                            .monospacedDigit()
                            .fontWeight(.bold)
                            .foregroundColor(WordwayColors.actionOrangeInk)
                            .frame(minWidth: 36, alignment: .trailing)
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 12)
                    .padding(.bottom, 10)

                    GeometryReader { canvasGeo in
                        ScrollView {
                            VStack(spacing: 0) {
                                Spacer(minLength: 16)

                                WordwayCard(cornerRadius: 26, padding: 20, showBottomLip: true, lipDepth: 4) {
                                    HStack {
                                        WordwayPillTag(
                                            text: card.topic?.name ?? "Ôn tập",
                                            background: WordwayColors.surfaceTonal,
                                            foreground: WordwayColors.actionOrangeInk,
                                            borderColor: nil
                                        )

                                        Spacer()

                                        HStack(spacing: 6) {
                                            WordwayPillTag(
                                                text: revealed ? "Mặt sau" : "Mặt trước",
                                                background: revealed ? WordwayColors.accentBlueSoft : WordwayColors.canvasCream,
                                                foreground: revealed ? WordwayColors.accentBlueInk : WordwayColors.inkSecondary,
                                                borderColor: nil
                                            )
                                            let masteryVi = card.mastery == .mastered
                                                ? "Đã nhớ"
                                                : (card.mastery == .learning ? "Đang học" : "Mới")
                                            WordwayPillTag(
                                                text: masteryVi,
                                                background: WordwayColors.actionGreenSoft,
                                                foreground: WordwayColors.pamGoodInk,
                                                borderColor: nil
                                            )
                                        }
                                    }

                                    if let priorDecision {
                                        WordwayPillTag(
                                            text: priorDecision ? "Đã chọn: Nhớ rồi" : "Đã chọn: Chưa nhớ",
                                            icon: priorDecision ? .check : .refresh,
                                            background: priorDecision ? WordwayColors.actionGreenSoft : WordwayColors.dangerSoft,
                                            foreground: priorDecision ? WordwayColors.pamGoodInk : WordwayColors.dangerInk,
                                            borderColor: priorDecision
                                                ? WordwayColors.actionGreenPrimary.opacity(0.35)
                                                : WordwayColors.dangerPrimary.opacity(0.35)
                                        )
                                    }

                                    if hasCardPhoto, let uri = activePhotoCue?.uri {
                                        WordwayPhotoVisual(
                                            photoUri: uri,
                                            label: card.term,
                                            height: revealed ? 156 : 176,
                                            cornerRadius: 16
                                        )
                                    }

                                    if !revealed && !hasCardPhoto {
                                        VStack(spacing: 14) {
                                            Text(card.term)
                                                .font(WordwayFonts.displayMetric)
                                                .foregroundColor(WordwayColors.inkPrimary)
                                                .multilineTextAlignment(.center)
                                            WordwayIconButton(
                                                glyph: .speaker,
                                                size: 46,
                                                cornerRadius: 15,
                                                faceColor: WordwayColors.surfaceTonal,
                                                borderColor: WordwayColors.borderTonal,
                                                lipColor: WordwayColors.borderCrisp,
                                                tint: WordwayColors.actionOrangeInk,
                                                isActive: store.isTermSpeaking(card.term),
                                                accessibilityLabelText: "Nghe mẫu"
                                            ) {
                                                speakTerm(card.term)
                                            }
                                        }
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 22)

                                        Text("Chạm thẻ để lật xem nghĩa")
                                            .font(WordwayFonts.bodySmall)
                                            .foregroundColor(WordwayColors.inkTertiary)
                                            .frame(maxWidth: .infinity)
                                    } else {
                                        HStack(alignment: .center, spacing: 10) {
                                            VStack(alignment: .leading, spacing: 3) {
                                                Text(card.term)
                                                    .font(WordwayFonts.headlineLarge)
                                                    .foregroundColor(WordwayColors.inkPrimary)
                                                if revealed, let phonetic = card.phonetic, !phonetic.isEmpty {
                                                    Text(phonetic)
                                                        .font(WordwayFonts.bodyMedium)
                                                        .foregroundColor(WordwayColors.inkTertiary)
                                                }
                                            }
                                            Spacer()
                                            WordwayIconButton(
                                                glyph: .speaker,
                                                size: 44,
                                                cornerRadius: 14,
                                                faceColor: WordwayColors.surfaceTonal,
                                                borderColor: WordwayColors.borderTonal,
                                                lipColor: WordwayColors.borderCrisp,
                                                tint: WordwayColors.actionOrangeInk,
                                                isActive: store.isTermSpeaking(card.term),
                                                accessibilityLabelText: "Nghe mẫu"
                                            ) {
                                                speakTerm(card.term)
                                            }
                                        }

                                        if !revealed {
                                            Text("Chạm thẻ để lật xem nghĩa")
                                                .font(WordwayFonts.bodySmall)
                                                .foregroundColor(WordwayColors.inkTertiary)
                                                .frame(maxWidth: .infinity)
                                        }
                                    }

                                    if revealed {
                                        WordwayDivider()
                                        VStack(alignment: .leading, spacing: 6) {
                                            Text(card.sense ?? "")
                                                .font(WordwayFonts.titleLarge)
                                                .foregroundColor(WordwayColors.inkPrimary)
                                            if let example = card.example {
                                                Text(example.target)
                                                    .font(WordwayFonts.bodyLarge)
                                                    .fontWeight(.medium)
                                                    .foregroundColor(WordwayColors.inkPrimary)
                                                Text(example.native)
                                                    .font(WordwayFonts.bodyMedium)
                                                    .foregroundColor(WordwayColors.inkSecondary)
                                            }
                                        }
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                        .padding(14)
                                        .background(WordwayColors.canvasCream)
                                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                                .stroke(WordwayColors.borderCrisp, lineWidth: 1)
                                        )

                                        if capability == PronunciationCapability.calibratedPamCloud ||
                                            capability == PronunciationCapability.calibratedPamOffline {
                                            let recordLabel: String = {
                                                guard isRecordingPronunciation else { return "Đọc thử phát âm" }
                                                return audioRecorder.normalizedLevel > 0.15 ? "Đang thu..." : "Dừng đọc"
                                            }()
                                            WordwaySecondaryButton(
                                                text: recordLabel,
                                                icon: .mic,
                                                compact: true
                                            ) {
                                                handlePronunciationCapture(cardId: card.id)
                                            }
                                        }

                                        if let bandFb = pamBandFeedback {
                                            PamThreeBandFeedbackCard(
                                                band: bandFb.band,
                                                bandLabelVi: bandFb.bandLabelVi,
                                                phonemesToPractice: bandFb.phonemesToPractice
                                            )
                                        }

                                        if capability == PronunciationCapability.listenAndRepeatOnly {
                                            Text("Nghe mẫu và đọc theo (chấm âm chỉ hỗ trợ Tiếng Anh).")
                                                .font(WordwayFonts.bodySmall)
                                                .foregroundColor(WordwayColors.inkSecondary)
                                        }

                                        if let msg = pronunciationMessage, !msg.isEmpty {
                                            WordwayNoticeBanner(text: msg, actionLabel: "Đóng") {
                                                pronunciationMessage = nil
                                            }
                                        }

                                        Text("Chạm thẻ để lật lại mặt trước")
                                            .font(WordwayFonts.labelNav)
                                            .foregroundColor(WordwayColors.inkTertiary)
                                            .frame(maxWidth: .infinity)
                                    }
                                }
                                .frame(minHeight: 268)
                                .contentShape(RoundedRectangle(cornerRadius: 26, style: .continuous))
                                .onTapGesture {
                                    WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                    withAnimation(.spring(response: 0.28, dampingFraction: 0.84)) {
                                        revealed.toggle()
                                    }
                                }

                                Spacer(minLength: 16)
                            }
                            .frame(minHeight: canvasGeo.size.height)
                            .padding(.horizontal, 16)
                        }
                    }
                    .frame(maxHeight: .infinity)

                    // Pinned bottom toolbar (Quay lại + Lật thẻ) & asymmetric decision buttons (1.0 : 1.65)
                    VStack(spacing: 8) {
                        HStack {
                            WordwayGhostButton(
                                text: "Quay lại",
                                icon: .back,
                                enabled: deckState.canGoBack
                            ) {
                                WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                deckState = deckState.goBack()
                            }

                            Spacer()

                            WordwayGhostButton(
                                text: revealed ? "Mặt trước" : "Lật thẻ",
                                icon: .refresh
                            ) {
                                WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                withAnimation(.spring(response: 0.28, dampingFraction: 0.84)) {
                                    revealed.toggle()
                                }
                            }
                        }

                        ReviewAsymmetricButtonRowLayout(spacing: 12, leftWeight: 1.0, rightWeight: 1.65) {
                            WordwaySecondaryButton(
                                text: "Chưa nhớ",
                                icon: .refresh,
                                compact: true,
                                lipColor: WordwayColors.dangerPrimary,
                                borderColor: WordwayColors.dangerPrimary.opacity(0.65),
                                inkColor: WordwayColors.dangerInk
                            ) {
                                rateCurrentCard(passed: false)
                            }

                            WordwayPrimaryButton(
                                text: "Nhớ rồi",
                                icon: .check,
                                tone: .success,
                                compact: false
                            ) {
                                rateCurrentCard(passed: true)
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 26)
                    .background(WordwayColors.sunlitCream)
                }
            } else {
                ScrollView {
                    VStack(spacing: 14) {
                        HStack {
                            WordwayGhostButton(text: "Ôn tập", icon: .back) {
                                cancelPronunciationCapture()
                                deckState = flushDecisions(deckState)
                                onExitReview()
                            }
                            Spacer()
                            WordwayPillTag(
                                text: "Chuỗi \(store.learnerState.streakCount) ngày",
                                icon: .star,
                                background: WordwayColors.actionGreenSoft,
                                foreground: WordwayColors.pamGoodInk,
                                borderColor: nil
                            )
                        }

                        if lastCompletedCount > 0 {
                            WordwayProgressBar(
                                progress: 1.0,
                                fillColor: WordwayColors.actionGreenPrimary,
                                height: 10
                            )
                        }

                        if store.cardsState.savedCardCount == 0 {
                            WordwayCard(
                                cornerRadius: 26,
                                padding: 24,
                                background: WordwayColors.heroPeachBg,
                                borderColor: WordwayColors.borderTonal,
                                showBottomLip: true,
                                lipColor: WordwayColors.blobPeach
                            ) {
                                VStack(spacing: 12) {
                                    WordwayMascotView(
                                        pose: .book,
                                        height: 116,
                                        animated: true,
                                        showShadow: true,
                                        showSparkles: false
                                    )
                                    Text("Chưa có thẻ để ôn tập")
                                        .font(WordwayFonts.headlineSmall)
                                        .multilineTextAlignment(.center)
                                    Text("Chụp đồ vật hoặc tạo thẻ để bắt đầu ôn tập.")
                                        .font(WordwayFonts.bodyMedium)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                        .multilineTextAlignment(.center)
                                    HStack(spacing: 10) {
                                        WordwayPrimaryButton(
                                            text: "Mở camera",
                                            icon: .camera,
                                            tone: .burntOrange,
                                            compact: true,
                                            action: onOpenCamera
                                        )
                                        WordwaySecondaryButton(
                                            text: "Tạo thẻ",
                                            icon: .plus,
                                            compact: true,
                                            action: onOpenCreateCard
                                        )
                                    }
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else {
                            WordwayCard(
                                cornerRadius: 26,
                                padding: 24,
                                background: WordwayColors.heroMintBg,
                                borderColor: WordwayColors.actionGreenPrimary.opacity(0.30),
                                showBottomLip: true,
                                lipColor: WordwayColors.blobSage
                            ) {
                                VStack(spacing: 12) {
                                    WordwayMascotView(
                                        pose: .celebrate,
                                        height: 122,
                                        animated: true,
                                        showShadow: true,
                                        showSparkles: false
                                    )
                                    Text("Bạn đã ôn xong thẻ hôm nay!")
                                        .font(WordwayFonts.headlineSmall)
                                        .multilineTextAlignment(.center)
                                    Text(
                                        lastCompletedCount > 0
                                            ? "Bạn vừa hoàn thành \(lastCompletedCount) thẻ. Hẹn gặp lại ở lượt ôn tiếp theo."
                                            : "Chưa có thẻ đến hạn. Chụp thêm từ hoặc chơi trò chơi nhé!"
                                    )
                                    .font(WordwayFonts.bodyMedium)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkSecondary)
                                    .multilineTextAlignment(.center)
                                    HStack(spacing: 10) {
                                        WordwayPrimaryButton(
                                            text: "Mở camera",
                                            icon: .camera,
                                            tone: .burntOrange,
                                            compact: true,
                                            action: onOpenCamera
                                        )
                                        WordwaySecondaryButton(
                                            text: "Trò chơi",
                                            icon: .gamepad,
                                            compact: true,
                                            action: onOpenPlay
                                        )
                                    }
                                }
                                .frame(maxWidth: .infinity)
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 12)
                    .padding(.bottom, 88)
                }
            }

            WordwayCelebrationBurst(triggerKey: celebrationNonce)
        }
        .onAppear {
            resolvePhotoCue(for: deckState.currentCard)
            if deckState.currentCard != nil, sessionStartUtcMs == 0 {
                sessionStartUtcMs = store.core.currentUtcMs()
            }
            onFocusedSessionChanged(isFocusedReviewSession)
        }
        .onChange(of: cardStepKey) { _, _ in
            cancelPronunciationCapture()
            revealed = false
            pamBandFeedback = nil
            pronunciationMessage = nil
            resolvePhotoCue(for: deckState.currentCard)
            if deckState.currentCard != nil, sessionStartUtcMs == 0 {
                sessionStartUtcMs = store.core.currentUtcMs()
            }
        }
        .onChange(of: trackRevisionKey) { _, _ in
            let currentTrack = store.cardsState.activeTrackId
            if loadedTrackId != currentTrack {
                deckState = flushDecisions(deckState)
                loadedTrackId = currentTrack
                completedSummary = nil
                consecutiveCorrectStreak = 0
                sessionStartUtcMs = 0
                lastCompletedCount = 0
                deckState = ReviewSessionDeckState(
                    cards: store.core.cards.reviewQueue(limit: nil)
                )
            } else if deckState.decisions.isEmpty && completedSummary == nil {
                deckState = ReviewSessionDeckState(
                    cards: store.core.cards.reviewQueue(limit: nil)
                )
            }
        }
        .onChange(of: isFocusedReviewSession) { _, active in
            onFocusedSessionChanged(active)
        }
        .onChange(of: isCelebrating) { _, celebrating in
            onCelebrationChanged(celebrating)
        }
        .onDisappear {
            cancelPronunciationCapture()
            deckState = flushDecisions(deckState)
            onFocusedSessionChanged(false)
            if completedSummary != nil {
                completedSummary = nil
                onCelebrationChanged(false)
            }
        }
    }
}

private struct PamThreeBandFeedbackCard: View {
    let band: Band
    let bandLabelVi: String
    let phonemesToPractice: [PhonemeAssessment]

    private var activeSegments: Int {
        switch band {
        case .good: return 3
        case .close: return 2
        default: return 1
        }
    }

    private var styling: (bg: Color, ink: Color, glyph: WordwayIconGlyph) {
        switch band {
        case .good:
            return (WordwayColors.pamGoodSoft, WordwayColors.pamGoodInk, .check)
        case .close:
            return (WordwayColors.pamCloseSoft, WordwayColors.pamCloseInk, .check)
        default:
            return (WordwayColors.pamRetrySoft, WordwayColors.pamRetryInk, .refresh)
        }
    }

    var body: some View {
        let style = styling
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                HStack(spacing: 6) {
                    WordwayIcon(glyph: style.glyph, tint: style.ink, size: 16)
                    Text(bandLabelVi)
                        .font(WordwayFonts.titleSmall)
                        .fontWeight(.bold)
                        .foregroundColor(style.ink)
                }

                Spacer()

                HStack(spacing: 5) {
                    ForEach(0..<3, id: \.self) { idx in
                        Capsule()
                            .fill(idx < activeSegments ? style.ink : style.ink.opacity(0.2))
                            .frame(width: 22, height: 8)
                    }
                }
            }

            if phonemesToPractice.isEmpty {
                Text("Các âm chính đều rõ ràng!")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(style.ink)
            } else {
                Text("Âm cần chú ý:")
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkSecondary)

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(Array(phonemesToPractice.enumerated()), id: \.offset) { _, ph in
                            let chipText: String = {
                                if let exp = ph.expected, let heard = ph.heard {
                                    return "/\(exp)/ → /\(heard)/"
                                }
                                if let exp = ph.expected { return "Thiếu /\(exp)/" }
                                if let heard = ph.heard { return "Thừa /\(heard)/" }
                                return "Luyện lại"
                            }()
                            WordwayPillTag(
                                text: chipText,
                                background: WordwayColors.surfaceElevated,
                                foreground: WordwayColors.pamRetryInk,
                                borderColor: WordwayColors.pamRetryInk.opacity(0.35)
                            )
                        }
                    }
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(style.bg)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(style.ink.opacity(0.3), lineWidth: 1.5)
        )
    }
}
