@preconcurrency import AVFoundation
#if canImport(CoreImage)
import CoreImage
#endif
import Observation
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

enum IosCameraAvailabilityState: Equatable {
    case liveReady
    case permissionRequired
    case permissionDenied
    case unavailable
}

/// Queue-confined configuration & run intent serialized strictly on `sessionQueue`.
private final class SessionConfigState: @unchecked Sendable {
    var configured: Bool = false
    var shouldRun: Bool = false
}

/// Tiny lock-guarded holder retaining at most the latest live preview `CVPixelBuffer` for
/// synchronous Frame-0 snapshots on shutter tap, released immediately on pause/stop (`ADR-0016`).
private final class LatestFrameStore: @unchecked Sendable {
    private let lock = NSLock()
    private var latestPixelBuffer: CVPixelBuffer?

    func store(_ pixelBuffer: CVPixelBuffer) {
        lock.lock()
        latestPixelBuffer = pixelBuffer
        lock.unlock()
    }

    func snapshotPixelBuffer() -> CVPixelBuffer? {
        lock.lock()
        let buffer = latestPixelBuffer
        lock.unlock()
        return buffer
    }

    func clear() {
        lock.lock()
        latestPixelBuffer = nil
        lock.unlock()
    }
}

/// Manages real iOS `AVCaptureSession` + `AVCapturePhotoOutput` capture with synchronous Frame-0
/// preview snapshots, overlay pause/resume, and graceful fallback to Bé Cam Studio on Simulator
/// or denied camera permissions (`ADR-0016`).
@MainActor
@Observable
final class IosCameraController: NSObject {
    var availability: IosCameraAvailabilityState = .unavailable
    var isCapturing: Bool = false
    var isPausedForOverlay: Bool = false

    @ObservationIgnored nonisolated let session = AVCaptureSession()
    @ObservationIgnored private let photoOutput = AVCapturePhotoOutput()
    @ObservationIgnored private let videoOutput = AVCaptureVideoDataOutput()
    @ObservationIgnored private let sessionQueue = DispatchQueue(label: "com.wordway.ios.camera.session")
    @ObservationIgnored private let frameQueue = DispatchQueue(
        label: "com.wordway.ios.camera.frames",
        qos: .userInteractive
    )
    @ObservationIgnored nonisolated private let configState = SessionConfigState()
    @ObservationIgnored private let latestFrameStore = LatestFrameStore()
    #if canImport(CoreImage)
    @ObservationIgnored private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    #endif
    @ObservationIgnored private var isConfigured: Bool = false
    @ObservationIgnored private var pendingContinuation: CheckedContinuation<String?, Never>?
    @ObservationIgnored private var captureTimeoutTask: Task<Void, Never>?
    @ObservationIgnored private var notificationTokens: [NSObjectProtocol] = []

    override init() {
        super.init()
        observeSessionInterruptions()
        refreshAvailability()
    }

    deinit {
        for token in notificationTokens {
            NotificationCenter.default.removeObserver(token)
        }
        captureTimeoutTask?.cancel()
        if let continuation = pendingContinuation {
            pendingContinuation = nil
            continuation.resume(returning: nil)
        }
        latestFrameStore.clear()
        stopSessionImmediate()
    }

    /// Read-only status probe; never configures or starts `AVCaptureSession` so non-camera tabs
    /// (Onboarding, Home, Học tập, Moments, Settings) keep the camera hardware idle (`ADR-0016`).
    func refreshAvailability() {
        #if targetEnvironment(simulator)
        availability = .unavailable
        #else
        guard Self.preferredCameraDevice() != nil else {
            availability = .unavailable
            return
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            availability = .liveReady
        case .notDetermined:
            availability = .permissionRequired
        case .denied, .restricted:
            availability = .permissionDenied
        @unknown default:
            availability = .unavailable
        }
        #endif
    }

    func requestPermission(completion: @escaping (Bool) -> Void = { _ in }) {
        #if targetEnvironment(simulator)
        availability = .unavailable
        completion(false)
        #else
        guard Self.preferredCameraDevice() != nil else {
            availability = .unavailable
            completion(false)
            return
        }
        AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
            Task { @MainActor [weak self] in
                guard let self else {
                    completion(granted)
                    return
                }
                self.availability = granted ? .liveReady : .permissionDenied
                completion(granted)
            }
        }
        #endif
    }

    func startSession() {
        guard availability == .liveReady, !isPausedForOverlay else { return }
        configureAndStartIfNeeded()
    }

    /// Stops live `AVCaptureSession` streaming during Thinking/Result overlays or photo pickers so
    /// 30 fps ISP/GPU frames never contend with Gemma 4 inference (`ADR-0016`).
    func pausePreview() {
        isPausedForOverlay = true
        resumePendingCapture(nil)
        latestFrameStore.clear()
        stopSessionImmediate()
    }

    /// Resumes live `AVCaptureSession` streaming when returning to the Camera viewfinder.
    func resumePreview() {
        isPausedForOverlay = false
        guard availability == .liveReady else { return }
        configureAndStartIfNeeded()
    }

    func stopSession() {
        resumePendingCapture(nil)
        latestFrameStore.clear()
        stopSessionImmediate()
    }

    nonisolated func stopSessionImmediate() {
        let captureSession = session
        let stateBox = configState
        sessionQueue.async {
            stateBox.shouldRun = false
            if captureSession.isRunning {
                captureSession.stopRunning()
            }
        }
    }

    #if canImport(UIKit)
    /// Renders the latest video preview frame synchronously on shutter tap so Frame 0 freezes
    /// immediately before `capturePhoto` finishes encoding (`ADR-0016`).
    func capturePreviewSnapshotImage() -> UIImage? {
        #if targetEnvironment(simulator) || !canImport(CoreImage)
        return nil
        #else
        guard let pixelBuffer = latestFrameStore.snapshotPixelBuffer() else {
            return nil
        }
        let ciImage = CIImage(cvPixelBuffer: pixelBuffer)
        let extent = ciImage.extent
        guard !extent.isEmpty,
              let cgImage = ciContext.createCGImage(ciImage, from: extent) else {
            return nil
        }
        return UIImage(cgImage: cgImage)
        #endif
    }
    #endif

    func capturePhoto() async -> String? {
        #if targetEnvironment(simulator) || !canImport(UIKit)
        return nil
        #else
        guard availability == .liveReady, isConfigured, !isCapturing, !isPausedForOverlay else {
            return nil
        }
        isCapturing = true
        return await withCheckedContinuation { continuation in
            self.pendingContinuation = continuation
            self.captureTimeoutTask?.cancel()
            self.captureTimeoutTask = Task { [weak self] in
                try? await Task.sleep(for: .seconds(6))
                guard !Task.isCancelled else { return }
                self?.resumePendingCapture(nil)
            }
            let captureSession = self.session
            let output = self.photoOutput
            self.sessionQueue.async { [weak self] in
                guard captureSession.isRunning,
                      !captureSession.isInterrupted,
                      let conn = output.connection(with: .video),
                      conn.isActive,
                      conn.isEnabled,
                      !output.availablePhotoCodecTypes.isEmpty else {
                    Task { @MainActor [weak self] in
                        self?.resumePendingCapture(nil)
                    }
                    return
                }
                guard let self else { return }
                let settings = AVCapturePhotoSettings()
                if #available(iOS 16.0, *) {
                    settings.maxPhotoDimensions = output.maxPhotoDimensions
                }
                settings.photoQualityPrioritization = .speed
                output.capturePhoto(with: settings, delegate: self)
            }
        }
        #endif
    }

    private func observeSessionInterruptions() {
        #if os(iOS)
        let center = NotificationCenter.default
        let interruptedToken = center.addObserver(
            forName: .AVCaptureSessionWasInterrupted,
            object: session,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.resumePendingCapture(nil)
            }
        }
        let errorToken = center.addObserver(
            forName: .AVCaptureSessionRuntimeError,
            object: session,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.resumePendingCapture(nil)
            }
        }
        notificationTokens = [interruptedToken, errorToken]
        #endif
    }

    fileprivate func resumePendingCapture(_ uri: String?) {
        captureTimeoutTask?.cancel()
        captureTimeoutTask = nil
        isCapturing = false
        let continuation = pendingContinuation
        pendingContinuation = nil
        continuation?.resume(returning: uri)
    }

    private func configureAndStartIfNeeded() {
        #if !targetEnvironment(simulator)
        let captureSession = session
        let output = photoOutput
        let previewVideoOutput = videoOutput
        let previewFrameQueue = frameQueue
        let stateBox = configState
        sessionQueue.async { [weak self] in
            stateBox.shouldRun = true
            if !stateBox.configured {
                #if os(iOS)
                captureSession.automaticallyConfiguresApplicationAudioSession = false
                #endif
                captureSession.beginConfiguration()
                if captureSession.canSetSessionPreset(.photo) {
                    captureSession.sessionPreset = .photo
                }
                do {
                    guard let device = Self.preferredCameraDevice() else {
                        captureSession.commitConfiguration()
                        Task { @MainActor [weak self] in
                            self?.availability = .unavailable
                        }
                        return
                    }
                    let input = try AVCaptureDeviceInput(device: device)
                    guard captureSession.canAddInput(input) else {
                        captureSession.commitConfiguration()
                        Task { @MainActor [weak self] in
                            self?.availability = .unavailable
                        }
                        return
                    }
                    captureSession.addInput(input)
                    guard captureSession.canAddOutput(output) else {
                        captureSession.removeInput(input)
                        captureSession.commitConfiguration()
                        Task { @MainActor [weak self] in
                            self?.availability = .unavailable
                        }
                        return
                    }
                    captureSession.addOutput(output)
                    if #available(iOS 16.0, *) {
                        let supported = device.activeFormat.supportedMaxPhotoDimensions
                        let bestDim = supported
                            .filter { $0.width >= 1280 && $0.height >= 960 }
                            .min { Int64($0.width) * Int64($0.height) < Int64($1.width) * Int64($1.height) }
                            ?? supported.max { Int64($0.width) * Int64($0.height) < Int64($1.width) * Int64($1.height) }
                        if let bestDim {
                            output.maxPhotoDimensions = bestDim
                        }
                    }

                    previewVideoOutput.alwaysDiscardsLateVideoFrames = true
                    previewVideoOutput.videoSettings = [
                        kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA)
                    ]
                    if let self {
                        previewVideoOutput.setSampleBufferDelegate(self, queue: previewFrameQueue)
                    }
                    if captureSession.canAddOutput(previewVideoOutput) {
                        captureSession.addOutput(previewVideoOutput)
                        if let videoConnection = previewVideoOutput.connection(with: .video) {
                            if #available(iOS 17.0, *), videoConnection.isVideoRotationAngleSupported(90) {
                                videoConnection.videoRotationAngle = 90
                            }
                            if device.position == .front, videoConnection.isVideoMirroringSupported {
                                videoConnection.isVideoMirrored = true
                            }
                        }
                    }

                    captureSession.commitConfiguration()
                    stateBox.configured = true
                    Task { @MainActor [weak self] in
                        self?.isConfigured = true
                    }
                } catch {
                    captureSession.commitConfiguration()
                    Task { @MainActor [weak self] in
                        self?.availability = .unavailable
                    }
                    return
                }
            }
            if stateBox.shouldRun && !captureSession.isRunning {
                captureSession.startRunning()
            }
        }
        #endif
    }

    nonisolated private static func preferredCameraDevice() -> AVCaptureDevice? {
        AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
            ?? AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front)
            ?? AVCaptureDevice.default(for: .video)
    }
}

#if canImport(UIKit)
extension IosCameraController: AVCaptureVideoDataOutputSampleBufferDelegate {
    nonisolated func captureOutput(
        _ output: AVCaptureOutput,
        didOutput sampleBuffer: CMSampleBuffer,
        from connection: AVCaptureConnection
    ) {
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        latestFrameStore.store(pixelBuffer)
    }
}

extension IosCameraController: AVCapturePhotoCaptureDelegate {
    nonisolated func photoOutput(
        _ output: AVCapturePhotoOutput,
        didFinishProcessingPhoto photo: AVCapturePhoto,
        error: Error?
    ) {
        let rawData = (error == nil) ? photo.fileDataRepresentation() : nil
        Task { @MainActor [weak self] in
            guard let self else { return }
            guard let data = rawData else {
                self.resumePendingCapture(nil)
                return
            }
            let capturedUri: String? = await Task.detached(priority: .userInitiated) {
                guard let image = UIImage(data: data),
                      let savedUrl = IosPhotoCompressor.compressAndStripExif(image: image) else {
                    return nil
                }
                return savedUrl.absoluteString
            }.value
            self.resumePendingCapture(capturedUri)
        }
    }
}

private final class CameraPreviewLayerHostView: UIView {
    override class var layerClass: AnyClass {
        AVCaptureVideoPreviewLayer.self
    }

    var previewLayer: AVCaptureVideoPreviewLayer? {
        layer as? AVCaptureVideoPreviewLayer
    }
}

/// Edge-to-edge SwiftUI wrapper around `AVCaptureVideoPreviewLayer`.
struct IosLiveCameraPreview: UIViewRepresentable {
    var controller: IosCameraController

    func makeUIView(context: Context) -> UIView {
        let host = CameraPreviewLayerHostView()
        host.backgroundColor = UIColor(red: 0.078, green: 0.067, blue: 0.059, alpha: 1.0)
        host.previewLayer?.videoGravity = .resizeAspectFill
        host.previewLayer?.session = controller.session
        if controller.availability == .liveReady && !controller.isPausedForOverlay {
            let activeController = controller
            Task { @MainActor in
                activeController.startSession()
            }
        }
        return host
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        guard let host = uiView as? CameraPreviewLayerHostView else { return }
        if host.previewLayer?.session !== controller.session {
            host.previewLayer?.session = controller.session
        }
    }
}
#endif
