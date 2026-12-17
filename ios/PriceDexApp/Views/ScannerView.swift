import SwiftUI

enum IOSScannerMode: String, CaseIterable, Identifiable {
    case card = "Carte"
    case pregrade = "Centrage PSA/BGS"
    case barcode = "Scellé / Slab"

    var id: String { rawValue }
}

struct ScannerView: View {
    @EnvironmentObject var store: PriceDexStore

    @State private var mode: IOSScannerMode = .card
    @State private var captureTrigger: Int = 0
    @State private var candidates: [FfiScanCandidate] = []
    @State private var centering: FfiCenteringReport?
    @State private var gradingRoi: FfiGradingRoi?
    @State private var scannedSealed: FfiSealedProduct?
    @State private var parsedSlab: FfiParsedSlab?
    @State private var statusText: String = "Aligne ta carte dans le cadre 63×88 mm"

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("Mode", selection: $mode) {
                    ForEach(IOSScannerMode.allCases) { m in
                        Text(m.rawValue).tag(m)
                    }
                }
                .pickerStyle(.segmented)
                .padding(12)
                .background(Obsidian.background)

                ZStack {
                    CameraPreviewRepresentable(
                        captureTrigger: $captureTrigger,
                        onPhotoCaptured: { data, ocrHint in
                            handleCapturedImage(data, ocrHint: ocrHint)
                        },
                        onCodeDetected: { raw in
                            if mode == .barcode {
                                handleDetectedCode(raw)
                            }
                        }
                    )

                    CenteringOverlayView(
                        showCenteringGuides: mode == .pregrade,
                        psaEligible: centering?.psa10Eligible
                    )

                    VStack {
                        Spacer()
                        VStack(spacing: 8) {
                            Text(statusText)
                                .font(.caption)
                                .foregroundStyle(Obsidian.textSecondary)
                                .multilineTextAlignment(.center)
                            if mode != .barcode {
                                Button(mode == .card ? "Scanner la carte" : "Mesurer le centrage + ROI") {
                                    statusText = "Vision OCR + Rust en cours..."
                                    captureTrigger += 1
                                }
                                .buttonStyle(PrimaryButtonStyle())
                            }
                        }
                        .padding(14)
                        .frame(maxWidth: .infinity)
                        .background(Obsidian.background.opacity(0.82))
                    }
                }

                // Résultats sous la caméra
                VStack(alignment: .leading, spacing: 6) {
                    if mode == .card, let best = candidates.first {
                        HStack {
                            VStack(alignment: .leading) {
                                Text("\(best.nameFr) (\(best.number))").font(.headline)
                                Text("\(best.matchedByOcr ? "OCR + Vision" : "Vision") · Confiance \(Int(best.confidence * 100))%")
                                    .font(.caption)
                                    .foregroundStyle(Obsidian.textMuted)
                            }
                            Spacer()
                            Button("Ajouter") {
                                // En cas d'échec, le store affiche la raison dans une alerte.
                                if store.addScannedCard(best) {
                                    statusText = "✓ \(best.nameFr) ajoutée à ta collection !"
                                }
                            }
                            .buttonStyle(PrimaryButtonStyle())
                        }
                    } else if mode == .pregrade, let c = centering {
                        Text("G/D \(Int(c.horizontalLeftPct))/\(Int(c.horizontalRightPct)) · H/B \(Int(c.verticalTopPct))/\(Int(c.verticalBottomPct)) · Note \(String(format: "%.1f", c.centeringSubgrade))/10")
                            .font(.subheadline.bold())
                        if let roi = gradingRoi {
                            Text(roi.verdict)
                                .font(.caption)
                                .foregroundStyle(roi.recommended ? Obsidian.gain : Obsidian.textSecondary)
                        }
                    } else if mode == .barcode {
                        if let p = scannedSealed {
                            Text("Scellé : \(p.nameFr)").font(.headline)
                            if let price = p.marketPriceEurCents {
                                // Sans cote : valeur relevée à l'import du catalogue.
                                Text("\(p.marketPriceIsEstimate ? "Valeur estimée" : "Cote") : \(String(format: "%.2f €", Double(price) / 100.0))")
                                    .font(.subheadline)
                            }
                        } else if let slab = parsedSlab {
                            Text("Slab \(slab.company) · Certificat #\(slab.certNumber)")
                                .font(.headline)
                        } else {
                            Text("Vise le code-barres d'un coffret scellé, un QR Slab ou un QR Échange.")
                                .font(.caption)
                                .foregroundStyle(Obsidian.textMuted)
                        }
                    }
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .foregroundStyle(Obsidian.textPrimary)
                .background(Obsidian.surface)
                .overlay(Rectangle().frame(height: 1).foregroundStyle(Obsidian.border), alignment: .top)
            }
            .navigationTitle("Scanner")
            .navigationBarTitleDisplayMode(.inline)
        }
    }

    private func handleCapturedImage(_ data: Data, ocrHint: String?) {
        if mode == .card {
            if let matches = try? store.engine.scanCardHybrid(imageBytes: data, ocrTextHint: ocrHint, topK: 3) {
                candidates = matches
                statusText = matches.first.map {
                    "[\($0.matchedByOcr ? "OCR+Vision" : "Vision")] \($0.nameFr) (\(Int($0.confidence * 100))%)"
                } ?? "Aucune correspondance"
            }
        } else if mode == .pregrade {
            if let report = try? store.engine.analyzeCentering(imageBytes: data) {
                centering = report
                let cardId = candidates.first?.cardId ?? "pkmn-sv3pt5-199"
                gradingRoi = try? store.engine.estimateGradingRoi(
                    catalogId: cardId,
                    language: "FR",
                    company: "PSA",
                    probGrade10: report.estimatedGrade10Prob
                )
                statusText = report.summary
            }
        }
    }

    private func handleDetectedCode(_ raw: String) {
        if raw.hasPrefix("pricedex://trade/") {
            store.importTradeQr(raw)
            statusText = "✓ Salon d'échange importé !"
            return
        }
        scannedSealed = try? store.engine.scanSealedBarcode(rawBarcode: raw)
        parsedSlab = store.engine.parseSlabQr(rawQr: raw)
        if let p = scannedSealed {
            statusText = "Scellé identifié : \(p.nameFr)"
        } else if let s = parsedSlab {
            statusText = "Certificat détecté : \(s.company) #\(s.certNumber)"
        } else {
            statusText = "Code lu : \(raw)"
        }
    }
}

struct CenteringOverlayView: View {
    let showCenteringGuides: Bool
    let psaEligible: Bool?

    var body: some View {
        GeometryReader { geo in
            let aspect: CGFloat = 63.0 / 88.0
            let maxH = geo.size.height * 0.70
            let width = min(geo.size.width * 0.74, maxH * aspect)
            let height = width / aspect
            let borderColor: Color = {
                switch psaEligible {
                case .some(true): return Color(hex: 0x34D399)
                case .some(false): return Color(hex: 0xF87171)
                case .none: return .white
                }
            }()

            ZStack {
                RoundedRectangle(cornerRadius: 16)
                    .stroke(borderColor, lineWidth: 2)
                    .frame(width: width, height: height)

                if showCenteringGuides {
                    // Tolérance PSA 10 (55/45)
                    RoundedRectangle(cornerRadius: 10)
                        .stroke(Color.white.opacity(0.7), style: StrokeStyle(lineWidth: 2, dash: [8, 6]))
                        .frame(width: width * 0.85, height: height * 0.87)

                    // Croix centrale 50/50
                    Path { p in
                        p.move(to: CGPoint(x: width / 2, y: 0))
                        p.addLine(to: CGPoint(x: width / 2, y: height))
                        p.move(to: CGPoint(x: 0, y: height / 2))
                        p.addLine(to: CGPoint(x: width, y: height / 2))
                    }
                    .stroke(Color.white.opacity(0.45), lineWidth: 1)
                    .frame(width: width, height: height)
                }
            }
            .position(x: geo.size.width / 2, y: geo.size.height / 2 - 16)
        }
        .allowsHitTesting(false)
    }
}
