import SwiftUI
import PhotosUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

private func collectionCardMasteryBadge(for card: Card) -> (label: String, bg: Color, ink: Color) {
    if card.isIncomplete {
        return ("Chưa đủ nghĩa", WordwayColors.dangerSoft, WordwayColors.dangerInk)
    }
    if card.mastery == Mastery.mastered {
        return ("Đã nhớ", WordwayColors.actionGreenSoft, WordwayColors.pamGoodInk)
    }
    if card.mastery == Mastery.learning {
        return ("Đang học", WordwayColors.surfaceTonal, WordwayColors.actionOrangeInk)
    }
    return ("Mới", WordwayColors.surfaceMuted, WordwayColors.inkSecondary)
}

@MainActor
private func cardLanguageCode(for card: Card, store: WordwayStore) -> LanguageCode {
    let targetLang = store.learnerState.tracks
        .first(where: { $0.id == card.trackId })?.targetLanguage
        ?? store.learnerState.activeTrack?.targetLanguage
        ?? TargetLanguageCode.en
    return LanguageCode.companion.fromIsoCode(isoCode: targetLang.isoCode)
}

@MainActor
private func isUnreferencedLocalMediaFile(_ url: URL, store: WordwayStore) -> Bool {
    guard url.isFileURL else { return false }
    let targetPath = url.standardizedFileURL.path
    let allCards = store.core.cards.collection(
        filter: CollectionFilter(tripId: nil, topicId: nil, mastery: nil, completeness: nil)
    )
    let isReferenced = allCards.contains { card in
        card.photos.contains { photo in
            guard let photoUrl = URL(string: photo.uri), photoUrl.isFileURL else {
                return photo.uri == url.absoluteString
            }
            return photoUrl.standardizedFileURL.path == targetPath
        }
    }
    return !isReferenced
}

@MainActor
private func cleanupDraftMediaAsync(_ uri: String?, store: WordwayStore) {
    guard let trimmed = uri?.trimmingCharacters(in: .whitespacesAndNewlines),
          !trimmed.isEmpty,
          let url = URL(string: trimmed),
          url.isFileURL else {
        return
    }
    guard isUnreferencedLocalMediaFile(url, store: store) else { return }
    let standardized = url.standardizedFileURL
    Task.detached(priority: .utility) {
        try? FileManager.default.removeItem(at: standardized)
    }
}

struct CollectionTabView: View {
    var store: WordwayStore
    @Binding var showManualForm: Bool
    var onSelectCard: (Card) -> Void = { _ in }
    var onOpenCamera: () -> Void
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @State private var searchQuery: String = ""
    @State private var selectedMastery: Mastery? = nil
    @State private var onlyIncomplete: Bool = false

    @State private var manualTerm: String = ""
    @State private var manualSense: String = ""
    @State private var manualDraftSourcePhotoUri: String? = nil
    @State private var manualDraftDisplayPhotoUri: String? = nil
    @State private var isProcessingManualSticker: Bool = false
    @State private var isPreparingManualPhoto: Bool = false
    @State private var manualStickerTask: Task<Void, Never>? = nil
    @State private var manualPickedPhotoItem: PhotosPickerItem? = nil
    @State private var showManualCameraPicker: Bool = false
    @State private var showManualCropSheet: Bool = false
    @State private var noticeMessage: String? = nil

    private var activeFilter: CollectionFilter {
        CollectionFilter(
            tripId: nil,
            topicId: nil,
            mastery: onlyIncomplete ? nil : selectedMastery,
            completeness: onlyIncomplete ? CardCompleteness.incomplete : nil
        )
    }

    private func speakCardTerm(_ card: Card) {
        WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
        store.speakText(card.term, language: cardLanguageCode(for: card, store: store))
    }

    private func isCardTermSpeaking(_ card: Card) -> Bool {
        store.isUtteranceActive(text: card.term, language: cardLanguageCode(for: card, store: store))
    }

    private func applyManualSourcePhoto(_ compressedUri: String) {
        manualStickerTask?.cancel()
        manualStickerTask = nil
        let oldSource = manualDraftSourcePhotoUri
        let oldDisplay = manualDraftDisplayPhotoUri
        manualDraftSourcePhotoUri = compressedUri
        manualDraftDisplayPhotoUri = compressedUri
        isProcessingManualSticker = true

        if let oldSource, oldSource != compressedUri {
            cleanupDraftMediaAsync(oldSource, store: store)
        }
        if let oldDisplay, oldDisplay != compressedUri, oldDisplay != oldSource {
            cleanupDraftMediaAsync(oldDisplay, store: store)
        }

        manualStickerTask = Task {
            let cutUri = await IosMagicTouchStickerProcessor.segmentToSticker(
                sourceUriString: compressedUri,
                tapNormalizedX: 0.5,
                tapNormalizedY: 0.5
            )
            await MainActor.run {
                defer { isProcessingManualSticker = false }
                guard !Task.isCancelled else { return }
                let cleanedCut = cutUri?.trimmingCharacters(in: .whitespacesAndNewlines)
                if let cleanedCut, !cleanedCut.isEmpty, manualDraftSourcePhotoUri == compressedUri {
                    let previousDisplay = manualDraftDisplayPhotoUri
                    manualDraftDisplayPhotoUri = cleanedCut
                    if let previousDisplay,
                       previousDisplay != compressedUri,
                       previousDisplay != cleanedCut {
                        cleanupDraftMediaAsync(previousDisplay, store: store)
                    }
                }
            }
        }
    }

    private func dismissManualDialog(cleanupDraftPhoto: Bool) {
        manualStickerTask?.cancel()
        manualStickerTask = nil
        isProcessingManualSticker = false
        isPreparingManualPhoto = false
        showManualCropSheet = false
        showManualCameraPicker = false

        let sourceUri = manualDraftSourcePhotoUri
        let displayUri = manualDraftDisplayPhotoUri
        manualDraftSourcePhotoUri = nil
        manualDraftDisplayPhotoUri = nil
        manualTerm = ""
        manualSense = ""
        showManualForm = false

        if cleanupDraftPhoto {
            cleanupDraftMediaAsync(sourceUri, store: store)
            if let displayUri, displayUri != sourceUri {
                cleanupDraftMediaAsync(displayUri, store: store)
            }
        } else if let sourceUri, sourceUri != displayUri {
            cleanupDraftMediaAsync(sourceUri, store: store)
        }
    }

    var body: some View {
        let _ = store.cardsState.revision
        let allTrackCards = store.core.cards.collection(
            filter: CollectionFilter(tripId: nil, topicId: nil, mastery: nil, completeness: nil)
        )
        let hasIncompleteCards = allTrackCards.contains { $0.isIncomplete }
        let facetCards = store.core.cards.collection(filter: activeFilter)
        let trimmedQuery = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        let cards: [Card] = trimmedQuery.isEmpty
            ? facetCards
            : facetCards.filter { card in
                card.term.localizedCaseInsensitiveContains(trimmedQuery)
                    || (card.sense ?? "").localizedCaseInsensitiveContains(trimmedQuery)
                    || (card.topic?.name ?? "").localizedCaseInsensitiveContains(trimmedQuery)
            }
        let anyModalPresented = showManualForm || showManualCameraPicker || showManualCropSheet

        ZStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    if let msg = noticeMessage {
                        WordwayNoticeBanner(text: msg, actionLabel: "Đóng") {
                            noticeMessage = nil
                        }
                    }

                    if allTrackCards.isEmpty {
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
                                    pose: .cards,
                                    height: 116,
                                    animated: false,
                                    showShadow: true,
                                    showSparkles: false
                                )
                                Text("Chưa có thẻ từ vựng nào")
                                    .font(WordwayFonts.headlineSmall)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .multilineTextAlignment(.center)
                                Text("Chụp đồ vật hoặc tự tạo thẻ đầu tiên.")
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
                                    WordwaySecondaryButton(text: "Tạo thẻ", icon: .plus, compact: true) {
                                        showManualForm = true
                                    }
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else {
                        VStack(alignment: .leading, spacing: 10) {
                            WordwayTextField(
                                label: "",
                                placeholder: "Tìm từ, nghĩa...",
                                text: $searchQuery,
                                leadingIcon: .search,
                                clearable: true
                            )

                            CollectionMasteryFilterBar(
                                selectedMastery: selectedMastery,
                                onlyIncomplete: onlyIncomplete,
                                onSelectAll: {
                                    selectedMastery = nil
                                    onlyIncomplete = false
                                },
                                onSelectMastery: { mastery in
                                    selectedMastery = selectedMastery == mastery ? nil : mastery
                                    onlyIncomplete = false
                                }
                            )

                            if hasIncompleteCards {
                                Button {
                                    WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                    onlyIncomplete.toggle()
                                    if onlyIncomplete {
                                        selectedMastery = nil
                                    }
                                } label: {
                                    HStack(spacing: 6) {
                                        if onlyIncomplete {
                                            WordwayIcon(
                                                glyph: .check,
                                                tint: WordwayColors.actionOrangeInk,
                                                size: 13
                                            )
                                        }
                                        Text("Chưa đủ nghĩa")
                                            .font(WordwayFonts.labelChip)
                                            .fontWeight(onlyIncomplete ? .bold : .medium)
                                            .foregroundColor(
                                                onlyIncomplete ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary
                                            )
                                    }
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 6)
                                    .frame(minHeight: 34)
                                    .background(
                                        onlyIncomplete ? WordwayColors.heroPeachBg : WordwayColors.surfaceElevated
                                    )
                                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                                            .stroke(
                                                onlyIncomplete ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                                                lineWidth: onlyIncomplete ? 1.5 : 1
                                            )
                                    )
                                }
                                .buttonStyle(.plain)
                            }
                        }

                        if cards.isEmpty {
                            WordwayCard(
                                cornerRadius: 22,
                                padding: 20,
                                background: WordwayColors.surfaceElevated,
                                borderColor: WordwayColors.borderCrisp,
                                showBottomLip: false
                            ) {
                                VStack(spacing: 10) {
                                    Text("Không có thẻ khớp bộ lọc")
                                        .font(WordwayFonts.titleMedium)
                                        .foregroundColor(WordwayColors.inkPrimary)
                                        .multilineTextAlignment(.center)
                                    Text("Thử từ khóa khác hoặc quay lại xem toàn bộ thẻ.")
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                        .multilineTextAlignment(.center)
                                    WordwaySecondaryButton(text: "Xem tất cả thẻ", compact: true) {
                                        searchQuery = ""
                                        selectedMastery = nil
                                        onlyIncomplete = false
                                    }
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else {
                            let columns = [
                                GridItem(.flexible(), spacing: 10, alignment: .top),
                                GridItem(.flexible(), spacing: 10, alignment: .top)
                            ]
                            LazyVGrid(columns: columns, spacing: 10) {
                                ForEach(cards, id: \.id) { card in
                                    VocabularyCardTile(
                                        card: card,
                                        isSpeaking: isCardTermSpeaking(card),
                                        onOpenDetail: {
                                            WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                            onSelectCard(card)
                                        },
                                        onSpeak: {
                                            speakCardTerm(card)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 4)
                .padding(.bottom, 116)
            }
            .background(WordwayColors.canvasCream)

            if showManualForm {
                manualCardCreationSheet()
            }

            if showManualForm,
               showManualCropSheet,
               let sourceForCrop = manualDraftSourcePhotoUri {
                let termHint = manualTerm.trimmingCharacters(in: .whitespacesAndNewlines)
                WordwayPhotoCropSheet(
                    sourceUri: sourceForCrop,
                    termHint: termHint.isEmpty ? "Nhãn dán thẻ mới" : termHint,
                    showStickerCutoutOption: true,
                    onDismiss: {
                        showManualCropSheet = false
                    },
                    onApplyCroppedUri: { croppedUri in
                        let previousDisplay = manualDraftDisplayPhotoUri
                        showManualCropSheet = false
                        manualDraftDisplayPhotoUri = croppedUri
                        store.playSoundEffect(.tap)
                        WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                        if let previousDisplay,
                           previousDisplay != sourceForCrop,
                           previousDisplay != croppedUri {
                            cleanupDraftMediaAsync(previousDisplay, store: store)
                        }
                    },
                    onApplyStickerUri: { stickerUri in
                        let previousDisplay = manualDraftDisplayPhotoUri
                        showManualCropSheet = false
                        manualDraftDisplayPhotoUri = stickerUri
                        store.playSoundEffect(.cardSaved)
                        WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
                        if let previousDisplay,
                           previousDisplay != sourceForCrop,
                           previousDisplay != stickerUri {
                            cleanupDraftMediaAsync(previousDisplay, store: store)
                        }
                    }
                )
            }
        }
        .onChange(of: anyModalPresented) { _, presented in
            onSheetPresentedChanged(presented)
        }
        .onChange(of: showManualForm) { _, isShown in
            if !isShown {
                manualStickerTask?.cancel()
                manualStickerTask = nil
                isProcessingManualSticker = false
                isPreparingManualPhoto = false
                showManualCropSheet = false
                let oldSource = manualDraftSourcePhotoUri
                let oldDisplay = manualDraftDisplayPhotoUri
                manualDraftSourcePhotoUri = nil
                manualDraftDisplayPhotoUri = nil
                cleanupDraftMediaAsync(oldSource, store: store)
                if let oldDisplay, oldDisplay != oldSource {
                    cleanupDraftMediaAsync(oldDisplay, store: store)
                }
            }
        }
        .onChange(of: manualPickedPhotoItem) { _, newItem in
            guard let newItem else { return }
            isPreparingManualPhoto = true
            Task {
                var savedUri: String? = nil
                if let data = try? await newItem.loadTransferable(type: Data.self) {
                    #if canImport(UIKit)
                    savedUri = await Task.detached(priority: .userInitiated) {
                        guard let uiImage = UIImage(data: data),
                              let url = IosPhotoCompressor.compressAndStripExif(image: uiImage) else {
                            return nil
                        }
                        return url.absoluteString
                    }.value
                    #endif
                }
                await MainActor.run {
                    defer {
                        isPreparingManualPhoto = false
                        manualPickedPhotoItem = nil
                    }
                    guard let savedUri else {
                        noticeMessage = "Không đọc được ảnh đã chọn. Hãy thử ảnh khác."
                        return
                    }
                    applyManualSourcePhoto(savedUri)
                }
            }
        }
        #if canImport(UIKit)
        .fullScreenCover(isPresented: $showManualCameraPicker) {
            IosCardCameraPickerView(
                onCapture: { capturedImage in
                    showManualCameraPicker = false
                    isPreparingManualPhoto = true
                    Task {
                        let savedUri: String? = await Task.detached(priority: .userInitiated) {
                            IosPhotoCompressor.compressAndStripExif(image: capturedImage)?.absoluteString
                        }.value
                        await MainActor.run {
                            defer { isPreparingManualPhoto = false }
                            guard let savedUri else {
                                noticeMessage = "Không xử lý được ảnh vừa chụp. Hãy thử lại."
                                return
                            }
                            applyManualSourcePhoto(savedUri)
                        }
                    }
                },
                onCancel: {
                    showManualCameraPicker = false
                }
            )
            .ignoresSafeArea()
        }
        #endif
    }

    @ViewBuilder
    private func manualCardCreationSheet() -> some View {
        let draftPhoto = manualDraftDisplayPhotoUri
        let canEditManualSticker = manualDraftSourcePhotoUri != nil && !isProcessingManualSticker
        let cleanTerm = manualTerm.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanSense = manualSense.trimmingCharacters(in: .whitespacesAndNewlines)
        #if canImport(UIKit)
        let isCameraAvailable = UIImagePickerController.isSourceTypeAvailable(.camera)
        #else
        let isCameraAvailable = false
        #endif

        WordwayBottomSheetOverlay(
            title: "Tạo thẻ mới",
            subtitle: "Thêm từ mới vào Bộ thẻ",
            badgePose: .cards,
            headerTint: WordwayColors.heroMintBg,
            onDismiss: {
                dismissManualDialog(cleanupDraftPhoto: true)
            }
        ) {
            WordwayTextField(
                label: "Từ vựng",
                placeholder: "Ví dụ: Coffee",
                text: $manualTerm
            )
            WordwayTextField(
                label: "Nghĩa tiếng Việt",
                placeholder: "Ví dụ: Cà phê",
                text: $manualSense
            )

            VStack(alignment: .leading, spacing: 8) {
                Text("Ảnh minh họa (tùy chọn)")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(WordwayColors.inkSecondary)

                if let draftPhoto {
                    let isStickerDraft = IosMagicTouchStickerProcessor.isStickerPhotoUri(draftPhoto)
                    HStack(spacing: 12) {
                        ZStack(alignment: .bottomTrailing) {
                            WordwayPhotoVisual(
                                photoUri: draftPhoto,
                                label: cleanTerm.isEmpty ? "Ảnh thẻ mới" : cleanTerm,
                                height: 68,
                                cornerRadius: 14
                            )
                            .frame(width: 68, height: 68)

                            if canEditManualSticker {
                                Circle()
                                    .fill(Color.white)
                                    .frame(width: 24, height: 24)
                                    .overlay(
                                        Circle().stroke(WordwayColors.accentBlueInk, lineWidth: 1.5)
                                    )
                                    .overlay(
                                        WordwayIcon(
                                            glyph: .edit,
                                            tint: WordwayColors.accentBlueInk,
                                            size: 13
                                        )
                                    )
                            }
                        }
                        .frame(width: 72, height: 72)
                        .contentShape(Rectangle())
                        .onTapGesture {
                            guard canEditManualSticker else { return }
                            showManualCropSheet = true
                        }

                        VStack(alignment: .leading, spacing: 2) {
                            Text(
                                isProcessingManualSticker
                                    ? "Đang tách nhãn dán..."
                                    : (isStickerDraft ? "Đã tạo nhãn dán" : "Đã chọn ảnh")
                            )
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkPrimary)

                            if !isProcessingManualSticker {
                                Text("Chạm bút để chỉnh nhãn dán")
                                    .font(WordwayFonts.labelNav)
                                    .foregroundColor(WordwayColors.inkSecondary)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)

                        if canEditManualSticker {
                            WordwayIconButton(
                                glyph: .edit,
                                size: 40,
                                cornerRadius: 12,
                                accessibilityLabelText: "Chỉnh nhãn dán vật thể"
                            ) {
                                showManualCropSheet = true
                            }
                        }

                        PhotosPicker(
                            selection: $manualPickedPhotoItem,
                            matching: .images,
                            photoLibrary: .shared()
                        ) {
                            ZStack(alignment: .top) {
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(WordwayColors.lipNeutral)
                                    .frame(width: 40, height: 40)
                                    .offset(y: 3)
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(WordwayColors.surfaceElevated)
                                    .frame(width: 40, height: 40)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                                            .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                                    )
                                    .overlay(
                                        WordwayIcon(glyph: .photo, tint: WordwayColors.inkPrimary, size: 19)
                                    )
                            }
                            .frame(width: 40, height: 43)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(isPreparingManualPhoto)
                        .accessibilityLabel("Đổi ảnh từ thư viện")

                        WordwayIconButton(
                            glyph: .trash,
                            size: 40,
                            cornerRadius: 12,
                            accessibilityLabelText: "Gỡ ảnh"
                        ) {
                            manualStickerTask?.cancel()
                            manualStickerTask = nil
                            isProcessingManualSticker = false
                            showManualCropSheet = false
                            let oldSource = manualDraftSourcePhotoUri
                            let oldDisplay = manualDraftDisplayPhotoUri
                            manualDraftSourcePhotoUri = nil
                            manualDraftDisplayPhotoUri = nil
                            cleanupDraftMediaAsync(oldSource, store: store)
                            if let oldDisplay, oldDisplay != oldSource {
                                cleanupDraftMediaAsync(oldDisplay, store: store)
                            }
                        }
                    }
                    .padding(10)
                    .background(WordwayColors.surfaceElevated)
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .stroke(WordwayColors.borderCrisp, lineWidth: 1.2)
                    )
                } else {
                    HStack(spacing: 10) {
                        PhotosPicker(
                            selection: $manualPickedPhotoItem,
                            matching: .images,
                            photoLibrary: .shared()
                        ) {
                            ZStack(alignment: .top) {
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(WordwayColors.lipNeutral)
                                    .frame(height: 44)
                                    .offset(y: 3)
                                HStack(spacing: 7) {
                                    WordwayIcon(
                                        glyph: .photo,
                                        tint: isPreparingManualPhoto
                                            ? WordwayColors.inkTertiary
                                            : WordwayColors.inkPrimary,
                                        size: 18
                                    )
                                    Text("Thư viện")
                                        .font(WordwayFonts.labelButton)
                                        .foregroundColor(
                                            isPreparingManualPhoto
                                                ? WordwayColors.inkTertiary
                                                : WordwayColors.inkPrimary
                                        )
                                        .lineLimit(1)
                                }
                                .frame(maxWidth: .infinity)
                                .frame(height: 44)
                                .background(WordwayColors.surfaceElevated)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                                        .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                                )
                            }
                            .padding(.bottom, 3)
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.plain)
                        .disabled(isPreparingManualPhoto)

                        WordwaySecondaryButton(
                            text: "Chụp ảnh",
                            icon: .camera,
                            compact: true,
                            enabled: !isPreparingManualPhoto
                        ) {
                            guard isCameraAvailable else {
                                noticeMessage = "Thiết bị hiện tại chưa hỗ trợ camera."
                                return
                            }
                            showManualCameraPicker = true
                        }
                        .frame(maxWidth: .infinity)
                    }
                }
            }
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                WordwayPrimaryButton(
                    text: isProcessingManualSticker ? "Đang tách nhãn dán..." : "Lưu thẻ",
                    icon: .check,
                    tone: .success,
                    compact: true,
                    enabled: !cleanTerm.isEmpty && !cleanSense.isEmpty && !isProcessingManualSticker
                ) {
                    let result = store.core.cards.createManualCard(
                        input: ManualCardInput(
                            term: cleanTerm,
                            sense: cleanSense,
                            partOfSpeech: PartOfSpeech.other,
                            phonetic: nil,
                            example: nil,
                            topicName: nil,
                            tripId: nil,
                            difficulty: nil,
                            photoUri: draftPhoto
                        ),
                        resolution: DuplicateResolutionPromptOnSenseMismatch.shared
                    )

                    switch onEnum(of: result) {
                    case .saved(let saved):
                        var savedCard: Card? = nil
                        switch onEnum(of: saved.outcome) {
                        case .duplicateMatch:
                            noticeMessage = "Từ '\(cleanTerm)' đã có trong Bộ thẻ với nghĩa khác."
                            dismissManualDialog(cleanupDraftPhoto: true)
                        case .autoMerged(let outcome):
                            savedCard = outcome.card
                            noticeMessage = "Đã cập nhật thẻ '\(cleanTerm)'."
                            store.playSoundEffect(.cardSaved)
                            WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
                            dismissManualDialog(cleanupDraftPhoto: false)
                        case .mergedIntoExisting(let outcome):
                            savedCard = outcome.card
                            noticeMessage = "Đã cập nhật thẻ '\(cleanTerm)'."
                            store.playSoundEffect(.cardSaved)
                            WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
                            dismissManualDialog(cleanupDraftPhoto: false)
                        case .created(let outcome):
                            savedCard = outcome.card
                            noticeMessage = "Đã thêm thẻ '\(cleanTerm)'."
                            store.playSoundEffect(.cardSaved)
                            WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
                            dismissManualDialog(cleanupDraftPhoto: false)
                        }
                        if let savedCard, savedCard.topic == nil {
                            Task {
                                _ = await store.autoClassifyCardTopic(cardId: savedCard.id)
                            }
                        }
                    case .failed(let failed):
                        noticeMessage = failed.messageVi
                        dismissManualDialog(cleanupDraftPhoto: true)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
    }
}

private struct CollectionMasteryFilterBar: View {
    let selectedMastery: Mastery?
    let onlyIncomplete: Bool
    let onSelectAll: () -> Void
    let onSelectMastery: (Mastery) -> Void

    private let options: [(label: String, mastery: Mastery?)] = [
        ("Tất cả", nil),
        ("Mới", .theNew),
        ("Đang học", .learning),
        ("Đã nhớ", .mastered)
    ]

    var body: some View {
        let allSelected = selectedMastery == nil && !onlyIncomplete
        HStack(spacing: 4) {
            ForEach(Array(options.enumerated()), id: \.offset) { _, option in
                let isSelected: Bool = {
                    if let mastery = option.mastery {
                        return selectedMastery == mastery && !onlyIncomplete
                    }
                    return allSelected
                }()
                let accentColor = option.mastery == .mastered
                    ? WordwayColors.pamGoodInk
                    : WordwayColors.actionOrangeInk

                Button {
                    WordwayHaptics.selection()
                    if let mastery = option.mastery {
                        onSelectMastery(mastery)
                    } else {
                        onSelectAll()
                    }
                } label: {
                    Text(option.label)
                        .font(WordwayFonts.labelNav)
                        .fontWeight(isSelected ? .bold : .medium)
                        .foregroundColor(isSelected ? accentColor : WordwayColors.inkSecondary)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity)
                        .frame(minHeight: 36)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 7)
                        .background(isSelected ? WordwayColors.surfaceElevated : Color.clear)
                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .stroke(isSelected ? WordwayColors.borderCrisp : Color.clear, lineWidth: 1)
                        )
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .padding(4)
        .background(WordwayColors.surfaceTonal)
        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1)
        )
    }
}

private struct VocabularyCardTile: View {
    let card: Card
    let isSpeaking: Bool
    let onOpenDetail: () -> Void
    let onSpeak: () -> Void

    var body: some View {
        let badge = collectionCardMasteryBadge(for: card)
        let coverUri = card.coverPhoto?.uri.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasPhoto = !(coverUri?.isEmpty ?? true)
        let metaLine: String = {
            if let phonetic = card.phonetic?.trimmingCharacters(in: .whitespacesAndNewlines), !phonetic.isEmpty {
                return phonetic
            }
            if let topic = card.topic?.name.trimmingCharacters(in: .whitespacesAndNewlines), !topic.isEmpty {
                return topic
            }
            return ""
        }()

        WordwayCard(
            cornerRadius: 18,
            padding: 10,
            background: WordwayColors.surfaceElevated,
            borderColor: WordwayColors.borderCrisp,
            showBottomLip: false
        ) {
            VStack(alignment: .leading, spacing: 8) {
                ZStack(alignment: .bottomTrailing) {
                    if hasPhoto, let uri = coverUri {
                        WordwayPhotoVisual(
                            photoUri: uri,
                            label: card.term,
                            height: 112,
                            cornerRadius: 12
                        )
                        .frame(maxWidth: .infinity)
                        .frame(height: 112)
                    } else {
                        let tileBg = card.mastery == .mastered
                            ? WordwayColors.actionGreenSoft
                            : WordwayColors.surfaceTonal
                        let tileInk = card.mastery == .mastered
                            ? WordwayColors.pamGoodInk
                            : WordwayColors.actionOrangeInk

                        ZStack {
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .fill(tileBg)
                            VStack(spacing: 2) {
                                Text(card.term)
                                    .font(WordwayFonts.titleMedium)
                                    .fontWeight(.heavy)
                                    .foregroundColor(tileInk)
                                    .multilineTextAlignment(.center)
                                    .lineLimit(2)
                                if let phonetic = card.phonetic?.trimmingCharacters(in: .whitespacesAndNewlines),
                                   !phonetic.isEmpty {
                                    Text(phonetic)
                                        .font(WordwayFonts.labelNav)
                                        .foregroundColor(tileInk.opacity(0.78))
                                        .multilineTextAlignment(.center)
                                        .lineLimit(1)
                                }
                            }
                            .padding(10)
                        }
                        .frame(maxWidth: .infinity)
                        .frame(height: 112)
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .stroke(WordwayColors.borderTonal, lineWidth: 1)
                        )
                    }

                    Button(action: onSpeak) {
                        ZStack {
                            Circle()
                                .fill(
                                    isSpeaking
                                        ? WordwayColors.brandTangerine
                                        : WordwayColors.surfaceElevated.opacity(0.94)
                                )
                            Circle()
                                .stroke(
                                    isSpeaking ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                                    lineWidth: 1
                                )
                            if isSpeaking {
                                WordwaySpeakerGlyph(
                                    isActive: true,
                                    tint: WordwayColors.inkPrimary,
                                    iconSize: 17
                                )
                            } else {
                                WordwayIcon(
                                    glyph: .speaker,
                                    tint: WordwayColors.actionOrangeInk,
                                    size: 17
                                )
                            }
                        }
                        .frame(width: 34, height: 34)
                        .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .padding(6)
                    .accessibilityLabel("Nghe phát âm \(card.term)")
                }
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))

                VStack(alignment: .leading, spacing: 2) {
                    if hasPhoto {
                        Text(card.term)
                            .font(WordwayFonts.titleMedium)
                            .fontWeight(.bold)
                            .foregroundColor(WordwayColors.inkPrimary)
                            .lineLimit(1)
                    }

                    let senseText: String = {
                        if let sense = card.sense?.trimmingCharacters(in: .whitespacesAndNewlines), !sense.isEmpty {
                            return sense
                        }
                        return "Chưa có nghĩa"
                    }()
                    Text(senseText)
                        .font(hasPhoto ? WordwayFonts.bodySmall : WordwayFonts.bodyMedium)
                        .fontWeight(hasPhoto ? .regular : .semibold)
                        .foregroundColor(hasPhoto ? WordwayColors.inkSecondary : WordwayColors.inkPrimary)
                        .lineLimit(hasPhoto ? 1 : 2)

                    HStack(spacing: 6) {
                        HStack(spacing: 5) {
                            Circle()
                                .fill(badge.ink)
                                .frame(width: 6, height: 6)
                            Text(badge.label)
                                .font(WordwayFonts.labelNav)
                                .fontWeight(.semibold)
                                .foregroundColor(badge.ink)
                                .lineLimit(1)
                        }

                        Spacer(minLength: 4)

                        let rightMeta: String = {
                            if hasPhoto { return metaLine }
                            return card.topic?.name.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                        }()
                        if !rightMeta.isEmpty {
                            Text(rightMeta)
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkTertiary)
                                .lineLimit(1)
                        }
                    }
                    .padding(.top, 2)
                }
                .padding(.horizontal, 2)
            }
        }
        .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .onTapGesture {
            onOpenDetail()
        }
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isButton)
    }
}

/// Shared Card Detail + Photo/ObjectSticker Editor + Delete Confirmation host mounted at root
/// so tapping a Card opens detail and photo zoom triggers `WordwayPhotoZoomLightbox` via `onInspectPhoto`.
struct WordwayCardDetailOverlay: View {
    var store: WordwayStore
    var enableMoments: Bool
    @Binding var detailCardId: String?
    var onShareCardToMoments: (String) -> Void
    var onInspectPhoto: (String, String, String?) -> Void
    var onNotice: (String) -> Void
    var onModalPresentedChanged: (Bool) -> Void

    @State private var photoEditCardId: String? = nil
    @State private var cropTargetCardId: String? = nil
    @State private var cropSourcePhotoUri: String? = nil
    @State private var cardPickedPhotoItem: PhotosPickerItem? = nil
    @State private var showCardCameraPicker: Bool = false
    @State private var cameraCaptureTargetCardId: String? = nil
    @State private var isPreparingCardPhoto: Bool = false
    @State private var cardPendingDelete: Card? = nil

    private func isEditableLocalPhotoUri(_ raw: String?) -> Bool {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty else {
            return false
        }
        let lower = trimmed.lowercased()
        if lower.hasPrefix("demo://") || lower.hasPrefix("https://") || lower.hasPrefix("http://") {
            return false
        }
        if let url = URL(string: trimmed), url.isFileURL {
            return FileManager.default.fileExists(atPath: url.path)
        }
        return FileManager.default.fileExists(atPath: trimmed)
    }

    private func applyUpdatedCardPhoto(cardId: String, newUri: String, isSticker: Bool) {
        let outcome = store.core.cards.addPhotoToCard(
            cardId: cardId,
            uri: newUri,
            setAsCover: true
        )
        switch onEnum(of: outcome) {
        case .succeeded:
            store.playSoundEffect(.cardSaved)
            WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
            onNotice(
                isSticker
                    ? "Đã tách và lưu nhãn dán vật thể cho thẻ."
                    : "Đã cập nhật ảnh mới cho thẻ."
            )
        case .failed(let failed):
            onNotice(failed.messageVi)
        }
        cropSourcePhotoUri = nil
        cropTargetCardId = nil
    }

    private func highlightedExample(_ text: String, term: String) -> AttributedString {
        var result = AttributedString(text)
        let cleanTerm = term.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTerm.isEmpty,
              let range = result.range(of: cleanTerm, options: .caseInsensitive) else {
            return result
        }
        result[range].foregroundColor = WordwayColors.actionOrangePrimary
        result[range].font = Font.custom("BeVietnamPro-Bold", size: 16, relativeTo: .body)
        return result
    }

    var body: some View {
        let _ = store.cardsState.revision
        let detailCard: Card? = detailCardId.flatMap { store.core.cards.card(cardId: $0) }
        let photoEditCard: Card? = photoEditCardId.flatMap { store.core.cards.card(cardId: $0) }
        let anyModalOpen = detailCard != nil
            || photoEditCard != nil
            || cropSourcePhotoUri != nil
            || showCardCameraPicker
            || cardPendingDelete != nil

        ZStack {
            if let card = detailCard {
                cardDetailSheet(card)
            }

            if let card = photoEditCard {
                cardPhotoSourceSheet(card)
            }

            if let srcUri = cropSourcePhotoUri, let targetCardId = cropTargetCardId {
                let targetTerm = store.core.cards.card(cardId: targetCardId)?.term ?? "Nhãn dán"
                WordwayPhotoCropSheet(
                    sourceUri: srcUri,
                    termHint: targetTerm,
                    showStickerCutoutOption: true,
                    onDismiss: {
                        cropSourcePhotoUri = nil
                        cropTargetCardId = nil
                    },
                    onApplyCroppedUri: { croppedUri in
                        applyUpdatedCardPhoto(cardId: targetCardId, newUri: croppedUri, isSticker: false)
                    },
                    onApplyStickerUri: { stickerUri in
                        applyUpdatedCardPhoto(cardId: targetCardId, newUri: stickerUri, isSticker: true)
                    }
                )
            }

            if let target = cardPendingDelete {
                WordwayDialogOverlay(
                    title: "Xóa thẻ '\(target.term)'?",
                    message: "Xóa vĩnh viễn thẻ và lịch ôn của từ này?",
                    confirmText: "Xóa thẻ",
                    confirmTone: .danger,
                    dismissText: "Giữ lại",
                    headerTint: WordwayColors.dangerSoft,
                    onConfirm: {
                        switch onEnum(of: store.core.cards.deleteCard(cardId: target.id)) {
                        case .deleted:
                            onNotice("Đã xóa thẻ '\(target.term)'.")
                        case .failed(let failed):
                            onNotice(failed.messageVi)
                        }
                        cardPendingDelete = nil
                    },
                    onDismiss: { cardPendingDelete = nil }
                )
            }
        }
        .onChange(of: anyModalOpen) { _, open in
            onModalPresentedChanged(open)
        }
        .onChange(of: cardPickedPhotoItem) { _, newItem in
            guard let newItem else { return }
            let targetCardId = photoEditCardId ?? detailCardId
            isPreparingCardPhoto = true
            Task {
                var savedUri: String? = nil
                if let data = try? await newItem.loadTransferable(type: Data.self) {
                    #if canImport(UIKit)
                    savedUri = await Task.detached(priority: .userInitiated) {
                        guard let uiImage = UIImage(data: data),
                              let savedUrl = IosPhotoCompressor.compressAndStripExif(image: uiImage) else {
                            return nil
                        }
                        return savedUrl.absoluteString
                    }.value
                    #endif
                }
                await MainActor.run {
                    defer {
                        isPreparingCardPhoto = false
                        cardPickedPhotoItem = nil
                    }
                    guard let savedUri, let targetCardId else {
                        onNotice("Không đọc được ảnh vừa chọn. Hãy thử ảnh khác.")
                        return
                    }
                    photoEditCardId = nil
                    cropTargetCardId = targetCardId
                    cropSourcePhotoUri = savedUri
                }
            }
        }
        #if canImport(UIKit)
        .fullScreenCover(isPresented: $showCardCameraPicker) {
            IosCardCameraPickerView(
                onCapture: { capturedImage in
                    let targetCardId = cameraCaptureTargetCardId ?? detailCardId
                    showCardCameraPicker = false
                    isPreparingCardPhoto = true
                    Task {
                        let savedUri: String? = await Task.detached(priority: .userInitiated) {
                            IosPhotoCompressor.compressAndStripExif(image: capturedImage)?.absoluteString
                        }.value
                        await MainActor.run {
                            defer {
                                isPreparingCardPhoto = false
                                cameraCaptureTargetCardId = nil
                            }
                            guard let savedUri, let targetCardId else {
                                onNotice("Không thể lưu ảnh vừa chụp. Vui lòng thử lại.")
                                return
                            }
                            cropTargetCardId = targetCardId
                            cropSourcePhotoUri = savedUri
                        }
                    }
                },
                onCancel: {
                    showCardCameraPicker = false
                    cameraCaptureTargetCardId = nil
                }
            )
            .ignoresSafeArea()
        }
        #endif
    }

    @ViewBuilder
    private func cardDetailSheet(_ card: Card) -> some View {
        let badge = collectionCardMasteryBadge(for: card)
        let coverUri = card.coverPhoto?.uri.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasRealPhoto: Bool = {
            guard let uri = coverUri, !uri.isEmpty else { return false }
            return !uri.lowercased().hasPrefix("demo://")
        }()
        let partOfSpeechLabel = WordwayDisplayLabels.shared.partOfSpeechVi(partOfSpeech: card.partOfSpeech)
        let canShareDirectMoment = card.isEligibleForDirectMoment && enableMoments
        let cardLang = cardLanguageCode(for: card, store: store)
        let isCardSpeaking = store.isUtteranceActive(text: card.term, language: cardLang)
        let exampleTargetText = card.example?.target.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let isExampleSpeaking = !exampleTargetText.isEmpty &&
            store.isUtteranceActive(text: exampleTargetText, language: cardLang)

        WordwayBottomSheetOverlay(
            title: "Chi tiết thẻ",
            subtitle: card.topic?.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
                ? card.topic?.name
                : nil,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { detailCardId = nil }
        ) {
            // 1. Visual Hero Photo Stage (or clean badge strip + add-photo chip when text-only)
            if hasRealPhoto, let uri = coverUri {
                ZStack {
                    WordwayPhotoVisual(
                        photoUri: uri,
                        label: card.term,
                        height: 192,
                        cornerRadius: 22,
                        background: WordwayColors.surfaceTonal
                    )
                    .frame(maxWidth: .infinity)
                    .frame(height: 192)
                    .contentShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                    .onTapGesture {
                        WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                        onInspectPhoto(uri, card.term, card.sense)
                    }

                    VStack {
                        HStack {
                            WordwayPillTag(
                                text: badge.label,
                                background: badge.bg,
                                foreground: badge.ink,
                                borderColor: nil
                            )
                            Spacer()
                        }
                        Spacer()
                        HStack {
                            Spacer()
                            Button {
                                WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                photoEditCardId = card.id
                            } label: {
                                Circle()
                                    .fill(WordwayColors.surfaceElevated)
                                    .frame(width: 44, height: 44)
                                    .overlay(
                                        Circle().stroke(WordwayColors.actionOrangePrimary, lineWidth: 1.5)
                                    )
                                    .overlay(
                                        WordwayIcon(
                                            glyph: .edit,
                                            tint: WordwayColors.actionOrangePrimary,
                                            size: 18
                                        )
                                    )
                            }
                            .buttonStyle(.plain)
                            .disabled(isPreparingCardPhoto)
                            .accessibilityLabel("Đổi ảnh")
                        }
                    }
                    .padding(10)
                }
                .frame(height: 192)
                .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                )
            } else {
                HStack {
                    WordwayPillTag(
                        text: badge.label,
                        background: WordwayColors.surfaceElevated,
                        foreground: badge.ink,
                        borderColor: nil
                    )
                    Spacer()
                    WordwayTonalChip(
                        text: "Đổi ảnh",
                        icon: .photo,
                        selected: true,
                        selectedBg: WordwayColors.surfaceElevated,
                        selectedInk: WordwayColors.actionOrangeInk
                    ) {
                        photoEditCardId = card.id
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 12)
                .background(
                    card.mastery == .mastered
                        ? WordwayColors.actionGreenSoft
                        : WordwayColors.heroPeachBg
                )
                .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                )
            }

            // 2. Term + Phonetic + POS + Tactile Icon-Only Speaker CTA
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(card.term)
                        .font(.custom("Nunito-ExtraBold", size: 26, relativeTo: .title))
                        .foregroundColor(WordwayColors.inkPrimary)

                    HStack(spacing: 8) {
                        if let phonetic = card.phonetic?.trimmingCharacters(in: .whitespacesAndNewlines),
                           !phonetic.isEmpty {
                            Text(phonetic)
                                .font(WordwayFonts.bodyMedium)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        WordwayPillTag(
                            text: partOfSpeechLabel,
                            background: WordwayColors.surfaceTonal,
                            foreground: WordwayColors.inkSecondary,
                            borderColor: WordwayColors.borderTonal
                        )
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                Button {
                    WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                    store.speakText(card.term, language: cardLang)
                } label: {
                    ZStack(alignment: .top) {
                        Circle()
                            .fill(
                                isCardSpeaking
                                    ? WordwayColors.actionOrangePrimary
                                    : WordwayColors.brandTangerineLip
                            )
                            .frame(width: 52, height: 52)
                            .offset(y: 3)

                        Circle()
                            .fill(
                                isCardSpeaking
                                    ? WordwayColors.surfaceWarmActive
                                    : WordwayColors.heroPeachBg
                            )
                            .frame(width: 52, height: 52)
                            .overlay(
                                Circle().stroke(
                                    isCardSpeaking
                                        ? WordwayColors.actionOrangePrimary
                                        : WordwayColors.brandTangerineBorder,
                                    lineWidth: 2
                                )
                            )
                            .overlay(
                                WordwaySpeakerGlyph(
                                    isActive: isCardSpeaking,
                                    tint: WordwayColors.actionOrangePrimary,
                                    iconSize: 22
                                )
                            )
                    }
                    .frame(width: 52, height: 55)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Nghe phát âm \(card.term)")
            }

            // 3. Elevated Meaning Card
            VStack(alignment: .leading, spacing: 4) {
                Text("NGHĨA TIẾNG VIỆT")
                    .font(.custom("BeVietnamPro-SemiBold", size: 11, relativeTo: .caption2).weight(.heavy))
                    .tracking(0.6)
                    .foregroundColor(WordwayColors.inkTertiary)
                Text(
                    card.sense?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
                        ? (card.sense ?? "")
                        : "Chưa có nghĩa"
                )
                .font(WordwayFonts.headlineSmall)
                .fontWeight(.heavy)
                .foregroundColor(WordwayColors.inkPrimary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 14)
            .background(WordwayColors.surfaceTonal)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
            )

            // 4. Elevated Bilingual Example Card with icon-only Speaker replay & term highlight
            if let example = card.example, !exampleTargetText.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text("VÍ DỤ")
                            .font(.custom("BeVietnamPro-SemiBold", size: 11, relativeTo: .caption2).weight(.heavy))
                            .tracking(0.6)
                            .foregroundColor(WordwayColors.inkTertiary)

                        Spacer()

                        Button {
                            WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                            store.speakText(exampleTargetText, language: cardLang)
                        } label: {
                            Circle()
                                .fill(
                                    isExampleSpeaking
                                        ? WordwayColors.surfaceWarmActive
                                        : WordwayColors.surfaceTonal
                                )
                                .frame(width: 36, height: 36)
                                .overlay(
                                    Circle().stroke(
                                        isExampleSpeaking
                                            ? WordwayColors.actionOrangePrimary
                                            : WordwayColors.borderTonal,
                                        lineWidth: 1.5
                                    )
                                )
                                .overlay(
                                    WordwaySpeakerGlyph(
                                        isActive: isExampleSpeaking,
                                        tint: WordwayColors.actionOrangePrimary,
                                        iconSize: 16
                                    )
                                )
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Nghe câu ví dụ")
                    }

                    Text(highlightedExample(example.target, term: card.term))
                        .font(WordwayFonts.bodyLarge)
                        .fontWeight(.semibold)
                        .foregroundColor(WordwayColors.inkPrimary)

                    if !example.native.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(example.native)
                            .font(WordwayFonts.bodyMedium)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 14)
                .background(WordwayColors.surfaceElevated)
                .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                )
            }

            // 5. Two Compact Memory Metric Tiles
            HStack(spacing: 10) {
                CardDetailMetricTile(
                    icon: .refresh,
                    label: "Đã ôn tập",
                    value: "\(card.schedule.totalRecalls) lượt"
                )
                CardDetailMetricTile(
                    icon: .clock,
                    label: "Chu kỳ nhắc",
                    value: "\(card.schedule.intervalDays) ngày"
                )
            }
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                HStack(spacing: 10) {
                    WordwaySecondaryButton(
                        text: "Xóa thẻ",
                        icon: .trash,
                        compact: true,
                        lipColor: WordwayColors.dangerPrimary,
                        borderColor: WordwayColors.dangerPrimary.opacity(0.65),
                        inkColor: WordwayColors.dangerInk
                    ) {
                        detailCardId = nil
                        cardPendingDelete = card
                    }
                    .frame(width: 132)

                    if canShareDirectMoment {
                        WordwayPrimaryButton(
                            text: "Gửi bạn",
                            icon: .share,
                            tone: .burntOrange,
                            compact: true
                        ) {
                            detailCardId = nil
                            onShareCardToMoments(card.id)
                        }
                        .frame(maxWidth: .infinity)
                    } else {
                        WordwaySecondaryButton(text: "Đóng", compact: true) {
                            detailCardId = nil
                        }
                        .frame(maxWidth: .infinity)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
    }

    private func resolveEditableSourcePhotoUri(for card: Card) -> String? {
        let cover = card.coverPhoto?.uri.trimmingCharacters(in: .whitespacesAndNewlines)
        if let cover, isEditableLocalPhotoUri(cover), !IosMagicTouchStickerProcessor.isStickerPhotoUri(cover) {
            return cover
        }
        if let nonSticker = card.photos
            .map({ $0.uri.trimmingCharacters(in: .whitespacesAndNewlines) })
            .first(where: { isEditableLocalPhotoUri($0) && !IosMagicTouchStickerProcessor.isStickerPhotoUri($0) }) {
            return nonSticker
        }
        if let cover, isEditableLocalPhotoUri(cover) {
            return cover
        }
        return nil
    }

    @ViewBuilder
    private func cardPhotoSourceSheet(_ card: Card) -> some View {
        let editablePhotoUri = resolveEditableSourcePhotoUri(for: card)
        #if canImport(UIKit)
        let isCameraAvailable = UIImagePickerController.isSourceTypeAvailable(.camera)
        #else
        let isCameraAvailable = false
        #endif

        WordwayBottomSheetOverlay(
            title: "Đổi ảnh thẻ",
            subtitle: "Cắt lại, tách nhãn dán hoặc chọn ảnh mới cho “\(card.term)”",
            badgePose: .camera,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { photoEditCardId = nil }
        ) {
            if let currentUri = editablePhotoUri {
                Button {
                    WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                    photoEditCardId = nil
                    cropTargetCardId = card.id
                    cropSourcePhotoUri = currentUri
                } label: {
                    cardPhotoOptionRow(
                        icon: .sparkle,
                        title: "Cắt lại / tách nhãn dán ảnh hiện tại",
                        accentTint: WordwayColors.actionOrangePrimary,
                        accentBg: WordwayColors.heroPeachBg
                    )
                }
                .buttonStyle(.plain)
            }

            PhotosPicker(selection: $cardPickedPhotoItem, matching: .images, photoLibrary: .shared()) {
                cardPhotoOptionRow(
                    icon: .photo,
                    title: "Chọn ảnh từ Thư viện",
                    accentTint: WordwayColors.actionGreenPrimary,
                    accentBg: WordwayColors.heroMintBg
                )
            }
            .buttonStyle(.plain)

            if isCameraAvailable {
                Button {
                    WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                    photoEditCardId = nil
                    cameraCaptureTargetCardId = card.id
                    showCardCameraPicker = true
                } label: {
                    cardPhotoOptionRow(
                        icon: .camera,
                        title: "Chụp ảnh mới",
                        accentTint: WordwayColors.accentBlueInk,
                        accentBg: WordwayColors.accentBlueSoft
                    )
                }
                .buttonStyle(.plain)
            }
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                WordwaySecondaryButton(text: "Đóng", compact: true) {
                    photoEditCardId = nil
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
    }

    @ViewBuilder
    private func cardPhotoOptionRow(
        icon: WordwayIconGlyph,
        title: String,
        accentTint: Color,
        accentBg: Color
    ) -> some View {
        HStack(spacing: 12) {
            ZStack {
                Circle()
                    .fill(accentBg)
                    .frame(width: 44, height: 44)
                WordwayIcon(glyph: icon, tint: accentTint, size: 20)
            }
            Text(title)
                .font(WordwayFonts.titleSmall)
                .foregroundColor(WordwayColors.inkPrimary)
                .frame(maxWidth: .infinity, alignment: .leading)
            WordwayIcon(glyph: .forward, tint: WordwayColors.inkTertiary, size: 15)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .background(WordwayColors.canvasCream)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
    }
}

private struct CardDetailMetricTile: View {
    let icon: WordwayIconGlyph
    let label: String
    let value: String

    var body: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(WordwayColors.surfaceElevated)
                .frame(width: 30, height: 30)
                .overlay(
                    WordwayIcon(
                        glyph: icon,
                        tint: WordwayColors.actionOrangeInk,
                        size: 15,
                        strokeWidth: 2
                    )
                )

            VStack(alignment: .leading, spacing: 1) {
                Text(label)
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkTertiary)
                Text(value)
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .fontWeight(.heavy)
                    .foregroundColor(WordwayColors.inkPrimary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(WordwayColors.surfaceMuted)
        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1)
        )
    }
}

#if canImport(UIKit)
struct IosCardCameraPickerView: UIViewControllerRepresentable {
    let onCapture: (UIImage) -> Void
    let onCancel: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onCapture: onCapture, onCancel: onCancel)
    }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.allowsEditing = false
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UINavigationControllerDelegate, UIImagePickerControllerDelegate {
        let onCapture: (UIImage) -> Void
        let onCancel: () -> Void

        init(onCapture: @escaping (UIImage) -> Void, onCancel: @escaping () -> Void) {
            self.onCapture = onCapture
            self.onCancel = onCancel
        }

        func imagePickerController(
            _ picker: UIImagePickerController,
            didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]
        ) {
            if let image = info[.originalImage] as? UIImage {
                onCapture(image)
            } else {
                onCancel()
            }
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
            onCancel()
        }
    }
}
#endif
