import SwiftUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

private enum SettingsPickerKind: Identifiable {
    case language
    case persona
    case processing

    var id: Self { self }
}

private func ttsEngineDisplayLabelVi(_ engineId: String?) -> String? {
    guard let engineId else { return nil }
    if engineId == ModelPackCatalog.shared.SPEECH_TTS_SUPERTONIC3_PACK_ID {
        return "Giọng ngoại tuyến"
    }
    if engineId == CompositeNeuralTextToSpeechPort.companion.ENGINE_SYSTEM_TTS {
        return "Apple Speech (hệ thống)"
    }
    return WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: engineId)
}

/// Settings & Offline ModelPack manager matching Android `PacksAndSettingsScreen.kt` 1:1
/// with Apple Speech built-in readiness card when native ONNX runtime is not linked.
struct PacksSettingsTabView: View {
    var store: WordwayStore
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @State private var activePicker: SettingsPickerKind? = nil
    @State private var showCloudConsentDialog: Bool = false
    @State private var showOssLicensesSheet: Bool = false
    @State private var showRawOssNotice: Bool = false
    @State private var showDiagnostics: Bool = false

    private var supportedLanguages: [TargetLanguageCode] {
        WordwayDisplayLabels.shared.supportedV1TargetLanguages
    }

    private let supportedPersonas: [Persona] = [.buddy, .coach, .traveler]

    private var ossNoticeText: String {
        if let url = Bundle.main.url(forResource: "THIRD_PARTY_NOTICE", withExtension: "txt"),
           let text = try? String(contentsOf: url, encoding: .utf8) {
            return text
        }
        return "Wordway sử dụng Gemma 4 (Apache 2.0), Google AI Edge LiteRT-LM (Apache 2.0), Kotlin Multiplatform, SQLDelight, SKIE, Nunito & Be Vietnam Pro (SIL OFL 1.1)."
    }

    private var cameraPermissionStatusVi: (label: String, granted: Bool) {
        switch store.cameraController.availability {
        case .liveReady:
            return ("Đã cấp quyền", true)
        case .permissionRequired:
            return ("Chưa cấp quyền", false)
        case .permissionDenied:
            return ("Đã từ chối", false)
        case .unavailable:
            return ("Không khả dụng", false)
        }
    }

    private var micPermissionStatusVi: (label: String, granted: Bool) {
        let micGranted = store.audioRecorder.availability == .ready
        let speechState = store.speechRecognizer.authorizationState
        if micGranted && (speechState == .authorized || speechState == .unavailable) {
            return ("Đã cấp quyền", true)
        }
        if store.audioRecorder.availability == .denied || speechState == .denied {
            return ("Đã từ chối", false)
        }
        if store.audioRecorder.availability == .unavailable && speechState == .unavailable {
            return ("Không khả dụng", false)
        }
        return ("Chưa cấp quyền", false)
    }

    private func openSystemAppSettings() {
        #if canImport(UIKit)
        if let settingsUrl = URL(string: UIApplication.openSettingsURLString) {
            openURL(settingsUrl)
        }
        #endif
    }

    private func refreshPermissions() {
        store.cameraController.refreshAvailability()
        store.audioRecorder.refreshAvailability()
        store.speechRecognizer.refreshAvailability()
    }

    var body: some View {
        let learner = store.learnerState.learner
        let activeLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        let hapticsEnabled = learner.hapticsEnabled
        let isCloudActive = store.endpointConfig.isCloudEnabled
            && store.learnerState.processingMode == ProcessingMode.cloud
        let processingValueLabel = isCloudActive ? "AI đám mây (Cloud)" : "AI ngoại tuyến (Local)"

        ZStack {
            WordwayColors.canvasCream.ignoresSafeArea()

            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Cài đặt")
                        .font(WordwayFonts.headlineLarge)
                        .foregroundColor(WordwayColors.inkPrimary)

                    // Group 1: Học tập
                    WordwayCard(
                        cornerRadius: 20,
                        padding: 16,
                        background: WordwayColors.surfaceElevated,
                        borderColor: WordwayColors.borderCrisp,
                        showBottomLip: false
                    ) {
                        Text("Học tập")
                            .font(WordwayFonts.titleLarge)
                            .foregroundColor(WordwayColors.inkPrimary)

                        SettingsSelectRow(
                            label: "Ngôn ngữ đang học",
                            subtitle: "Ngôn ngữ gốc: Tiếng Việt",
                            value: WordwayDisplayLabels.shared.targetLanguageNameVi(language: activeLang),
                            leading: {
                                WordwayLanguageFlagIcon(
                                    isoCode: activeLang.isoCode,
                                    width: 24,
                                    height: 16
                                )
                            }
                        ) {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            activePicker = .language
                        }

                        WordwayDivider()

                        SettingsSelectRow(
                            label: "Phong cách gia sư",
                            value: learner.persona.displayNameVi
                        ) {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            activePicker = .persona
                        }
                    }

                    // Group 2: Âm thanh & Trải nghiệm
                    WordwayCard(
                        cornerRadius: 20,
                        padding: 16,
                        background: WordwayColors.surfaceElevated,
                        borderColor: WordwayColors.borderCrisp,
                        showBottomLip: false
                    ) {
                        Text("Âm thanh & Trải nghiệm")
                            .font(WordwayFonts.titleLarge)
                            .foregroundColor(WordwayColors.inkPrimary)

                        SettingsToggleRow(
                            title: "Hiệu ứng âm thanh",
                            isOn: Binding(
                                get: { learner.soundEffectsEnabled },
                                set: { enabled in
                                    store.setAudioPreferences(
                                        soundEffectsEnabled: enabled,
                                        backgroundMusicEnabled: learner.backgroundMusicEnabled,
                                        hapticsEnabled: learner.hapticsEnabled
                                    )
                                    if enabled {
                                        store.playSoundEffect(.tap)
                                    }
                                }
                            )
                        )

                        WordwayDivider()

                        SettingsToggleRow(
                            title: "Nhạc nền vui nhộn",
                            isOn: Binding(
                                get: { learner.backgroundMusicEnabled },
                                set: { enabled in
                                    store.setAudioPreferences(
                                        soundEffectsEnabled: learner.soundEffectsEnabled,
                                        backgroundMusicEnabled: enabled,
                                        hapticsEnabled: learner.hapticsEnabled
                                    )
                                }
                            )
                        )

                        WordwayDivider()

                        SettingsToggleRow(
                            title: "Rung phản hồi",
                            isOn: Binding(
                                get: { learner.hapticsEnabled },
                                set: { enabled in
                                    store.setAudioPreferences(
                                        soundEffectsEnabled: learner.soundEffectsEnabled,
                                        backgroundMusicEnabled: learner.backgroundMusicEnabled,
                                        hapticsEnabled: enabled
                                    )
                                    if enabled {
                                        WordwayHaptics.success(enabled: true)
                                    }
                                }
                            )
                        )

                        WordwayDivider()

                        SettingsToggleRow(
                            title: "Tự động phát âm",
                            isOn: Binding(
                                get: { learner.ttsAutoPlay },
                                set: { enabled in
                                    store.setTtsAutoPlay(enabled)
                                }
                            )
                        )

                        WordwayDivider()

                        SettingsToggleRow(
                            title: "Tự lưu thẻ",
                            isOn: Binding(
                                get: { learner.autoSave },
                                set: { enabled in
                                    _ = store.core.learner.setAutoSave(enabled: enabled)
                                }
                            )
                        )
                    }

                    // Group 3: AI & Gói ngoại tuyến
                    WordwayCard(
                        cornerRadius: 20,
                        padding: 16,
                        background: WordwayColors.surfaceElevated,
                        borderColor: WordwayColors.borderCrisp,
                        showBottomLip: false
                    ) {
                        Text("AI & Gói ngoại tuyến")
                            .font(WordwayFonts.titleLarge)
                            .foregroundColor(WordwayColors.inkPrimary)

                        SettingsSelectRow(
                            label: "Chế độ xử lý",
                            value: processingValueLabel,
                            enabled: store.endpointConfig.isCloudEnabled,
                            leading: {
                                Circle()
                                    .fill(isCloudActive ? WordwayColors.brandTangerine : WordwayColors.actionGreenPrimary)
                                    .frame(width: 8, height: 8)
                            }
                        ) {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            activePicker = .processing
                        }

                        WordwayDivider()

                        SettingsToggleRow(
                            title: "Cho phép tải gói bằng 4G/5G",
                            isOn: Binding(
                                get: { store.modelPacksState.allowCellularDownload },
                                set: { store.core.modelPacks.setAllowCellularDownload(allowed: $0) }
                            )
                        )
                    }

                    ModelPackSettingsSectionView(store: store, isCloudActive: isCloudActive)

                    // Group 4: Quyền riêng tư (tự ẩn khi Camera & Micro đã bật)
                    let camStatus = cameraPermissionStatusVi
                    let micStatus = micPermissionStatusVi
                    if !camStatus.granted || !micStatus.granted {
                        WordwayCard(
                            cornerRadius: 20,
                            padding: 16,
                            background: WordwayColors.surfaceElevated,
                            borderColor: WordwayColors.borderCrisp,
                            showBottomLip: false
                        ) {
                            Text("Quyền riêng tư")
                                .font(WordwayFonts.titleLarge)
                                .foregroundColor(WordwayColors.inkPrimary)

                            if !camStatus.granted {
                                PermissionStatusRow(
                                    label: "Quyền Camera",
                                    statusLabel: camStatus.label,
                                    actionText: store.cameraController.availability == .permissionDenied
                                        ? "Mở Cài đặt"
                                        : "Cấp quyền",
                                    onOpenSettings: openSystemAppSettings
                                ) {
                                    if store.cameraController.availability == .permissionDenied {
                                        openSystemAppSettings()
                                    } else {
                                        store.cameraController.requestPermission()
                                    }
                                }
                            }

                            if !camStatus.granted && !micStatus.granted {
                                WordwayDivider()
                            }

                            if !micStatus.granted {
                                let isDenied = store.audioRecorder.availability == .denied
                                    || store.speechRecognizer.authorizationState == .denied
                                PermissionStatusRow(
                                    label: "Quyền Micro",
                                    statusLabel: micStatus.label,
                                    actionText: isDenied ? "Mở Cài đặt" : "Cấp quyền",
                                    onOpenSettings: openSystemAppSettings
                                ) {
                                    if isDenied {
                                        openSystemAppSettings()
                                    } else {
                                        store.audioRecorder.requestPermission { _ in
                                            store.speechRecognizer.requestAuthorization()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Group 5: Thông tin & Pháp lý + Collapsible Chẩn đoán thiết bị (Nâng cao)
                    WordwayCard(
                        cornerRadius: 20,
                        padding: 16,
                        background: WordwayColors.surfaceElevated,
                        borderColor: WordwayColors.borderCrisp,
                        showBottomLip: false
                    ) {
                        HStack {
                            Text("Thông tin & Pháp lý")
                                .font(WordwayFonts.titleLarge)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Spacer()
                            WordwayPillTag(
                                text: "v\(store.endpointConfig.appVersion)",
                                background: WordwayColors.surfaceTonal,
                                foreground: WordwayColors.inkSecondary,
                                borderColor: nil
                            )
                        }

                        Text("AI hỗ trợ học tập, không thay thế chứng chỉ chính thức.")
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkSecondary)

                        WordwaySecondaryButton(text: "Giấy phép mã nguồn mở & Mô hình", compact: true) {
                            showOssLicensesSheet = true
                        }

                        VStack(spacing: 2) {
                            LegalLinkRow(text: "Chính sách bảo mật") {
                                if let privacyUrl = URL(string: WordwayEndpointConfig.privacyPolicyUrl()) {
                                    openURL(privacyUrl)
                                }
                            }
                            WordwayDivider()
                            LegalLinkRow(text: "Điều khoản sử dụng") {
                                if let termsUrl = URL(string: WordwayEndpointConfig.termsUrl()) {
                                    openURL(termsUrl)
                                }
                            }
                        }

                        WordwayDivider()

                        Button {
                            withAnimation(.easeInOut(duration: 0.2)) {
                                showDiagnostics.toggle()
                            }
                        } label: {
                            HStack(spacing: 10) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Chẩn đoán thiết bị (Nâng cao)")
                                        .font(WordwayFonts.titleSmall)
                                        .foregroundColor(WordwayColors.inkPrimary)
                                    Text("RAM, độ trễ & đo tốc độ AI")
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)

                                WordwayIcon(
                                    glyph: showDiagnostics ? .chevronUp : .chevronDown,
                                    tint: WordwayColors.inkSecondary,
                                    size: 20
                                )
                            }
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)

                        if showDiagnostics {
                            if let assessment = store.learnerState.deviceAssessment {
                                let caps = assessment.capabilities
                                Text(
                                    "RAM \(caps.totalRamMb) MB, trống \(caps.freeStorageMb) MB, "
                                        + (caps.hasNpuOrNeuralEngine ? "có tăng tốc phần cứng" : "CPU chuẩn")
                                )
                                .font(WordwayFonts.labelChip)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.inkSecondary)

                                if !assessment.limitations.isEmpty {
                                    let friendlyLimitations = assessment.limitations
                                        .map { WordwayDisplayLabels.shared.deviceLimitationVi(limitation: $0) }
                                        .joined(separator: ", ")
                                    Text("Lưu ý: \(friendlyLimitations).")
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.actionOrangeInk)
                                }
                            }

                            if let lastBench = learner.lastBenchmark {
                                let passed = lastBench.passedLatencyThreshold(
                                    maxAcceptableTtftMs: DeviceTierThresholds.companion.DEFAULT.maxAcceptableBenchmarkLatencyMs
                                )
                                Text(
                                    "Lần đo gần nhất: \(lastBench.ttftMs) ms, "
                                        + String(format: "%.1f", lastBench.decodeTokensPerSec) + " tok/s, "
                                        + "RAM ~\(lastBench.ramUsedMb) MB (\(passed ? "mượt" : "hơi chậm"))"
                                )
                                .font(WordwayFonts.bodySmall)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.inkPrimary)
                            }

                            let isTargetAsrReady = store.core.speechRecognizer.isAvailable(language: activeLang.languageCode)
                            let ttsEngineLabel: String = {
                                if let label = ttsEngineDisplayLabelVi(store.lastTtsEngineUsed) {
                                    return label
                                }
                                return IosNeuralTtsBridgeAdapter.isNativeOnnxRuntimeLinked
                                    ? "Chưa chạy"
                                    : "Apple Speech (hệ thống)"
                            }()
                            let asrEngineLabel: String = {
                                if let engineId = store.lastAsrEngineUsed {
                                    if engineId == CompositeNeuralSpeechRecognizerPort.companion.ENGINE_SYSTEM_ASR {
                                        return "Apple Speech (hệ thống)"
                                    }
                                    return WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: engineId)
                                }
                                if !IosNeuralTtsBridgeAdapter.isNativeOnnxRuntimeLinked {
                                    return isTargetAsrReady
                                        ? "Apple Speech (hệ thống)"
                                        : "Apple Speech (hệ thống — chưa sẵn sàng ngoại tuyến)"
                                }
                                return "Chưa chạy"
                            }()

                            Text("Giọng đọc gần nhất: \(ttsEngineLabel)\nNhận giọng gần nhất: \(asrEngineLabel)")
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)

                            if let reason = store.lastOnnxTtsFallbackReason {
                                PackNoticeBox(text: "TTS dự phòng: \(reason)", isError: true)
                            }
                            if let reason = store.lastOnnxAsrFallbackReason {
                                PackNoticeBox(text: "ASR dự phòng: \(reason)", isError: true)
                            }

                            switch onEnum(of: store.modelPacksState.benchmark) {
                            case .idle:
                                EmptyView()
                            case .running:
                                SettingsInlineFeedback(text: "Đang đo tốc độ AI trên máy...", isError: false)
                            case .completed(let completed):
                                SettingsInlineFeedback(text: completed.summaryVi, isError: false)
                            case .failed(let failed):
                                SettingsInlineFeedback(text: failed.messageVi, isError: true)
                            }

                            if let activeCore = store.modelPacksState.activeCorePackDescriptor {
                                let isBenchmarkRunning: Bool = {
                                    if case .running = onEnum(of: store.modelPacksState.benchmark) { return true }
                                    return false
                                }()
                                let packName = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(
                                    packId: activeCore.id
                                )
                                WordwaySecondaryButton(
                                    text: isBenchmarkRunning
                                        ? "Đang đo tốc độ AI trên máy..."
                                        : "Đo tốc độ (\(packName))",
                                    compact: true,
                                    enabled: !isBenchmarkRunning
                                ) {
                                    switch onEnum(of: store.core.modelPacks.runBenchmark(packId: activeCore.id)) {
                                    case .started, .alreadyRunning:
                                        break
                                    case .notInstalled(let notInstalled):
                                        store.lastErrorMessage = notInstalled.messageVi
                                    case .unavailable:
                                        store.lastErrorMessage = "Chức năng đo tốc độ chưa khả dụng trên thiết bị này."
                                    case .failed(let failed):
                                        store.lastErrorMessage = failed.messageVi
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 16)
                .padding(.bottom, 108)
            }

            if let picker = activePicker {
                let pickerTitle: String = {
                    switch picker {
                    case .language: return "Ngôn ngữ đang học"
                    case .persona: return "Phong cách gia sư"
                    case .processing: return "Chế độ xử lý AI"
                    }
                }()
                let pickerIcon: WordwayIconGlyph = {
                    switch picker {
                    case .language: return .globe
                    case .persona: return .dialogue
                    case .processing: return .sparkle
                    }
                }()

                WordwayBottomSheetOverlay(
                    title: pickerTitle,
                    subtitle: picker == .language ? "Ngôn ngữ gốc: Tiếng Việt" : nil,
                    badgeIcon: pickerIcon,
                    headerTint: WordwayColors.heroPeachBg,
                    onDismiss: { activePicker = nil }
                ) {
                    VStack(alignment: .leading, spacing: 10) {
                        switch picker {
                        case .language:
                            ForEach(supportedLanguages, id: \.isoCode) { lang in
                                let isActive = store.learnerState.activeTrack?.targetLanguage == lang
                                SettingsPickerOptionRow(
                                    title: WordwayDisplayLabels.shared.targetLanguageNameVi(language: lang),
                                    selected: isActive,
                                    leading: {
                                        WordwayLanguageFlagIcon(isoCode: lang.isoCode, width: 30, height: 21)
                                    }
                                ) {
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
                                        break
                                    case .failed(let failed):
                                        store.lastErrorMessage = failed.messageVi
                                    }
                                    activePicker = nil
                                }
                            }
                        case .persona:
                            ForEach(supportedPersonas, id: \.name) { persona in
                                let selected = learner.persona == persona
                                SettingsPickerOptionRow(
                                    title: persona.displayNameVi,
                                    subtitle: persona.descriptionVi,
                                    selected: selected
                                ) {
                                    store.playSoundEffect(.tap)
                                    WordwayHaptics.selection(enabled: hapticsEnabled)
                                    store.setPersona(persona)
                                    activePicker = nil
                                }
                            }
                        case .processing:
                            SettingsPickerOptionRow(
                                title: "Ngoại tuyến",
                                subtitle: "Xử lý trực tiếp trên máy",
                                selected: store.learnerState.processingMode == ProcessingMode.offline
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
                                    store.withdrawCloudConsent()
                                }
                                activePicker = nil
                            }
                            SettingsPickerOptionRow(
                                title: "AI đám mây",
                                subtitle: "Nhanh hơn khi có mạng, không lưu ảnh sau xử lý",
                                selected: store.learnerState.processingMode == ProcessingMode.cloud
                            ) {
                                store.playSoundEffect(.tap)
                                WordwayHaptics.selection(enabled: hapticsEnabled)
                                activePicker = nil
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
                    }
                } footerContent: {
                    EmptyView()
                }
            }

            if showOssLicensesSheet {
                let parsedOss = ThirdPartyNoticeParser.shared.parse(rawText: ossNoticeText)
                WordwayBottomSheetOverlay(
                    title: "Giấy phép mã nguồn mở",
                    subtitle: "Mô hình AI, thư viện & phông chữ",
                    badgeIcon: .library,
                    headerTint: WordwayColors.heroMintBg,
                    onDismiss: {
                        showOssLicensesSheet = false
                        showRawOssNotice = false
                    }
                ) {
                    VStack(alignment: .leading, spacing: 14) {
                        if let disclaimer = parsedOss.disclaimer, !disclaimer.isEmpty {
                            WordwayCard(
                                cornerRadius: 18,
                                padding: 14,
                                background: WordwayColors.heroPeachBg,
                                borderColor: WordwayColors.borderTonal,
                                showBottomLip: false
                            ) {
                                HStack(spacing: 8) {
                                    WordwayIcon(glyph: .sparkle, tint: WordwayColors.actionOrangePrimary, size: 16)
                                    Text("Lưu ý học tập AI")
                                        .font(WordwayFonts.titleSmall)
                                        .foregroundColor(WordwayColors.actionOrangeInk)
                                }
                                Text(disclaimer)
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(WordwayColors.inkPrimary)
                            }
                        }

                        ForEach(parsedOss.sections, id: \.number) { section in
                            VStack(alignment: .leading, spacing: 10) {
                                HStack(spacing: 8) {
                                    Text("\(section.number)")
                                        .font(WordwayFonts.labelNav.weight(.bold))
                                        .monospacedDigit()
                                        .foregroundColor(WordwayColors.actionOrangeInk)
                                        .frame(width: 24, height: 24)
                                        .background(WordwayColors.surfaceTonal)
                                        .clipShape(Circle())
                                        .overlay(Circle().stroke(WordwayColors.borderTonal, lineWidth: 1))
                                    Text(section.title)
                                        .font(WordwayFonts.titleMedium)
                                        .foregroundColor(WordwayColors.inkPrimary)
                                }

                                ForEach(Array(section.items.enumerated()), id: \.offset) { _, item in
                                    ossNoticeItemCard(item)
                                }

                                ForEach(Array(section.summaryParagraphs.enumerated()), id: \.offset) { _, paragraph in
                                    Text(paragraph)
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                }

                                if !section.urls.isEmpty {
                                    WordwayWrapLayout(horizontalSpacing: 8, verticalSpacing: 6) {
                                        ForEach(Array(section.urls.enumerated()), id: \.offset) { _, rawUrl in
                                            if let url = URL(string: rawUrl) {
                                                WordwayGhostButton(text: formatUrlLabel(rawUrl), icon: .forward) {
                                                    openURL(url)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        WordwayDivider()

                        Button {
                            withAnimation(.easeInOut(duration: 0.2)) {
                                showRawOssNotice.toggle()
                            }
                        } label: {
                            HStack {
                                Text("Văn bản pháp lý gốc")
                                    .font(WordwayFonts.titleSmall)
                                    .foregroundColor(WordwayColors.inkSecondary)
                                Spacer()
                                WordwayIcon(
                                    glyph: showRawOssNotice ? .chevronUp : .chevronDown,
                                    tint: WordwayColors.inkSecondary,
                                    size: 16
                                )
                            }
                            .frame(minHeight: 44)
                        }
                        .buttonStyle(.plain)

                        if showRawOssNotice {
                            Text(ossNoticeText)
                                .font(.system(size: 11, design: .monospaced))
                                .foregroundColor(WordwayColors.inkSecondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(12)
                                .background(WordwayColors.canvasCream)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                                        .stroke(WordwayColors.borderCrisp, lineWidth: 1)
                                )
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                } footerContent: {
                    VStack(spacing: 0) {
                        WordwayDivider()
                        WordwayPrimaryButton(text: "Đóng", tone: .tangerine, compact: true) {
                            showOssLicensesSheet = false
                            showRawOssNotice = false
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 14)
                    }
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
            refreshPermissions()
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                refreshPermissions()
            }
        }
        .onChange(
            of: activePicker != nil
                || showOssLicensesSheet
                || showCloudConsentDialog
                || store.modelPacksState.activePrompt != nil
        ) { _, presented in
            onSheetPresentedChanged(presented)
        }
        .onDisappear {
            onSheetPresentedChanged(false)
        }
    }

    @ViewBuilder
    private func ossNoticeItemCard(_ item: ThirdPartyNoticeItem) -> some View {
        let colors = licenseBadgeColors(item.badge)
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .top, spacing: 8) {
                Text(item.name)
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let label = item.licenseLabel, !label.isEmpty {
                    WordwayPillTag(
                        text: label,
                        background: colors.bg,
                        foreground: colors.fg,
                        borderColor: nil
                    )
                }
            }
            if let subtitle = item.subtitle, !subtitle.isEmpty {
                Text(subtitle)
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            }
            if let copyright = item.copyright, !copyright.isEmpty {
                Text(copyright)
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkTertiary)
            }
            if !item.urls.isEmpty {
                WordwayWrapLayout(horizontalSpacing: 8, verticalSpacing: 4) {
                    ForEach(Array(item.urls.enumerated()), id: \.offset) { _, rawUrl in
                        if let url = URL(string: rawUrl) {
                            WordwayGhostButton(text: formatUrlLabel(rawUrl), icon: .forward) {
                                openURL(url)
                            }
                        }
                    }
                }
            }
        }
        .padding(12)
        .background(WordwayColors.canvasCream)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.2)
        )
    }

    private func licenseBadgeColors(_ badge: ThirdPartyLicenseBadge) -> (bg: Color, fg: Color) {
        switch badge {
        case .apache2:
            return (WordwayColors.actionGreenSoft, WordwayColors.pamGoodInk)
        case .mit:
            return (WordwayColors.surfaceTonal, WordwayColors.actionOrangeInk)
        case .openRailM:
            return (WordwayColors.sunGoldSoft, WordwayColors.inkWarmBrown)
        case .silOfl:
            return (WordwayColors.heroPeachBg, WordwayColors.actionOrangePrimary)
        case .proprietary:
            return (WordwayColors.surfaceMuted, WordwayColors.inkSecondary)
        case .other:
            return (WordwayColors.surfaceElevated, WordwayColors.inkSecondary)
        }
    }

    private func formatUrlLabel(_ raw: String) -> String {
        let stripped = raw
            .replacingOccurrences(of: "https://", with: "")
            .replacingOccurrences(of: "http://", with: "")
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if stripped.count > 36 {
            return String(stripped.prefix(33)) + "..."
        }
        return stripped
    }
}

private struct ModelPackSettingsSectionView: View {
    var store: WordwayStore
    let isCloudActive: Bool

    @State private var lastTestedTtsPackId: String? = nil

    private func startDownload(_ packId: String) {
        switch onEnum(of: store.core.modelPacks.downloadPack(packId: packId, allowCellularOverride: nil)) {
        case .started, .alreadyInstalled, .alreadyDownloading, .promptRequired:
            break
        case .failed(let failed):
            store.lastErrorMessage = failed.messageVi
        }
    }

    private func pauseDownload(_ packId: String) {
        switch onEnum(of: store.core.modelPacks.pauseDownload(packId: packId)) {
        case .paused, .notDownloading:
            break
        case .failed(let failed):
            store.lastErrorMessage = failed.messageVi
        }
    }

    private func removePack(_ packId: String) {
        switch onEnum(of: store.core.modelPacks.removePack(packId: packId)) {
        case .removed:
            break
        case .failed(let failed):
            store.lastErrorMessage = failed.messageVi
        }
    }

    private func activateCorePack(_ packId: String) {
        switch onEnum(of: store.core.modelPacks.activateCorePack(packId: packId)) {
        case .activated:
            store.statusNotice = "Đã chuyển gói AI đang dùng."
        case .failed(let failed):
            store.lastErrorMessage = failed.messageVi
        }
    }

    var body: some View {
        let recommendedCoreId = store.learnerState.recommendedOfflinePackId
        let allCoreItems = store.modelPacksState.visibleV1Items
        let orderedCoreItems = allCoreItems.filter { $0.descriptor.id == recommendedCoreId }
            + allCoreItems.filter { $0.descriptor.id != recommendedCoreId }

        if !orderedCoreItems.isEmpty {
            let hasInstalledCore = orderedCoreItems.contains {
                if case .installed = onEnum(of: $0.stage) { return true }
                return false
            }
            let isDownloadingCore = orderedCoreItems.contains {
                switch onEnum(of: $0.stage) {
                case .downloading, .verifying: return true
                default: return false
                }
            }
            let coreBadgeText: String = {
                if hasInstalledCore { return "Đã cài" }
                if isDownloadingCore { return "Đang tải" }
                if isCloudActive { return "Tùy chọn" }
                return "Trên máy"
            }()
            let coreBadgeBg: Color = {
                if hasInstalledCore { return WordwayColors.actionGreenSoft }
                if isDownloadingCore { return WordwayColors.heroPeachBg }
                if isCloudActive { return WordwayColors.surfaceTonal }
                return WordwayColors.actionGreenSoft
            }()
            let coreBadgeInk: Color = {
                if hasInstalledCore { return WordwayColors.pamGoodInk }
                if isDownloadingCore { return WordwayColors.actionOrangeInk }
                if isCloudActive { return WordwayColors.inkSecondary }
                return WordwayColors.pamGoodInk
            }()

            SettingsModelCategoryCard(
                title: "Trợ lý AI",
                badgeText: coreBadgeText,
                badgeIcon: coreBadgeText == "Đã cài" ? .check : nil,
                badgeBg: coreBadgeBg,
                badgeInk: coreBadgeInk
            ) {
                ForEach(orderedCoreItems, id: \.descriptor.id) { packItem in
                    WordwayDivider()
                    OfflineModelPackRowCard(
                        item: packItem,
                        recommendedLabel: packItem.descriptor.id == recommendedCoreId
                            ? "Khuyên dùng cho máy này"
                            : nil,
                        isPreferredTts: false,
                        allowCellularDownload: store.modelPacksState.allowCellularDownload,
                        isTestingTts: false,
                        onTestSpeak: nil,
                        onDownload: { startDownload(packItem.descriptor.id) },
                        onPause: { pauseDownload(packItem.descriptor.id) },
                        onActivate: { activateCorePack(packItem.descriptor.id) },
                        onRemove: { removePack(packItem.descriptor.id) }
                    )
                }
            }
        }

        if IosNeuralTtsBridgeAdapter.isNativeOnnxRuntimeLinked {
            let activeLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
            let onboardingSpeechIds = Set(
                store.core.modelPacks.onboardingSpeechPackIds(targetLanguage: activeLang)
            )
            let allSpeechItems = store.modelPacksState.speechPackItems
            let allTts = allSpeechItems.filter { $0.descriptor.packRole == ModelPackRole.speechTts }
            let ttsPackItems = allTts.filter { onboardingSpeechIds.contains($0.descriptor.id) }
                + allTts.filter { !onboardingSpeechIds.contains($0.descriptor.id) }
            let allAsr = allSpeechItems.filter { $0.descriptor.packRole == ModelPackRole.speechAsr }
            let asrPackItems = allAsr.filter { onboardingSpeechIds.contains($0.descriptor.id) }
                + allAsr.filter { !onboardingSpeechIds.contains($0.descriptor.id) }

            if !ttsPackItems.isEmpty || !asrPackItems.isEmpty {
                Text("Giọng nói ngoại tuyến")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(WordwayColors.inkSecondary)
            }

            if !ttsPackItems.isEmpty {
                let hasInstalledTts = ttsPackItems.contains {
                    if case .installed = onEnum(of: $0.stage) { return true }
                    return false
                }
                let isDownloadingTts = ttsPackItems.contains {
                    switch onEnum(of: $0.stage) {
                    case .downloading, .verifying: return true
                    default: return false
                    }
                }
                let recommendedTtsId = ttsPackItems.count > 1 ? ttsPackItems.first?.descriptor.id : nil
                SettingsModelCategoryCard(
                    title: "Giọng đọc (TTS)",
                    badgeText: hasInstalledTts ? "Đã cài" : (isDownloadingTts ? "Đang tải" : "Cần tải trước"),
                    badgeIcon: hasInstalledTts ? .check : nil,
                    badgeBg: hasInstalledTts ? WordwayColors.actionGreenSoft : (isDownloadingTts ? WordwayColors.heroPeachBg : WordwayColors.surfaceWarmActive),
                    badgeInk: hasInstalledTts ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk
                ) {
                    ForEach(ttsPackItems, id: \.descriptor.id) { speechItem in
                        WordwayDivider()
                        let isPreferred = store.learnerState.learner.preferredTtsPackId == speechItem.descriptor.id
                        let isTesting = lastTestedTtsPackId == speechItem.descriptor.id && store.isPreviewTtsActive()
                        OfflineModelPackRowCard(
                            item: speechItem,
                            recommendedLabel: speechItem.descriptor.id == recommendedTtsId ? "Khuyên dùng" : nil,
                            isPreferredTts: isPreferred,
                            allowCellularDownload: store.modelPacksState.allowCellularDownload,
                            isTestingTts: isTesting,
                            onTestSpeak: {
                                store.playSoundEffect(.tap)
                                WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                lastTestedTtsPackId = speechItem.descriptor.id
                                store.previewInstalledTtsPack(packId: speechItem.descriptor.id)
                            },
                            onDownload: { startDownload(speechItem.descriptor.id) },
                            onPause: { pauseDownload(speechItem.descriptor.id) },
                            onActivate: {
                                store.playSoundEffect(.tap)
                                _ = store.core.learner.setPreferredTtsPackId(packId: speechItem.descriptor.id)
                                store.statusNotice = "Đã chọn giọng đọc ngoại tuyến."
                            },
                            onRemove: { removePack(speechItem.descriptor.id) }
                        )
                    }
                }
            }

            if !asrPackItems.isEmpty {
                let hasInstalledAsr = asrPackItems.contains {
                    if case .installed = onEnum(of: $0.stage) { return true }
                    return false
                }
                let isDownloadingAsr = asrPackItems.contains {
                    switch onEnum(of: $0.stage) {
                    case .downloading, .verifying: return true
                    default: return false
                    }
                }
                let recommendedAsrId = asrPackItems.count > 1 ? asrPackItems.first?.descriptor.id : nil
                SettingsModelCategoryCard(
                    title: "Nhận diện giọng nói (ASR)",
                    badgeText: hasInstalledAsr ? "Đã cài" : (isDownloadingAsr ? "Đang tải" : "Cần tải trước"),
                    badgeIcon: hasInstalledAsr ? .check : nil,
                    badgeBg: hasInstalledAsr ? WordwayColors.actionGreenSoft : (isDownloadingAsr ? WordwayColors.heroPeachBg : WordwayColors.surfaceWarmActive),
                    badgeInk: hasInstalledAsr ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk
                ) {
                    ForEach(asrPackItems, id: \.descriptor.id) { speechItem in
                        WordwayDivider()
                        OfflineModelPackRowCard(
                            item: speechItem,
                            recommendedLabel: speechItem.descriptor.id == recommendedAsrId ? "Khuyên dùng" : nil,
                            isPreferredTts: false,
                            allowCellularDownload: store.modelPacksState.allowCellularDownload,
                            isTestingTts: false,
                            onTestSpeak: nil,
                            onDownload: { startDownload(speechItem.descriptor.id) },
                            onPause: { pauseDownload(speechItem.descriptor.id) },
                            onActivate: {},
                            onRemove: { removePack(speechItem.descriptor.id) }
                        )
                    }
                }
            }
        } else {
            SettingsModelCategoryCard(
                title: "Giọng nói ngoại tuyến",
                badgeText: "Sẵn sàng",
                badgeIcon: .check,
                badgeBg: WordwayColors.actionGreenSoft,
                badgeInk: WordwayColors.pamGoodInk
            ) {
                WordwayDivider()
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 10) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Giọng đọc & Nhận dạng giọng nói")
                                .font(WordwayFonts.titleSmall)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Text("Dùng Apple Speech tích hợp sẵn trên iPhone")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)

                        ActiveGreenCheckCircle()
                    }

                    let isTesting = store.isPreviewTtsActive()
                    WordwaySecondaryButton(
                        text: isTesting ? "Đang phát..." : "Nghe thử",
                        icon: .speaker,
                        compact: true,
                        borderColor: isTesting ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                        inkColor: isTesting ? WordwayColors.actionOrangePrimary : WordwayColors.inkPrimary
                    ) {
                        store.playSoundEffect(.tap)
                        WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                        let lang = store.learnerState.activeTrack?.targetLanguage.languageCode ?? LanguageCode.vi
                        let sampleText = WordwayDisplayLabels.shared.ttsSamplePhrase(language: lang)
                        store.speakText(sampleText, language: lang)
                    }
                    .overlay(
                        WordwayTtsPulseRing(
                            active: isTesting,
                            shape: RoundedRectangle(cornerRadius: 16, style: .continuous),
                            tint: WordwayColors.actionOrangePrimary
                        )
                        .padding(.bottom, 3)
                    )
                }
                .padding(.vertical, 2)
            }
        }
    }
}

private struct SettingsModelCategoryCard<Content: View>: View {
    let title: String
    let badgeText: String
    var badgeIcon: WordwayIconGlyph? = nil
    let badgeBg: Color
    let badgeInk: Color
    @ViewBuilder let content: () -> Content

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
                    icon: badgeIcon,
                    background: badgeBg,
                    foreground: badgeInk,
                    borderColor: nil
                )
            }
            content()
        }
    }
}

private struct OfflineModelPackRowCard: View {
    let item: ModelPackItemUi
    let recommendedLabel: String?
    let isPreferredTts: Bool
    let allowCellularDownload: Bool
    var isTestingTts: Bool = false
    var onTestSpeak: (() -> Void)? = nil
    let onDownload: () -> Void
    let onPause: () -> Void
    let onActivate: () -> Void
    let onRemove: () -> Void

    var body: some View {
        let desc = item.descriptor
        let sizeLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: desc.sizeBytes)
        let isSpeechPack = desc.packRole == ModelPackRole.speechTts || desc.packRole == ModelPackRole.speechAsr
        let friendlyTitle = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: desc.id)
        let cleanRecommended = recommendedLabel?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let isRecommended = !cleanRecommended.isEmpty
        let metaLine = isRecommended ? "\(sizeLabel) — \(cleanRecommended)" : sizeLabel

        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(friendlyTitle)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .lineLimit(1)
                    Text(metaLine)
                        .font(WordwayFonts.labelNav)
                        .monospacedDigit()
                        .foregroundColor(isRecommended ? WordwayColors.pamGoodInk : WordwayColors.inkSecondary)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                switch onEnum(of: item.stage) {
                case .installed(let installed):
                    let activeInRole = (desc.tier == ModelPackTier.coreOffline && installed.isActiveCore)
                        || (desc.packRole == ModelPackRole.speechTts && isPreferredTts)
                    HStack(spacing: 8) {
                        if activeInRole {
                            ActiveGreenCheckCircle()
                        }
                        PackActionIconButton(
                            glyph: .trash,
                            tint: WordwayColors.dangerInk,
                            background: WordwayColors.dangerSoft,
                            border: WordwayColors.dangerPrimary.opacity(0.55),
                            accessibilityLabelText: "Gỡ gói",
                            action: onRemove
                        )
                    }
                case .downloading, .verifying:
                    PackActionIconButton(
                        glyph: .pause,
                        tint: WordwayColors.inkPrimary,
                        background: WordwayColors.surfaceTonal,
                        border: WordwayColors.borderTonal,
                        accessibilityLabelText: "Tạm dừng",
                        action: onPause
                    )
                case .paused:
                    HStack(spacing: 8) {
                        PackActionIconButton(
                            glyph: .download,
                            tint: WordwayColors.actionOrangePrimary,
                            background: WordwayColors.heroPeachBg,
                            border: WordwayColors.actionOrangePrimary,
                            accessibilityLabelText: "Tiếp tục tải",
                            action: onDownload
                        )
                        PackActionIconButton(
                            glyph: .trash,
                            tint: WordwayColors.dangerInk,
                            background: WordwayColors.dangerSoft,
                            border: WordwayColors.dangerPrimary.opacity(0.55),
                            accessibilityLabelText: "Hủy tải",
                            action: onRemove
                        )
                    }
                case .notDownloaded:
                    let downloadDesc: String = {
                        if isSpeechPack && !desc.requiresCustomMirror { return "Tải xuống" }
                        return allowCellularDownload ? "Tải xuống" : "Tải qua Wi-Fi"
                    }()
                    PackActionIconButton(
                        glyph: .download,
                        tint: WordwayColors.actionOrangePrimary,
                        background: WordwayColors.heroPeachBg,
                        border: WordwayColors.actionOrangePrimary,
                        accessibilityLabelText: downloadDesc,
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
                    WordwayPillTag(
                        text: "Chưa khả dụng",
                        background: WordwayColors.surfaceElevated,
                        foreground: WordwayColors.inkSecondary,
                        borderColor: nil
                    )
                }
            }

            switch onEnum(of: item.stage) {
            case .downloading(let dl):
                let downloadedLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: item.downloadedBytes)
                let totalLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: item.totalBytes)
                let statusTail = WordwayUiTextFormatters.shared.formatPackDownloadStatusVi(
                    statusDetailVi: dl.statusDetailVi ?? item.statusDetailVi,
                    speedBytesPerSec: dl.speedBytesPerSec,
                    etaSeconds: dl.etaSeconds
                )
                WordwayProgressBar(
                    progress: min(1.0, max(0.0, Double(item.progressFraction))),
                    fillColor: WordwayColors.brandTangerine
                )
                Text("\(downloadedLabel) / \(totalLabel) (\(statusTail))")
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.inkSecondary)
            case .verifying(let verifying):
                let verifyLine = WordwayUiTextFormatters.shared.formatPackVerifyStatusVi(
                    statusDetailVi: verifying.statusDetailVi ?? item.statusDetailVi
                )
                WordwayProgressBar(progress: 1.0, fillColor: WordwayColors.actionGreenPrimary)
                Text(verifyLine)
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.pamGoodInk)
            case .paused:
                if item.downloadedBytes > 0 && item.totalBytes > 0 {
                    let dlStr = WordwayDisplayLabels.shared.formatBytesVi(bytes: item.downloadedBytes)
                    let totalStr = WordwayDisplayLabels.shared.formatBytesVi(bytes: item.totalBytes)
                    WordwayProgressBar(
                        progress: min(1.0, max(0.0, Double(item.progressFraction))),
                        fillColor: WordwayColors.brandTangerine
                    )
                    Text("Tạm dừng \(item.percent)% (\(dlStr) / \(totalStr))")
                        .font(WordwayFonts.labelNav)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }
            case .failed(let failed):
                PackNoticeBox(text: item.errorMessageVi ?? failed.messageVi, isError: true)
            case .mirrorUnavailable(let unavailable):
                PackNoticeBox(text: unavailable.noticeVi, isError: false)
            case .installed, .notDownloaded:
                EmptyView()
            }

            if case .installed(let installed) = onEnum(of: item.stage) {
                let showActivateCore = desc.tier == ModelPackTier.coreOffline && !installed.isActiveCore
                let showSelectTts = desc.packRole == ModelPackRole.speechTts && !isPreferredTts
                let showTestTts = desc.packRole == ModelPackRole.speechTts && onTestSpeak != nil

                if showActivateCore || showSelectTts || showTestTts {
                    WordwayWrapLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                        if showActivateCore {
                            WordwayPrimaryButton(
                                text: "Kích hoạt",
                                tone: .success,
                                compact: true,
                                action: onActivate
                            )
                        } else if showSelectTts {
                            WordwayPrimaryButton(
                                text: "Chọn dùng",
                                tone: .success,
                                compact: true,
                                action: onActivate
                            )
                        }
                        if showTestTts, let onTestSpeak {
                            WordwaySecondaryButton(
                                text: isTestingTts ? "Đang phát..." : "Nghe thử",
                                icon: .speaker,
                                compact: true,
                                borderColor: isTestingTts ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                                inkColor: isTestingTts ? WordwayColors.actionOrangePrimary : WordwayColors.inkPrimary,
                                action: onTestSpeak
                            )
                            .overlay(
                                WordwayTtsPulseRing(
                                    active: isTestingTts,
                                    shape: RoundedRectangle(cornerRadius: 16, style: .continuous),
                                    tint: WordwayColors.actionOrangePrimary
                                )
                                .padding(.bottom, 3)
                            )
                        }
                    }
                }
            }
        }
        .padding(.vertical, 2)
    }
}

private struct ActiveGreenCheckCircle: View {
    var body: some View {
        ZStack {
            Circle()
                .fill(WordwayColors.actionGreenSoft)
                .frame(width: 26, height: 26)
                .overlay(
                    Circle()
                        .stroke(WordwayColors.actionGreenPrimary.opacity(0.55), lineWidth: 1.2)
                )
            WordwayIcon(
                glyph: .check,
                tint: WordwayColors.pamGoodInk,
                size: 14,
                strokeWidth: 2.6
            )
        }
        .accessibilityLabel("Đang dùng")
    }
}

private struct SettingsSelectRow<Leading: View>: View {
    let label: String
    var subtitle: String? = nil
    let value: String
    var enabled: Bool = true
    @ViewBuilder let leading: () -> Leading
    let action: () -> Void

    init(
        label: String,
        subtitle: String? = nil,
        value: String,
        enabled: Bool = true,
        @ViewBuilder leading: @escaping () -> Leading = { EmptyView() },
        action: @escaping () -> Void
    ) {
        self.label = label
        self.subtitle = subtitle
        self.value = value
        self.enabled = enabled
        self.leading = leading
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(label)
                        .font(WordwayFonts.bodyMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                    if let subtitle, !subtitle.isEmpty {
                        Text(subtitle)
                            .font(WordwayFonts.labelNav)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 6) {
                    leading()
                    Text(value)
                        .font(WordwayFonts.labelChip)
                        .foregroundColor(enabled ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                        .lineLimit(1)
                    if enabled {
                        WordwayIcon(glyph: .chevronRight, tint: WordwayColors.inkTertiary, size: 16)
                    }
                }
            }
            .padding(.vertical, 6)
            .frame(minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
    }
}

private struct SettingsPickerOptionRow<Leading: View>: View {
    let title: String
    var subtitle: String? = nil
    let selected: Bool
    @ViewBuilder let leading: () -> Leading
    let action: () -> Void

    init(
        title: String,
        subtitle: String? = nil,
        selected: Bool,
        @ViewBuilder leading: @escaping () -> Leading = { EmptyView() },
        action: @escaping () -> Void
    ) {
        self.title = title
        self.subtitle = subtitle
        self.selected = selected
        self.leading = leading
        self.action = action
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        Button(action: action) {
            HStack(spacing: 12) {
                leading()
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(selected ? WordwayColors.pamGoodInk : WordwayColors.inkPrimary)
                    if let subtitle, !subtitle.isEmpty {
                        Text(subtitle)
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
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
            .frame(minHeight: 52)
            .background(selected ? WordwayColors.heroMintBg : WordwayColors.canvasCream)
            .clipShape(shape)
            .overlay(
                shape.stroke(
                    selected ? WordwayColors.actionGreenPrimary : WordwayColors.borderCrisp,
                    lineWidth: selected ? 1.8 : 1.2
                )
            )
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct SettingsToggleRow: View {
    let title: String
    @Binding var isOn: Bool

    var body: some View {
        HStack(spacing: 12) {
            Text(title)
                .font(WordwayFonts.bodyMedium)
                .foregroundColor(WordwayColors.inkPrimary)
                .frame(maxWidth: .infinity, alignment: .leading)
            WordwayToggle(isOn: $isOn, accessibilityLabelText: title)
        }
    }
}

private struct PermissionStatusRow: View {
    let label: String
    let statusLabel: String
    let actionText: String
    let onOpenSettings: () -> Void
    let onRequest: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Button(action: onOpenSettings) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(label)
                        .font(WordwayFonts.bodyMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text(statusLabel)
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.actionOrangeInk)
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            WordwayTonalChip(text: actionText, selected: true, action: onRequest)
        }
    }
}

private struct LegalLinkRow: View {
    let text: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack {
                Text(text)
                    .font(WordwayFonts.labelButton)
                    .foregroundColor(WordwayColors.actionOrangePrimary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                WordwayIcon(glyph: .chevronRight, tint: WordwayColors.actionOrangePrimary, size: 16)
            }
            .padding(.horizontal, 4)
            .padding(.vertical, 10)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

private struct PackNoticeBox: View {
    let text: String
    let isError: Bool

    var body: some View {
        Text(text)
            .font(WordwayFonts.bodySmall)
            .foregroundColor(isError ? WordwayColors.dangerInk : WordwayColors.actionOrangeInk)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(isError ? WordwayColors.dangerSoft : WordwayColors.surfaceTonal)
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(
                        isError ? WordwayColors.dangerInk.opacity(0.25) : WordwayColors.borderTonal,
                        lineWidth: 1
                    )
            )
    }
}

private struct SettingsInlineFeedback: View {
    let text: String
    let isError: Bool

    var body: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(isError ? WordwayColors.dangerPrimary : WordwayColors.actionOrangePrimary)
                .frame(width: 7, height: 7)
            Text(text)
                .font(WordwayFonts.bodySmall)
                .foregroundColor(isError ? WordwayColors.dangerInk : WordwayColors.inkSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(isError ? WordwayColors.dangerSoft : WordwayColors.surfaceTonal)
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}
