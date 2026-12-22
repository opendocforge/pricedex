import AVFoundation
import PhotosUI
import SwiftUI
import UIKit

// MARK: - Modèle

enum PhotoScanPurpose {
    /// Reconnaître la carte : la photo part seule quand la carte ne bouge plus.
    case identify
    /// Mesurer le centrage et la rentabilité d'une gradation : photo prise à la main.
    case pregrade
}

enum PhotoScanPhase { case aiming, steady, capturing, analyzing, result, notFound }

struct IdentifiedScan {
    /// Carte redressée, montrée à côté de l'image officielle.
    let card: UIImage
    let candidates: [FfiScanCandidate]
    let detectedName: String?
    let detectedNumber: String?
}

struct PregradeScan {
    let report: FfiCenteringReport
    let roi: FfiGradingRoi?
    let cardId: String?
    let cardLabel: String?
}

/// Résultat d'une analyse : la photo à l'endroit, les coins de la carte, puis l'identification
/// ou la pré-gradation.
struct PhotoScanAnalysisResult {
    let photo: UIImage
    let photoPixelSize: CGSize
    let quad: FfiCardQuad
    /// Faux si le contour n'a pas été trouvé (le moteur s'est replié sur le centre de la photo).
    let detected: Bool
    let identified: IdentifiedScan?
    let pregrade: PregradeScan?

    /// Probabilité que la première proposition soit la bonne.
    var confidence: Float { identified?.candidates.first?.confidence ?? 0 }
}

/// En dessous, la réponse est présentée comme incertaine et une seconde photo est tentée.
let sureScanConfidence: Float = 0.8

struct PhotoScanFailure: Error {
    let message: String
}

extension FfiCardQuad {
    /// Coins dans l'ordre haut-gauche, haut-droit, bas-droit, bas-gauche.
    var corners: [CGPoint] {
        [
            CGPoint(x: CGFloat(tlX), y: CGFloat(tlY)),
            CGPoint(x: CGFloat(trX), y: CGFloat(trY)),
            CGPoint(x: CGFloat(brX), y: CGFloat(brY)),
            CGPoint(x: CGFloat(blX), y: CGFloat(blY)),
        ]
    }

    var area: CGFloat {
        let p = corners
        var sum: CGFloat = 0
        for i in 0..<4 {
            let a = p[i]
            let b = p[(i + 1) % 4]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2
    }

    /// Coins projetés sur une vue qui affiche l'image en remplissage (comme l'aperçu caméra).
    func projected(frameWidth: CGFloat, frameHeight: CGFloat, into size: CGSize) -> [CGPoint] {
        guard frameWidth > 0, frameHeight > 0 else { return [] }
        let scale = max(size.width / frameWidth, size.height / frameHeight)
        let dx = (size.width - frameWidth * scale) / 2
        let dy = (size.height - frameHeight * scale) / 2
        return corners.map { CGPoint(x: $0.x * scale + dx, y: $0.y * scale + dy) }
    }
}

/// Suit la carte d'une image à l'autre et dit depuis combien de temps elle est immobile.
struct SteadinessTracker {
    private var last: FfiFrameDetection?
    private var steadySince: CFTimeInterval = 0

    mutating func update(_ detection: FfiFrameDetection?, now: CFTimeInterval) -> CFTimeInterval {
        let previous = last
        last = detection
        guard let detection else {
            steadySince = 0
            return 0
        }
        let frameWidth = max(CGFloat(detection.frameWidth), 1)
        var moved = CGFloat.greatestFiniteMagnitude
        if let previous {
            var largest: CGFloat = 0
            for (a, b) in zip(previous.quad.corners, detection.quad.corners) {
                largest = max(largest, hypot(a.x - b.x, a.y - b.y))
            }
            moved = largest / frameWidth
        }
        if moved > 0.022 || steadySince == 0 {
            steadySince = now
        }
        return now - steadySince
    }

    mutating func reset() {
        last = nil
        steadySince = 0
    }
}

/// Analyse d'une photo hors du fil principal (moteur Rust et Vision).
enum PhotoScanAnalysis {
    static func run(photo: UIImage, engine: PriceDexEngine, purpose: PhotoScanPurpose) -> Result<PhotoScanAnalysisResult, PhotoScanFailure> {
        // La carte occupe la moitié de la photo : elle garde 1000 px de large ou plus, de quoi
        // lire son numéro, imprimé en caractères d'un millimètre.
        let maxSide: CGFloat = purpose == .pregrade ? 2000 : 2600
        let quality: CGFloat = purpose == .pregrade ? 0.92 : 0.9
        guard let upright = ScanImageTools.uprightJPEG(photo, maxSide: maxSide, quality: quality) else {
            return .failure(PhotoScanFailure(message: tr("Impossible d'ouvrir cette image")))
        }
        let pixelSize = CGSize(
            width: upright.image.size.width * upright.image.scale,
            height: upright.image.size.height * upright.image.scale
        )
        let located: FfiLocatedCard
        do {
            located = try engine.locateCardInPhoto(imageBytes: upright.jpeg, measureEdges: purpose == .pregrade)
        } catch {
            let message = purpose == .pregrade
                ? tr("Impossible d'analyser les bordures — réessaie")
                : PriceDexStore.describe(error)
            return .failure(PhotoScanFailure(message: message))
        }

        switch purpose {
        case .identify:
            guard let cardImage = UIImage(data: located.cardJpeg), let cgCard = cardImage.cgImage else {
                return .failure(PhotoScanFailure(message: tr("Carte redressée illisible")))
            }
            let reading = CardTextReader.read(cgCard)
            let hint: String? = reading.tagged.isEmpty ? nil : reading.tagged
            let candidates: [FfiScanCandidate]
            do {
                candidates = try engine.identifyCard(visualSignature: located.visualSignature, ocrTextHint: hint, topK: 6)
            } catch {
                return .failure(PhotoScanFailure(message: PriceDexStore.describe(error)))
            }
            let identified = IdentifiedScan(
                card: cardImage,
                candidates: candidates,
                detectedName: reading.name,
                detectedNumber: reading.number
            )
            return .success(PhotoScanAnalysisResult(
                photo: upright.image,
                photoPixelSize: pixelSize,
                quad: located.quad,
                detected: located.detected,
                identified: identified,
                pregrade: nil
            ))

        case .pregrade:
            // Centrage mesuré sur la carte détourée et redressée (ses bords réels), puis carte
            // identifiée par son image pour estimer la rentabilité de la gradation.
            guard let report = try? engine.analyzeCentering(imageBytes: located.cardJpeg) else {
                return .failure(PhotoScanFailure(message: tr("Impossible d'analyser les bordures — réessaie")))
            }
            let matches = (try? engine.identifyCard(visualSignature: located.visualSignature, ocrTextHint: nil, topK: 3)) ?? []
            var best: FfiScanCandidate?
            if let first = matches.first, first.confidence >= 0.5 {
                best = first
            }
            var roi: FfiGradingRoi?
            if let best {
                roi = try? engine.estimateGradingRoi(
                    catalogId: best.cardId,
                    language: best.cardId.hasPrefix("pkmn-jp-") ? "JP" : "FR",
                    company: "PSA",
                    probGrade10: report.estimatedGrade10Prob
                )
            }
            let scan = PregradeScan(
                report: report,
                roi: roi,
                cardId: best?.cardId,
                cardLabel: best.map { "\($0.name) #\($0.number)" }
            )
            return .success(PhotoScanAnalysisResult(
                photo: upright.image,
                photoPixelSize: pixelSize,
                quad: located.quad,
                detected: located.detected,
                identified: nil,
                pregrade: scan
            ))
        }
    }
}

@MainActor
final class PhotoScanModel: ObservableObject {
    @Published private(set) var phase: PhotoScanPhase = .aiming
    @Published private(set) var availability: CardCamera.Availability = .unknown
    @Published private(set) var detection: FfiFrameDetection?
    @Published private(set) var result: PhotoScanAnalysisResult?
    @Published private(set) var frozenPhoto: UIImage?
    @Published private(set) var errorMessage: String?
    @Published private(set) var torchOn = false

    let purpose: PhotoScanPurpose
    let camera = CardCamera()
    private var tracker = SteadinessTracker()
    private var engine: PriceDexEngine?

    /// Durée d'immobilité avant la prise de vue automatique.
    private let steadyDuration: CFTimeInterval = 0.65

    init(purpose: PhotoScanPurpose) {
        self.purpose = purpose
    }

    var isAiming: Bool { phase == .aiming || phase == .steady }

    func start(engine: PriceDexEngine) {
        self.engine = engine
        camera.engine = engine
        camera.onFrame = Self.frameHandler(for: self)
        camera.prepare { [weak self] availability in
            guard let self else { return }
            self.availability = availability
            if availability == .ready {
                self.camera.isLiveDetectionEnabled = self.isAiming
                self.camera.start()
            }
        }
    }

    func stop() {
        camera.isLiveDetectionEnabled = false
        camera.stop()
        torchOn = false
    }

    func toggleTorch() {
        torchOn.toggle()
        camera.setTorch(torchOn)
    }

    func focus(at point: CGPoint) {
        guard availability == .ready, isAiming else { return }
        camera.focus(atLayerPoint: point)
    }

    /// Fonction appelée par la caméra sur sa file : elle repasse sur le fil principal.
    nonisolated private static func frameHandler(for model: PhotoScanModel) -> (FfiFrameDetection?) -> Void {
        return { [weak model] detection in
            guard let model else { return }
            Task { @MainActor in
                model.handleFrame(detection)
            }
        }
    }

    func handleFrame(_ frame: FfiFrameDetection?) {
        guard isAiming, camera.isLiveDetectionEnabled else { return }
        var usable: FfiFrameDetection?
        if let frame, frame.confidence >= 0.45 {
            let frameArea = CGFloat(frame.frameWidth) * CGFloat(frame.frameHeight)
            if frame.quad.area >= 0.08 * frameArea {
                usable = frame
            }
        }
        if let usable, phase == .aiming { focus(on: usable) }
        detection = usable
        let steadyFor = tracker.update(usable, now: CACurrentMediaTime())
        phase = usable == nil ? .aiming : .steady
        if purpose == .identify, usable != nil, steadyFor >= steadyDuration {
            capture()
        }
    }

    /// Mise au point sur la carte qui vient d'entrer dans le cadre, pas sur la table.
    private func focus(on frame: FfiFrameDetection) {
        guard let layer = camera.previewLayer else { return }
        let corners = frame.quad.projected(
            frameWidth: CGFloat(frame.frameWidth),
            frameHeight: CGFloat(frame.frameHeight),
            into: layer.bounds.size
        )
        guard !corners.isEmpty else { return }
        let sum = corners.reduce(CGPoint.zero) { CGPoint(x: $0.x + $1.x, y: $0.y + $1.y) }
        let count = CGFloat(corners.count)
        camera.focus(atLayerPoint: CGPoint(x: sum.x / count, y: sum.y / count), tracking: true)
    }

    func capture() {
        guard isAiming, availability == .ready else { return }
        camera.isLiveDetectionEnabled = false
        phase = .capturing
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        camera.capturePhoto { [weak self] data in
            guard let self else { return }
            if let data, let image = UIImage(data: data) {
                self.analyze(image, mayRetake: true)
            } else {
                self.fail(tr("Erreur de capture : la photo n'a pas pu être prise"))
            }
        }
    }

    /// Analyse la photo ; si le résultat est incertain, `mayRetake` en prend une seconde et on garde la meilleure.
    func analyze(_ photo: UIImage, mayRetake: Bool = false) {
        guard let engine else { return }
        camera.isLiveDetectionEnabled = false
        detection = nil
        result = nil
        errorMessage = nil
        frozenPhoto = photo
        phase = .analyzing
        let purpose = self.purpose
        let camera = self.camera
        Task { @MainActor in
            var outcome = await runInBackground {
                PhotoScanAnalysis.run(photo: photo, engine: engine, purpose: purpose)
            }
            // Reflet ou flou : la carte est encore devant l'appareil, une autre photo suffit souvent.
            if mayRetake, purpose == .identify, case .success(let first) = outcome,
               first.confidence < sureScanConfidence, let secondPhoto = await camera.capturePhoto() {
                let again = await runInBackground {
                    PhotoScanAnalysis.run(photo: secondPhoto, engine: engine, purpose: purpose)
                }
                if case .success(let second) = again, second.confidence > first.confidence {
                    outcome = again
                }
            }
            self.finish(outcome)
        }
    }

    private func finish(_ outcome: Result<PhotoScanAnalysisResult, PhotoScanFailure>) {
        switch outcome {
        case .success(let analysis):
            result = analysis
            frozenPhoto = analysis.photo
            if let identified = analysis.identified {
                if identified.candidates.isEmpty {
                    phase = .notFound
                } else {
                    phase = .result
                    UserDefaults.standard.set(true, forKey: PrefKeys.firstScanDone)
                }
            } else {
                phase = .result
            }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        case .failure(let failure):
            fail(failure.message)
        }
    }

    func fail(_ message: String) {
        camera.isLiveDetectionEnabled = false
        errorMessage = message
        phase = .notFound
    }

    func reset() {
        result = nil
        frozenPhoto = nil
        errorMessage = nil
        detection = nil
        tracker.reset()
        phase = .aiming
        if availability == .ready {
            camera.isLiveDetectionEnabled = true
            camera.start()
        }
    }
}

// MARK: - Écran

/// Scanner photo inspiré du parcours PokéItem : la carte est repérée en direct, la photo part
/// seule quand elle ne bouge plus, puis l'analyse travaille sur la photo haute définition.
struct PhotoScannerView: View {
    @EnvironmentObject var store: PriceDexStore
    @Environment(\.openURL) private var openURL
    @StateObject private var model: PhotoScanModel
    @State private var pickerItem: PhotosPickerItem? = nil
    @State private var detailRef: CardRef? = nil
    @State private var refreshKey = 0

    private static let detectBlue = Color(hex: 0x38BDF8)
    private static let steadyGreen = Color(hex: 0x34D399)

    init(purpose: PhotoScanPurpose) {
        _model = StateObject(wrappedValue: PhotoScanModel(purpose: purpose))
    }

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .bottom) {
                viewfinder(size: geo.size)
                if model.phase == .result || model.phase == .notFound {
                    ScanPanelContainer(maxHeight: geo.size.height * 0.8) {
                        resultPanel
                    }
                    .transition(.move(edge: .bottom))
                }
            }
        }
        .background(Color.black)
        .animation(.easeOut(duration: 0.22), value: model.phase)
        .onAppear { model.start(engine: store.engine) }
        .onDisappear { model.stop() }
        .onChange(of: pickerItem) { _, item in
            loadPicked(item)
        }
        .sheet(item: $detailRef, onDismiss: { refreshKey += 1 }) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
    }

    // MARK: Viseur

    private func viewfinder(size: CGSize) -> some View {
        ZStack {
            switch model.availability {
            case .denied:
                cameraMessage(
                    title: "Accès à la caméra refusé",
                    text: tr("Autorise Pépite à utiliser la caméra dans les Réglages pour scanner tes cartes, ou choisis une photo dans ta galerie."),
                    showSettings: true
                )
            case .unavailable:
                cameraMessage(
                    title: "Caméra indisponible",
                    text: tr("Aucune caméra n'est disponible sur cet appareil. Choisis une photo de la carte dans ta galerie."),
                    showSettings: false
                )
            case .unknown, .ready:
                CardCameraPreview(camera: model.camera)
                    .onTapGesture(coordinateSpace: .local) { point in
                        model.focus(at: point)
                    }
            }

            if model.isAiming && model.availability == .ready {
                liveOverlay(size: size)
            }

            if let photo = model.frozenPhoto {
                frozenLayer(photo, size: size)
            }

            if model.phase == .analyzing || model.phase == .capturing {
                ProgressView()
                    .controlSize(.large)
                    .tint(.white)
            }

            VStack {
                if showsStatus {
                    statusBubble
                        .padding(.top, 14)
                }
                Spacer()
                if model.isAiming && model.availability == .ready {
                    controls
                        .padding(.bottom, 18)
                }
            }
        }
        .frame(width: size.width, height: size.height)
        .clipped()
    }

    private var showsStatus: Bool {
        model.availability == .ready || model.availability == .unknown || !model.isAiming
    }

    private func liveOverlay(size: CGSize) -> some View {
        let color = model.phase == .steady ? Self.steadyGreen : Self.detectBlue
        return ZStack {
            if let d = model.detection {
                let points = d.quad.projected(
                    frameWidth: CGFloat(d.frameWidth),
                    frameHeight: CGFloat(d.frameHeight),
                    into: size
                )
                QuadOutline(points: points)
                    .fill(color.opacity(0.16))
                QuadOutline(points: points)
                    .stroke(color.opacity(0.55), lineWidth: 1.5)
                CornerBrackets(points: points, armRatio: 0.18)
                    .stroke(color, style: StrokeStyle(lineWidth: 4.5, lineCap: .round))
            } else {
                CornerBrackets(points: Self.guidePoints(in: size), armRatio: 0.16)
                    .stroke(Color.white.opacity(0.92), style: StrokeStyle(lineWidth: 4, lineCap: .round))
            }
        }
        .allowsHitTesting(false)
    }

    /// Cadre au format carte (63 × 88) au centre de l'aperçu.
    private static func guidePoints(in size: CGSize) -> [CGPoint] {
        let guideW = size.width * 0.74
        let guideH = min(guideW * 88 / 63, size.height * 0.72)
        let gw = guideH * 63 / 88
        let left = (size.width - gw) / 2
        let top = (size.height - guideH) / 2 - size.height * 0.02
        return [
            CGPoint(x: left, y: top),
            CGPoint(x: left + gw, y: top),
            CGPoint(x: left + gw, y: top + guideH),
            CGPoint(x: left, y: top + guideH),
        ]
    }

    private func frozenLayer(_ photo: UIImage, size: CGSize) -> some View {
        ZStack {
            Image(uiImage: photo)
                .resizable()
                .scaledToFill()
                .frame(width: size.width, height: size.height)
                .clipped()
            Color.black.opacity(model.phase == .analyzing ? 0.45 : 0.6)
            if let analysis = model.result, analysis.detected {
                CornerBrackets(
                    points: analysis.quad.projected(
                        frameWidth: analysis.photoPixelSize.width,
                        frameHeight: analysis.photoPixelSize.height,
                        into: size
                    ),
                    armRatio: 0.18
                )
                .stroke(Color.white, style: StrokeStyle(lineWidth: 4, lineCap: .round))
            }
        }
        .allowsHitTesting(false)
    }

    private var statusText: String {
        let pregrade = model.purpose == .pregrade
        switch model.phase {
        case .aiming:
            if model.availability != .ready { return tr("Démarrage de la caméra…") }
            return pregrade ? tr("Aligne les 4 bordures dans le cadre") : tr("Place la carte dans le cadre")
        case .steady:
            return pregrade ? tr("Bords repérés · prends la photo") : tr("Ne bouge plus…")
        case .capturing:
            return tr("Capture…")
        case .analyzing:
            return pregrade ? tr("Calcul du centrage PSA/BGS…") : tr("Analyse de la carte…")
        case .result:
            return pregrade ? tr("Centrage mesuré") : tr("Carte trouvée")
        case .notFound:
            return pregrade ? tr("Analyse impossible") : tr("Carte non reconnue")
        }
    }

    private var statusBubble: some View {
        let active = model.phase == .steady
        return Text(statusText)
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(.white)
            .lineLimit(1)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .background(Capsule().fill(Color.black.opacity(0.62)))
            .overlay(
                Capsule().stroke(active ? Self.steadyGreen.opacity(0.8) : Color.white.opacity(0.18), lineWidth: 1)
            )
    }

    private var controls: some View {
        HStack {
            PhotosPicker(selection: $pickerItem, matching: .images) {
                roundIcon("photo.on.rectangle")
            }
            .accessibilityLabel("Galerie")
            Spacer()
            Button {
                model.capture()
            } label: {
                ZStack {
                    Circle()
                        .stroke(Color.white.opacity(0.7), lineWidth: 4)
                        .frame(width: 80, height: 80)
                    Circle()
                        .fill(Color.white)
                        .frame(width: 66, height: 66)
                }
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Prendre la photo")
            Spacer()
            Button {
                model.toggleTorch()
            } label: {
                roundIcon(model.torchOn ? "bolt.fill" : "bolt.slash")
            }
            .buttonStyle(.plain)
            .accessibilityLabel(model.torchOn ? "Éteindre la lampe" : "Allumer la lampe")
        }
        .padding(.horizontal, 28)
    }

    private func roundIcon(_ name: String) -> some View {
        Image(systemName: name)
            .font(.system(size: 20, weight: .semibold))
            .foregroundStyle(.white)
            .frame(width: 52, height: 52)
            .background(Circle().fill(Color.black.opacity(0.45)))
            .overlay(Circle().stroke(Color.white.opacity(0.25), lineWidth: 1))
    }

    private func cameraMessage(title: String, text: String, showSettings: Bool) -> some View {
        VStack(spacing: 14) {
            Image(systemName: "camera.fill")
                .font(.system(size: 34))
                .foregroundStyle(Color.white.opacity(0.8))
            uiText(title)
                .font(.headline)
                .foregroundStyle(.white)
            Text(text)
                .font(.subheadline)
                .foregroundStyle(Color.white.opacity(0.75))
                .multilineTextAlignment(.center)
            if showSettings {
                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        openURL(url)
                    }
                } label: {
                    Text("Ouvrir les Réglages")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.black)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 10)
                        .background(Capsule().fill(Color.white))
                }
                .buttonStyle(.plain)
            }
            PhotosPicker(selection: $pickerItem, matching: .images) {
                Label("Choisir une photo", systemImage: "photo.on.rectangle")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 10)
                    .overlay(Capsule().stroke(Color.white.opacity(0.6), lineWidth: 1))
            }
        }
        .padding(28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.black)
    }

    // MARK: Résultat

    @ViewBuilder
    private var resultPanel: some View {
        if model.phase == .result, let analysis = model.result, let identified = analysis.identified {
            ScanResultPanel(
                scan: identified,
                outlineFound: analysis.detected,
                refreshKey: refreshKey,
                onRescan: { model.reset() },
                onOpenCard: { detailRef = CardRef(id: $0) }
            )
        } else if model.phase == .result, let analysis = model.result, let pregrade = analysis.pregrade {
            PregradeResultPanel(
                scan: pregrade,
                edgesFound: analysis.detected,
                onRescan: { model.reset() },
                onOpenCard: { detailRef = CardRef(id: $0) }
            )
        } else {
            ScanNotFoundPanel(
                purpose: model.purpose,
                scan: model.result?.identified,
                errorMessage: model.errorMessage,
                onRescan: { model.reset() },
                onOpenCard: { detailRef = CardRef(id: $0) }
            )
        }
    }

    private func loadPicked(_ item: PhotosPickerItem?) {
        guard let item else { return }
        pickerItem = nil
        Task { @MainActor in
            let data = try? await item.loadTransferable(type: Data.self)
            if let data, let image = UIImage(data: data) {
                model.analyze(image)
            } else {
                model.fail(tr("Impossible d'ouvrir cette image"))
            }
        }
    }
}

// MARK: - Panneaux

/// Feuille du bas, à la hauteur de son contenu (défilante au-delà de `maxHeight`).
private struct ScanPanelContainer<Content: View>: View {
    let maxHeight: CGFloat
    let content: Content
    @State private var contentHeight: CGFloat = 320

    init(maxHeight: CGFloat, @ViewBuilder content: () -> Content) {
        self.maxHeight = maxHeight
        self.content = content()
    }

    var body: some View {
        ScrollView {
            content
                .padding(.horizontal, 20)
                .padding(.vertical, 18)
                .background(
                    GeometryReader { proxy in
                        Color.clear.preference(key: ScanPanelHeightKey.self, value: proxy.size.height)
                    }
                )
        }
        .frame(height: min(contentHeight, maxHeight))
        .frame(maxWidth: .infinity)
        .background(Obsidian.background)
        .clipShape(UnevenRoundedRectangle(topLeadingRadius: 24, topTrailingRadius: 24))
        .onPreferenceChange(ScanPanelHeightKey.self) { height in
            MainActor.assumeIsolated {
                contentHeight = height
            }
        }
    }
}

private struct ScanPanelHeightKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

struct ChosenScanCard: Equatable {
    let id: String
    let name: String
    let number: String
    let confidence: Float?
}

private struct ScanResultPanel: View {
    @EnvironmentObject var store: PriceDexStore
    let scan: IdentifiedScan
    let outlineFound: Bool
    let refreshKey: Int
    let onRescan: () -> Void
    let onOpenCard: (String) -> Void

    @State private var chosen: ChosenScanCard
    @State private var detail: FfiCardDetail? = nil
    @State private var showAlternatives: Bool
    @State private var language: String
    @State private var addedMessage: String? = nil
    @AppStorage(RevealStyle.storageKey) private var revealStyleRaw = RevealStyle.holo.rawValue

    init(
        scan: IdentifiedScan,
        outlineFound: Bool,
        refreshKey: Int,
        onRescan: @escaping () -> Void,
        onOpenCard: @escaping (String) -> Void
    ) {
        self.scan = scan
        self.outlineFound = outlineFound
        self.refreshKey = refreshKey
        self.onRescan = onRescan
        self.onOpenCard = onOpenCard
        let top = scan.candidates.first
        let first = ChosenScanCard(
            id: top?.cardId ?? "",
            name: top?.name ?? "",
            number: top?.number ?? "",
            confidence: top?.confidence
        )
        _chosen = State(initialValue: first)
        _showAlternatives = State(initialValue: (top?.confidence ?? 0) < sureScanConfidence)
        _language = State(initialValue: defaultAddLanguage(forCardId: first.id))
    }

    var body: some View {
        let card = detail?.card
        let owned = ownedCount
        VStack(spacing: 0) {
            ZStack(alignment: .bottomLeading) {
                // Apparition animée de la carte trouvée (Holo, Éclat ou Révélation, au choix dans Plus).
                CardReveal(style: RevealStyle(rawValue: revealStyleRaw) ?? .holo, cornerRadius: 10, seed: chosen.id) {
                    CardArtwork(url: card?.imageUrl, name: chosen.name, cornerRadius: 10)
                }
                .id(chosen.id)
                .frame(width: 168)
                .shadow(color: Color(hex: 0x38BDF8).opacity(0.35), radius: 14)
                .frame(maxWidth: .infinity)
                // La photo redressée, pour comparer d'un coup d'œil.
                VStack(spacing: 2) {
                    Image(uiImage: scan.card)
                        .resizable()
                        .scaledToFill()
                        .frame(width: 54, height: 75)
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                        .overlay(RoundedRectangle(cornerRadius: 6).stroke(Obsidian.border, lineWidth: 1))
                    Text("Ta photo")
                        .font(.system(size: 10))
                        .foregroundStyle(Obsidian.textMuted)
                }
                .padding(.leading, 4)
            }

            Text(card?.name ?? chosen.name)
                .font(.title2.bold())
                .foregroundStyle(Obsidian.textPrimary)
                .multilineTextAlignment(.center)
                .padding(.top, 14)
            Text(subtitle(card))
                .font(.subheadline)
                .foregroundStyle(Obsidian.textSecondary)
                .multilineTextAlignment(.center)
                .padding(.top, 2)

            HStack(spacing: 8) {
                Text(priceText(card))
                    .font(.system(size: 28, weight: .bold))
                    .foregroundStyle(Obsidian.textPrimary)
                languageMenu
            }
            .padding(.top, 10)

            if owned > 0 || addedMessage != nil {
                ScanPill(text: addedMessage ?? tr("Déjà dans ta collection · ×\(owned)"), highlighted: true)
                    .padding(.top, 8)
            }
            if let confidence = chosen.confidence, confidence < sureScanConfidence {
                Text("À vérifier : cette carte ressemble à d'autres.")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Obsidian.accent)
                    .multilineTextAlignment(.center)
                    .padding(.top, 8)
            }
            if let confidence = chosen.confidence {
                Text(confidenceText(confidence))
                    .font(.system(size: 11))
                    .foregroundStyle(Obsidian.textMuted)
                    .padding(.top, 6)
            }

            Button {
                showAlternatives.toggle()
            } label: {
                Text("Pas la bonne carte ?")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Obsidian.textSecondary)
                    .padding(.vertical, 8)
            }
            .buttonStyle(.plain)
            .padding(.top, 6)

            if showAlternatives {
                ScanAlternativesList(
                    candidates: scan.candidates.filter { $0.cardId != chosen.id },
                    initialQuery: scan.detectedName ?? scan.detectedNumber ?? "",
                    onPick: { picked in
                        chosen = picked
                        language = defaultAddLanguage(forCardId: picked.id)
                        addedMessage = nil
                        showAlternatives = false
                    }
                )
            }

            HStack(spacing: 10) {
                Button(action: onRescan) {
                    Label("Re-scanner", systemImage: "arrow.clockwise")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(GhostButtonStyle())
                Button {
                    onOpenCard(chosen.id)
                } label: {
                    Text("Voir la fiche")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(GhostButtonStyle())
            }
            .padding(.top, 12)

            Button {
                add()
            } label: {
                Label("Ajouter", systemImage: "plus")
                    .font(.system(size: 16, weight: .bold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 4)
            }
            .buttonStyle(PrimaryButtonStyle())
            .padding(.top, 10)
        }
        .task(id: "\(chosen.id)#\(refreshKey)") {
            detail = try? store.engine.getCardDetail(cardId: chosen.id)
        }
    }

    private var ownedCount: Int {
        guard let copies = detail?.ownedCopies else { return 0 }
        return copies.reduce(0) { $0 + Int($1.quantity) }
    }

    private var languageMenu: some View {
        Menu {
            ForEach(["FR", "EN", "JP"], id: \.self) { code in
                Button("\(languageFlag(code)) \(code)") {
                    language = code
                }
            }
        } label: {
            ScanPill(text: "\(languageFlag(language)) \(language) ▾")
        }
        .accessibilityLabel("Langue de la carte : \(language)")
    }

    private func subtitle(_ card: FfiCard?) -> String {
        var parts: [String] = []
        if let setId = card?.setId {
            let name = store.sets.first(where: { $0.id == setId })?.name
            parts.append(name ?? setId.replacingOccurrences(of: "pkmn-", with: "").uppercased())
        }
        parts.append("#\(card?.number ?? chosen.number)")
        if let rarity = card?.rarity, !rarity.isEmpty {
            parts.append(rarity)
        }
        return parts.joined(separator: " · ")
    }

    private func priceText(_ card: FfiCard?) -> String {
        guard let cents = card?.marketPriceEurCents else { return tr("sans prix") }
        return formatEuro(cents)
    }

    private func confidenceText(_ confidence: Float) -> String {
        let percent = Int(confidence * 100).formatted(.percent.locale(AppLanguage.locale))
        return outlineFound ? tr("Confiance \(percent)") : tr("Confiance \(percent) · contour non trouvé")
    }

    private func add() {
        let name = detail?.card.name ?? chosen.name
        guard store.addScannedCard(cardId: chosen.id, name: name, language: language) else { return }
        detail = try? store.engine.getCardDetail(cardId: chosen.id)
        addedMessage = tr("Ajoutée à ta collection")
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        let addedId = chosen.id
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_600_000_000)
            if chosen.id == addedId {
                addedMessage = nil
            }
        }
    }
}

private struct PregradeResultPanel: View {
    let scan: PregradeScan
    let edgesFound: Bool
    let onRescan: () -> Void
    let onOpenCard: (String) -> Void

    var body: some View {
        let c = scan.report
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .center) {
                Text("Note centrage \(Double(c.centeringSubgrade).formatted(.number.precision(.fractionLength(1)).locale(AppLanguage.locale)))/10")
                    .font(.title3.bold())
                    .foregroundStyle(Obsidian.textPrimary)
                Spacer()
                ScanPill(text: c.psa10Eligible ? tr("Éligible PSA 10") : tr("Plutôt PSA 9"), highlighted: c.psa10Eligible)
            }
            Text("G/D \(percent(c.horizontalLeftPct))/\(percent(c.horizontalRightPct)) · H/B \(percent(c.verticalTopPct))/\(percent(c.verticalBottomPct))")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Obsidian.textPrimary)
            if c.bgsBlackLabelEligible {
                Text("Centrage compatible BGS Black Label")
                    .font(.footnote)
                    .foregroundStyle(Obsidian.gain)
            }
            Text(scan.cardLabel.map { tr("Carte : \($0)") } ?? tr("Carte non reconnue : la rentabilité de la gradation n'est pas estimée."))
                .font(.footnote)
                .foregroundStyle(Obsidian.textSecondary)
            if !edgesFound {
                Text("Bords de la carte non trouvés : la mesure est approximative. Pose-la sur un fond uni et contrasté.")
                    .font(.footnote)
                    .foregroundStyle(Obsidian.danger)
            }
            if let roi = scan.roi {
                Text(roi.verdict)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(roi.recommended ? Obsidian.gain : Obsidian.textSecondary)
            }
            HStack(spacing: 10) {
                Button(action: onRescan) {
                    Label("Re-scanner", systemImage: "arrow.clockwise")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(GhostButtonStyle())
                if let cardId = scan.cardId {
                    Button {
                        onOpenCard(cardId)
                    } label: {
                        Text("Voir la fiche")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(GhostButtonStyle())
                }
            }
            .padding(.top, 4)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func percent(_ value: Float) -> Int {
        Int(value.rounded())
    }
}

private struct ScanNotFoundPanel: View {
    let purpose: PhotoScanPurpose
    let scan: IdentifiedScan?
    let errorMessage: String?
    let onRescan: () -> Void
    let onOpenCard: (String) -> Void

    var body: some View {
        VStack(spacing: 8) {
            Text(purpose == .pregrade ? "Analyse impossible" : "Carte non reconnue")
                .font(.title3.bold())
                .foregroundStyle(Obsidian.textPrimary)
            Text(errorMessage ?? defaultHint)
                .font(.subheadline)
                .foregroundStyle(Obsidian.textSecondary)
                .multilineTextAlignment(.center)
            if purpose == .identify {
                ScanAlternativesList(
                    candidates: [],
                    initialQuery: scan?.detectedName ?? scan?.detectedNumber ?? "",
                    onPick: { onOpenCard($0.id) }
                )
                .padding(.top, 4)
            }
            Button(action: onRescan) {
                Label("Réessayer", systemImage: "arrow.clockwise")
                    .font(.system(size: 15, weight: .bold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 4)
            }
            .buttonStyle(PrimaryButtonStyle())
            .padding(.top, 8)
        }
    }

    private var defaultHint: String {
        purpose == .pregrade
            ? tr("Pose la carte à plat sur un fond uni et contrasté, puis réessaie.")
            : tr("Rapproche la carte, évite les reflets, ou cherche-la par son nom.")
    }
}

/// Autres propositions du scan, puis recherche par nom ou numéro.
private struct ScanAlternativesList: View {
    @EnvironmentObject var store: PriceDexStore
    let candidates: [FfiScanCandidate]
    let onPick: (ChosenScanCard) -> Void
    @State private var query: String
    @State private var results: [FfiCard] = []
    /// Extension de chaque proposition : deux impressions d'une carte portent le même nom.
    @State private var candidateSets: [String: String] = [:]

    init(candidates: [FfiScanCandidate], initialQuery: String, onPick: @escaping (ChosenScanCard) -> Void) {
        self.candidates = candidates
        self.onPick = onPick
        _query = State(initialValue: initialQuery)
    }

    var body: some View {
        VStack(spacing: 6) {
            ForEach(Array(candidates.prefix(4)), id: \.cardId) { candidate in
                ScanAlternativeRow(
                    title: candidate.name,
                    subtitle: candidateSubtitle(candidate)
                ) {
                    onPick(ChosenScanCard(
                        id: candidate.cardId,
                        name: candidate.name,
                        number: candidate.number,
                        confidence: candidate.confidence
                    ))
                }
            }
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass")
                    .foregroundStyle(Obsidian.textMuted)
                TextField("Nom ou numéro de la carte", text: $query)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .foregroundStyle(Obsidian.textPrimary)
                if !query.isEmpty {
                    Button {
                        query = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(Obsidian.textMuted)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Effacer")
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(RoundedRectangle(cornerRadius: 14).fill(Obsidian.surface))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(Obsidian.border, lineWidth: 1))
            ForEach(Array(results.prefix(6)), id: \.id) { card in
                ScanAlternativeRow(title: card.name, subtitle: resultSubtitle(card)) {
                    onPick(ChosenScanCard(id: card.id, name: card.name, number: card.number, confidence: nil))
                }
            }
        }
        .task(id: query) {
            await search()
        }
        .task(id: candidates.map(\.cardId)) {
            loadCandidateSets()
        }
    }

    private func setName(_ setId: String) -> String {
        store.sets.first(where: { $0.id == setId })?.name ?? setId
    }

    private func candidateSubtitle(_ candidate: FfiScanCandidate) -> String {
        let parts = [candidateSets[candidate.cardId], "#\(candidate.number)", "\(Int(candidate.confidence * 100)) %"]
        return parts.compactMap { $0 }.joined(separator: " · ")
    }

    @MainActor
    private func loadCandidateSets() {
        var names: [String: String] = [:]
        for candidate in candidates.prefix(4) {
            if let card = try? store.engine.getCardDetail(cardId: candidate.cardId).card {
                names[candidate.cardId] = setName(card.setId)
            }
        }
        candidateSets = names
    }

    private func resultSubtitle(_ card: FfiCard) -> String {
        var parts = [setName(card.setId), "#\(card.number)"]
        if let cents = card.marketPriceEurCents {
            parts.append("\(priceFlag(card.id)) \(formatEuro(cents))")
        }
        return parts.joined(separator: " · ")
    }

    @MainActor
    private func search() async {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard q.count >= 2 else {
            results = []
            return
        }
        try? await Task.sleep(nanoseconds: 180_000_000)
        guard !Task.isCancelled else { return }
        results = (try? store.engine.searchCards(query: q, limit: 8)) ?? []
    }
}

private struct ScanAlternativeRow: View {
    let title: String
    let subtitle: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 2) {
                uiText(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(1)
                uiText(subtitle)
                    .font(.caption)
                    .foregroundStyle(Obsidian.textMuted)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(RoundedRectangle(cornerRadius: 12).fill(Obsidian.surface))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(Obsidian.border, lineWidth: 1))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

private struct ScanPill: View {
    let text: String
    var highlighted = false

    var body: some View {
        HStack(spacing: 4) {
            if highlighted {
                Image(systemName: "checkmark")
                    .font(.system(size: 11, weight: .bold))
            }
            Text(text)
                .font(.system(size: 12, weight: .semibold))
        }
        .foregroundStyle(highlighted ? Obsidian.gain : Obsidian.textSecondary)
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
        .background(Capsule().fill(highlighted ? Obsidian.gainTint : Obsidian.surfaceElevated))
        .overlay(Capsule().stroke(highlighted ? Obsidian.gain.opacity(0.4) : Obsidian.border, lineWidth: 1))
    }
}

// MARK: - Formes

struct QuadOutline: Shape {
    let points: [CGPoint]

    func path(in rect: CGRect) -> Path {
        var path = Path()
        guard points.count == 4 else { return path }
        path.addLines(points)
        path.closeSubpath()
        return path
    }
}

/// Coins en « L » le long des côtés d'un quadrilatère.
struct CornerBrackets: Shape {
    let points: [CGPoint]
    let armRatio: CGFloat

    func path(in rect: CGRect) -> Path {
        var path = Path()
        guard points.count == 4 else { return path }
        let width = hypot(points[1].x - points[0].x, points[1].y - points[0].y)
        let arm = width * armRatio
        for i in 0..<4 {
            let corner = points[i]
            for neighbour in [points[(i + 1) % 4], points[(i + 3) % 4]] {
                let dx = neighbour.x - corner.x
                let dy = neighbour.y - corner.y
                let length = max(hypot(dx, dy), 1)
                path.move(to: corner)
                path.addLine(to: CGPoint(x: corner.x + dx / length * arm, y: corner.y + dy / length * arm))
            }
        }
        return path
    }
}
