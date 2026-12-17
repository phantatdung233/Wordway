import PhotosUI
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

/// 3-style Camera Ask stage (`AskInputStyle`: `Chụp` · `Nói` · `Nhập`) with live viewfinder,
/// pre-speech frame anchoring, streamlined inline floating text composer, gallery auto-inference,
/// unified `"Tùy chọn chụp"` sheet, and dark-glass result overlay (`ADR-0010`, `ADR-0014`, `ADR-0015`).
struct AskTabView: View {
    var store: WordwayStore
    var cameraController: IosCameraController
    var audioRecorder: IosAudioRecorderAdapter
    var speechRecognizer: IosSpeechRecognizerAdapter
    var onOpenSettings: () -> Void = {}
    var onResultsSheetOpenChanged: (Bool) -> Void = { _ in }
    var onKeyboardVisibleChanged: (Bool) -> Void = { _ in }
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @Environment(\.openURL) private var openURL
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @FocusState private var isTextInputFocused: Bool
    @State private var isSystemKeyboardVisible: Bool = false
    @State private var useLiveViewfinder: Bool = true
    @State private var isRecordingAudioFallback: Bool = false
    @State private var isVoiceSessionActive: Bool = false
    @State private var livePartialTranscript: String = ""
    @State private var liveRmsLevel: Float = 0
    @State private var flashActive: Bool = false
    @State private var flashTask: Task<Void, Never>? = nil
    @State private var voiceListenTask: Task<Void, Never>? = nil
    @State private var audioFallbackTask: Task<Void, Never>? = nil
    @State private var showCameraOptionsSheet: Bool = false
    @State private var showCropSheet: Bool = false
    @State private var showCloudConsentDialog: Bool = false
    @State private var pickedPhotoItem: PhotosPickerItem? = nil
    @State private var textDraft: String = ""
    @State private var saveCelebrationNonce: Int = 0
    @State private var hasEphemeralLiveVoiceAnchor: Bool = false
    @State private var activeToast: WordwayToastPayload? = nil
    #if canImport(UIKit)
    @State private var instantSnapshotImage: UIImage? = nil
    #endif

    private var askState: AskSessionState { store.askState }
    private var showResultOverlay: Bool { askState.showResultOverlay }
    private var inputStyle: AskInputStyle { askState.inputStyle }
    private var hapticsEnabled: Bool { store.learnerState.learner.hapticsEnabled }

    private var anchoredPhotoUri: String? {
        askState.rawPhotoUri ?? store.selectedPhotoUri
    }

    private var hasAnchoredPhoto: Bool {
        let rawBlank = askState.rawPhotoUri?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true
        let displayBlank = askState.activeDisplayPhotoUri?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true
        let storeBlank = store.selectedPhotoUri?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true
        return !rawBlank || !displayBlank || !storeBlank
    }

    private var isListeningAny: Bool {
        isVoiceSessionActive || speechRecognizer.isListening || isRecordingAudioFallback
    }

    private var activeVoiceLevel: Float {
        if speechRecognizer.isListening {
            return max(liveRmsLevel, speechRecognizer.normalizedRmsLevel)
        }
        return isRecordingAudioFallback ? audioRecorder.normalizedLevel : liveRmsLevel
    }

    private var activeTranscriptPreview: String {
        if !livePartialTranscript.isEmpty { return livePartialTranscript }
        return speechRecognizer.partialTranscript
    }

    private var effectiveKeyboardVisible: Bool {
        isSystemKeyboardVisible || isTextInputFocused
    }

    private var targetLanguageName: String {
        let lang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        return WordwayDisplayLabels.shared.targetLanguageNameVi(language: lang)
    }

    private var isOfflineAiInitializing: Bool {
        store.learnerState.processingMode == ProcessingMode.offline &&
            askState.isOfflineCoreReady &&
            store.offlineAiWarmupState == .initializing
    }

    private var isCoreAiReady: Bool {
        store.learnerState.processingMode == ProcessingMode.cloud ||
            askState.isOfflineCoreReady ||
            store.modelPacksState.isOfflineCoreReady
    }

    nonisolated private static func resolveLocalUrl(from raw: String) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if trimmed.lowercased().hasPrefix("asset://"),
           let bundledPath = IosAssetBundleResolver.resolveBundledAssetPath(uriString: trimmed) {
            return URL(fileURLWithPath: bundledPath)
        }
        if let url = URL(string: trimmed), url.isFileURL {
            return url
        }
        if FileManager.default.fileExists(atPath: trimmed) {
            return URL(fileURLWithPath: trimmed)
        }
        return nil
    }

    private static func cropObjectPhotoOffMain(from rawPhotoUri: String?) async -> String? {
        guard let rawPhotoUri, !rawPhotoUri.isEmpty else { return nil }
        #if canImport(UIKit)
        guard !rawPhotoUri.lowercased().hasPrefix("demo://") else { return rawPhotoUri }
        return await Task.detached(priority: .userInitiated) {
            if let url = Self.resolveLocalUrl(from: rawPhotoUri),
               let cropped = IosPhotoCompressor.cropSquareObjectPhoto(
                   sourceUrl: url,
                   centerX: 0.5,
                   centerY: 0.5,
                   zoom: 1.45
               ) {
                return cropped.absoluteString
            }
            return rawPhotoUri
        }.value
        #else
        return rawPhotoUri
        #endif
    }

    private func ensureAllModelsReadyOrShowNotice() -> Bool {
        if isCoreAiReady { return true }
        let items = store.modelPacksState.visibleV1Items
        let activeCore = items.filter { $0.descriptor.id == store.modelPacksState.activeCorePackId }
        let candidates = activeCore.isEmpty ? items : activeCore
        if let downloading = candidates.first(where: {
            if case .downloading = onEnum(of: $0.stage) { return true }
            return false
        }) {
            let title = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: downloading.descriptor.id)
            store.lastErrorMessage = "Đang tải \(title) (\(downloading.percent)%). Chờ tải xong hoặc chuyển sang AI đám mây."
            return false
        }
        if let verifying = candidates.first(where: {
            if case .verifying = onEnum(of: $0.stage) { return true }
            return false
        }) {
            let title = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: verifying.descriptor.id)
            store.lastErrorMessage = "Đang hoàn tất \(title). Chờ giây lát hoặc chuyển sang AI đám mây."
            return false
        }
        store.lastErrorMessage = "Cần tải xong gói Trợ lý AI ngoại tuyến trong Cài đặt hoặc chuyển sang AI đám mây."
        return false
    }

    private func captureLiveSnapshot() {
        #if canImport(UIKit)
        if instantSnapshotImage == nil &&
            !hasAnchoredPhoto &&
            cameraController.availability == .liveReady &&
            useLiveViewfinder {
            instantSnapshotImage = cameraController.capturePreviewSnapshotImage()
        }
        #endif
    }

    private func syncCameraPreviewState() {
        if showResultOverlay && !cameraController.isCapturing {
            cameraController.pausePreview()
        } else if !showResultOverlay && useLiveViewfinder && cameraController.availability == .liveReady {
            cameraController.resumePreview()
        }
    }

    private func submitPointAndSpeakAsk(
        question: String? = nil,
        capturedPhotoUri: String? = nil,
        audioUri: String? = nil
    ) {
        let cleaned = question?.trimmingCharacters(in: .whitespacesAndNewlines)
        let effectiveQuestion = (cleaned?.isEmpty == false) ? cleaned : nil
        let rawUri = capturedPhotoUri ?? anchoredPhotoUri
        hasEphemeralLiveVoiceAnchor = false
        if let rawUri {
            store.selectedPhotoUri = rawUri
            useLiveViewfinder = false
            if rawUri == askState.rawPhotoUri {
                store.core.ask.askPhoto(
                    questionText: effectiveQuestion,
                    audioUri: audioUri,
                    rawPhotoUri: nil,
                    croppedPhotoUri: nil,
                    includePhoto: true
                )
            } else {
                Task {
                    let cropped = await Self.cropObjectPhotoOffMain(from: rawUri)
                    await MainActor.run {
                        store.core.ask.askPhoto(
                            questionText: effectiveQuestion,
                            audioUri: audioUri,
                            rawPhotoUri: rawUri,
                            croppedPhotoUri: cropped,
                            includePhoto: true
                        )
                    }
                }
            }
        } else {
            store.core.ask.askPhoto(
                questionText: effectiveQuestion,
                audioUri: audioUri,
                rawPhotoUri: nil,
                croppedPhotoUri: nil,
                includePhoto: true
            )
        }
    }

    private func captureFrameIfLive(completion: @escaping (String?) -> Void) {
        let showLive = !showResultOverlay && cameraController.availability == .liveReady && useLiveViewfinder
        guard showLive else {
            completion(anchoredPhotoUri)
            return
        }
        captureLiveSnapshot()
        flashActive = true
        flashTask?.cancel()
        flashTask = Task {
            try? await Task.sleep(for: .milliseconds(140))
            guard !Task.isCancelled else { return }
            flashActive = false
        }
        Task {
            let uri = await cameraController.capturePhoto()
            if let uri {
                store.selectedPhotoUri = uri
                useLiveViewfinder = false
            } else {
                #if canImport(UIKit)
                instantSnapshotImage = nil
                #endif
            }
            completion(uri ?? anchoredPhotoUri)
        }
    }

    private func triggerSilentShutter() {
        guard !askState.isStreaming && !cameraController.isCapturing else { return }
        guard ensureAllModelsReadyOrShowNotice() else { return }
        store.playSoundEffect(.tap)
        WordwayHaptics.impact(.medium, enabled: hapticsEnabled)
        captureFrameIfLive { capturedUri in
            submitPointAndSpeakAsk(
                question: nil,
                capturedPhotoUri: capturedUri,
                audioUri: nil
            )
        }
    }

    private func triggerTapToSpeak(showLive: Bool) {
        guard !askState.isStreaming && !cameraController.isCapturing else { return }

        if isVoiceSessionActive || speechRecognizer.isListening {
            store.playSoundEffect(.tap)
            WordwayHaptics.impact(.medium, enabled: hapticsEnabled)
            store.core.speechRecognizer.stopListening()
            return
        }

        if isRecordingAudioFallback {
            store.playSoundEffect(.tap)
            WordwayHaptics.impact(.medium, enabled: hapticsEnabled)
            audioFallbackTask?.cancel()
            audioFallbackTask = nil
            isRecordingAudioFallback = false
            store.setMicrophoneDucking(false)
            let rec = audioRecorder.stopRecording()
            finishVoiceTurn(
                transcript: nil,
                audioUri: rec.audioUri
            )
            return
        }

        guard ensureAllModelsReadyOrShowNotice() else { return }
        store.playSoundEffect(.tap)
        WordwayHaptics.impact(.medium, enabled: hapticsEnabled)

        if audioRecorder.availability == .permissionRequired {
            audioRecorder.requestPermission { granted in
                if granted {
                    speechRecognizer.requestAuthorization { _ in
                        triggerTapToSpeak(showLive: showLive)
                    }
                } else {
                    store.core.ask.setStatusNotice(messageVi: "Cần cấp quyền Micro để sử dụng giọng nói.")
                }
            }
            return
        }

        if audioRecorder.availability == .denied {
            store.core.ask.setStatusNotice(messageVi: "Cần cấp quyền Micro trong Cài đặt để sử dụng giọng nói.")
            return
        }

        let startKmpSpeechCapture: (String?) -> Void = { frameUri in
            voiceListenTask?.cancel()
            isVoiceSessionActive = true
            livePartialTranscript = ""
            liveRmsLevel = 0
            store.setMicrophoneDucking(true)

            voiceListenTask = Task {
                do {
                    let result = try await store.core.speechRecognizer.listenOnce(
                        languageTag: "vi-VN",
                        onPartial: { partial in
                            Task { @MainActor in
                                livePartialTranscript = partial
                            }
                        },
                        onRmsChanged: { rms in
                            Task { @MainActor in
                                liveRmsLevel = rms.floatValue
                            }
                        }
                    )
                    guard !Task.isCancelled else {
                        await MainActor.run {
                            store.setMicrophoneDucking(false)
                        }
                        return
                    }
                    await MainActor.run {
                        isVoiceSessionActive = false
                        livePartialTranscript = ""
                        liveRmsLevel = 0
                        switch onEnum(of: result) {
                        case .transcript(let transcript):
                            store.setMicrophoneDucking(false)
                            let spoken = transcript.text.trimmingCharacters(in: .whitespacesAndNewlines)
                            if !spoken.isEmpty {
                                submitPointAndSpeakAsk(
                                    question: spoken,
                                    capturedPhotoUri: frameUri,
                                    audioUri: nil
                                )
                            } else {
                                clearEphemeralLiveVoiceAnchorIfNeeded()
                                store.core.ask.setStatusNotice(
                                    messageVi: "Chưa nghe rõ câu hỏi. Hãy thử nói lại hoặc chuyển sang Nhập."
                                )
                            }
                        case .cancelled:
                            store.setMicrophoneDucking(false)
                            clearEphemeralLiveVoiceAnchorIfNeeded()
                        case .unavailable:
                            startAudioFallbackCapture(frameUri: frameUri)
                        case .failed(let failed):
                            if failed.shouldFallbackToAudio {
                                startAudioFallbackCapture(frameUri: frameUri)
                            } else {
                                store.setMicrophoneDucking(false)
                                clearEphemeralLiveVoiceAnchorIfNeeded()
                                let trimmedReason = failed.reason.trimmingCharacters(in: .whitespacesAndNewlines)
                                let notice = trimmedReason.isEmpty
                                    ? "Chưa nghe rõ câu hỏi. Hãy thử nói lại nhé."
                                    : trimmedReason
                                store.core.ask.setStatusNotice(messageVi: notice)
                            }
                        }
                    }
                } catch {
                    // A cancelled listen (tab left / style switched / stop) must not open the mic fallback.
                    guard !Task.isCancelled else {
                        await MainActor.run {
                            store.setMicrophoneDucking(false)
                        }
                        return
                    }
                    await MainActor.run {
                        isVoiceSessionActive = false
                        livePartialTranscript = ""
                        liveRmsLevel = 0
                        startAudioFallbackCapture(frameUri: frameUri)
                    }
                }
            }
        }

        let hasAnchoredGalleryPhoto = !useLiveViewfinder && anchoredPhotoUri != nil
        let voicePlan = IosCameraCapturePlanner.planVoiceStart(
            hasAnchoredGalleryPhoto: hasAnchoredGalleryPhoto,
            isLiveCameraActive: showLive
        )
        if voicePlan.shouldCaptureLiveFrameBeforeAsr {
            // Capture and anchor live camera frame BEFORE opening ASR so moving phone won't blur.
            captureFrameIfLive { capturedUri in
                if let capturedUri {
                    hasEphemeralLiveVoiceAnchor = true
                    Task {
                        let cropped = await Self.cropObjectPhotoOffMain(from: capturedUri)
                        await MainActor.run {
                            store.core.ask.attachCapturedPhoto(
                                rawPhotoUri: capturedUri,
                                croppedPhotoUri: cropped,
                                tapNormalizedX: 0.5,
                                tapNormalizedY: 0.5,
                                triggerCutout: true
                            )
                            startKmpSpeechCapture(capturedUri)
                        }
                    }
                } else {
                    startKmpSpeechCapture(nil)
                }
            }
        } else {
            hasEphemeralLiveVoiceAnchor = false
            startKmpSpeechCapture(anchoredPhotoUri)
        }
    }

    private func submitInlineTextAsk(showLive: Bool) {
        let hasAnchored = !useLiveViewfinder && anchoredPhotoUri != nil
        let plan = IosCameraCapturePlanner.planTextSubmission(
            question: textDraft,
            includePhoto: true,
            hasAnchoredPhoto: hasAnchored,
            isLiveCameraActive: showLive
        )
        guard plan.canSubmit, !askState.isStreaming, !cameraController.isCapturing else { return }
        guard ensureAllModelsReadyOrShowNotice() else { return }

        store.playSoundEffect(.tap)
        WordwayHaptics.impact(.medium, enabled: hapticsEnabled)
        textDraft = ""

        if plan.shouldCaptureLiveFrameBeforeSubmit {
            captureFrameIfLive { capturedUri in
                if let capturedUri {
                    Task {
                        let cropped = await Self.cropObjectPhotoOffMain(from: capturedUri)
                        await MainActor.run {
                            store.core.ask.attachCapturedPhoto(
                                rawPhotoUri: capturedUri,
                                croppedPhotoUri: cropped,
                                tapNormalizedX: 0.5,
                                tapNormalizedY: 0.5,
                                triggerCutout: true
                            )
                            store.core.ask.askText(
                                questionText: plan.normalizedQuestion,
                                photoUri: capturedUri,
                                includePhoto: true
                            )
                        }
                    }
                } else {
                    store.core.ask.askText(
                        questionText: plan.normalizedQuestion,
                        photoUri: nil,
                        includePhoto: true
                    )
                }
            }
        } else {
            store.core.ask.askText(
                questionText: plan.normalizedQuestion,
                photoUri: plan.shouldAttachPhoto ? anchoredPhotoUri : nil,
                includePhoto: plan.shouldAttachPhoto
            )
        }
    }

    private func startAudioFallbackCapture(frameUri: String?) {
        audioFallbackTask?.cancel()
        store.setMicrophoneDucking(true)
        let startedMic = audioRecorder.startRecording()
        isRecordingAudioFallback = true
        let waitMs = startedMic ? 3200 : 850
        audioFallbackTask = Task {
            try? await Task.sleep(for: .milliseconds(waitMs))
            guard !Task.isCancelled else { return }
            if isRecordingAudioFallback && !askState.isStreaming {
                isRecordingAudioFallback = false
                store.setMicrophoneDucking(false)
                let rec = startedMic ? audioRecorder.stopRecording() : nil
                finishVoiceTurn(
                    transcript: nil,
                    audioUri: rec?.audioUri,
                    frameUriOverride: frameUri
                )
            }
        }
    }

    private func finishVoiceTurn(
        transcript: String?,
        audioUri: String?,
        frameUriOverride: String? = nil
    ) {
        submitPointAndSpeakAsk(
            question: transcript,
            capturedPhotoUri: frameUriOverride ?? askState.rawPhotoUri,
            audioUri: audioUri
        )
    }

    private func clearEphemeralLiveVoiceAnchorIfNeeded() {
        guard hasEphemeralLiveVoiceAnchor else { return }
        hasEphemeralLiveVoiceAnchor = false
        #if canImport(UIKit)
        instantSnapshotImage = nil
        #endif
        store.clearAttachedPhoto()
        useLiveViewfinder = true
        if cameraController.availability == .liveReady {
            cameraController.resumePreview()
        }
    }

    private func stopAllVoiceActivity() {
        voiceListenTask?.cancel()
        voiceListenTask = nil
        audioFallbackTask?.cancel()
        audioFallbackTask = nil
        isVoiceSessionActive = false
        isRecordingAudioFallback = false
        livePartialTranscript = ""
        liveRmsLevel = 0
        store.setMicrophoneDucking(false)
        store.core.speechRecognizer.cancel()
        speechRecognizer.cancel()
        audioRecorder.cancelAndRelease()
        clearEphemeralLiveVoiceAnchorIfNeeded()
    }

    private func resetToLiveCamera() {
        store.playSoundEffect(.tap)
        WordwayHaptics.selection(enabled: hapticsEnabled)
        isTextInputFocused = false
        showCropSheet = false
        showCameraOptionsSheet = false
        flashTask?.cancel()
        flashTask = nil
        hasEphemeralLiveVoiceAnchor = false
        #if canImport(UIKit)
        instantSnapshotImage = nil
        #endif
        stopAllVoiceActivity()
        store.clearAttachedPhoto()
        store.core.ask.resetToViewfinder()
        useLiveViewfinder = true
        if cameraController.availability == .liveReady {
            cameraController.resumePreview()
        }
    }

    var body: some View {
        let showLive = !showResultOverlay && cameraController.availability == .liveReady && useLiveViewfinder
        let isCameraPermissionBlocked =
            cameraController.availability == .permissionRequired
            || cameraController.availability == .permissionDenied
        let anyModal =
            showCameraOptionsSheet ||
            showCropSheet ||
            showCloudConsentDialog ||
            askState.pendingDuplicate != nil ||
            store.modelPacksState.activePrompt != nil
        let shouldShowOfflineSetupCard = IosCameraCapturePlanner.shouldShowOfflineModelSetupCard(
            isOfflineCoreReady: store.askState.isOfflineCoreReady,
            isOfflineProcessing: store.learnerState.processingMode == ProcessingMode.offline,
            isCameraPermissionBlocked: isCameraPermissionBlocked,
            isTextInputStyle: inputStyle == AskInputStyle.text
        )

        let isThinkingOverlayActive = askState.isThinkingBeforeCard

        ZStack(alignment: .top) {
            // 1. Live viewfinder or frozen frame background (ignores keyboard so preview never shifts)
            cameraBackdrop(showLive: showLive)
                .ignoresSafeArea(.keyboard)

            // 2. Top & bottom contrast scrims for crisp readability
            if !isThinkingOverlayActive {
                VStack(spacing: 0) {
                    LinearGradient(
                        colors: [Color.black.opacity(0.72), .clear],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                    .frame(height: 170)
                    Spacer()
                    LinearGradient(
                        colors: [.clear, Color.black.opacity(showResultOverlay ? 0.62 : 0.88)],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                    .frame(height: showResultOverlay ? 220 : 320)
                }
                .ignoresSafeArea()
                .allowsHitTesting(false)
            }

            // 3. Active Stage: 3D Fibonacci Dotted-Sphere Thinking Orb, Notice/Result Overlay, or Live Viewfinder
            if isThinkingOverlayActive {
                let thinkingHasPhoto = hasAnchoredPhoto || askState.inputStyle != AskInputStyle.text
                WordwayThinkingSphereOverlay(
                    stage: askState.thinkingStage ?? ThinkingStage.preparingMedia,
                    hasPhoto: thinkingHasPhoto,
                    detectedObject: askState.detectedObject,
                    lowOverheadAnimation: store.learnerState.processingMode == ProcessingMode.offline && store.isLowOverheadThinkingUi,
                    onCancel: {
                        resetToLiveCamera()
                    }
                )
            } else if showResultOverlay {
                askResultOrNoticeLayer()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                VStack(spacing: 0) {
                    topOverlayBar(showLive: showLive)

                    Group {
                        if shouldShowOfflineSetupCard {
                            firstRunOfflineModelOnboardingCard()
                        } else if (isCameraPermissionBlocked || cameraController.availability == .unavailable)
                            && !hasAnchoredPhoto
                            && !effectiveKeyboardVisible {
                            cameraPermissionPromptCard()
                        } else {
                            viewfinderReticle(showLive: showLive)
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .contentShape(Rectangle())
                    .onTapGesture {
                        if isTextInputFocused {
                            isTextInputFocused = false
                        }
                    }

                    threeStyleControlDock(showLive: showLive)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }

            // 4. Capture flash, card-save celebration burst, and floating toast
            if flashActive {
                Color.white.opacity(0.75).ignoresSafeArea()
            }
            WordwayCelebrationBurst(triggerKey: saveCelebrationNonce)
            WordwayToastOverlay(payload: activeToast) {
                activeToast = nil
            }

            // 5. Sheets & Dialogs
            if showCameraOptionsSheet {
                cameraOptionsSheet()
            }
            if showCropSheet, let srcUri = anchoredPhotoUri {
                let safeIdx = askState.candidates.isEmpty
                    ? 0
                    : min(Int(askState.selectedCandidateIndex), askState.candidates.count - 1)
                let cropHint = askState.candidates.isEmpty
                    ? (askState.detectedObject?.term ?? "")
                    : askState.candidates[safeIdx].term
                WordwayPhotoCropSheet(
                    sourceUri: srcUri,
                    termHint: cropHint,
                    showStickerCutoutOption: true,
                    onDismiss: { showCropSheet = false },
                    onApplyCroppedUri: { cropped in
                        store.core.ask.applyManualCrop(croppedPhotoUri: cropped)
                        showCropSheet = false
                    },
                    onApplyStickerUri: { stickerUri in
                        store.core.ask.applyManualSticker(stickerPhotoUri: stickerUri)
                        showCropSheet = false
                    }
                )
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
            if let dup = askState.pendingDuplicate {
                WordwayDialogOverlay(
                    title: "Từ '\(dup.existingTerm)' đã có trong Bộ thẻ",
                    message: "Nghĩa cũ: '\(dup.existingSense)'. Tạo thẻ riêng cho '\(dup.candidate.sense)' hay gộp vào thẻ cũ?",
                    confirmText: "Tạo thẻ nghĩa mới",
                    confirmTone: .burntOrange,
                    dismissText: "Gộp vào thẻ cũ",
                    badgePose: .cards,
                    headerTint: WordwayColors.heroPeachBg,
                    onConfirm: {
                        _ = store.core.ask.resolvePendingDuplicate(createSeparateSense: true)
                    },
                    onDismiss: {
                        _ = store.core.ask.resolvePendingDuplicate(createSeparateSense: false)
                    }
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
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(WordwayColors.cameraDark)
        .onAppear {
            onResultsSheetOpenChanged(showResultOverlay)
            onKeyboardVisibleChanged(effectiveKeyboardVisible)
            onSheetPresentedChanged(anyModal)
            cameraController.refreshAvailability()
            audioRecorder.refreshAvailability()
            speechRecognizer.refreshAvailability()
            syncCameraPreviewState()
        }
        .onDisappear {
            flashTask?.cancel()
            flashTask = nil
            isTextInputFocused = false
            isSystemKeyboardVisible = false
            stopAllVoiceActivity()
            cameraController.stopSession()
            onKeyboardVisibleChanged(false)
            onSheetPresentedChanged(false)
        }
        .onChange(of: showResultOverlay) { _, next in
            onResultsSheetOpenChanged(next)
            syncCameraPreviewState()
            if !next && !hasAnchoredPhoto && !cameraController.isCapturing && !isListeningAny {
                #if canImport(UIKit)
                instantSnapshotImage = nil
                #endif
            }
        }
        .onChange(of: cameraController.isCapturing) { _, _ in
            syncCameraPreviewState()
        }
        .onChange(of: effectiveKeyboardVisible) { _, visible in
            onKeyboardVisibleChanged(visible)
        }
        #if canImport(UIKit)
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in
            isSystemKeyboardVisible = true
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
            isSystemKeyboardVisible = false
        }
        #endif
        .onChange(of: anyModal) { _, next in
            onSheetPresentedChanged(next)
        }
        .onChange(of: askState.saveBurstNonce) { oldVal, newVal in
            if newVal > oldVal {
                saveCelebrationNonce += 1
                store.playSoundEffect(.cardSaved)
                WordwayHaptics.success(enabled: hapticsEnabled)
            }
        }
        .onChange(of: askState.runtimeFallbackNoticeVi) { _, notice in
            guard showResultOverlay, let msg = notice, !msg.isEmpty else { return }
            activeToast = WordwayToastPayload(text: msg, isError: false, actionLabel: nil)
            store.core.ask.dismissRuntimeFallbackNotice()
        }
        .onChange(of: askState.statusNoticeVi) { _, notice in
            guard showResultOverlay, let msg = notice, !msg.isEmpty else { return }
            activeToast = WordwayToastPayload(text: msg, isError: false, actionLabel: nil)
            store.core.ask.dismissStatusNotice()
        }
        .onChange(of: pickedPhotoItem) { _, newItem in
            guard let newItem else { return }
            let activeStyle = askState.inputStyle
            if activeStyle == AskInputStyle.photo && !isCoreAiReady {
                _ = ensureAllModelsReadyOrShowNotice()
                pickedPhotoItem = nil
                return
            }
            Task {
                #if canImport(UIKit)
                var savedResult: (rawUri: String, croppedUri: String?)? = nil
                if let data = try? await newItem.loadTransferable(type: Data.self) {
                    savedResult = await Task.detached(priority: .userInitiated) {
                        guard let uiImage = UIImage(data: data),
                              let savedUrl = IosPhotoCompressor.compressAndStripExif(image: uiImage) else {
                            return nil
                        }
                        let rawUri = savedUrl.absoluteString
                        let cropped = IosPhotoCompressor.cropSquareObjectPhoto(
                            sourceUrl: savedUrl,
                            centerX: 0.5,
                            centerY: 0.5,
                            zoom: 1.45
                        )?.absoluteString ?? rawUri
                        return (rawUri: rawUri, croppedUri: cropped)
                    }.value
                }
                #else
                let savedResult: (rawUri: String, croppedUri: String?)? = nil
                #endif
                await MainActor.run {
                    if let saved = savedResult {
                        let plan = IosCameraCapturePlanner.planGallerySelection()
                        hasEphemeralLiveVoiceAnchor = false
                        #if canImport(UIKit)
                        instantSnapshotImage = nil
                        #endif
                        store.selectedPhotoUri = saved.rawUri
                        useLiveViewfinder = !plan.shouldSwitchToStaticBackdrop
                        store.core.ask.attachCapturedPhoto(
                            rawPhotoUri: saved.rawUri,
                            croppedPhotoUri: saved.croppedUri,
                            tapNormalizedX: 0.5,
                            tapNormalizedY: 0.5,
                            triggerCutout: true
                        )
                        if activeStyle == AskInputStyle.photo && plan.shouldAutoInferImmediately {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.impact(.light, enabled: hapticsEnabled)
                            store.core.ask.askPhoto(
                                questionText: nil,
                                audioUri: nil,
                                rawPhotoUri: nil,
                                croppedPhotoUri: nil,
                                includePhoto: true
                            )
                        }
                    } else {
                        store.core.ask.setStatusNotice(messageVi: "Không đọc được ảnh vừa chọn. Hãy thử ảnh khác.")
                    }
                    pickedPhotoItem = nil
                }
            }
        }
    }

    // MARK: - Backdrop

    @ViewBuilder
    private func cameraBackdrop(showLive: Bool) -> some View {
        let liveReady = cameraController.availability == .liveReady
        let hasAnyPhoto = hasAnchoredPhoto

        ZStack {
            #if canImport(UIKit)
            if liveReady {
                IosLiveCameraPreview(controller: cameraController)
                    .ignoresSafeArea()
            } else if !hasAnyPhoto && instantSnapshotImage == nil {
                LinearGradient(
                    colors: [Color(hex: 0x1F2721), Color(hex: 0x141916)],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .ignoresSafeArea()
            } else {
                WordwayColors.cameraDark.ignoresSafeArea()
            }

            let showFrozenBackdrop = showResultOverlay || instantSnapshotImage != nil || (!showLive && hasAnyPhoto)
            if showFrozenBackdrop {
                if let photoUri = anchoredPhotoUri {
                    AskAsyncLocalImage(uriString: photoUri) { image in
                        image
                            .resizable()
                            .scaledToFill()
                            .ignoresSafeArea()
                    } placeholder: {
                        if let snap = instantSnapshotImage {
                            Image(uiImage: snap)
                                .resizable()
                                .scaledToFill()
                                .ignoresSafeArea()
                        } else {
                            WordwayColors.cameraDark.ignoresSafeArea()
                        }
                    }
                } else if let snap = instantSnapshotImage {
                    Image(uiImage: snap)
                        .resizable()
                        .scaledToFill()
                        .ignoresSafeArea()
                }
            }
            #else
            WordwayColors.cameraDark.ignoresSafeArea()
            #endif
        }
    }

    // MARK: - Top Overlay Bar

    @ViewBuilder
    private func topOverlayBar(showLive: Bool) -> some View {
        let activeLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        let isOffline = store.learnerState.processingMode == ProcessingMode.offline

        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Button {
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    showCameraOptionsSheet = true
                } label: {
                    HStack(spacing: 8) {
                        WordwayLanguageFlagIcon(isoCode: activeLang.isoCode, width: 24, height: 17)
                        Text(WordwayDisplayLabels.shared.targetLanguageNameVi(language: activeLang))
                            .font(.custom("BeVietnamPro-SemiBold", size: 13))
                            .foregroundColor(WordwayColors.inkOnDark)
                            .lineLimit(1)
                        Circle()
                            .fill(isOffline ? WordwayColors.meadowMid : WordwayColors.brandTangerine)
                            .frame(width: 7, height: 7)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .frame(minHeight: 38)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
                    .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Ngôn ngữ và chế độ AI")

                Spacer()

                Button {
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    showCameraOptionsSheet = true
                } label: {
                    WordwayIcon(glyph: .settings, tint: WordwayColors.inkOnDark, size: 18)
                        .frame(width: 40, height: 40)
                        .background(WordwayColors.cameraGlass)
                        .clipShape(Circle())
                        .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Tùy chọn chụp")
            }

            // QueuedAsk drain badge (Cloud offline parity)
            if askState.queuedAskCount > 0 {
                Button {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    store.drainQueuedAsks()
                } label: {
                    HStack(spacing: 6) {
                        WordwayIcon(glyph: .refresh, tint: WordwayColors.brandTangerine, size: 13)
                        Text("\(askState.queuedAskCount) lượt hỏi chờ gửi · Gửi ngay")
                            .font(WordwayFonts.labelChip)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkOnDark)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
                    .overlay(Capsule().stroke(WordwayColors.brandTangerine.opacity(0.8), lineWidth: 1.2))
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }

            // Quick photo chips ONLY when a photo is anchored before result overlay
            if (!showLive || hasAnchoredPhoto) && !showResultOverlay && anchoredPhotoUri != nil {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        WordwayTonalChip(
                            text: "Quay lại camera",
                            icon: .camera,
                            selected: true,
                            action: resetToLiveCamera
                        )
                        WordwayTonalChip(
                            text: "Cắt lại vật thể",
                            icon: .edit,
                            selected: false
                        ) {
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            showCropSheet = true
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.top, 10)
    }

    // MARK: - Viewfinder Reticle & Guidance

    @ViewBuilder
    private func viewfinderReticle(showLive: Bool) -> some View {
        let guidanceText: String = {
            if isOfflineAiInitializing {
                return "Đang khởi động AI ngoại tuyến..."
            }
            if hasAnchoredPhoto && inputStyle == AskInputStyle.voice {
                return "Đã ghim ảnh, bấm nói để hỏi"
            }
            switch inputStyle {
            case .photo:
                return "Đưa vật vào khung rồi chụp"
            case .text:
                return "Hướng camera rồi nhập câu hỏi"
            default:
                return "Hướng camera rồi bấm nói"
            }
        }()

        GeometryReader { geo in
            let availW = max(0, geo.size.width - 56)
            let availH = max(0, geo.size.height)
            let reticleSide = min(196, min(availW, availH - 112))
            let showReticle = !hasAnchoredPhoto && reticleSide >= 120
            let showGuidance = availH >= 76

            VStack(spacing: 14) {
                if showGuidance {
                    Group {
                        if isOfflineAiInitializing {
                            OfflineAiInitPulsePill(text: guidanceText)
                        } else {
                            Text(guidanceText)
                                .font(WordwayFonts.labelChip)
                                .foregroundColor(WordwayColors.inkOnDark)
                                .multilineTextAlignment(.center)
                                .padding(.horizontal, 16)
                                .padding(.vertical, 8)
                                .background(WordwayColors.cameraGlass)
                                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                                        .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1)
                                )
                        }
                    }
                }

                if showReticle {
                    ViewfinderReticleCanvas(
                        accentColor: isListeningAny ? WordwayColors.brandTangerine : Color.white.opacity(0.86)
                    )
                    .frame(width: reticleSide, height: reticleSide)
                }
            }
            .padding(.horizontal, 20)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    @ViewBuilder
    private func cameraPermissionPromptCard() -> some View {
        let needsPermission =
            cameraController.availability == .permissionRequired
            || cameraController.availability == .permissionDenied
        let isDenied = cameraController.availability == .permissionDenied

        ScrollView {
            VStack(spacing: 12) {
                WordwayMascotView(pose: .camera, height: 76, animated: !reduceMotion, showShadow: false)

                Text(
                    needsPermission
                        ? "Cấp quyền camera để chỉ vật và học từ trực tiếp"
                        : "Chọn ảnh từ thư viện hoặc dùng câu hỏi bằng chữ"
                )
                .font(WordwayFonts.titleMedium)
                .foregroundColor(WordwayColors.inkOnDark)
                .multilineTextAlignment(.center)

                if needsPermission {
                    WordwayPrimaryButton(
                        text: "Cấp quyền Camera",
                        icon: .camera,
                        tone: .tangerine,
                        compact: true
                    ) {
                        store.playSoundEffect(.tap)
                        if isDenied {
                            #if canImport(UIKit)
                            if let settingsUrl = URL(string: UIApplication.openSettingsURLString) {
                                openURL(settingsUrl)
                            }
                            #endif
                        } else {
                            cameraController.requestPermission { granted in
                                if granted {
                                    useLiveViewfinder = true
                                    cameraController.resumePreview()
                                    WordwayHaptics.success(enabled: hapticsEnabled)
                                }
                            }
                        }
                    }

                    PhotosPicker(selection: $pickedPhotoItem, matching: .images, photoLibrary: .shared()) {
                        HStack(spacing: 6) {
                            WordwayIcon(glyph: .photo, tint: WordwayColors.actionOrangePrimary, size: 16)
                            Text("Chọn ảnh từ thư viện")
                                .font(WordwayFonts.labelButton)
                                .foregroundColor(WordwayColors.actionOrangePrimary)
                        }
                        .padding(.horizontal, 12)
                        .frame(minHeight: 44)
                    }
                    .buttonStyle(.plain)
                } else {
                    PhotosPicker(selection: $pickedPhotoItem, matching: .images, photoLibrary: .shared()) {
                        ZStack(alignment: .top) {
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                .fill(WordwayColors.lipNeutral)
                                .frame(height: 44)
                                .offset(y: 3)
                            HStack(spacing: 7) {
                                WordwayIcon(glyph: .photo, tint: WordwayColors.inkPrimary, size: 18)
                                Text("Chọn ảnh từ thư viện")
                                    .font(WordwayFonts.labelButton)
                                    .foregroundColor(WordwayColors.inkPrimary)
                            }
                            .frame(maxWidth: .infinity)
                            .frame(height: 44)
                            .background(WordwayColors.surfaceElevated)
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 16, style: .continuous)
                                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                            )
                        }
                        .frame(height: 47)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 18)
            .background(WordwayColors.cameraGlass)
            .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 24, style: .continuous)
                    .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.2)
            )
            .padding(.horizontal, 24)
            .padding(.vertical, 12)
        }
    }

    // MARK: - 3-Style Camera Dock (Chụp · Nói · Nhập)

    @ViewBuilder
    private func threeStyleControlDock(showLive: Bool) -> some View {
        VStack(spacing: effectiveKeyboardVisible ? 6 : 10) {
            if let notice = askState.statusNoticeVi, !notice.isEmpty {
                Text(notice)
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkOnDark)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1)
                    )
            }

            if isListeningAny {
                VStack(spacing: 8) {
                    Text(activeTranscriptPreview.isEmpty ? "Đang nghe... nói xong tự xử lý" : activeTranscriptPreview)
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkOnDark)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)

                    HStack(spacing: 12) {
                        Button {
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            stopAllVoiceActivity()
                        } label: {
                            WordwayIcon(glyph: .close, tint: WordwayColors.inkOnDark, size: 18)
                                .frame(width: 44, height: 44)
                                .background(WordwayColors.dangerPrimary)
                                .clipShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Hủy nghe giọng nói")

                        WordwayLiveVoiceWaveformBar(amplitude: activeVoiceLevel, height: 34)
                            .frame(maxWidth: .infinity)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 28, style: .continuous)
                            .stroke(WordwayColors.brandTangerine, lineWidth: 1.5)
                    )
                }
            }

            AskInputStylePillBar(
                selectedStyle: inputStyle,
                compact: effectiveKeyboardVisible,
                onSelectStyle: { nextStyle in
                    if nextStyle != inputStyle {
                        if isListeningAny && nextStyle != AskInputStyle.voice {
                            stopAllVoiceActivity()
                        }
                        if nextStyle != AskInputStyle.text {
                            isTextInputFocused = false
                        }
                        store.playSoundEffect(.tap)
                        WordwayHaptics.selection(enabled: hapticsEnabled)
                        store.setAskInputStyle(nextStyle)
                    }
                }
            )

            Group {
                switch inputStyle {
                case .photo:
                    HStack(spacing: 0) {
                        cameraDockGalleryAction()
                            .frame(maxWidth: .infinity)

                        VStack(spacing: 5) {
                            Button(action: triggerSilentShutter) {
                                ZStack {
                                    Circle()
                                        .fill(Color.white.opacity(0.22))
                                        .frame(width: 78, height: 78)
                                        .overlay(Circle().stroke(Color.white, lineWidth: 3))
                                    Circle()
                                        .fill(WordwayColors.brandTangerine)
                                        .frame(width: 66, height: 66)
                                    WordwayIcon(glyph: .camera, tint: WordwayColors.inkPrimary, size: 30)
                                }
                            }
                            .buttonStyle(.plain)
                            .disabled(cameraController.isCapturing)
                            .accessibilityLabel("Chụp ảnh hỏi từ ngay")

                            let shutterLabel: String = {
                                if cameraController.isCapturing { return "Đang chụp..." }
                                if isOfflineAiInitializing { return "Đang bật AI..." }
                                return "Chụp ngay"
                            }()
                            Text(shutterLabel)
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkOnDark)
                        }
                        .frame(maxWidth: .infinity)

                        Color.clear
                            .frame(height: 50)
                            .frame(maxWidth: .infinity)
                            .accessibilityHidden(true)
                    }

                case .voice:
                    HStack(spacing: 0) {
                        cameraDockGalleryAction()
                            .frame(maxWidth: .infinity)

                        VStack(spacing: 5) {
                            Button {
                                triggerTapToSpeak(showLive: showLive)
                            } label: {
                                ZStack {
                                    Circle()
                                        .fill(isListeningAny ? WordwayColors.actionGreenPrimary : WordwayColors.actionOrangePrimary)
                                        .frame(width: 78, height: 78)
                                        .overlay(Circle().stroke(Color.white, lineWidth: 3))
                                    WordwayIcon(glyph: .mic, tint: WordwayColors.inkOnDark, size: 32)
                                }
                            }
                            .buttonStyle(.plain)
                            .disabled(cameraController.isCapturing)
                            .accessibilityLabel(isListeningAny ? "Dừng nghe câu hỏi" : "Chạm để nói câu hỏi")

                            Text(isListeningAny ? "Đang nghe..." : "Chạm để nói")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkOnDark)
                        }
                        .frame(maxWidth: .infinity)

                        Color.clear
                            .frame(height: 50)
                            .frame(maxWidth: .infinity)
                            .accessibilityHidden(true)
                    }

                default:
                    compactInlineTextComposer(showLive: showLive)
                }
            }
            .frame(minHeight: effectiveKeyboardVisible ? nil : 128)
        }
        .padding(.horizontal, 16)
        .padding(.bottom, effectiveKeyboardVisible ? 8 : 92)
        .animation(.easeInOut(duration: 0.22), value: effectiveKeyboardVisible)
    }

    @ViewBuilder
    private func cameraDockGalleryAction() -> some View {
        PhotosPicker(selection: $pickedPhotoItem, matching: .images, photoLibrary: .shared()) {
            VStack(spacing: 5) {
                ZStack {
                    Circle()
                        .fill(hasAnchoredPhoto ? WordwayColors.brandTangerine : WordwayColors.cameraGlass)
                        .frame(width: 48, height: 48)
                        .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5))
                    WordwayIcon(
                        glyph: .photo,
                        tint: hasAnchoredPhoto ? WordwayColors.inkPrimary : WordwayColors.inkOnDark,
                        size: 21
                    )
                }
                Text("Thư viện")
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkOnDark.opacity(0.9))
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Chọn ảnh từ thư viện")
    }

    @ViewBuilder
    private func compactInlineTextComposer(showLive: Bool) -> some View {
        let darkGlassSurface = Color(hex: 0x1A1512, alpha: 0.88)
        let darkGlassBorder = Color.white.opacity(0.16)
        let darkFieldSurface = Color.white.opacity(0.08)
        let warmCreamInk = Color(hex: 0xFBF8F3)
        let mutedCreamInk = Color(hex: 0xFBF8F3, alpha: 0.70)
        let canSend = !textDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !askState.isStreaming
            && !cameraController.isCapturing

        HStack(spacing: 8) {
            PhotosPicker(selection: $pickedPhotoItem, matching: .images, photoLibrary: .shared()) {
                ZStack {
                    Circle()
                        .fill(hasAnchoredPhoto ? WordwayColors.brandTangerine : Color.white.opacity(0.12))
                        .frame(width: 38, height: 38)
                        .overlay(
                            Circle().stroke(
                                hasAnchoredPhoto ? WordwayColors.brandTangerineBorder : WordwayColors.cameraGlassStroke,
                                lineWidth: 1
                            )
                        )
                    WordwayIcon(
                        glyph: .photo,
                        tint: hasAnchoredPhoto ? WordwayColors.inkPrimary : warmCreamInk,
                        size: 18
                    )
                }
                .frame(width: 44, height: 44)
                .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .disabled(cameraController.isCapturing)
            .accessibilityLabel("Chọn ảnh từ thư viện")

            TextField(
                "",
                text: $textDraft,
                prompt: Text(hasAnchoredPhoto ? "Hỏi về ảnh này..." : "Hỏi bằng \(targetLanguageName)...")
                    .foregroundColor(mutedCreamInk)
            )
            .font(WordwayFonts.bodyMedium)
            .foregroundColor(warmCreamInk)
            .tint(WordwayColors.brandTangerine)
            .focused($isTextInputFocused)
            .submitLabel(.send)
            .onSubmit {
                isTextInputFocused = false
                submitInlineTextAsk(showLive: showLive)
            }
            .padding(.horizontal, 13)
            .padding(.vertical, 9)
            .frame(minHeight: 42)
            .background(darkFieldSurface)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(darkGlassBorder, lineWidth: 1)
            )

            Button {
                isTextInputFocused = false
                submitInlineTextAsk(showLive: showLive)
            } label: {
                ZStack {
                    Circle()
                        .fill(canSend ? WordwayColors.actionOrangePrimary : Color.white.opacity(0.14))
                        .frame(width: 38, height: 38)
                    WordwayIcon(
                        glyph: .forward,
                        tint: canSend ? WordwayColors.inkOnDark : mutedCreamInk,
                        size: 18
                    )
                }
                .frame(width: 44, height: 44)
                .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .disabled(!canSend)
            .accessibilityLabel("Gửi câu hỏi")
        }
        .padding(8)
        .background(darkGlassSurface)
        .clipShape(RoundedRectangle(cornerRadius: 26, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 26, style: .continuous)
                .stroke(darkGlassBorder, lineWidth: 1)
        )
    }

    // MARK: - Result & Notice Overlays

    @ViewBuilder
    private func askResultOrNoticeLayer() -> some View {
        switch onEnum(of: askState.phase) {
        case .queued:
            askNoticeOnlyOverlay(
                messageVi: "Không kết nối được AI đám mây. Kiểm tra mạng hoặc chuyển sang chế độ Ngoại tuyến.",
                isError: true
            )

        case .failed(let failed):
            let msg = failed.messageVi.trimmingCharacters(in: .whitespacesAndNewlines)
            askNoticeOnlyOverlay(
                messageVi: msg.isEmpty ? "Không thể xử lý câu hỏi lúc này. Hãy thử chụp ảnh mới." : msg,
                isError: true
            )

        case .answered(let answered):
            singleVocabAskResultOverlay(
                segments: answered.segments,
                completedResponse: answered.response,
                candidates: answered.candidates
            )

        case .viewfinder, .thinking:
            EmptyView()
        }
    }

    @ViewBuilder
    private func askNoticeOnlyOverlay(messageVi: String, isError: Bool) -> some View {
        let accentBorder = isError
            ? WordwayColors.dangerPrimary.opacity(0.72)
            : WordwayColors.brandTangerine.opacity(0.72)
        VStack(spacing: 12) {
            Spacer()
            HStack(spacing: 12) {
                Circle()
                    .fill(
                        isError
                            ? WordwayColors.dangerPrimary.opacity(0.24)
                            : WordwayColors.brandTangerine.opacity(0.24)
                    )
                    .frame(width: 36, height: 36)
                    .overlay(
                        WordwayIcon(
                            glyph: isError ? .close : .sparkle,
                            tint: isError ? Color(hex: 0xFFB4AB) : WordwayColors.brandTangerine,
                            size: 18
                        )
                    )
                Text(messageVi)
                    .font(WordwayFonts.bodyMedium)
                    .foregroundColor(WordwayColors.inkOnDark)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 14)
            .background(Color(hex: 0x1A1512, alpha: 0.88))
            .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .stroke(accentBorder, lineWidth: 1.5)
            )

            WordwayPrimaryButton(
                text: "Hỏi ảnh mới",
                icon: .camera,
                tone: .tangerine,
                action: resetToLiveCamera
            )
        }
        .padding(.horizontal, 16)
        .padding(.top, 20)
        .padding(.bottom, 32)
    }

    @ViewBuilder
    private func singleVocabAskResultOverlay(
        segments: [ResponseSegment],
        completedResponse: Response?,
        candidates: [CardCandidate]
    ) -> some View {
        let activeTrackLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        let targetLang = LanguageCode.companion.fromIsoCode(isoCode: activeTrackLang.isoCode)
        let safeIndex = candidates.isEmpty ? -1 : min(max(0, Int(askState.selectedCandidateIndex)), candidates.count - 1)
        let activeCandidate: CardCandidate? = safeIndex >= 0 ? candidates[safeIndex] : nil
        let displayPhotoUri = askState.activeCardPhotoUri ?? store.selectedPhotoUri
        let canRecrop = anchoredPhotoUri != nil
        let isOffline = store.learnerState.processingMode == ProcessingMode.offline
        let persona = store.learnerState.learner.persona
        let hasTtsWarning = !askState.ttsState.warnings.isEmpty
        let explanationNote = WordwayUiTextFormatters.shared.buildDedupedAskNote(
            segments: segments,
            candidate: activeCandidate
        )
        let bubbleText = buildAskResultBubbleText(
            segments: segments,
            explanationNote: explanationNote,
            candidate: activeCandidate,
            targetLang: targetLang
        )
        let ttsStatusLabel: String = {
            if hasTtsWarning {
                return "Chưa có giọng đọc ngoại tuyến"
            }
            if store.lastTtsEngineUsed == ModelPackCatalog.shared.SPEECH_TTS_SUPERTONIC3_PACK_ID {
                return "Giọng đọc ngoại tuyến"
            }
            return "Giọng đọc iOS"
        }()

        let darkSheetSurface = Color(hex: 0x1D1917, alpha: 0.96)
        let darkCardSurface = Color(hex: 0x282320)
        let darkExampleSurface = Color(hex: 0x332D29)
        let darkSubtleBorder = Color.white.opacity(0.10)
        let mutedDarkInk = Color(hex: 0xB5ACA4)
        let secondaryDarkInk = Color(hex: 0xD9D1C9)
        let sheetShape = UnevenRoundedRectangle(
            topLeadingRadius: 28,
            bottomLeadingRadius: 0,
            bottomTrailingRadius: 0,
            topTrailingRadius: 28,
            style: .continuous
        )

        VStack(spacing: 0) {
            // 1. Top Floating Tutor Explanation Bubble
            VStack(alignment: .leading, spacing: 8) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        Button {
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            showCameraOptionsSheet = true
                        } label: {
                            Text(persona.displayNameVi)
                                .font(.custom("Nunito-ExtraBold", size: 12, relativeTo: .caption))
                                .foregroundColor(WordwayColors.inkOnDark)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 6)
                                .background(WordwayColors.actionOrangePrimary)
                                .clipShape(Capsule())
                                .overlay(Capsule().stroke(Color.white.opacity(0.18), lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Phong cách gia sư: \(persona.displayNameVi)")

                        Button {
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            showCameraOptionsSheet = true
                        } label: {
                            HStack(spacing: 5) {
                                Text("Việt")
                                    .font(.custom("Nunito-ExtraBold", size: 12, relativeTo: .caption))
                                    .foregroundColor(WordwayColors.inkOnDark)
                                WordwayIcon(glyph: .forward, tint: WordwayColors.inkOnDark, size: 12, strokeWidth: 1.8)
                                Text(targetLanguageName)
                                    .font(.custom("Nunito-ExtraBold", size: 12, relativeTo: .caption))
                                    .foregroundColor(WordwayColors.inkOnDark)
                            }
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(Color(hex: 0x1D5FA8, alpha: 0.85))
                            .clipShape(Capsule())
                            .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Ngôn ngữ: Việt sang \(targetLanguageName)")
                    }
                }

                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 10) {
                        HStack(spacing: 10) {
                            HStack(spacing: 5) {
                                Circle()
                                    .fill(isOffline ? WordwayColors.meadowMid : WordwayColors.brandTangerine)
                                    .frame(width: 7, height: 7)
                                Text(isOffline ? "AI ngoại tuyến" : "AI đám mây")
                                    .font(WordwayFonts.labelNav)
                                    .foregroundColor(mutedDarkInk)
                                    .lineLimit(1)
                            }
                            HStack(spacing: 5) {
                                Circle()
                                    .fill(hasTtsWarning ? WordwayColors.brandTangerine : WordwayColors.meadowMid)
                                    .frame(width: 7, height: 7)
                                Text(ttsStatusLabel)
                                    .font(WordwayFonts.labelNav)
                                    .foregroundColor(mutedDarkInk)
                                    .lineLimit(1)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)

                        if completedResponse != nil || activeCandidate != nil {
                            let replayActive: Bool = {
                                if let resp = completedResponse {
                                    return store.isResponseReplayActive(responseId: resp.responseId)
                                }
                                if let cand = activeCandidate {
                                    return store.isUtteranceActive(text: cand.term, language: targetLang)
                                }
                                return false
                            }()
                            Button {
                                WordwayHaptics.selection(enabled: hapticsEnabled)
                                if replayActive {
                                    store.stopSpeaking()
                                } else if completedResponse != nil {
                                    store.core.ask.replayResponse()
                                } else if let cand = activeCandidate {
                                    store.speakText(cand.term, language: targetLang)
                                }
                            } label: {
                                Circle()
                                    .fill(replayActive ? WordwayColors.actionOrangePrimary : WordwayColors.accentBlueInk)
                                    .frame(width: 44, height: 44)
                                    .overlay(Circle().stroke(Color.white.opacity(0.22), lineWidth: 1))
                                    .overlay(
                                        WordwayIcon(
                                            glyph: replayActive ? .pause : .play,
                                            tint: WordwayColors.inkOnDark,
                                            size: 18
                                        )
                                    )
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(replayActive ? "Dừng đọc giải thích" : "Nghe giải thích")
                        }
                    }

                    ExpandableAskBubbleView(attributedText: bubbleText)
                        .id("\(completedResponse?.responseId ?? "live")|\(activeCandidate?.term ?? "")")
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 12)
                .background(Color(hex: 0x1A1512, alpha: 0.90))
                .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1)
                )
            }
            .padding(.horizontal, 14)
            .padding(.top, 8)

            // 2. Open middle stage so captured scene remains clearly visible
            Spacer(minLength: 16)

            // 3. Dark Bottom Sheet: "Từ vựng tìm thấy" + tilted sticker/photo card + example + save CTA
            VStack(alignment: .leading, spacing: 10) {
                ZStack {
                    Text(activeCandidate != nil ? "Từ vựng tìm thấy" : "Giải thích nhanh")
                        .font(.custom("Nunito-ExtraBold", size: 16, relativeTo: .headline))
                        .foregroundColor(WordwayColors.inkOnDark)

                    HStack {
                        Spacer()
                        Button(action: resetToLiveCamera) {
                            ZStack {
                                Circle()
                                    .fill(Color.white.opacity(0.12))
                                    .frame(width: 34, height: 34)
                                    .overlay(Circle().stroke(Color.white.opacity(0.16), lineWidth: 1))
                                WordwayIcon(glyph: .close, tint: WordwayColors.inkOnDark, size: 16)
                            }
                            .frame(width: 44, height: 44)
                            .contentShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Đóng kết quả")
                    }
                }

                if hasTtsWarning {
                    Button {
                        store.core.ask.clearTtsWarnings()
                    } label: {
                        Text("Chưa sẵn sàng giọng đọc ngoại tuyến cho ngôn ngữ này.")
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.brandTangerine)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(Color(hex: 0x33271D))
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .stroke(WordwayColors.brandTangerine.opacity(0.4), lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)
                }

                if candidates.count > 1 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(Array(candidates.enumerated()), id: \.offset) { idx, item in
                                let isSelected = idx == safeIndex
                                Button {
                                    WordwayHaptics.selection(enabled: hapticsEnabled)
                                    store.core.ask.selectCandidate(index: Int32(idx))
                                } label: {
                                    Text(item.term)
                                        .font(WordwayFonts.labelChip)
                                        .fontWeight(isSelected ? .heavy : .semibold)
                                        .foregroundColor(WordwayColors.inkOnDark)
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 6)
                                        .background(isSelected ? WordwayColors.actionOrangePrimary : darkExampleSurface)
                                        .clipShape(Capsule())
                                        .overlay(
                                            Capsule().stroke(
                                                isSelected ? WordwayColors.brandTangerine : darkSubtleBorder,
                                                lineWidth: 1
                                            )
                                        )
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }

                if let candidate = activeCandidate {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(alignment: .center, spacing: 14) {
                            resultCropSlot(
                                photoUri: displayPhotoUri,
                                term: candidate.term,
                                isSticker: askState.isActiveCardSticker
                                    || IosMagicTouchStickerProcessor.isStickerPhotoUri(displayPhotoUri),
                                canRecrop: canRecrop
                            )

                            VStack(alignment: .leading, spacing: 3) {
                                Text(candidate.term)
                                    .font(.custom("Nunito-ExtraBold", size: 22, relativeTo: .title2))
                                    .foregroundColor(WordwayColors.inkOnDark)
                                if !candidate.phonetic.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    Text(candidate.phonetic)
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(mutedDarkInk)
                                }
                                Text(candidate.sense)
                                    .font(WordwayFonts.titleSmall)
                                    .foregroundColor(secondaryDarkInk)
                                    .lineLimit(2)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            let wordSpeaking = store.isTermSpeaking(candidate.term)
                            Button {
                                WordwayHaptics.selection(enabled: hapticsEnabled)
                                store.speakText(candidate.term, language: targetLang)
                            } label: {
                                Circle()
                                    .fill(wordSpeaking ? WordwayColors.surfaceWarmActive : WordwayColors.heroPeachBg)
                                    .frame(width: 44, height: 44)
                                    .overlay(
                                        Circle().stroke(
                                            wordSpeaking ? WordwayColors.actionOrangePrimary : WordwayColors.borderTonal,
                                            lineWidth: wordSpeaking ? 2 : 1.5
                                        )
                                    )
                                    .overlay(
                                        WordwaySpeakerGlyph(
                                            isActive: wordSpeaking,
                                            tint: WordwayColors.actionOrangePrimary,
                                            iconSize: 19
                                        )
                                    )
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Nghe phát âm từ")
                        }

                        // Nested Bilingual Example Container
                        let highlightedExample = buildHighlightedExampleText(
                            exampleTarget: candidate.example.target,
                            term: candidate.term
                        )
                        let exampleSpeaking = store.isUtteranceActive(
                            text: candidate.example.target,
                            language: targetLang
                        )
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(highlightedExample)
                                    .lineSpacing(3)
                                Text(candidate.example.native)
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(mutedDarkInk)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            Button {
                                WordwayHaptics.selection(enabled: hapticsEnabled)
                                store.speakText(candidate.example.target, language: targetLang)
                            } label: {
                                Circle()
                                    .fill(WordwayColors.actionOrangePrimary.opacity(exampleSpeaking ? 0.42 : 0.24))
                                    .frame(width: 44, height: 44)
                                    .overlay(
                                        Circle().stroke(
                                            exampleSpeaking
                                                ? WordwayColors.brandTangerine
                                                : WordwayColors.brandTangerine.opacity(0.45),
                                            lineWidth: exampleSpeaking ? 1.5 : 1
                                        )
                                    )
                                    .overlay(
                                        WordwaySpeakerGlyph(
                                            isActive: exampleSpeaking,
                                            tint: WordwayColors.brandTangerine,
                                            iconSize: 18
                                        )
                                    )
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Nghe câu ví dụ")
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 12)
                        .background(darkExampleSurface)
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                .stroke(darkSubtleBorder, lineWidth: 1)
                        )

                        let isSaved = askState.savedCardIdsByTerm[candidate.term] != nil
                        if isSaved {
                            HStack(spacing: 8) {
                                WordwayIcon(glyph: .check, tint: WordwayColors.inkOnDark, size: 18)
                                Text("Đã lưu")
                                    .font(WordwayFonts.labelButton)
                                    .foregroundColor(WordwayColors.inkOnDark)
                            }
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .background(WordwayColors.actionGreenPrimary)
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 16, style: .continuous)
                                    .stroke(WordwayColors.actionGreenLip, lineWidth: 1)
                            )
                        } else {
                            WordwayPrimaryButton(
                                text: "Lưu vào Bộ thẻ",
                                icon: .check,
                                tone: .burntOrange,
                                compact: true
                            ) {
                                _ = store.core.ask.saveCandidate(
                                    candidate: candidate,
                                    resolution: DuplicateResolutionPromptOnSenseMismatch.shared,
                                    photoUriOverride: displayPhotoUri
                                )
                            }
                        }
                    }
                    .padding(14)
                    .background(darkCardSurface)
                    .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 22, style: .continuous)
                            .stroke(darkSubtleBorder, lineWidth: 1)
                    )
                } else {
                    WordwayPrimaryButton(
                        text: "Hỏi ảnh mới",
                        icon: .camera,
                        tone: .burntOrange,
                        compact: true,
                        action: resetToLiveCamera
                    )
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 12)
            .padding(.bottom, 14)
            .frame(maxWidth: .infinity)
            .background(darkSheetSurface)
            .clipShape(sheetShape)
            .overlay(sheetShape.stroke(darkSubtleBorder, lineWidth: 1))
            .background(darkSheetSurface.ignoresSafeArea(edges: .bottom))
        }
    }

    @ViewBuilder
    private func resultCropSlot(
        photoUri: String?,
        term: String,
        isSticker: Bool,
        canRecrop: Bool
    ) -> some View {
        let slotContent = ZStack(alignment: .bottomTrailing) {
            ZStack {
                AskAsyncLocalImage(uriString: photoUri) { image in
                    if isSticker {
                        image
                            .resizable()
                            .scaledToFit()
                            .frame(width: 78, height: 78)
                    } else {
                        image
                            .resizable()
                            .scaledToFill()
                            .frame(width: 74, height: 74)
                            .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
                            .padding(2)
                            .background(Color.white)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .stroke(Color.white, lineWidth: 3)
                            )
                            .shadow(color: Color.black.opacity(0.28), radius: 6, x: 0, y: 3)
                    }
                } placeholder: {
                    let monogramShape = RoundedRectangle(cornerRadius: 16, style: .continuous)
                    ZStack {
                        monogramShape.fill(WordwayColors.heroPeachBg)
                        Text(WordwayUiTextFormatters.shared.monogramInitialFor(label: term))
                            .font(.custom("Nunito-ExtraBold", size: 22, relativeTo: .title2))
                            .foregroundColor(WordwayColors.actionOrangeInk)
                    }
                    .frame(width: 78, height: 78)
                    .overlay(monogramShape.stroke(Color.white, lineWidth: 2.5))
                    .shadow(color: Color.black.opacity(0.22), radius: 4, x: 0, y: 2)
                }
            }
            .frame(width: 78, height: 78)
            .rotationEffect(.degrees(-2.5))
            .frame(width: 88, height: 88)

            if canRecrop {
                Circle()
                    .fill(Color.white)
                    .frame(width: 28, height: 28)
                    .overlay(Circle().stroke(WordwayColors.accentBlueInk, lineWidth: 1.5))
                    .overlay(WordwayIcon(glyph: .edit, tint: WordwayColors.accentBlueInk, size: 13))
                    .shadow(color: Color.black.opacity(0.22), radius: 3, x: 0, y: 2)
            }
        }
        .frame(width: 88, height: 88)

        if canRecrop {
            Button {
                WordwayHaptics.selection(enabled: hapticsEnabled)
                showCropSheet = true
            } label: {
                slotContent
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Chạm để cắt lại vật thể hoặc tách nhãn dán")
        } else {
            slotContent
        }
    }

    // MARK: - Unified Camera Options Sheet ("Tùy chọn chụp")

    @ViewBuilder
    private func cameraOptionsSheet() -> some View {
        let activeLanguage = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        let isOffline = store.learnerState.processingMode == ProcessingMode.offline
        let isCloudEnabled = store.endpointConfig.isCloudEnabled
        let personas: [Persona] = [.buddy, .coach, .traveler]

        WordwayBottomSheetOverlay(
            title: "Tùy chọn chụp",
            subtitle: "Chế độ AI, ngôn ngữ và phong cách gia sư",
            badgeIcon: .settings,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { showCameraOptionsSheet = false }
        ) {
            VStack(alignment: .leading, spacing: 14) {
                Text("Chế độ xử lý AI")
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)

                HStack(spacing: 8) {
                    CameraOptionPillCard(
                        title: "Ngoại tuyến",
                        subtitle: "Trên máy",
                        selected: isOffline,
                        enabled: true
                    ) {
                        store.playSoundEffect(.tap)
                        WordwayHaptics.impact(.light, enabled: hapticsEnabled)
                        switch onEnum(of: store.core.learner.setProcessingMode(mode: ProcessingMode.offline)) {
                        case .succeeded:
                            break
                        case .failed(let failed):
                            store.lastErrorMessage = failed.messageVi
                        }
                        if store.learnerState.isCloudConsentActive {
                            store.withdrawCloudConsent()
                        }
                        showCameraOptionsSheet = false
                    }

                    CameraOptionPillCard(
                        title: "AI đám mây",
                        subtitle: "Nhanh khi có mạng",
                        selected: !isOffline,
                        enabled: isCloudEnabled
                    ) {
                        store.playSoundEffect(.tap)
                        WordwayHaptics.impact(.light, enabled: hapticsEnabled)
                        showCameraOptionsSheet = false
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

                WordwayDivider()

                Text("Ngôn ngữ đang học")
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(WordwayDisplayLabels.shared.supportedV1TargetLanguages, id: \.isoCode) { lang in
                            CameraLanguageFlagChip(
                                language: lang,
                                selected: activeLanguage == lang
                            ) {
                                store.playSoundEffect(.tap)
                                WordwayHaptics.impact(.light, enabled: hapticsEnabled)
                                store.stopSpeaking()
                                if let existing = store.learnerState.tracks.first(where: { $0.targetLanguage == lang }) {
                                    switch onEnum(of: store.core.learner.switchActiveTrack(trackId: existing.id)) {
                                    case .succeeded:
                                        break
                                    case .failed(let failed):
                                        store.lastErrorMessage = failed.messageVi
                                    }
                                } else {
                                    let outcome = store.core.learner.createTrack(
                                        targetLanguage: lang,
                                        level: Level.a1,
                                        dailyReviewCap: WordwayCore.companion.DEFAULT_DAILY_REVIEW_CAP,
                                        activate: true
                                    )
                                    switch onEnum(of: outcome) {
                                    case .succeeded:
                                        break
                                    case .failed(let failed):
                                        store.lastErrorMessage = failed.messageVi
                                    }
                                }
                            }
                        }
                    }
                }

                WordwayDivider()

                Text("Phong cách gia sư")
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)

                VStack(spacing: 10) {
                    ForEach(personas, id: \.name) { option in
                        AskPickerOptionRow(
                            title: option.displayNameVi,
                            subtitle: option.descriptionVi,
                            selected: store.learnerState.learner.persona == option,
                            unselectedGlyph: .dialogue
                        ) {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.impact(.light, enabled: hapticsEnabled)
                            store.setPersona(option)
                            showCameraOptionsSheet = false
                        }
                    }
                }
            }
        } footerContent: {
            EmptyView()
        }
    }

    // MARK: - Offline AI Model Setup Card

    @ViewBuilder
    private func cloudFallbackOnboardingButton() -> some View {
        if store.endpointConfig.isCloudEnabled {
            WordwaySecondaryButton(text: "Dùng ngay bằng AI đám mây", compact: true) {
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

    @ViewBuilder
    private func firstRunOfflineModelOnboardingCard() -> some View {
        switch onEnum(of: store.modelPacksState.offlineSetupBanner) {
        case .hidden:
            EmptyView()

        case .needsDownload(let banner):
            let totalBytes = max(1, banner.totalBytes)
            let totalSizeLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: totalBytes)
            let progress = Double(
                ModelPackUiModelsKt.downloadProgressFraction(
                    downloadedBytes: banner.downloadedBytes,
                    totalBytes: banner.totalBytes
                )
            )
            let percent = Int(
                ModelPackUiModelsKt.downloadPercent(
                    downloadedBytes: banner.downloadedBytes,
                    totalBytes: banner.totalBytes
                )
            )
            let ctaLabel: String = {
                if banner.isResume { return "Tiếp tục tải gói AI" }
                if let err = banner.errorMessageVi, !err.isEmpty { return "Thử tải lại gói AI" }
                return "Tải gói AI (~\(totalSizeLabel))"
            }()

            onboardingCardContainer(totalSizeLabel: totalSizeLabel) {
                if banner.downloadedBytes > 0 {
                    WordwayProgressBar(
                        progress: progress,
                        fillColor: WordwayColors.actionOrangePrimary
                    )
                    let downloadedLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: banner.downloadedBytes)
                    Text("\(downloadedLabel) / \(totalSizeLabel) (\(percent)%)")
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }

                if let err = banner.errorMessageVi, !err.isEmpty {
                    Text(err)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.dangerInk)
                        .multilineTextAlignment(.center)
                }

                WordwayPrimaryButton(
                    text: ctaLabel,
                    icon: .forward,
                    tone: .tangerine,
                    compact: true
                ) {
                    switch onEnum(
                        of: store.core.modelPacks.downloadPack(
                            packId: banner.packId,
                            allowCellularOverride: nil
                        )
                    ) {
                    case .failed(let failed):
                        store.lastErrorMessage = failed.messageVi
                    case .started, .alreadyInstalled, .alreadyDownloading, .promptRequired:
                        break
                    }
                }

                cloudFallbackOnboardingButton()
            }

        case .downloading(let banner):
            let totalSizeLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: max(1, banner.totalBytes))
            let downloadedLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: banner.downloadedBytes)
            let statusTail = WordwayUiTextFormatters.shared.formatPackDownloadStatusVi(
                statusDetailVi: banner.statusDetailVi,
                speedBytesPerSec: banner.speedBytesPerSec,
                etaSeconds: banner.etaSeconds
            )

            onboardingCardContainer(totalSizeLabel: totalSizeLabel) {
                WordwayProgressBar(
                    progress: min(1.0, max(0.0, Double(banner.progressFraction))),
                    fillColor: WordwayColors.actionOrangePrimary
                )
                Text("\(banner.percent)% (\(downloadedLabel) / \(totalSizeLabel)) \(statusTail)")
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.center)

                WordwaySecondaryButton(text: "Tạm dừng tải", compact: true) {
                    _ = store.core.modelPacks.pauseDownload(packId: banner.packId)
                }

                cloudFallbackOnboardingButton()
            }

        case .verifying(let banner):
            let totalSizeLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: max(1, banner.totalBytes))
            let verifyLine = WordwayUiTextFormatters.shared.formatPackVerifyStatusVi(
                statusDetailVi: banner.statusDetailVi
            )

            onboardingCardContainer(totalSizeLabel: totalSizeLabel) {
                WordwayProgressBar(
                    progress: 1.0,
                    fillColor: WordwayColors.actionGreenPrimary
                )
                Text(verifyLine)
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.pamGoodInk)
                    .multilineTextAlignment(.center)

                WordwaySecondaryButton(text: "Tạm dừng tải", compact: true) {
                    _ = store.core.modelPacks.pauseDownload(packId: banner.packId)
                }
            }
        }
    }

    @ViewBuilder
    private func onboardingCardContainer<Content: View>(
        totalSizeLabel: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        ScrollView {
            VStack(spacing: 10) {
                WordwayMascotView(pose: .camera, height: 78, animated: !reduceMotion, showShadow: false)
                Text("Tải gói AI để học ngoại tuyến")
                    .font(WordwayFonts.titleMedium)
                    .foregroundColor(WordwayColors.inkPrimary)
                    .multilineTextAlignment(.center)
                Text("Tải 1 lần qua Wi-Fi (\(totalSizeLabel)) để hỏi từ ngoại tuyến.")
                    .font(WordwayFonts.bodySmall)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.center)

                content()

                WordwayGhostButton(text: "Quản lý gói AI trong Cài đặt") {
                    onOpenSettings()
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 16)
            .background(WordwayColors.surfaceElevated.opacity(0.96))
            .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 24, style: .continuous)
                    .stroke(WordwayColors.borderCrisp, lineWidth: 2)
            )
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
        }
    }

    // MARK: - Attributed Bilingual Text Formatters

    private func buildAskResultBubbleText(
        segments: [ResponseSegment],
        explanationNote: String?,
        candidate: CardCandidate?,
        targetLang: LanguageCode
    ) -> AttributedString {
        var result = AttributedString()
        let baseFont = WordwayFonts.bodyMedium
        let boldFont = Font.custom("Nunito-ExtraBold", size: 14, relativeTo: .subheadline)

        if !segments.isEmpty {
            let noLeadingSpaceChars: Set<Character> = [
                ".", ",", "!", "?", ";", ":", ")", "]", "}", "。", "、", "！", "？", "」", "』", "】",
            ]
            let noTrailingSpaceChars: Set<Character> = ["(", "[", "{", "「", "『", "【", " "]
            var prevTrailingChar: Character? = nil
            var wroteAny = false

            for seg in segments {
                let text = seg.text.trimmingCharacters(in: .whitespacesAndNewlines)
                if text.isEmpty { continue }
                if wroteAny, let prev = prevTrailingChar, let first = text.first {
                    if !noLeadingSpaceChars.contains(first) && !noTrailingSpaceChars.contains(prev) {
                        var space = AttributedString(" ")
                        space.foregroundColor = WordwayColors.inkOnDark
                        space.font = baseFont
                        result.append(space)
                    }
                }
                var part = AttributedString(text)
                if seg.lang == targetLang {
                    part.foregroundColor = WordwayColors.brandTangerine
                    part.font = boldFont
                } else {
                    part.foregroundColor = WordwayColors.inkOnDark
                    part.font = baseFont
                }
                result.append(part)
                prevTrailingChar = text.last
                wroteAny = true
            }
            return result
        }

        if let note = explanationNote?.trimmingCharacters(in: .whitespacesAndNewlines), !note.isEmpty {
            var part = AttributedString(note)
            part.foregroundColor = WordwayColors.inkOnDark
            part.font = baseFont
            return part
        }

        if let candidate {
            var prefix = AttributedString("Đây là ")
            prefix.foregroundColor = WordwayColors.inkOnDark
            prefix.font = baseFont

            var term = AttributedString(candidate.term)
            term.foregroundColor = WordwayColors.brandTangerine
            term.font = boldFont

            var suffix = AttributedString(" (\(candidate.sense)).")
            suffix.foregroundColor = WordwayColors.inkOnDark
            suffix.font = baseFont

            result.append(prefix)
            result.append(term)
            result.append(suffix)
        }
        return result
    }

    private func buildHighlightedExampleText(
        exampleTarget: String,
        term: String
    ) -> AttributedString {
        let cleanTerm = term.trimmingCharacters(in: .whitespacesAndNewlines)
        let baseFont = WordwayFonts.titleSmall
        let boldFont = Font.custom("Nunito-ExtraBold", size: 14, relativeTo: .subheadline)

        guard !cleanTerm.isEmpty,
              let range = exampleTarget.range(of: cleanTerm, options: .caseInsensitive) else {
            var plain = AttributedString(exampleTarget)
            plain.foregroundColor = WordwayColors.inkOnDark
            plain.font = baseFont
            return plain
        }

        var result = AttributedString()
        if range.lowerBound > exampleTarget.startIndex {
            var before = AttributedString(String(exampleTarget[..<range.lowerBound]))
            before.foregroundColor = WordwayColors.inkOnDark
            before.font = baseFont
            result.append(before)
        }
        var matched = AttributedString(String(exampleTarget[range]))
        matched.foregroundColor = WordwayColors.brandTangerine
        matched.font = boldFont
        result.append(matched)
        if range.upperBound < exampleTarget.endIndex {
            var after = AttributedString(String(exampleTarget[range.upperBound...]))
            after.foregroundColor = WordwayColors.inkOnDark
            after.font = baseFont
            result.append(after)
        }
        return result
    }
}

// MARK: - Subviews

private struct AskInputStylePillBar: View {
    let selectedStyle: AskInputStyle
    var compact: Bool = false
    let onSelectStyle: (AskInputStyle) -> Void

    private let entries: [(style: AskInputStyle, glyph: WordwayIconGlyph)] = [
        (.photo, .camera),
        (.voice, .mic),
        (.text, .keyboard),
    ]

    var body: some View {
        HStack(spacing: 4) {
            ForEach(entries, id: \.style.name) { entry in
                let selected = selectedStyle == entry.style
                Button {
                    onSelectStyle(entry.style)
                } label: {
                    HStack(spacing: 6) {
                        WordwayIcon(
                            glyph: entry.glyph,
                            tint: selected ? WordwayColors.inkPrimary : WordwayColors.inkOnDark,
                            size: 16
                        )
                        Text(entry.style.labelVi)
                            .font(.custom(selected ? "Nunito-ExtraBold" : "BeVietnamPro-SemiBold", size: 12, relativeTo: .caption))
                            .foregroundColor(selected ? WordwayColors.inkPrimary : WordwayColors.inkOnDark)
                    }
                    .padding(.horizontal, compact ? 12 : 14)
                    .padding(.vertical, compact ? 6 : 8)
                    .frame(minHeight: 44)
                    .background(selected ? WordwayColors.brandTangerine : Color.clear)
                    .clipShape(Capsule())
                    .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Kiểu hỏi: \(entry.style.labelVi)")
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(compact ? 3 : 4)
        .background(WordwayColors.cameraGlass)
        .clipShape(Capsule())
        .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.2))
    }
}

private struct ViewfinderReticleCanvas: View {
    let accentColor: Color

    var body: some View {
        Canvas { ctx, size in
            let stroke: CGFloat = 3.2
            let inset = stroke * 0.5
            let corner: CGFloat = min(28, min(size.width, size.height) * 0.35)
            let left = inset
            let top = inset
            let right = size.width - inset
            let bottom = size.height - inset

            var path = Path()
            // Top-left
            path.move(to: CGPoint(x: left, y: top + corner))
            path.addLine(to: CGPoint(x: left, y: top))
            path.addLine(to: CGPoint(x: left + corner, y: top))
            // Top-right
            path.move(to: CGPoint(x: right - corner, y: top))
            path.addLine(to: CGPoint(x: right, y: top))
            path.addLine(to: CGPoint(x: right, y: top + corner))
            // Bottom-left
            path.move(to: CGPoint(x: left, y: bottom - corner))
            path.addLine(to: CGPoint(x: left, y: bottom))
            path.addLine(to: CGPoint(x: left + corner, y: bottom))
            // Bottom-right
            path.move(to: CGPoint(x: right - corner, y: bottom))
            path.addLine(to: CGPoint(x: right, y: bottom))
            path.addLine(to: CGPoint(x: right, y: bottom - corner))

            ctx.stroke(
                path,
                with: .color(accentColor),
                style: StrokeStyle(lineWidth: stroke, lineCap: .round, lineJoin: .round)
            )
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

private struct OfflineAiInitPulsePill: View {
    let text: String

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var pulseHigh: Bool = false

    private var shouldAnimate: Bool {
        !reduceMotion && scenePhase == .active
    }

    private func syncPulse() {
        if shouldAnimate {
            pulseHigh = false
            withAnimation(.easeInOut(duration: 0.7).repeatForever(autoreverses: true)) {
                pulseHigh = true
            }
        } else {
            pulseHigh = true
        }
    }

    var body: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(WordwayColors.brandTangerine.opacity(shouldAnimate ? (pulseHigh ? 1.0 : 0.35) : 0.85))
                .frame(width: 8, height: 8)
            Text(text)
                .font(WordwayFonts.labelChip)
                .foregroundColor(WordwayColors.inkOnDark)
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(WordwayColors.cameraGlass)
        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1)
        )
        .onAppear { syncPulse() }
        .onDisappear { pulseHigh = false }
        .onChange(of: shouldAnimate) { _, _ in syncPulse() }
    }
}

private struct CameraOptionPillCard: View {
    let title: String
    let subtitle: String
    let selected: Bool
    var enabled: Bool = true
    let action: () -> Void

    var body: some View {
        let bg = selected ? WordwayColors.heroPeachBg : WordwayColors.canvasCream
        let border = selected ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp
        Button(action: action) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(selected ? WordwayColors.actionOrangePrimary : WordwayColors.inkPrimary)
                    .lineLimit(1)
                Text(subtitle)
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(bg)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(border, lineWidth: selected ? 2 : 1.5)
            )
            .opacity(enabled ? 1.0 : 0.45)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct CameraLanguageFlagChip: View {
    let language: TargetLanguageCode
    let selected: Bool
    let action: () -> Void

    var body: some View {
        let bg = selected ? WordwayColors.surfaceWarmActive : WordwayColors.surfaceElevated
        let fg = selected ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary
        let border = selected ? WordwayColors.actionOrangeInk.opacity(0.45) : WordwayColors.borderCrisp

        Button(action: action) {
            HStack(spacing: 7) {
                WordwayLanguageFlagIcon(isoCode: language.isoCode, width: 22, height: 15)
                Text(WordwayDisplayLabels.shared.targetLanguageNameVi(language: language))
                    .font(.custom(selected ? "Nunito-Bold" : "BeVietnamPro-SemiBold", size: 12, relativeTo: .caption))
                    .foregroundColor(fg)
                    .lineLimit(1)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .frame(minHeight: 42)
            .background(bg)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(border, lineWidth: 1.5))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct AskPickerOptionRow: View {
    let title: String
    let subtitle: String?
    let selected: Bool
    let unselectedGlyph: WordwayIconGlyph
    let action: () -> Void

    var body: some View {
        let bg = selected ? WordwayColors.heroPeachBg : WordwayColors.canvasCream
        let border = selected ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp

        Button(action: action) {
            HStack(spacing: 12) {
                Circle()
                    .fill(selected ? WordwayColors.actionOrangePrimary : WordwayColors.surfaceElevated)
                    .frame(width: 40, height: 40)
                    .overlay(
                        WordwayIcon(
                            glyph: selected ? .check : unselectedGlyph,
                            tint: selected ? WordwayColors.inkOnDark : WordwayColors.actionOrangePrimary,
                            size: 18
                        )
                    )

                VStack(alignment: .leading, spacing: 3) {
                    Text(title)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                    if let subtitle, !subtitle.isEmpty {
                        Text(subtitle)
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(14)
            .background(bg)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(border, lineWidth: selected ? 2 : 1.5)
            )
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct ExpandableAskBubbleView: View {
    let attributedText: AttributedString

    @State private var isExpanded: Bool = false
    @State private var fullHeight: CGFloat = 0
    @State private var clampedHeight: CGFloat = 0

    private var isOverflowing: Bool {
        fullHeight > 0 && clampedHeight > 0 && fullHeight > clampedHeight + 1.5
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Group {
                if isExpanded {
                    ScrollView {
                        Text(attributedText)
                            .lineSpacing(4)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .frame(maxHeight: 150)
                } else {
                    Text(attributedText)
                        .lineSpacing(4)
                        .lineLimit(4)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .background(
                ZStack(alignment: .topLeading) {
                    Text(attributedText)
                        .lineSpacing(4)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(
                            GeometryReader { geo in
                                Color.clear
                                    .onAppear { fullHeight = geo.size.height }
                                    .onChange(of: geo.size.height) { _, nextH in
                                        fullHeight = nextH
                                    }
                            }
                        )
                    Text(attributedText)
                        .lineSpacing(4)
                        .lineLimit(4)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(
                            GeometryReader { geo in
                                Color.clear
                                    .onAppear { clampedHeight = geo.size.height }
                                    .onChange(of: geo.size.height) { _, nextH in
                                        clampedHeight = nextH
                                    }
                            }
                        )
                }
                .hidden()
            )
            .contentShape(Rectangle())
            .onTapGesture {
                if isOverflowing || isExpanded {
                    withAnimation(.easeInOut(duration: 0.2)) {
                        isExpanded.toggle()
                    }
                }
            }

            if isOverflowing || isExpanded {
                Button {
                    withAnimation(.easeInOut(duration: 0.2)) {
                        isExpanded.toggle()
                    }
                } label: {
                    Text(isExpanded ? "Thu gọn" : "Xem thêm")
                        .font(.custom("Nunito-ExtraBold", size: 12, relativeTo: .caption))
                        .foregroundColor(WordwayColors.brandTangerine)
                        .padding(.vertical, 2)
                }
                .buttonStyle(.plain)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct AskAsyncLocalImage<Content: View, Placeholder: View>: View {
    let uriString: String?
    @ViewBuilder let content: (Image) -> Content
    @ViewBuilder let placeholder: () -> Placeholder

    #if canImport(UIKit)
    @State private var loaded: UIImage? = nil
    @State private var loadedUri: String? = nil
    #endif

    var body: some View {
        Group {
            #if canImport(UIKit)
            if let img = IosAsyncImageCache.shared.cachedImage(uriString: uriString)
                ?? (loadedUri == uriString ? loaded : nil) {
                content(Image(uiImage: img))
            } else {
                placeholder()
            }
            #else
            placeholder()
            #endif
        }
        #if canImport(UIKit)
        .task(id: uriString) {
            if let cached = IosAsyncImageCache.shared.cachedImage(uriString: uriString) {
                loaded = cached
                loadedUri = uriString
                return
            }
            let decoded = await IosAsyncImageCache.shared.loadImage(uriString: uriString)
            loaded = decoded
            loadedUri = uriString
        }
        #endif
    }
}
