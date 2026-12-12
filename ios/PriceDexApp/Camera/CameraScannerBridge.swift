import AVFoundation
import SwiftUI
import UIKit

/// Pont AVFoundation temps réel : aperçu caméra 60fps, capture photo recadrée 63:88
/// et détection native des codes-barres EAN-13 / UPC-A (scellé) et QR (slabs PSA/PCA/CGC).
final class CameraController: UIViewController, AVCapturePhotoCaptureDelegate, AVCaptureMetadataOutputObjectsDelegate {
    private let session = AVCaptureSession()
    private let photoOutput = AVCapturePhotoOutput()
    private let metadataOutput = AVCaptureMetadataOutput()
    private var previewLayer: AVCaptureVideoPreviewLayer?

    var onPhotoCaptured: ((Data) -> Void)?
    var onCodeDetected: ((String) -> Void)?
    private var lastDetectedCode: String?

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        configureSession()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.bounds
    }

    private func configureSession() {
        session.beginConfiguration()
        session.sessionPreset = .photo

        guard
            let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
            let input = try? AVCaptureDeviceInput(device: device),
            session.canAddInput(input)
        else {
            session.commitConfiguration()
            return
        }

        session.addInput(input)

        if session.canAddOutput(photoOutput) {
            session.addOutput(photoOutput)
        }

        if session.canAddOutput(metadataOutput) {
            session.addOutput(metadataOutput)
            metadataOutput.setMetadataObjectsDelegate(self, queue: DispatchQueue.main)
            metadataOutput.metadataObjectTypes = [.ean13, .ean8, .upce, .qr]
        }

        session.commitConfiguration()

        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.addSublayer(layer)
        self.previewLayer = layer

        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            self?.session.startRunning()
        }
    }

    func captureCardFrame() {
        let settings = AVCapturePhotoSettings()
        photoOutput.capturePhoto(with: settings, delegate: self)
    }

    func photoOutput(
        _ output: AVCapturePhotoOutput,
        didFinishProcessingPhoto photo: AVCapturePhoto,
        error: Error?
    ) {
        guard
            error == nil,
            let rawData = photo.fileDataRepresentation(),
            let uiImage = UIImage(data: rawData),
            let cropped = cropToCardFrame(uiImage),
            let jpeg = cropped.jpegData(compressionQuality: 0.9)
        else {
            return
        }
        DispatchQueue.main.async { [weak self] in
            self?.onPhotoCaptured?(jpeg)
        }
    }

    func metadataOutput(
        _ output: AVCaptureMetadataOutput,
        didOutput metadataObjects: [AVMetadataObject],
        from connection: AVCaptureConnection
    ) {
        guard
            let obj = metadataObjects.first as? AVMetadataMachineReadableCodeObject,
            let value = obj.stringValue,
            value != lastDetectedCode
        else {
            return
        }
        lastDetectedCode = value
        onCodeDetected?(value)
    }

    private func cropToCardFrame(_ image: UIImage) -> UIImage? {
        guard let cg = image.cgImage else { return nil }
        let width = CGFloat(cg.width)
        let height = CGFloat(cg.height)
        let cropW = width * 0.74
        let cropH = min(cropW * (88.0 / 63.0), height)
        let rect = CGRect(
            x: (width - cropW) / 2.0,
            y: (height - cropH) / 2.0,
            width: cropW,
            height: cropH
        )
        guard let croppedCg = cg.cropping(to: rect) else { return nil }
        return UIImage(cgImage: croppedCg, scale: image.scale, orientation: image.imageOrientation)
    }
}

struct CameraPreviewRepresentable: UIViewControllerRepresentable {
    @Binding var captureTrigger: Int
    let onPhotoCaptured: (Data) -> Void
    let onCodeDetected: (String) -> Void

    final class Coordinator {
        var lastTrigger: Int = 0
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> CameraController {
        let vc = CameraController()
        vc.onPhotoCaptured = onPhotoCaptured
        vc.onCodeDetected = onCodeDetected
        return vc
    }

    func updateUIViewController(_ uiViewController: CameraController, context: Context) {
        if context.coordinator.lastTrigger != captureTrigger {
            context.coordinator.lastTrigger = captureTrigger
            uiViewController.captureCardFrame()
        }
    }
}
