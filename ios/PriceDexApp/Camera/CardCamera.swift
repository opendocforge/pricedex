import AVFoundation
import SwiftUI
import UIKit

/// Caméra du parcours photo : aperçu, repérage de la carte en direct sur le plan Y des
/// images (≈ 9 par seconde) et photo pleine définition.
final class CardCamera: NSObject, ObservableObject, AVCaptureVideoDataOutputSampleBufferDelegate, AVCapturePhotoCaptureDelegate {
    enum Availability { case unknown, ready, denied, unavailable }

    let session = AVCaptureSession()
    private let photoOutput = AVCapturePhotoOutput()
    private let videoOutput = AVCaptureVideoDataOutput()
    private let sessionQueue = DispatchQueue(label: "fr.pepite.camera.session")
    private let frameQueue = DispatchQueue(label: "fr.pepite.camera.frames")
    private var device: AVCaptureDevice?
    private var configured = false

    /// Moteur Rust appelé sur la file des images (le moteur est utilisable depuis n'importe quel fil).
    var engine: PriceDexEngine?
    /// Résultat du repérage d'une image, appelé sur la file des images.
    var onFrame: ((FfiFrameDetection?) -> Void)?
    /// Couche d'aperçu, pour convertir un toucher en point de mise au point.
    weak var previewLayer: AVCaptureVideoPreviewLayer?

    private let lock = NSLock()
    private var liveDetection = true
    private var lastFrameTime: CFTimeInterval = 0
    private var photoCompletion: ((Data?) -> Void)?

    /// Intervalle minimal entre deux repérages sur l'aperçu.
    private let frameInterval: CFTimeInterval = 0.11

    var isLiveDetectionEnabled: Bool {
        get { lock.lock(); defer { lock.unlock() }; return liveDetection }
        set { lock.lock(); liveDetection = newValue; lock.unlock() }
    }

    /// Demande l'accès à la caméra si besoin, puis prépare la session.
    func prepare(completion: @escaping (Availability) -> Void) {
        // Sans caméra (simulateur), pas de demande d'accès : la galerie reste disponible.
        guard AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back) != nil else {
            completion(.unavailable)
            return
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            configure(completion: completion)
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in
                if granted {
                    self.configure(completion: completion)
                } else {
                    DispatchQueue.main.async { completion(.denied) }
                }
            }
        default:
            completion(.denied)
        }
    }

    private func configure(completion: @escaping (Availability) -> Void) {
        sessionQueue.async {
            if self.configured {
                DispatchQueue.main.async { completion(.ready) }
                return
            }
            self.session.beginConfiguration()
            self.session.sessionPreset = .photo
            guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
                  let input = try? AVCaptureDeviceInput(device: device),
                  self.session.canAddInput(input) else {
                self.session.commitConfiguration()
                DispatchQueue.main.async { completion(.unavailable) }
                return
            }
            self.session.addInput(input)
            self.device = device
            if self.session.canAddOutput(self.photoOutput) {
                self.session.addOutput(self.photoOutput)
            }
            self.videoOutput.videoSettings = [
                kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange,
            ]
            self.videoOutput.alwaysDiscardsLateVideoFrames = true
            self.videoOutput.setSampleBufferDelegate(self, queue: self.frameQueue)
            if self.session.canAddOutput(self.videoOutput) {
                self.session.addOutput(self.videoOutput)
            }
            // Photo à l'endroit en portrait (orientation enregistrée dans l'EXIF).
            if let connection = self.photoOutput.connection(with: .video), connection.isVideoRotationAngleSupported(90) {
                connection.videoRotationAngle = 90
            }
            self.session.commitConfiguration()
            self.configured = true
            DispatchQueue.main.async { completion(.ready) }
        }
    }

    func start() {
        sessionQueue.async {
            if self.configured && !self.session.isRunning { self.session.startRunning() }
        }
    }

    func stop() {
        setTorch(false)
        sessionQueue.async {
            if self.session.isRunning { self.session.stopRunning() }
        }
    }

    func setTorch(_ on: Bool) {
        sessionQueue.async {
            guard let device = self.device, device.hasTorch, (try? device.lockForConfiguration()) != nil else { return }
            device.torchMode = on ? .on : .off
            device.unlockForConfiguration()
        }
    }

    /// Mise au point et exposition sur un point de l'aperçu : une fois quand on le touche, en
    /// continu (`tracking`) sur la carte repérée, qui peut encore bouger.
    func focus(atLayerPoint point: CGPoint, tracking: Bool = false) {
        guard let layer = previewLayer else { return }
        let devicePoint = layer.captureDevicePointConverted(fromLayerPoint: point)
        let focusMode: AVCaptureDevice.FocusMode = tracking ? .continuousAutoFocus : .autoFocus
        let exposureMode: AVCaptureDevice.ExposureMode = tracking ? .continuousAutoExposure : .autoExpose
        sessionQueue.async {
            guard let device = self.device, (try? device.lockForConfiguration()) != nil else { return }
            if device.isFocusPointOfInterestSupported && device.isFocusModeSupported(focusMode) {
                device.focusPointOfInterest = devicePoint
                device.focusMode = focusMode
            }
            if device.isExposurePointOfInterestSupported && device.isExposureModeSupported(exposureMode) {
                device.exposurePointOfInterest = devicePoint
                device.exposureMode = exposureMode
            }
            device.unlockForConfiguration()
        }
    }

    /// Photo pleine définition (JPEG/HEIF avec son orientation), `nil` en cas d'échec.
    func capturePhoto(completion: @escaping (Data?) -> Void) {
        sessionQueue.async {
            guard self.configured, self.session.isRunning, self.photoCompletion == nil else {
                DispatchQueue.main.async { completion(nil) }
                return
            }
            self.photoCompletion = completion
            let settings = AVCapturePhotoSettings(format: [AVVideoCodecKey: AVVideoCodecType.jpeg])
            self.photoOutput.capturePhoto(with: settings, delegate: self)
        }
    }

    /// La même, à attendre depuis une tâche.
    func capturePhoto() async -> UIImage? {
        let data = await withCheckedContinuation { continuation in
            capturePhoto { continuation.resume(returning: $0) }
        }
        return data.flatMap(UIImage.init(data:))
    }

    func photoOutput(_ output: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto, error: Error?) {
        let data = error == nil ? photo.fileDataRepresentation() : nil
        sessionQueue.async {
            let completion = self.photoCompletion
            self.photoCompletion = nil
            DispatchQueue.main.async { completion?(data) }
        }
    }

    // MARK: - Repérage en direct

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard isLiveDetectionEnabled, let engine, let onFrame else { return }
        let now = CACurrentMediaTime()
        guard now - lastFrameTime >= frameInterval else { return }
        lastFrameTime = now
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer),
              let plane = Self.lumaPlane(pixelBuffer, maxSide: 960) else { return }
        // Image du capteur en paysage : 90° pour la remettre à l'endroit en portrait.
        let detection = engine.detectCardInFrame(
            width: UInt32(plane.width),
            height: UInt32(plane.height),
            rowStride: UInt32(plane.width),
            luma: plane.data,
            rotationDegrees: 90
        )
        onFrame(detection)
    }

    /// Plan de luminance réduit par sous-échantillonnage à ≈ `maxSide` pixels de côté long.
    private static func lumaPlane(_ buffer: CVPixelBuffer, maxSide: Int) -> (data: Data, width: Int, height: Int)? {
        guard CVPixelBufferGetPlaneCount(buffer) >= 1 else { return nil }
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddressOfPlane(buffer, 0) else { return nil }
        let width = CVPixelBufferGetWidthOfPlane(buffer, 0)
        let height = CVPixelBufferGetHeightOfPlane(buffer, 0)
        let stride = CVPixelBufferGetBytesPerRowOfPlane(buffer, 0)
        let step = max(1, Int((Double(max(width, height)) / Double(maxSide)).rounded(.up)))
        let outW = width / step
        let outH = height / step
        guard outW >= 64, outH >= 64 else { return nil }
        let src = base.assumingMemoryBound(to: UInt8.self)
        var data = Data(count: outW * outH)
        data.withUnsafeMutableBytes { raw in
            guard let dst = raw.bindMemory(to: UInt8.self).baseAddress else { return }
            for y in 0..<outH {
                let row = src + y * step * stride
                let out = dst + y * outW
                if step == 1 {
                    out.update(from: row, count: outW)
                } else {
                    for x in 0..<outW { out[x] = row[x * step] }
                }
            }
        }
        return (data, outW, outH)
    }
}

/// Aperçu de la caméra en plein cadre (remplissage, sans bandes).
struct CardCameraPreview: UIViewRepresentable {
    let camera: CardCamera

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer {
            // swiftlint:disable:next force_cast
            layer as! AVCaptureVideoPreviewLayer
        }
    }

    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        view.backgroundColor = .black
        view.previewLayer.session = camera.session
        view.previewLayer.videoGravity = .resizeAspectFill
        camera.previewLayer = view.previewLayer
        return view
    }

    func updateUIView(_ uiView: PreviewView, context: Context) {
        if let connection = uiView.previewLayer.connection,
           connection.isVideoRotationAngleSupported(90),
           connection.videoRotationAngle != 90 {
            connection.videoRotationAngle = 90
        }
    }
}

// MARK: - Images

enum ScanImageTools {
    /// Photo remise à l'endroit et réduite à `maxSide` pixels de côté long, puis encodée en JPEG.
    static func uprightJPEG(_ image: UIImage, maxSide: CGFloat, quality: CGFloat = 0.9) -> (image: UIImage, jpeg: Data)? {
        let pixelW = image.size.width * image.scale
        let pixelH = image.size.height * image.scale
        guard pixelW > 0, pixelH > 0 else { return nil }
        let ratio = min(1, maxSide / max(pixelW, pixelH))
        let target = CGSize(width: (pixelW * ratio).rounded(), height: (pixelH * ratio).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let rendered = UIGraphicsImageRenderer(size: target, format: format).image { _ in
            image.draw(in: CGRect(origin: .zero, size: target))
        }
        guard let jpeg = rendered.jpegData(compressionQuality: quality) else { return nil }
        return (rendered, jpeg)
    }
}
