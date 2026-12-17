import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Storybook Tactile interactive 1:1 circular-spotlight object crop and die-cut sticker sheet
/// shared across Ask Result (`WordwayAskTabView`) and Card Detail (`ADR-0013`, `ADR-0015`).
struct WordwayPhotoCropSheet: View {
    let sourceUri: String
    let termHint: String
    var showStickerCutoutOption: Bool = true
    let onDismiss: () -> Void
    let onApplyCroppedUri: (String) -> Void
    var onApplyStickerUri: (String) -> Void = { _ in }

    private static let defaultObjectZoom: CGFloat = 1.45
    private static let minZoom: CGFloat = 1.0
    private static let maxZoom: CGFloat = 4.0
    private static let zoomPresets: [(zoom: CGFloat, label: String)] = [
        (1.0, "Toàn ảnh 1x"),
        (1.45, "Cận vật 1.5x"),
        (2.3, "Phóng to 2.3x"),
    ]

    @State private var zoom: CGFloat = defaultObjectZoom
    @State private var lastZoom: CGFloat = defaultObjectZoom
    @State private var panOffset: CGSize = .zero
    @State private var lastPanOffset: CGSize = .zero
    @State private var viewportSide: CGFloat = 280
    @State private var isSavingCrop: Bool = false
    @State private var isSegmentingSticker: Bool = false
    @State private var cropError: String? = nil
    #if canImport(UIKit)
    @State private var loadedImage: UIImage? = nil
    @State private var didAttemptLoad: Bool = false
    #endif

    private var isBusy: Bool {
        isSavingCrop || isSegmentingSticker
    }

    private var cropSubjectAccessibilityLabel: String {
        let trimmed = termHint.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "Ảnh vật thể để cắt" : "Ảnh \(trimmed) để cắt"
    }

    private var hasLoadedBitmap: Bool {
        #if canImport(UIKit)
        loadedImage != nil
        #else
        false
        #endif
    }

    var body: some View {
        WordwayBottomSheetOverlay(
            title: "Chỉnh nhãn dán vật thể",
            subtitle: "Đưa vật vào vòng tròn để tách nhãn dán hoặc cắt ảnh",
            badgePose: .camera,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: {
                if !isBusy {
                    onDismiss()
                }
            }
        ) {
            VStack(spacing: 12) {
                cropViewport()

                if let err = cropError {
                    WordwayNoticeBanner(text: err, isError: true)
                }

                HStack(spacing: 8) {
                    ForEach(Self.zoomPresets, id: \.zoom) { preset in
                        let selected = abs(zoom - preset.zoom) < 0.18
                        WordwayTonalChip(text: preset.label, selected: selected) {
                            withAnimation(.spring(response: 0.24, dampingFraction: 0.8)) {
                                zoom = preset.zoom
                                lastZoom = preset.zoom
                                let clamped = clampedPanOffset(panOffset, for: preset.zoom, boxSize: viewportSide)
                                panOffset = clamped
                                lastPanOffset = clamped
                            }
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .center)
            }
            .frame(maxWidth: .infinity)
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                VStack(spacing: 8) {
                    if showStickerCutoutOption {
                        WordwayPrimaryButton(
                            text: isSegmentingSticker ? "Đang tách nhãn dán..." : "Tách nhãn dán vật thể",
                            icon: .sparkle,
                            tone: .burntOrange,
                            compact: true,
                            enabled: !isBusy && hasLoadedBitmap
                        ) {
                            applyStickerCutout()
                        }
                    }

                    GeometryReader { rowGeo in
                        let usableWidth = max(0, rowGeo.size.width - 10)
                        let resetWidth = usableWidth * 0.375
                        let cropWidth = usableWidth * 0.625
                        HStack(spacing: 10) {
                            WordwaySecondaryButton(
                                text: "Đặt lại",
                                compact: true,
                                enabled: !isBusy
                            ) {
                                withAnimation(.spring(response: 0.28, dampingFraction: 0.8)) {
                                    zoom = Self.defaultObjectZoom
                                    lastZoom = Self.defaultObjectZoom
                                    panOffset = .zero
                                    lastPanOffset = .zero
                                    cropError = nil
                                }
                            }
                            .frame(width: resetWidth)

                            WordwayPrimaryButton(
                                text: isSavingCrop ? "Đang cắt ảnh..." : "Cắt ảnh tròn",
                                icon: .check,
                                tone: .success,
                                compact: true,
                                enabled: !isBusy && hasLoadedBitmap
                            ) {
                                applyCrop()
                            }
                            .frame(width: cropWidth)
                        }
                    }
                    .frame(height: 47)
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
        #if canImport(UIKit)
        .task(id: sourceUri) {
            didAttemptLoad = false
            cropError = nil
            zoom = Self.defaultObjectZoom
            lastZoom = Self.defaultObjectZoom
            panOffset = .zero
            lastPanOffset = .zero
            if let cached = IosAsyncImageCache.shared.cachedImage(uriString: sourceUri) {
                loadedImage = cached
                didAttemptLoad = true
                return
            }
            loadedImage = await IosAsyncImageCache.shared.loadImage(uriString: sourceUri)
            didAttemptLoad = true
        }
        #endif
        .onChange(of: zoom) { _, nextZoom in
            let clamped = clampedPanOffset(panOffset, for: nextZoom, boxSize: viewportSide)
            panOffset = clamped
            lastPanOffset = clamped
        }
    }

    @ViewBuilder
    private func cropViewport() -> some View {
        let cropShape = RoundedRectangle(cornerRadius: 24, style: .continuous)
        Color.clear
            .aspectRatio(1.0, contentMode: .fit)
            .frame(maxWidth: .infinity)
            .overlay {
                GeometryReader { geo in
                    let side = max(1, min(geo.size.width, geo.size.height))
                    ZStack {
                        WordwayColors.cameraDark

                        #if canImport(UIKit)
                        if let image = loadedImage {
                            Image(uiImage: image)
                                .resizable()
                                .scaledToFill()
                                .frame(width: side, height: side)
                                .scaleEffect(zoom)
                                .offset(panOffset)
                                .clipped()
                                .accessibilityLabel(cropSubjectAccessibilityLabel)
                                .gesture(
                                    DragGesture()
                                        .onChanged { value in
                                            let proposed = CGSize(
                                                width: lastPanOffset.width + value.translation.width,
                                                height: lastPanOffset.height + value.translation.height
                                            )
                                            panOffset = clampedPanOffset(proposed, for: zoom, boxSize: side)
                                        }
                                        .onEnded { _ in
                                            lastPanOffset = panOffset
                                        }
                                )
                                .simultaneousGesture(
                                    MagnificationGesture()
                                        .onChanged { scale in
                                            zoom = max(Self.minZoom, min(Self.maxZoom, lastZoom * scale))
                                        }
                                        .onEnded { _ in
                                            lastZoom = zoom
                                        }
                                )
                        } else if didAttemptLoad {
                            Text("Không tải được ảnh gốc để cắt.")
                                .font(WordwayFonts.bodyMedium)
                                .foregroundColor(WordwayColors.inkOnDark)
                                .multilineTextAlignment(.center)
                                .padding(16)
                        } else {
                            WordwayPhotoVisual(
                                photoUri: sourceUri,
                                label: termHint.isEmpty ? "Ảnh vật thể" : termHint,
                                height: side,
                                cornerRadius: 24
                            )
                        }
                        #else
                        Text("Không tải được ảnh gốc để cắt.")
                            .font(WordwayFonts.bodyMedium)
                            .foregroundColor(WordwayColors.inkOnDark)
                            .multilineTextAlignment(.center)
                            .padding(16)
                        #endif

                        // Circular spotlight mask preview matching Vocab found & Arcade 60s thumbnails
                        Canvas { ctx, canvasSize in
                            let minDim = min(canvasSize.width, canvasSize.height)
                            let radius = minDim * 0.43
                            let center = CGPoint(x: canvasSize.width * 0.5, y: canvasSize.height * 0.5)
                            let circleRect = CGRect(
                                x: center.x - radius,
                                y: center.y - radius,
                                width: radius * 2,
                                height: radius * 2
                            )
                            var spotlight = Path(CGRect(origin: .zero, size: canvasSize))
                            spotlight.addEllipse(in: circleRect)
                            ctx.fill(
                                spotlight,
                                with: .color(Color.black.opacity(0.56)),
                                style: FillStyle(eoFill: true)
                            )
                            ctx.stroke(
                                Path(ellipseIn: circleRect),
                                with: .color(Color.white.opacity(0.92)),
                                lineWidth: 3
                            )
                        }
                        .allowsHitTesting(false)
                    }
                    .frame(width: side, height: side)
                    .onAppear {
                        viewportSide = side
                    }
                    .onChange(of: side) { _, nextSide in
                        viewportSide = nextSide
                        let clamped = clampedPanOffset(panOffset, for: zoom, boxSize: nextSide)
                        panOffset = clamped
                        lastPanOffset = clamped
                    }
                }
            }
            .clipShape(cropShape)
            .overlay(cropShape.stroke(WordwayColors.borderCrisp, lineWidth: 2))
    }

    /// Computes rendered dimensions of `.scaledToFill()` inside the square viewport
    /// accounting for portrait/landscape aspect ratios so pan and crop stay 1:1 aligned (`ADR-0015`).
    private func viewportScaledSize(for currentZoom: CGFloat, boxSize: CGFloat) -> CGSize {
        let box = max(1, boxSize)
        let safeZoom = max(Self.minZoom, currentZoom)
        #if canImport(UIKit)
        if let image = loadedImage, image.size.width > 0, image.size.height > 0 {
            let shortSide = min(image.size.width, image.size.height)
            let fittedW = box * (image.size.width / shortSide)
            let fittedH = box * (image.size.height / shortSide)
            return CGSize(width: fittedW * safeZoom, height: fittedH * safeZoom)
        }
        #endif
        return CGSize(width: box * safeZoom, height: box * safeZoom)
    }

    private func clampedPanOffset(_ proposed: CGSize, for currentZoom: CGFloat, boxSize: CGFloat) -> CGSize {
        let box = max(1, boxSize)
        let scaled = viewportScaledSize(for: currentZoom, boxSize: box)
        let maxPanX = max(0, (scaled.width - box) * 0.5)
        let maxPanY = max(0, (scaled.height - box) * 0.5)
        return CGSize(
            width: max(-maxPanX, min(maxPanX, proposed.width)),
            height: max(-maxPanY, min(maxPanY, proposed.height))
        )
    }

    private func normalizedFocusCenter() -> (x: CGFloat, y: CGFloat) {
        let scaled = viewportScaledSize(for: zoom, boxSize: viewportSide)
        let centerX = max(0.05, min(0.95, 0.5 - (panOffset.width / max(1, scaled.width))))
        let centerY = max(0.05, min(0.95, 0.5 - (panOffset.height / max(1, scaled.height))))
        return (x: centerX, y: centerY)
    }

    private func resolveLocalFileUrl(from raw: String) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if trimmed.lowercased().hasPrefix("asset://") {
            if let bundledPath = IosAssetBundleResolver.resolveBundledAssetPath(uriString: trimmed) {
                return URL(fileURLWithPath: bundledPath)
            }
            return nil
        }
        if let url = URL(string: trimmed), url.isFileURL {
            return url
        }
        if FileManager.default.fileExists(atPath: trimmed) {
            return URL(fileURLWithPath: trimmed)
        }
        return nil
    }

    private func applyStickerCutout() {
        guard showStickerCutoutOption else { return }
        guard !sourceUri.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().hasPrefix("demo://") else {
            cropError = "Ảnh minh họa không hỗ trợ tách nhãn dán. Hãy chọn hoặc chụp ảnh thật."
            return
        }
        guard !IosMagicTouchStickerProcessor.isStickerPhotoUri(sourceUri) else {
            cropError = "Ảnh này đã là nhãn dán tách nền. Hãy chọn ảnh gốc hoặc chụp ảnh mới."
            return
        }
        let focus = normalizedFocusCenter()
        let currentZoom = zoom
        let source = sourceUri
        isSegmentingSticker = true
        cropError = nil
        Task {
            var tempSpotlightUrl: URL? = nil
            defer {
                if let tempUrl = tempSpotlightUrl {
                    try? FileManager.default.removeItem(at: tempUrl)
                }
            }

            var targetUri = source
            var tapX = focus.x
            var tapY = focus.y

            #if canImport(UIKit)
            if currentZoom > 1.15, let sourceUrl = resolveLocalFileUrl(from: source) {
                let spotlight = await Task.detached(priority: .userInitiated) {
                    IosPhotoCompressor.cropSpotlightForSticker(
                        sourceUrl: sourceUrl,
                        centerX: focus.x,
                        centerY: focus.y,
                        zoom: currentZoom,
                        contextMargin: 0.25
                    )
                }.value
                if let spotlight {
                    tempSpotlightUrl = spotlight.url
                    targetUri = spotlight.url.absoluteString
                    tapX = spotlight.tapNormalizedX
                    tapY = spotlight.tapNormalizedY
                }
            }
            #endif

            let stickerUri = await IosMagicTouchStickerProcessor.segmentToSticker(
                sourceUriString: targetUri,
                tapNormalizedX: tapX,
                tapNormalizedY: tapY
            )
            await MainActor.run {
                defer { isSegmentingSticker = false }
                if let stickerUri, !stickerUri.isEmpty {
                    onApplyStickerUri(stickerUri)
                } else {
                    cropError = "Chưa tách được viền vật thể rõ ràng. Bạn có thể bấm Cắt ảnh tròn bên dưới."
                }
            }
        }
    }

    private func applyCrop() {
        #if canImport(UIKit)
        guard !sourceUri.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().hasPrefix("demo://") else {
            onApplyCroppedUri(sourceUri)
            return
        }
        guard let url = resolveLocalFileUrl(from: sourceUri) else {
            cropError = "Không tìm thấy ảnh gốc để cắt."
            return
        }
        isSavingCrop = true
        cropError = nil
        let focus = normalizedFocusCenter()
        let currentZoom = zoom
        Task {
            let croppedUrl = await Task.detached(priority: .userInitiated) {
                IosPhotoCompressor.cropSquareObjectPhoto(
                    sourceUrl: url,
                    centerX: focus.x,
                    centerY: focus.y,
                    zoom: currentZoom
                )
            }.value
            await MainActor.run {
                defer { isSavingCrop = false }
                if let croppedUrl {
                    onApplyCroppedUri(croppedUrl.absoluteString)
                } else {
                    cropError = "Không thể cắt ảnh này. Hãy thử chỉnh lại vùng chọn hoặc đóng hộp thoại."
                }
            }
        }
        #else
        onApplyCroppedUri(sourceUri)
        #endif
    }
}
