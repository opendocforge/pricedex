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
    /// Étiquette de gradation lue au-dessus de la carte.
    var slab: FfiSlabLabel? = nil
    /// Produits scellés proposés, quand la photo ne montre pas une carte.
    var sealed: [FfiSealedCandidate] = []

    var confidence: Float { candidates.first?.confidence ?? sealed.first?.confidence ?? 0 }

    /// Langue de la carte photographiée : celle que révèle le texte imprimé, sinon celle d'habitude.
    /// Choisir une autre carte dans la liste ne change pas la photo : la langue lue reste valable.
    func language(forCardId cardId: String) -> String {
        if let only = singleLanguage(cardId) { return only }
        return candidates.first { $0.cardId == cardId }?.language
            ?? candidates.compactMap(\.language).first { $0 != "JP" }
            ?? defaultAddLanguage(forCardId: cardId)
    }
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
    var confidence: Float { identified?.confidence ?? 0 }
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
            var identified = IdentifiedScan(
                card: cardImage,
                candidates: candidates,
                detectedName: reading.name,
                detectedNumber: reading.number
            )
            let best = candidates.first?.confidence ?? 0
            if best < sureScanConfidence {
                // Aucune carte sûre : peut-être une boîte, un coffret ou un booster.
                let text = CardTextReader.plainText(upright.image)
                let sealed = (try? engine.identifySealed(imageBytes: upright.jpeg, text: text, topK: 5)) ?? []
                if let first = sealed.first, first.confidence > best {
                    identified = IdentifiedScan(
                        card: cardImage, candidates: [], detectedName: reading.name, detectedNumber: reading.number, sealed: sealed
                    )
                }
            }
            if identified.sealed.isEmpty, let label = located.labelJpeg.flatMap(UIImage.init(data:)) {
                identified.slab = engine.readSlabLabel(text: CardTextReader.plainText(label))
            }
            return .success(PhotoScanAnalysisResult(
                photo: upright.image,
                photoPixelSize: pixelSize,
                quad: located.quad,
                detected: located.detected && identified.sealed.isEmpty,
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
                    language: singleLanguage(best.cardId) ?? "FR",
                    company: "PSA",
                    probGrade10: report.estimatedGrade10Prob
                )
            }
            let scan = PregradeScan(
                report: report,
                roi: roi,
                cardId: best?.cardId,
                cardLabel: best.map { [$0.name, numberTag($0.number)].compactMap { $0 }.joined(separator: " ") }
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
    /// Cartes ajoutées depuis l'ouverture du scanner.
    @Published private(set) var session: [ScannedCard] = []
    /// Carte cherchée à la main quand la photo n'a rien donné.
    @Published private(set) var picked: ChosenScanCard?
    @Published private(set) var awaitingNext = false

    let purpose: PhotoScanPurpose
    let camera = CardCamera()
    private var tracker = SteadinessTracker()
    private var gate = NextCardGate()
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
        awaitingNext = gate.blocks(frame?.quad.corners, frameWidth: CGFloat(frame?.frameWidth ?? 0), now: CACurrentMediaTime())
        guard !awaitingNext else { return }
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
                if identified.candidates.isEmpty && identified.sealed.isEmpty {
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

    /// Carte ajoutée : l'appareil photo est aussitôt prêt pour la suivante.
    func added(_ card: ScannedCard) {
        session.append(card)
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        gate.arm()
        awaitingNext = true
        reset()
    }

    /// Retire de la collection une carte ajoutée pendant cette séance.
    func remove(_ card: ScannedCard, store: PriceDexStore) {
        guard store.removeScannedCard(card) else { return }
        session.removeAll { $0.id == card.id }
    }

    /// La carte cherchée à la main s'ajoute comme une carte reconnue, sans quitter le scanner.
    func pick(_ card: ChosenScanCard) {
        picked = card
        phase = .result
    }

    func reset() {
        result = nil
        picked = nil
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
    @State private var sealedRef: CardRef? = nil
    @State private var refreshKey = 0
    @State private var showSession = false

    private static let detectBlue = Color(hex: 0x38BDF8)
    private static let steadyGreen = Color(hex: 0x34D399)

    init(purpose: PhotoScanPurpose) {
        _model = StateObject(wrappedValue: PhotoScanModel(purpose: purpose))
    }

    var body: some View {
        VStack(spacing: 0) {
            GeometryReader { geo in
                ZStack(alignment: .bottom) {
                    viewfinder(size: geo.size)
                    if model.phase == .result || model.phase == .notFound {
                        resultPanel(maxHeight: geo.size.height * 0.88)
                            .transition(.move(edge: .bottom))
                    }
                }
            }
            .background(Color.black)
            if let last = model.session.last {
                ScanSessionStrip(cards: model.session, onOpen: { showSession = true }, onUndo: { model.remove(last, store: store) })
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
            }
        }
        .background(Obsidian.background)
        .animation(.easeOut(duration: 0.22), value: model.phase)
        .onAppear { model.start(engine: store.engine) }
        .onDisappear { model.stop() }
        .onChange(of: pickerItem) { _, item in
            loadPicked(item)
        }
        .sheet(item: $detailRef, onDismiss: { refreshKey += 1 }) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .sheet(item: $sealedRef) { ref in
            SealedDetailSheetView(sealedId: ref.id).environmentObject(store)
        }
        .sheet(isPresented: $showSession) {
            ScanSessionSheet(model: model).environmentObject(store)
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
            if model.awaitingNext { return tr("Ajoutée. Place la carte suivante") }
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
        let active = model.phase == .steady || model.awaitingNext
        return Text(statusText)
            .font(.app(size: 14, .semibold))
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
                .font(.app(.headline))
                .foregroundStyle(.white)
            Text(text)
                .font(.app(.subheadline))
                .foregroundStyle(Color.white.opacity(0.75))
                .multilineTextAlignment(.center)
            if showSettings {
                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        openURL(url)
                    }
                } label: {
                    Text("Ouvrir les Réglages")
                        .font(.app(size: 15, .semibold))
                        .foregroundStyle(.black)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 10)
                        .background(Capsule().fill(Color.white))
                }
                .buttonStyle(.plain)
            }
            PhotosPicker(selection: $pickerItem, matching: .images) {
                Label("Choisir une photo", systemImage: "photo.on.rectangle")
                    .font(.app(size: 15, .semibold))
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
    private func resultPanel(maxHeight: CGFloat) -> some View {
        if model.phase == .result, let sealed = model.result?.identified?.sealed, !sealed.isEmpty {
            SealedResultPanel(
                candidates: sealed,
                maxHeight: maxHeight,
                onRescan: { model.reset() },
                onOpenSealed: { sealedRef = CardRef(id: $0) },
                onAdded: { model.added($0) }
            )
        } else if model.phase == .result, let analysis = model.result, let identified = analysis.identified {
            ScanResultPanel(
                scan: identified,
                picked: model.picked,
                outlineFound: analysis.detected,
                refreshKey: refreshKey,
                maxHeight: maxHeight,
                onRescan: { model.reset() },
                onOpenCard: { detailRef = CardRef(id: $0) },
                onAdded: { model.added($0) }
            )
        } else if model.phase == .result, let analysis = model.result, let pregrade = analysis.pregrade {
            ScanPanelContainer(maxHeight: maxHeight) {
                PregradeResultPanel(
                    scan: pregrade,
                    edgesFound: analysis.detected,
                    onRescan: { model.reset() },
                    onOpenCard: { detailRef = CardRef(id: $0) }
                )
            }
        } else {
            ScanPanelContainer(maxHeight: maxHeight) {
                ScanNotFoundPanel(
                    purpose: model.purpose,
                    scan: model.result?.identified,
                    errorMessage: model.errorMessage,
                    onRescan: { model.reset() },
                    onPick: { card in
                        if model.result?.identified == nil {
                            detailRef = CardRef(id: card.id)
                        } else {
                            model.pick(card)
                        }
                    }
                )
            }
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

/// Feuille du bas, à la hauteur de son contenu (défilante au-delà de `maxHeight`). Le pied, avec ses
/// boutons, reste toujours visible.
struct ScanPanelContainer<Content: View, Footer: View>: View {
    let maxHeight: CGFloat
    let content: Content
    let footer: Footer
    @State private var contentHeight: CGFloat = 320
    @State private var footerHeight: CGFloat = 0

    init(maxHeight: CGFloat, @ViewBuilder content: () -> Content, @ViewBuilder footer: () -> Footer) {
        self.maxHeight = maxHeight
        self.content = content()
        self.footer = footer()
    }

    var body: some View {
        VStack(spacing: 0) {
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
            .frame(height: max(min(contentHeight, maxHeight - footerHeight), 0))
            footer
                .padding(.horizontal, 20)
                .background(
                    GeometryReader { proxy in
                        Color.clear.preference(key: ScanPanelFooterHeightKey.self, value: proxy.size.height)
                    }
                )
        }
        .frame(maxWidth: .infinity)
        .background(Obsidian.background)
        .clipShape(UnevenRoundedRectangle(topLeadingRadius: 24, topTrailingRadius: 24))
        .onPreferenceChange(ScanPanelHeightKey.self) { height in
            MainActor.assumeIsolated {
                contentHeight = height
            }
        }
        .onPreferenceChange(ScanPanelFooterHeightKey.self) { height in
            MainActor.assumeIsolated {
                footerHeight = height
            }
        }
    }
}

extension ScanPanelContainer where Footer == EmptyView {
    init(maxHeight: CGFloat, @ViewBuilder content: () -> Content) {
        self.init(maxHeight: maxHeight, content: content) { EmptyView() }
    }
}

private struct ScanPanelHeightKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

private struct ScanPanelFooterHeightKey: PreferenceKey {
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

struct ScanResultPanel: View {
    @EnvironmentObject var store: PriceDexStore
    let scan: IdentifiedScan
    let outlineFound: Bool
    let refreshKey: Int
    let maxHeight: CGFloat
    let onRescan: () -> Void
    let onOpenCard: (String) -> Void
    let onAdded: (ScannedCard) -> Void

    @State private var chosen: ChosenScanCard
    @State private var detail: FfiCardDetail? = nil
    /// Version choisie à la main ; `nil` : celle du catalogue.
    @State private var finish: String? = nil
    @State private var showAlternatives: Bool
    @State private var showOptions = false
    @State private var language: String
    /// La même carte dans les langues d'Asie, qui ont chacune leur fiche : choisir la langue change de carte.
    @State private var twins: [FfiCard] = []
    @State private var slab: SlabChoice?
    @AppStorage(RevealStyle.storageKey) private var revealStyleRaw = RevealStyle.holo.rawValue

    init(
        scan: IdentifiedScan,
        picked: ChosenScanCard?,
        outlineFound: Bool,
        refreshKey: Int,
        maxHeight: CGFloat,
        onRescan: @escaping () -> Void,
        onOpenCard: @escaping (String) -> Void,
        onAdded: @escaping (ScannedCard) -> Void
    ) {
        self.scan = scan
        self.outlineFound = outlineFound
        self.refreshKey = refreshKey
        self.maxHeight = maxHeight
        self.onRescan = onRescan
        self.onOpenCard = onOpenCard
        self.onAdded = onAdded
        let top = scan.candidates.first
        let first = picked ?? ChosenScanCard(
            id: top?.cardId ?? "",
            name: top?.name ?? "",
            number: top?.number ?? "",
            confidence: top?.confidence
        )
        _chosen = State(initialValue: first)
        _showAlternatives = State(initialValue: picked == nil && (top?.confidence ?? 0) < sureScanConfidence)
        _language = State(initialValue: scan.language(forCardId: first.id))
        _slab = State(initialValue: scan.slab.map { SlabChoice($0) })
    }

    var body: some View {
        ScanPanelContainer(maxHeight: maxHeight) {
            summary
        } footer: {
            actions
        }
        .task(id: "\(chosen.id)#\(refreshKey)") {
            detail = try? store.engine.getCardDetail(cardId: chosen.id)
            twins = asianTwins(chosen.id, versions: (try? store.engine.listCardVersions(cardId: chosen.id)) ?? [])
        }
        .sheet(isPresented: $showOptions) {
            if let detail {
                AddCopySheet(detail: detail, binders: [], language: language, finish: version?.finish, grade: slab, notes: scannerNote, onAdd: add)
            }
        }
    }

    /// Version affichée : son prix, et celle que « Ajouter » enregistre.
    private var version: FfiVariantPrice? {
        guard let detail else { return nil }
        let wanted = finish ?? detail.defaultFinish
        return detail.variantPrices.first { $0.finish == wanted }
    }

    /// Cote de la carte dans la note retenue.
    private var gradedPrice: FfiGradedEstimate? {
        slab.flatMap { detail?.gradedPrice($0) }
    }

    private var summary: some View {
        let card = detail?.card
        let owned = ownedCount
        return VStack(spacing: 0) {
            ZStack(alignment: .bottomLeading) {
                // Apparition animée de la carte trouvée (Holo, Éclat ou Révélation, au choix dans Plus).
                CardReveal(style: RevealStyle(rawValue: revealStyleRaw) ?? .holo, cornerRadius: 10, seed: chosen.id) {
                    CardArtwork(url: card?.imageUrl, name: chosen.name, cornerRadius: 10)
                }
                .id(chosen.id)
                // La liste des autres cartes a besoin de la place.
                .frame(width: showAlternatives ? 104 : 168)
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
                        .font(.app(size: 10))
                        .foregroundStyle(Obsidian.textMuted)
                }
                .padding(.leading, 4)
            }

            Text(card?.name ?? chosen.name)
                .font(.app(.title2, .bold))
                .foregroundStyle(Obsidian.textPrimary)
                .multilineTextAlignment(.center)
                .padding(.top, 14)
            Text(subtitle(card))
                .font(.app(.subheadline))
                .foregroundStyle(Obsidian.textSecondary)
                .multilineTextAlignment(.center)
                .padding(.top, 2)

            HStack(spacing: 8) {
                // Sans note, pas de prix à montrer : elle se choisit juste en dessous.
                if slab == nil || slab?.grade != nil {
                    Text(priceText(card))
                        .font(.app(size: 28, .bold))
                        .monospacedDigit()
                        .foregroundStyle(Obsidian.textPrimary)
                }
                languageMenu
            }
            .padding(.top, 10)
            // La cote de la version vendue le plus souvent, la seule dont la fiabilité est connue.
            if slab == nil, version == nil || version?.finish == detail?.defaultFinish {
                ConfidenceLine(confidence: card?.priceConfidence)
            }
            if gradedPrice?.isEstimate == true {
                Text("Prix estimé d'après la carte non gradée")
                    .font(.app(.footnote))
                    .foregroundStyle(Obsidian.textMuted)
            }
            if let label = scan.slab {
                SlabPicker(label: label, slab: $slab)
                    .padding(.top, 10)
            }

            if let versions = detail?.variantPrices, versions.count > 1 {
                versionPicker(versions)
                    .padding(.top, 10)
            }
            if owned > 0 {
                ScanPill(text: tr("Déjà dans ta collection · ×\(owned)"), highlighted: true)
                    .padding(.top, 8)
            }
            if let confidence = chosen.confidence, confidence < sureScanConfidence {
                Text("À vérifier : cette carte ressemble à d'autres.")
                    .font(.app(.footnote, .semibold))
                    .foregroundStyle(Obsidian.accent)
                    .multilineTextAlignment(.center)
                    .padding(.top, 8)
            }
            if let confidence = chosen.confidence {
                Text(confidenceText(confidence))
                    .font(.app(size: 11))
                    .foregroundStyle(Obsidian.textMuted)
                    .padding(.top, 6)
            }

            Button {
                showAlternatives.toggle()
            } label: {
                Text("Pas la bonne carte ?")
                    .font(.app(.subheadline, .semibold))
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
                        choose(picked)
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
        }
    }

    /// Versions imprimées de la carte : l'appareil photo ne distingue pas une reverse d'une normale.
    private func versionPicker(_ versions: [FfiVariantPrice]) -> some View {
        ViewThatFits(in: .horizontal) {
            versionChips(versions)
            ScrollView(.horizontal, showsIndicators: false) { versionChips(versions) }
        }
    }

    private func versionChips(_ versions: [FfiVariantPrice]) -> some View {
        HStack(spacing: 6) {
            ForEach(versions, id: \.finish) { option in
                FilterChip(label: option.label, active: option.finish == version?.finish) { finish = option.finish }
            }
        }
        .padding(.vertical, 1)
    }

    private var actions: some View {
        VStack(spacing: 10) {
            HStack(spacing: 10) {
                Button {
                    showOptions = true
                } label: {
                    Text("Options")
                        .padding(.vertical, 4)
                }
                .buttonStyle(GhostButtonStyle())
                Button(action: addAsShown) {
                    Label("Ajouter", systemImage: "plus")
                        .font(.app(size: 16, .bold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 4)
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(slab != nil && slab?.grade == nil)
            }
            .disabled(detail == nil)
            // Ce que le bouton enregistre, pour ne pas le découvrir après.
            Text("\(language), \(slab?.title ?? "Near Mint"), sans prix d'achat")
                .font(.app(.footnote))
                .foregroundStyle(Obsidian.textMuted)
        }
        .padding(.bottom, 14)
    }

    private var ownedCount: Int {
        guard let copies = detail?.ownedCopies else { return 0 }
        return copies.reduce(0) { $0 + Int($1.quantity) }
    }

    private func choose(_ card: ChosenScanCard) {
        detail = nil
        finish = nil
        twins = []
        chosen = card
        language = scan.language(forCardId: card.id)
    }

    private var languageMenu: some View {
        Menu {
            ForEach(copyLanguages(chosen.id, chosen: language), id: \.self) { code in
                Button("\(languageFlag(code)) \(code)") {
                    language = code
                }
            }
            ForEach(twins, id: \.id) { twin in
                let code = singleLanguage(twin.id) ?? ""
                Button("\(languageFlag(code)) \(code)") {
                    choose(ChosenScanCard(id: twin.id, name: twin.name, number: twin.number, confidence: chosen.confidence))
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
        if let number = numberTag(card?.number ?? chosen.number) { parts.append(number) }
        if let rarity = card?.rarity, !rarity.isEmpty {
            parts.append(rarity)
        }
        return parts.joined(separator: " · ")
    }

    private func priceText(_ card: FfiCard?) -> String {
        let raw = version.map(\.priceCents) ?? card?.marketPriceEurCents
        let cents = slab == nil ? raw : gradedPrice?.estimatedEurCents
        return cents.map(formatEuro) ?? tr("sans prix")
    }

    private func confidenceText(_ confidence: Float) -> String {
        let percent = Int(confidence * 100).formatted(.percent.locale(AppLanguage.locale))
        return outlineFound ? tr("Confiance \(percent)") : tr("Confiance \(percent) · contour non trouvé")
    }

    private var scannerNote: String { tr("Ajouté par scanner (\(language))") }

    private func addAsShown() {
        guard let detail else { return }
        add(FfiAddCardRequest(
            catalogId: chosen.id,
            binderId: nil,
            language: language,
            finish: version?.finish ?? detail.defaultFinish,
            condition: "NM",
            gradedCompany: slab?.company,
            gradedScore: slab?.grade,
            gradedCert: slab?.cert,
            quantity: 1,
            purchasePriceCents: nil,
            purchaseCurrency: "EUR",
            notes: scannerNote
        ))
    }

    private func add(_ request: FfiAddCardRequest) {
        guard let detail, let card = store.addScannedCard(request, detail: detail) else { return }
        onAdded(card)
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
                    .font(.app(.title3, .bold))
                    .foregroundStyle(Obsidian.textPrimary)
                Spacer()
                ScanPill(text: c.psa10Eligible ? tr("Éligible PSA 10") : tr("Plutôt PSA 9"), highlighted: c.psa10Eligible)
            }
            Text("G/D \(percent(c.horizontalLeftPct))/\(percent(c.horizontalRightPct)) · H/B \(percent(c.verticalTopPct))/\(percent(c.verticalBottomPct))")
                .font(.app(.subheadline, .semibold))
                .foregroundStyle(Obsidian.textPrimary)
            if c.bgsBlackLabelEligible {
                Text("Centrage compatible BGS Black Label")
                    .font(.app(.footnote))
                    .foregroundStyle(Obsidian.gain)
            }
            Text(scan.cardLabel.map { tr("Carte : \($0)") } ?? tr("Carte non reconnue : la rentabilité de la gradation n'est pas estimée."))
                .font(.app(.footnote))
                .foregroundStyle(Obsidian.textSecondary)
            if !edgesFound {
                Text("Bords de la carte non trouvés : la mesure est approximative. Pose-la sur un fond uni et contrasté.")
                    .font(.app(.footnote))
                    .foregroundStyle(Obsidian.danger)
            }
            if let roi = scan.roi {
                Text(roi.verdict)
                    .font(.app(.footnote, .semibold))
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
    let onPick: (ChosenScanCard) -> Void

    var body: some View {
        VStack(spacing: 8) {
            Text(purpose == .pregrade ? "Analyse impossible" : "Carte non reconnue")
                .font(.app(.title3, .bold))
                .foregroundStyle(Obsidian.textPrimary)
            Text(errorMessage ?? defaultHint)
                .font(.app(.subheadline))
                .foregroundStyle(Obsidian.textSecondary)
                .multilineTextAlignment(.center)
            if purpose == .identify {
                ScanAlternativesList(
                    candidates: [],
                    initialQuery: scan?.detectedName ?? scan?.detectedNumber ?? "",
                    onPick: onPick
                )
                .padding(.top, 4)
            }
            Button(action: onRescan) {
                Label("Réessayer", systemImage: "arrow.clockwise")
                    .font(.app(size: 15, .bold))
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
                    subtitle: candidateSubtitle(candidate),
                    imageUrl: candidate.imageUrl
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
                ScanAlternativeRow(title: card.name, subtitle: resultSubtitle(card), imageUrl: card.imageUrl) {
                    onPick(ChosenScanCard(id: card.id, name: card.name, number: card.number, confidence: nil))
                }
            }
        }
        .task(id: query) {
            await search()
        }
    }

    private func setName(_ setId: String) -> String {
        store.sets.first(where: { $0.id == setId })?.name ?? setId
    }

    private func candidateSubtitle(_ candidate: FfiScanCandidate) -> String {
        let percent = Int(candidate.confidence * 100).formatted(.percent.locale(AppLanguage.locale))
        return [candidate.setName, numberTag(candidate.number) ?? "", percent].filter { !$0.isEmpty }.joined(separator: ", ")
    }

    private func resultSubtitle(_ card: FfiCard) -> String {
        var parts = [setName(card.setId), numberTag(card.number)].compactMap { $0 }
        if let cents = card.marketPriceEurCents {
            parts.append(formatEuro(cents))
        }
        return parts.joined(separator: ", ")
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

struct ScanAlternativeRow: View {
    let title: String
    let subtitle: String
    let imageUrl: String?
    var product = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                CardArtwork(url: imageUrl, cornerRadius: 4, product: product)
                    .frame(width: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: title)
                        .font(.app(.subheadline, .semibold))
                        .foregroundStyle(Obsidian.textPrimary)
                    Text(verbatim: subtitle)
                        .font(.app(.caption))
                        .foregroundStyle(Obsidian.textMuted)
                }
                .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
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
                .font(.app(size: 12, .semibold))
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
