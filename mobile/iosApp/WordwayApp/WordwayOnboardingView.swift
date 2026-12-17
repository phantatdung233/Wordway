import SwiftUI
import WordwayShared

extension IosOnboardingLanguage {
    var domainTargetLanguage: TargetLanguageCode {
        switch self {
        case .en: return .en
        case .ja: return .ja
        case .ko: return .ko
        case .zh: return .zh
        case .fr: return .fr
        }
    }
}

extension IosOnboardingLevel {
    var domainLevel: Level {
        switch self {
        case .a1: return .a1
        case .a2: return .a2
        case .b1: return .b1
        case .b2: return .b2
        case .c1: return .c1
        }
    }
}

extension IosOnboardingPersona {
    var domainPersona: Persona {
        switch self {
        case .buddy: return .buddy
        case .coach: return .coach
        case .traveler: return .traveler
        }
    }
}

extension IosOnboardingDraft {
    var domainTargetLanguage: TargetLanguageCode { targetLanguage.domainTargetLanguage }
    var domainLevel: Level { level.domainLevel }
    var domainPersona: Persona { persona.domainPersona }
}

private enum SpeechBubbleTailPosition {
    case left
    case bottom
}

private struct OnboardingSpeechRequirementStatus {
    let hasInstalledTts: Bool
    let hasInstalledAsr: Bool
    let isDownloadingTts: Bool
    let isDownloadingAsr: Bool
    let recommendedTtsToDownloadId: String?
    let recommendedAsrToDownloadId: String?

    var isSatisfied: Bool { hasInstalledTts && hasInstalledAsr }

    var hasStartedOrInstalled: Bool {
        (hasInstalledTts || isDownloadingTts) && (hasInstalledAsr || isDownloadingAsr)
    }

    var pendingDownloadPackIds: [String] {
        [recommendedTtsToDownloadId, recommendedAsrToDownloadId].compactMap { $0 }
    }

    var missingSummaryVi: String {
        if isSatisfied { return "" }
        if hasStartedOrInstalled {
            return "Đang tải nền gói TTS và ASR. Cần tải xong mới dùng được tính năng."
        }
        if !hasInstalledTts && !hasInstalledAsr {
            return "Gói TTS & ASR sẽ tải nền khi vào app, và cần tải đủ mới dùng được."
        }
        if !hasInstalledTts {
            return isDownloadingTts
                ? "Đang tải nền gói Giọng đọc (TTS)."
                : "Cần tải gói Giọng đọc (TTS) để phát âm."
        }
        return isDownloadingAsr
            ? "Đang tải nền gói Nhận diện giọng nói (ASR)."
            : "Cần tải gói Nhận diện giọng nói (ASR) để dùng micro."
    }

    static func evaluate(
        ttsItems: [ModelPackItemUi],
        asrItems: [ModelPackItemUi]
    ) -> OnboardingSpeechRequirementStatus {
        let actionableTts = ttsItems.filter {
            if case .mirrorUnavailable = onEnum(of: $0.stage) { return false }
            return true
        }
        let actionableAsr = asrItems.filter {
            if case .mirrorUnavailable = onEnum(of: $0.stage) { return false }
            return true
        }

        let hasInstalledTts = actionableTts.isEmpty || actionableTts.contains {
            if case .installed = onEnum(of: $0.stage) { return true }
            return false
        }
        let hasInstalledAsr = actionableAsr.isEmpty || actionableAsr.contains {
            if case .installed = onEnum(of: $0.stage) { return true }
            return false
        }

        let isDownloadingTts = actionableTts.contains {
            switch onEnum(of: $0.stage) {
            case .downloading, .verifying: return true
            default: return false
            }
        }
        let isDownloadingAsr = actionableAsr.contains {
            switch onEnum(of: $0.stage) {
            case .downloading, .verifying: return true
            default: return false
            }
        }

        let recommendedTtsId = (!hasInstalledTts && !isDownloadingTts)
            ? actionableTts.first?.descriptor.id
            : nil
        let recommendedAsrId = (!hasInstalledAsr && !isDownloadingAsr)
            ? actionableAsr.first?.descriptor.id
            : nil

        return OnboardingSpeechRequirementStatus(
            hasInstalledTts: hasInstalledTts,
            hasInstalledAsr: hasInstalledAsr,
            isDownloadingTts: isDownloadingTts,
            isDownloadingAsr: isDownloadingAsr,
            recommendedTtsToDownloadId: recommendedTtsId,
            recommendedAsrToDownloadId: recommendedAsrId
        )
    }
}

/// Duolingo-inspired single-decision first-run onboarding wizard matching Android
/// `OnboardingFlowScreen.kt` 1:1 (6/5 steps, CanvasCream background, PointedSpeechBubble,
/// Apple Speech built-in ready card when native ONNX runtime is not linked, and non-blocking AI setup).
struct WordwayOnboardingView: View {
    var store: WordwayStore
    @Binding var draft: IosOnboardingDraft
    var enableMoments: Bool
    var isAuthOverlayPresented: Bool = false
    var onFinished: () -> Void
    var onOpenPreOnboardingAuth: () -> Void

    @State private var didPlayWelcomeAudio: Bool = false
    @State private var showCloudConsentDialog: Bool = false
    @State private var showProcessingSheet: Bool = false

    init(
        store: WordwayStore,
        draft: Binding<IosOnboardingDraft>,
        enableMoments: Bool = false,
        isAuthOverlayPresented: Bool = false,
        onFinished: @escaping () -> Void,
        onOpenPreOnboardingAuth: @escaping () -> Void = {}
    ) {
        self.store = store
        self._draft = draft
        self.enableMoments = enableMoments
        self.isAuthOverlayPresented = isAuthOverlayPresented
        self.onFinished = onFinished
        self.onOpenPreOnboardingAuth = onOpenPreOnboardingAuth
    }

    private var hapticsEnabled: Bool {
        store.learnerState.learner.hapticsEnabled
    }

    private var isCameraGranted: Bool {
        store.cameraController.availability == .liveReady
    }

    private var isMicAndSpeechGranted: Bool {
        store.audioRecorder.availability == .ready
            && (store.speechRecognizer.authorizationState == .authorized
                || store.speechRecognizer.authorizationState == .unavailable)
    }

    private func goNext() {
        store.playSoundEffect(.tap)
        WordwayHaptics.selection(enabled: hapticsEnabled)
        withAnimation(.easeInOut(duration: 0.22)) {
            draft = draft.advance()
        }
    }

    private func goBack() {
        store.playSoundEffect(.tap)
        WordwayHaptics.selection(enabled: hapticsEnabled)
        withAnimation(.easeInOut(duration: 0.22)) {
            draft = draft.back()
        }
    }

    private func finishOnboarding() {
        store.setBackgroundMusicActive(false)
        let ok = store.completeOnboarding(
            targetLanguage: draft.domainTargetLanguage,
            level: .a1,
            persona: draft.domainPersona,
            dailyGoalMinutes: 10
        )
        guard ok else { return }
        store.playSoundEffect(.lessonFanfare)
        WordwayHaptics.success(enabled: hapticsEnabled)
        onFinished()
    }

    private func openPreOnboardingAuth() {
        store.setBackgroundMusicActive(false)
        store.playSoundEffect(.tap)
        WordwayHaptics.selection(enabled: hapticsEnabled)
        onOpenPreOnboardingAuth()
    }

    private func resolveOnboardingSpeechCategories() -> (tts: [ModelPackItemUi], asr: [ModelPackItemUi]) {
        let onboardingSpeechIds = store.core.modelPacks.onboardingSpeechPackIds(
            targetLanguage: draft.domainTargetLanguage
        )
        let speechItems = store.modelPacksState.speechPackItems
        let byId = Dictionary(uniqueKeysWithValues: speechItems.map { ($0.descriptor.id, $0) })
        let onboardingItems = onboardingSpeechIds.compactMap { byId[$0] }
        let optionalAsrPackId = ModelPackCatalog.shared.optionalOnboardingAsrPackId(
            targetLanguage: draft.domainTargetLanguage
        )
        let optionalAsrItem: ModelPackItemUi? = {
            guard let optId = optionalAsrPackId, !onboardingSpeechIds.contains(optId) else {
                return nil
            }
            return speechItems.first { $0.descriptor.id == optId }
        }()

        let pickedTts = onboardingItems.filter { $0.descriptor.packRole == ModelPackRole.speechTts }
        let ttsItems = pickedTts.isEmpty
            ? speechItems.filter { $0.descriptor.packRole == ModelPackRole.speechTts }
            : pickedTts

        let baseAsr = onboardingItems.filter { $0.descriptor.packRole == ModelPackRole.speechAsr }
        let mergedAsr: [ModelPackItemUi] = {
            if let optionalAsrItem, !baseAsr.contains(where: { $0.descriptor.id == optionalAsrItem.descriptor.id }) {
                return baseAsr + [optionalAsrItem]
            }
            return baseAsr
        }()
        let asrItems = mergedAsr.isEmpty
            ? speechItems.filter { $0.descriptor.packRole == ModelPackRole.speechAsr }
            : mergedAsr
        return (ttsItems, asrItems)
    }

    private func triggerPackDownload(_ packId: String) {
        switch onEnum(of: store.core.modelPacks.downloadPack(packId: packId, allowCellularOverride: nil)) {
        case .started, .alreadyInstalled, .alreadyDownloading, .promptRequired:
            break
        case .failed(let failed):
            store.lastErrorMessage = failed.messageVi
        }
    }

    var body: some View {
        let isCloudActive = store.endpointConfig.isCloudEnabled
            && store.learnerState.processingMode == ProcessingMode.cloud

        ZStack {
            WordwayColors.canvasCream.ignoresSafeArea()

            VStack(spacing: 0) {
                if draft.step != .welcome {
                    HStack(spacing: 12) {
                        if draft.canGoBack {
                            WordwayIconButton(
                                glyph: .back,
                                size: 44,
                                cornerRadius: 14,
                                accessibilityLabelText: "Quay lại bước trước",
                                action: goBack
                            )
                        } else {
                            Spacer().frame(width: 44, height: 44)
                        }

                        WordwayProgressBar(
                            progress: draft.progressFraction,
                            fillColor: WordwayColors.actionGreenPrimary,
                            height: 14
                        )

                        Text("\(draft.step.stepNumber)/\(draft.totalSteps)")
                            .font(WordwayFonts.labelChip)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                            .frame(minWidth: 34, alignment: .trailing)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                } else {
                    Spacer().frame(height: 20)
                }

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        switch draft.step {
                        case .welcome:
                            welcomeStepContent()
                        case .language:
                            languageStepContent()
                        case .persona:
                            personaStepContent()
                        case .permissions:
                            permissionsStepContent()
                        case .aiSetup:
                            aiSetupStepContent(isCloudActive: isCloudActive)
                        case .accountChoice:
                            accountChoiceStepContent()
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 8)
                    .padding(.bottom, 16)
                }

                bottomActionFooter()
            }

            if showProcessingSheet {
                WordwayBottomSheetOverlay(
                    title: "Chọn chế độ AI",
                    badgeIcon: .sparkle,
                    headerTint: WordwayColors.heroPeachBg,
                    onDismiss: { showProcessingSheet = false }
                ) {
                    VStack(spacing: 10) {
                        OnboardingProcessingOptionRow(
                            title: "AI ngoại tuyến (Local)",
                            subtitle: "Chạy trực tiếp trên máy, không cần mạng",
                            selected: !isCloudActive,
                            enabled: true
                        ) {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            switch onEnum(of: store.core.learner.setProcessingMode(mode: ProcessingMode.offline)) {
                            case .succeeded:
                                break
                            case .failed(let failed):
                                store.lastErrorMessage = failed.messageVi
                            }
                            if store.learnerState.isCloudConsentActive {
                                Task {
                                    _ = try? await store.core.learner.withdrawCloudConsent(
                                        policyVersion: WordwayCore.companion.DEFAULT_CONSENT_POLICY_VERSION
                                    )
                                }
                            }
                            showProcessingSheet = false
                        }

                        OnboardingProcessingOptionRow(
                            title: "AI đám mây (Cloud)",
                            subtitle: store.endpointConfig.isCloudEnabled
                                ? "Phản hồi nhanh khi có mạng, không cần tải AI nặng"
                                : "Chưa cấu hình máy chủ đám mây trên bản dựng này",
                            selected: isCloudActive,
                            enabled: store.endpointConfig.isCloudEnabled
                        ) {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            showProcessingSheet = false
                            if store.learnerState.isCloudConsentActive {
                                switch onEnum(of: store.core.learner.setProcessingMode(mode: ProcessingMode.cloud)) {
                                case .succeeded:
                                    break
                                case .failed(let failed):
                                    store.lastErrorMessage = failed.messageVi
                                }
                            } else {
                                showCloudConsentDialog = true
                            }
                        }
                    }
                } footerContent: {
                    EmptyView()
                }
            }

            if showCloudConsentDialog {
                WordwayCloudConsentDialog(
                    onConfirm: {
                        store.confirmCloudProcessingConsent()
                        showCloudConsentDialog = false
                    },
                    onDismiss: { showCloudConsentDialog = false }
                )
            }

            if let prompt = store.modelPacksState.activePrompt {
                WordwayPackPromptDialog(
                    prompt: prompt,
                    onAllowCellularAndRetry: {
                        _ = store.core.modelPacks.resolvePrompt(
                            choice: PackPromptChoice.allowCellularAndRetry
                        )
                    },
                    onDismiss: {
                        _ = store.core.modelPacks.resolvePrompt(choice: PackPromptChoice.dismiss)
                    }
                )
            }
        }
        .onAppear {
            store.cameraController.refreshAvailability()
            store.audioRecorder.refreshAvailability()
            store.speechRecognizer.refreshAvailability()
            if !didPlayWelcomeAudio {
                didPlayWelcomeAudio = true
                store.playSoundEffect(.onboardingWelcome)
            }
            if !isAuthOverlayPresented {
                store.setBackgroundMusicActive(true)
            }
        }
        .onChange(of: isAuthOverlayPresented) { _, presented in
            store.setBackgroundMusicActive(!presented)
        }
        .onDisappear {
            store.setBackgroundMusicActive(false)
        }
    }

    // MARK: - Step 1: Welcome

    @ViewBuilder
    private func welcomeStepContent() -> some View {
        VStack(spacing: 20) {
            WordwayWordmark(fontSize: 30, showRays: false, showOrangeEmblem: true)
            Spacer().frame(height: 6)
            PointedSpeechBubble(
                text: "Chào bạn! Mình là Bé Cam. Học ngoại ngữ ngay từ đồ vật quanh bạn nhé!",
                tailPosition: .bottom
            )
            WordwayMascotView(
                pose: .celebrate,
                height: 184,
                animated: true,
                showShadow: true,
                showSparkles: false
            )
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 36)
        .padding(.bottom, 16)
    }

    // MARK: - Step 2: Target Language

    @ViewBuilder
    private func languageStepContent() -> some View {
        mascotSpeechHeader(
            pose: .explore,
            message: "Bạn muốn học ngôn ngữ nào cùng Bé Cam?"
        )

        Text("Dành cho người nói Tiếng Việt")
            .font(WordwayFonts.labelChip)
            .foregroundColor(WordwayColors.inkSecondary)

        VStack(spacing: 10) {
            ForEach(IosOnboardingLanguage.supportedV1Languages) { item in
                let selected = draft.targetLanguage == item
                OnboardingSelectableTile(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingLanguage(item)
                } content: {
                    WordwayLanguageFlagIcon(onboardingLanguage: item, width: 34, height: 24)
                    Text(item.titleVi)
                        .font(WordwayFonts.titleMedium.weight(.bold))
                        .foregroundColor(WordwayColors.inkPrimary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if selected {
                        WordwayIcon(glyph: .check, tint: WordwayColors.actionOrangePrimary, size: 20)
                    }
                }
            }
        }
    }

    // MARK: - Step 3: Tutor Persona

    @ViewBuilder
    private func personaStepContent() -> some View {
        mascotSpeechHeader(
            pose: .friends,
            message: "Bạn thích gia sư Bé Cam trò chuyện theo phong cách nào?"
        )

        VStack(spacing: 10) {
            ForEach(IosOnboardingPersona.allCases) { item in
                let persona = item.domainPersona
                let selected = draft.persona == item
                let glyph: WordwayIconGlyph = {
                    switch item {
                    case .buddy: return .heart
                    case .coach: return .library
                    case .traveler: return .flag
                    }
                }()

                OnboardingSelectableTile(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingPersona(item)
                } content: {
                    ZStack {
                        Circle()
                            .fill(selected ? WordwayColors.actionOrangePrimary : WordwayColors.surfaceTonal)
                            .frame(width: 44, height: 44)
                        WordwayIcon(
                            glyph: glyph,
                            tint: selected ? WordwayColors.inkOnDark : WordwayColors.actionOrangeInk,
                            size: 20
                        )
                    }
                    VStack(alignment: .leading, spacing: 3) {
                        Text(persona.displayNameVi)
                            .font(WordwayFonts.titleMedium)
                            .foregroundColor(selected ? WordwayColors.actionOrangePrimary : WordwayColors.inkPrimary)
                        Text(persona.descriptionVi)
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if selected {
                        WordwayIcon(glyph: .check, tint: WordwayColors.actionOrangePrimary, size: 18)
                    }
                }
            }
        }
    }

    // MARK: - Step 4: Permissions

    @ViewBuilder
    private func permissionsStepContent() -> some View {
        mascotSpeechHeader(
            pose: .camera,
            message: "Cho phép Camera và Micro để Bé Cam nhìn và nghe cùng bạn nhé!"
        )

        WordwayCard(
            cornerRadius: 20,
            padding: 16,
            background: WordwayColors.surfaceElevated,
            borderColor: WordwayColors.borderCrisp,
            showBottomLip: false
        ) {
            HStack(spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .fill(WordwayColors.heroPeachBg)
                        .frame(width: 44, height: 44)
                    WordwayIcon(glyph: .camera, tint: WordwayColors.actionOrangePrimary, size: 22)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Camera để học từ vật thật")
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text("Chụp đồ vật quanh bạn ngay trên máy.")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            OnboardingPermissionActionButton(
                granted: isCameraGranted,
                grantLabel: store.cameraController.availability == .permissionDenied
                    ? "Đã từ chối — mở Cài đặt sau"
                    : "Cấp quyền Camera",
                grantedLabel: "Đã cấp quyền Camera",
                icon: .camera
            ) {
                store.playSoundEffect(.tap)
                WordwayHaptics.selection(enabled: hapticsEnabled)
                store.cameraController.requestPermission()
            }

            WordwayDivider()

            HStack(spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .fill(WordwayColors.heroMintBg)
                        .frame(width: 44, height: 44)
                    WordwayIcon(glyph: .mic, tint: WordwayColors.actionGreenPrimary, size: 22)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Micro để hỏi & luyện phát âm")
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text("Hỏi bằng giọng nói và luyện phát âm.")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            OnboardingPermissionActionButton(
                granted: isMicAndSpeechGranted,
                grantLabel: "Cấp quyền Micro",
                grantedLabel: "Đã cấp quyền Micro",
                icon: .mic
            ) {
                store.playSoundEffect(.tap)
                WordwayHaptics.selection(enabled: hapticsEnabled)
                store.audioRecorder.requestPermission { _ in
                    store.speechRecognizer.requestAuthorization()
                }
            }
        }

        HStack {
            Spacer()
            WordwayGhostButton(text: "Để sau", action: goNext)
            Spacer()
        }
    }

    // MARK: - Step 5: AI Setup

    @ViewBuilder
    private func aiSetupStepContent(isCloudActive: Bool) -> some View {
        let recommendedId = store.learnerState.recommendedOfflinePackId
        let allCoreItems = store.modelPacksState.visibleV1Items
        let orderedCoreItems = allCoreItems.filter { $0.descriptor.id == recommendedId }
            + allCoreItems.filter { $0.descriptor.id != recommendedId }
        let processingLabel = isCloudActive ? "AI đám mây (Cloud)" : "AI ngoại tuyến (Local)"

        mascotSpeechHeader(
            pose: .celebrate,
            message: "Chọn chế độ AI và tải gói cần dùng. Tải xong mới dùng được tính năng."
        )

        Button {
            store.playSoundEffect(.tap)
            WordwayHaptics.selection(enabled: hapticsEnabled)
            showProcessingSheet = true
        } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Chế độ xử lý AI")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkSecondary)
                    HStack(spacing: 8) {
                        Circle()
                            .fill(isCloudActive ? WordwayColors.brandTangerine : WordwayColors.actionGreenPrimary)
                            .frame(width: 8, height: 8)
                        Text(processingLabel)
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkPrimary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                WordwayIcon(glyph: .chevronDown, tint: WordwayColors.inkSecondary, size: 18)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(WordwayColors.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
            )
        }
        .buttonStyle(.plain)

        if !orderedCoreItems.isEmpty {
            OnboardingPackCategoryCard(
                title: "Trợ lý AI",
                badgeText: isCloudActive ? "Tùy chọn" : "Trên máy",
                badgeBg: isCloudActive ? WordwayColors.surfaceTonal : WordwayColors.actionGreenSoft,
                badgeInk: isCloudActive ? WordwayColors.inkSecondary : WordwayColors.pamGoodInk,
                items: orderedCoreItems,
                recommendedIds: Set([recommendedId]),
                recommendedLabel: "Khuyên dùng cho máy này",
                onDownload: triggerPackDownload,
                onPause: { packId in _ = store.core.modelPacks.pauseDownload(packId: packId) }
            )
        }

        if IosNeuralTtsBridgeAdapter.isNativeOnnxRuntimeLinked {
            let (recommendedTtsItems, recommendedAsrItems) = resolveOnboardingSpeechCategories()
            let speechItems = store.modelPacksState.speechPackItems
            let ttsPriorityIds = Set(recommendedTtsItems.map { $0.descriptor.id })
            let allTtsItems = recommendedTtsItems + speechItems.filter {
                $0.descriptor.packRole == ModelPackRole.speechTts && !ttsPriorityIds.contains($0.descriptor.id)
            }
            let asrPriorityIds = Set(recommendedAsrItems.map { $0.descriptor.id })
            let allAsrItems = recommendedAsrItems + speechItems.filter {
                $0.descriptor.packRole == ModelPackRole.speechAsr && !asrPriorityIds.contains($0.descriptor.id)
            }

            if !allTtsItems.isEmpty || !allAsrItems.isEmpty {
                Text("Giọng nói ngoại tuyến")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(WordwayColors.inkSecondary)
            }

            if !allTtsItems.isEmpty {
                let isInstalled = allTtsItems.contains {
                    if case .installed = onEnum(of: $0.stage) { return true }
                    return false
                }
                let isDownloading = allTtsItems.contains {
                    switch onEnum(of: $0.stage) {
                    case .downloading, .verifying: return true
                    default: return false
                    }
                }
                OnboardingPackCategoryCard(
                    title: "Giọng đọc (TTS)",
                    badgeText: isInstalled ? "Đã cài" : (isDownloading ? "Đang tải" : "Bắt buộc"),
                    badgeBg: isInstalled ? WordwayColors.actionGreenSoft : (isDownloading ? WordwayColors.heroPeachBg : WordwayColors.surfaceWarmActive),
                    badgeInk: isInstalled ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk,
                    items: allTtsItems,
                    recommendedIds: ttsPriorityIds,
                    recommendedLabel: allTtsItems.count > 1 ? "Khuyên dùng" : nil,
                    onDownload: triggerPackDownload,
                    onPause: { packId in _ = store.core.modelPacks.pauseDownload(packId: packId) }
                )
            }

            if !allAsrItems.isEmpty {
                let isInstalled = allAsrItems.contains {
                    if case .installed = onEnum(of: $0.stage) { return true }
                    return false
                }
                let isDownloading = allAsrItems.contains {
                    switch onEnum(of: $0.stage) {
                    case .downloading, .verifying: return true
                    default: return false
                    }
                }
                OnboardingPackCategoryCard(
                    title: "Nhận diện giọng nói (ASR)",
                    badgeText: isInstalled ? "Đã cài" : (isDownloading ? "Đang tải" : "Bắt buộc"),
                    badgeBg: isInstalled ? WordwayColors.actionGreenSoft : (isDownloading ? WordwayColors.heroPeachBg : WordwayColors.surfaceWarmActive),
                    badgeInk: isInstalled ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk,
                    items: allAsrItems,
                    recommendedIds: Set(recommendedAsrItems.prefix(1).map { $0.descriptor.id }),
                    recommendedLabel: "Khuyên dùng",
                    onDownload: triggerPackDownload,
                    onPause: { packId in _ = store.core.modelPacks.pauseDownload(packId: packId) }
                )
            }
        } else {
            WordwayCard(
                cornerRadius: 20,
                padding: 16,
                background: WordwayColors.surfaceElevated,
                borderColor: WordwayColors.borderCrisp,
                showBottomLip: false
            ) {
                HStack(spacing: 10) {
                    Text("Giọng nói ngoại tuyến")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    WordwayPillTag(
                        text: "Sẵn sàng",
                        icon: .check,
                        background: WordwayColors.actionGreenSoft,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: nil
                    )
                }
                Text("iPhone sử dụng giọng đọc và nhận dạng Apple tích hợp sẵn, không cần tải thêm.")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            }
        }
    }

    // MARK: - Step 6: Account Choice

    @ViewBuilder
    private func accountChoiceStepContent() -> some View {
        VStack(spacing: 12) {
            WordwayMascotView(
                pose: .celebrate,
                height: 160,
                animated: true,
                showShadow: true,
                showSparkles: false
            )
            Text("Mọi thứ đã sẵn sàng!")
                .font(WordwayFonts.headlineLarge)
                .foregroundColor(WordwayColors.inkPrimary)
                .multilineTextAlignment(.center)
            Text("Học ngay trên máy hoặc kết nối Moments cùng bạn bè.")
                .font(WordwayFonts.bodyMedium)
                .foregroundColor(WordwayColors.inkSecondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 8)

        WordwayCard(
            cornerRadius: 20,
            padding: 16,
            background: WordwayColors.surfaceElevated,
            borderColor: WordwayColors.borderCrisp,
            showBottomLip: false
        ) {
            OnboardingFinishHighlightRow(
                icon: .camera,
                iconTint: WordwayColors.actionGreenPrimary,
                iconBg: WordwayColors.heroMintBg,
                title: "Học ngoại tuyến ngay trên máy",
                subtitle: "Chụp ảnh, tạo thẻ và ôn tập không cần tài khoản."
            )
            WordwayDivider()
            OnboardingFinishHighlightRow(
                icon: .heart,
                iconTint: WordwayColors.actionOrangePrimary,
                iconBg: WordwayColors.heroPeachBg,
                title: "Kết nối Moments với bạn bè",
                subtitle: "Chia sẻ thẻ mới, tạo vòng bạn thân và giữ lửa cùng nhau."
            )
        }
    }

    // MARK: - Shared Onboarding Building Blocks

    @ViewBuilder
    private func mascotSpeechHeader(pose: WordwayMascotPose, message: String) -> some View {
        HStack(alignment: .center, spacing: 10) {
            WordwayMascotView(pose: pose, height: 92, animated: true, showShadow: false)
            PointedSpeechBubble(text: message, tailPosition: .left)
                .frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private func bottomActionFooter() -> some View {
        if draft.step == .accountChoice {
            VStack(spacing: 10) {
                WordwayPrimaryButton(
                    text: "Chạy ngoại tuyến ngay",
                    icon: .camera,
                    tone: .success,
                    action: finishOnboarding
                )
                if enableMoments {
                    WordwaySecondaryButton(
                        text: "Đăng nhập hoặc tạo Moments",
                        icon: .heart,
                        action: openPreOnboardingAuth
                    )
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 14)
            .background(WordwayColors.canvasCream)
        } else {
            let speechGate: OnboardingSpeechRequirementStatus? = {
                guard draft.step == .aiSetup, IosNeuralTtsBridgeAdapter.isNativeOnnxRuntimeLinked else {
                    return nil
                }
                let (ttsItems, asrItems) = resolveOnboardingSpeechCategories()
                return OnboardingSpeechRequirementStatus.evaluate(ttsItems: ttsItems, asrItems: asrItems)
            }()
            let pendingSpeechIds = speechGate?.pendingDownloadPackIds ?? []
            let needsSpeechDownloadStart = !pendingSpeechIds.isEmpty

            let primaryText: String = {
                if needsSpeechDownloadStart {
                    return draft.isFinalStep ? "Tải nền & Vào học" : "Tải nền & Tiếp tục"
                }
                if draft.step == .welcome { return "Bắt đầu" }
                if draft.step == .aiSetup {
                    return draft.isFinalStep ? "Bắt đầu học ngay" : "Tiếp tục"
                }
                return "Tiếp tục"
            }()

            let primaryIcon: WordwayIconGlyph = {
                if needsSpeechDownloadStart { return .download }
                if draft.isFinalStep { return .check }
                return .forward
            }()

            let primaryTone: WordwayButtonTone = {
                if needsSpeechDownloadStart { return .tangerine }
                if draft.isFinalStep { return .success }
                if draft.step == .welcome { return .tangerine }
                return .burntOrange
            }()

            let advanceAfterAiStep: () -> Void = {
                if draft.isFinalStep {
                    finishOnboarding()
                } else {
                    goNext()
                }
            }

            VStack(spacing: 6) {
                if let speechGate, !speechGate.isSatisfied {
                    Text(speechGate.missingSummaryVi)
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)
                }

                WordwayPrimaryButton(
                    text: primaryText,
                    icon: primaryIcon,
                    tone: primaryTone,
                    enabled: draft.canAdvance
                ) {
                    if needsSpeechDownloadStart {
                        store.playSoundEffect(.tap)
                        WordwayHaptics.selection(enabled: hapticsEnabled)
                        var waitingForPromptOrError = false
                        for packId in pendingSpeechIds {
                            switch onEnum(of: store.core.modelPacks.downloadPack(packId: packId, allowCellularOverride: nil)) {
                            case .failed(let failed):
                                waitingForPromptOrError = true
                                store.lastErrorMessage = failed.messageVi
                            case .promptRequired:
                                waitingForPromptOrError = true
                            case .started, .alreadyInstalled, .alreadyDownloading:
                                break
                            }
                            if waitingForPromptOrError { break }
                        }
                        if !waitingForPromptOrError {
                            advanceAfterAiStep()
                        }
                    } else if draft.isFinalStep {
                        finishOnboarding()
                    } else {
                        goNext()
                    }
                }

                if draft.step == .aiSetup,
                   let speechGate,
                   !speechGate.isSatisfied,
                   needsSpeechDownloadStart {
                    WordwayGhostButton(text: "Tải sau trong Cài đặt") {
                        store.playSoundEffect(.tap)
                        WordwayHaptics.selection(enabled: hapticsEnabled)
                        advanceAfterAiStep()
                    }
                }

                if draft.step == .welcome && enableMoments {
                    WordwayGhostButton(text: "Đã có tài khoản? Đăng nhập", action: openPreOnboardingAuth)
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 14)
            .background(WordwayColors.canvasCream)
        }
    }
}

/// Shared 40x40 rounded-12 tactile action icon button used by Onboarding and Settings ModelPack cards.
struct PackActionIconButton: View {
    let glyph: WordwayIconGlyph
    let tint: Color
    let background: Color
    let border: Color
    let accessibilityLabelText: String
    let action: () -> Void

    var body: some View {
        Button {
            WordwayHaptics.selection()
            action()
        } label: {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(background)
                    .frame(width: 40, height: 40)
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .stroke(border, lineWidth: 1.4)
                    )
                WordwayIcon(glyph: glyph, tint: tint, size: 18)
            }
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibilityLabelText)
    }
}

private struct PointedSpeechBubble: View {
    let text: String
    let tailPosition: SpeechBubbleTailPosition

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        if tailPosition == .bottom {
            VStack(spacing: 0) {
                Text(text)
                    .font(WordwayFonts.titleMedium)
                    .foregroundColor(WordwayColors.inkPrimary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 14)
                    .background(WordwayColors.surfaceElevated)
                    .clipShape(shape)
                    .overlay(shape.stroke(WordwayColors.borderCrisp, lineWidth: 1.8))

                Canvas { ctx, size in
                    var triangle = Path()
                    triangle.move(to: .zero)
                    triangle.addLine(to: CGPoint(x: size.width * 0.5, y: size.height))
                    triangle.addLine(to: CGPoint(x: size.width, y: 0))
                    triangle.closeSubpath()
                    ctx.fill(triangle, with: .color(WordwayColors.surfaceElevated))

                    var edges = Path()
                    edges.move(to: .zero)
                    edges.addLine(to: CGPoint(x: size.width * 0.5, y: size.height))
                    edges.addLine(to: CGPoint(x: size.width, y: 0))
                    ctx.stroke(
                        edges,
                        with: .color(WordwayColors.borderCrisp),
                        style: StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round)
                    )
                }
                .frame(width: 22, height: 10)
                .offset(y: -2)
            }
        } else {
            HStack(spacing: 0) {
                Canvas { ctx, size in
                    var triangle = Path()
                    triangle.move(to: CGPoint(x: size.width, y: 0))
                    triangle.addLine(to: CGPoint(x: 0, y: size.height * 0.5))
                    triangle.addLine(to: CGPoint(x: size.width, y: size.height))
                    triangle.closeSubpath()
                    ctx.fill(triangle, with: .color(WordwayColors.surfaceElevated))

                    var edges = Path()
                    edges.move(to: CGPoint(x: size.width, y: 0))
                    edges.addLine(to: CGPoint(x: 0, y: size.height * 0.5))
                    edges.addLine(to: CGPoint(x: size.width, y: size.height))
                    ctx.stroke(
                        edges,
                        with: .color(WordwayColors.borderCrisp),
                        style: StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round)
                    )
                }
                .frame(width: 10, height: 18)
                .offset(x: 2)
                .zIndex(1)

                Text(text)
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .background(WordwayColors.surfaceElevated)
                    .clipShape(shape)
                    .overlay(shape.stroke(WordwayColors.borderCrisp, lineWidth: 1.8))
            }
        }
    }
}

private struct OnboardingSelectableTileStyle: ButtonStyle {
    let selected: Bool

    func makeBody(configuration: Configuration) -> some View {
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        let faceColor = selected ? WordwayColors.heroPeachBg : WordwayColors.surfaceElevated
        let borderColor = selected ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp
        let lipColor = selected ? WordwayColors.brandTangerineLip : WordwayColors.lipNeutral

        ZStack(alignment: .top) {
            shape
                .fill(lipColor)
                .padding(.top, 3.5)
            configuration.label
                .padding(.horizontal, 14)
                .padding(.vertical, 14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(faceColor)
                .clipShape(shape)
                .overlay(shape.stroke(borderColor, lineWidth: selected ? 2.0 : 1.5))
                .offset(y: configuration.isPressed ? 2.0 : 0)
                .padding(.bottom, 3.5)
                .animation(.spring(response: 0.22, dampingFraction: 0.60), value: configuration.isPressed)
        }
    }
}

private struct OnboardingSelectableTile<Content: View>: View {
    let selected: Bool
    let action: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                content()
            }
        }
        .buttonStyle(OnboardingSelectableTileStyle(selected: selected))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct OnboardingPermissionActionButton: View {
    let granted: Bool
    let grantLabel: String
    let grantedLabel: String
    let icon: WordwayIconGlyph
    let action: () -> Void

    var body: some View {
        if granted {
            HStack(spacing: 8) {
                WordwayIcon(
                    glyph: .check,
                    tint: WordwayColors.pamGoodInk,
                    size: 16,
                    strokeWidth: 2.6
                )
                Text(grantedLabel)
                    .font(WordwayFonts.labelButton)
                    .foregroundColor(WordwayColors.pamGoodInk)
            }
            .frame(maxWidth: .infinity, minHeight: 46)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(WordwayColors.heroMintBg)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(WordwayColors.actionGreenPrimary, lineWidth: 1.5)
            )
        } else {
            WordwaySecondaryButton(
                text: grantLabel,
                icon: icon,
                compact: true,
                action: action
            )
        }
    }
}

private struct OnboardingFinishHighlightRow: View {
    let icon: WordwayIconGlyph
    let iconTint: Color
    let iconBg: Color
    let title: String
    let subtitle: String

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(iconBg)
                    .frame(width: 40, height: 40)
                WordwayIcon(glyph: icon, tint: iconTint, size: 20)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)
                Text(subtitle)
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

private struct OnboardingProcessingOptionRow: View {
    let title: String
    let subtitle: String
    let selected: Bool
    let enabled: Bool
    let action: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        let bg: Color = {
            if selected { return WordwayColors.heroMintBg }
            if !enabled { return WordwayColors.surfaceMuted }
            return WordwayColors.canvasCream
        }()
        let border = selected ? WordwayColors.actionGreenPrimary : WordwayColors.borderCrisp
        let titleColor: Color = {
            if !enabled { return WordwayColors.inkTertiary }
            if selected { return WordwayColors.pamGoodInk }
            return WordwayColors.inkPrimary
        }()

        Button(action: action) {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(titleColor)
                    Text(subtitle)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(enabled ? WordwayColors.inkSecondary : WordwayColors.inkTertiary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                if selected {
                    ZStack {
                        Circle()
                            .fill(WordwayColors.actionGreenPrimary)
                            .frame(width: 26, height: 26)
                        WordwayIcon(glyph: .check, tint: .white, size: 15)
                    }
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .background(bg)
            .clipShape(shape)
            .overlay(shape.stroke(border, lineWidth: selected ? 1.8 : 1.2))
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
    }
}

private struct OnboardingPackCategoryCard: View {
    let title: String
    let badgeText: String
    let badgeBg: Color
    let badgeInk: Color
    let items: [ModelPackItemUi]
    let recommendedIds: Set<String>
    let recommendedLabel: String?
    let onDownload: (String) -> Void
    let onPause: (String) -> Void

    var body: some View {
        WordwayCard(
            cornerRadius: 20,
            padding: 16,
            background: WordwayColors.surfaceElevated,
            borderColor: WordwayColors.borderCrisp,
            showBottomLip: false
        ) {
            HStack {
                Text(title)
                    .font(WordwayFonts.titleMedium)
                    .foregroundColor(WordwayColors.inkPrimary)
                Spacer()
                WordwayPillTag(
                    text: badgeText,
                    icon: badgeText == "Đã cài" ? .check : nil,
                    background: badgeBg,
                    foreground: badgeInk,
                    borderColor: nil
                )
            }

            ForEach(items, id: \.descriptor.id) { packItem in
                WordwayDivider()
                OnboardingCompactPackRow(
                    item: packItem,
                    recommendedTag: recommendedIds.contains(packItem.descriptor.id) ? recommendedLabel : nil,
                    onDownload: { onDownload(packItem.descriptor.id) },
                    onPause: { onPause(packItem.descriptor.id) }
                )
            }
        }
    }
}

private struct OnboardingCompactPackRow: View {
    let item: ModelPackItemUi
    let recommendedTag: String?
    let onDownload: () -> Void
    let onPause: () -> Void

    var body: some View {
        let desc = item.descriptor
        let sizeLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: desc.sizeBytes)
        let title = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: desc.id)
        let cleanTag = recommendedTag?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let metaLine = cleanTag.isEmpty ? sizeLabel : "\(sizeLabel) — \(cleanTag)"

        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .lineLimit(1)
                    Text(metaLine)
                        .font(WordwayFonts.labelNav)
                        .monospacedDigit()
                        .foregroundColor(cleanTag.isEmpty ? WordwayColors.inkSecondary : WordwayColors.pamGoodInk)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                switch onEnum(of: item.stage) {
                case .installed:
                    ZStack {
                        Circle()
                            .fill(WordwayColors.actionGreenSoft)
                            .frame(width: 34, height: 34)
                        WordwayIcon(glyph: .check, tint: WordwayColors.pamGoodInk, size: 16)
                    }
                    .accessibilityLabel("Đã cài")
                case .downloading, .verifying:
                    PackActionIconButton(
                        glyph: .pause,
                        tint: WordwayColors.inkPrimary,
                        background: WordwayColors.surfaceTonal,
                        border: WordwayColors.borderTonal,
                        accessibilityLabelText: "Tạm dừng tải",
                        action: onPause
                    )
                case .paused:
                    PackActionIconButton(
                        glyph: .download,
                        tint: WordwayColors.actionOrangePrimary,
                        background: WordwayColors.heroPeachBg,
                        border: WordwayColors.actionOrangePrimary,
                        accessibilityLabelText: "Tiếp tục tải",
                        action: onDownload
                    )
                case .notDownloaded:
                    PackActionIconButton(
                        glyph: .download,
                        tint: WordwayColors.actionOrangePrimary,
                        background: WordwayColors.heroPeachBg,
                        border: WordwayColors.actionOrangePrimary,
                        accessibilityLabelText: "Tải về",
                        action: onDownload
                    )
                case .failed:
                    PackActionIconButton(
                        glyph: .refresh,
                        tint: WordwayColors.dangerInk,
                        background: WordwayColors.dangerSoft,
                        border: WordwayColors.dangerInk,
                        accessibilityLabelText: "Thử tải lại",
                        action: onDownload
                    )
                case .mirrorUnavailable:
                    ZStack {
                        Circle()
                            .fill(WordwayColors.surfaceMuted)
                            .frame(width: 34, height: 34)
                        WordwayIcon(glyph: .close, tint: WordwayColors.inkTertiary, size: 14)
                    }
                    .accessibilityLabel("Chưa có")
                }
            }

            switch onEnum(of: item.stage) {
            case .downloading(let dl):
                let statusTail = WordwayUiTextFormatters.shared.formatPackDownloadStatusVi(
                    statusDetailVi: dl.statusDetailVi ?? item.statusDetailVi,
                    speedBytesPerSec: dl.speedBytesPerSec,
                    etaSeconds: dl.etaSeconds
                )
                WordwayProgressBar(
                    progress: min(1.0, max(0.0, Double(item.progressFraction))),
                    fillColor: WordwayColors.brandTangerine
                )
                Text("\(item.percent)% (\(statusTail))")
                    .font(WordwayFonts.labelNav)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.actionOrangeInk)
            case .verifying(let verifying):
                let verifyLine = WordwayUiTextFormatters.shared.formatPackVerifyStatusVi(
                    statusDetailVi: verifying.statusDetailVi ?? item.statusDetailVi
                )
                WordwayProgressBar(progress: 1.0, fillColor: WordwayColors.actionGreenPrimary)
                Text(verifyLine)
                    .font(WordwayFonts.labelNav)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.pamGoodInk)
            case .paused:
                if item.downloadedBytes > 0 && item.totalBytes > 0 {
                    WordwayProgressBar(
                        progress: min(1.0, max(0.0, Double(item.progressFraction))),
                        fillColor: WordwayColors.brandTangerine
                    )
                    Text("Tạm dừng \(item.percent)%")
                        .font(WordwayFonts.labelNav)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }
            case .failed(let failed):
                Text(item.errorMessageVi ?? failed.messageVi)
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.dangerInk)
            case .installed, .notDownloaded, .mirrorUnavailable:
                EmptyView()
            }
        }
        .padding(.vertical, 2)
    }
}
