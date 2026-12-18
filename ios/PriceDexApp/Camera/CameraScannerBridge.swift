import AVFoundation
import SwiftUI
import UIKit

/// Lecture native des codes-barres EAN-13 / EAN-8 / UPC-E (scellé) et des QR (slabs, salons
/// d'échange). Les cartes passent par le scanner photo (`PhotoScannerView`).
final class CodeScannerController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    private let session = AVCaptureSession()
    private let metadataOutput = AVCaptureMetadataOutput()
    private let sessionQueue = DispatchQueue(label: "fr.pricedex.camera.codes")
    private var previewLayer: AVCaptureVideoPreviewLayer?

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

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        let session = self.session
        sessionQueue.async {
            if session.isRunning { session.stopRunning() }
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        startSession()
    }

    private func configureSession() {
        session.beginConfiguration()
        guard
            let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
            let input = try? AVCaptureDeviceInput(device: device),
            session.canAddInput(input)
        else {
            session.commitConfiguration()
            return
        }

        session.addInput(input)
        if session.canAddOutput(metadataOutput) {
            session.addOutput(metadataOutput)
            metadataOutput.setMetadataObjectsDelegate(self, queue: DispatchQueue.main)
            metadataOutput.metadataObjectTypes = [.ean13, .ean8, .upce, .qr]
        }
        session.commitConfiguration()

        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        if let connection = layer.connection, connection.isVideoRotationAngleSupported(90) {
            connection.videoRotationAngle = 90
        }
        view.layer.addSublayer(layer)
        previewLayer = layer
    }

    private func startSession() {
        let session = self.session
        sessionQueue.async {
            if !session.isRunning && !session.inputs.isEmpty { session.startRunning() }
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
}

struct CodeScannerRepresentable: UIViewControllerRepresentable {
    let onCodeDetected: (String) -> Void

    func makeUIViewController(context: Context) -> CodeScannerController {
        let vc = CodeScannerController()
        vc.onCodeDetected = onCodeDetected
        return vc
    }

    func updateUIViewController(_ uiViewController: CodeScannerController, context: Context) {
        uiViewController.onCodeDetected = onCodeDetected
    }
}
