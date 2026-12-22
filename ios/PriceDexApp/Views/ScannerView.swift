import SwiftUI

enum IOSScannerMode: String, CaseIterable, Identifiable {
    case card = "Carte"
    case pregrade = "Centrage"
    case barcode = "Scellé / Slab"

    var id: String { rawValue }
}

struct ScannerView: View {
    @EnvironmentObject var store: PriceDexStore

    @State private var mode: IOSScannerMode = .card
    @State private var scannedSealed: FfiSealedProduct?
    @State private var parsedSlab: FfiParsedSlab?
    @State private var statusText: String = tr("Vise le code-barres d'un coffret scellé, un QR Slab ou un QR Échange.")

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("Mode", selection: $mode) {
                    ForEach(IOSScannerMode.allCases) { m in
                        uiText(m.rawValue).tag(m)
                    }
                }
                .pickerStyle(.segmented)
                .padding(12)
                .background(Obsidian.background)

                // Chaque mode a sa propre caméra : celle du mode quitté s'arrête.
                switch mode {
                case .card:
                    PhotoScannerView(purpose: .identify)
                        .id(IOSScannerMode.card)
                case .pregrade:
                    PhotoScannerView(purpose: .pregrade)
                        .id(IOSScannerMode.pregrade)
                case .barcode:
                    barcodeScanner
                }
            }
            .navigationTitle("Scanner")
            .navigationBarTitleDisplayMode(.inline)
        }
    }

    private var barcodeScanner: some View {
        VStack(spacing: 0) {
            CodeScannerRepresentable { raw in
                handleDetectedCode(raw)
            }

            VStack(alignment: .leading, spacing: 6) {
                if let p = scannedSealed {
                    Text("Scellé : \(p.name)").font(.app(.headline))
                    if let price = p.marketPriceEurCents {
                        // Sans cote : valeur relevée à l'import du catalogue.
                        Text(p.marketPriceIsEstimate ? "Valeur estimée : \(formatEuro(price))" : "Cote : \(formatEuro(price))")
                            .font(.app(.subheadline))
                    }
                } else if let slab = parsedSlab {
                    Text("Slab \(slab.company) · Certificat #\(slab.certNumber)")
                        .font(.app(.headline))
                }
                Text(statusText)
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textMuted)
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .foregroundStyle(Obsidian.textPrimary)
            .background(Obsidian.surface)
            .overlay(Rectangle().frame(height: 1).foregroundStyle(Obsidian.border), alignment: .top)
        }
    }

    private func handleDetectedCode(_ raw: String) {
        if raw.hasPrefix("pricedex://trade/") {
            store.importTradeQr(raw)
            statusText = tr("✓ Salon d'échange importé !")
            return
        }
        scannedSealed = try? store.engine.scanSealedBarcode(rawBarcode: raw)
        parsedSlab = store.engine.parseSlabQr(rawQr: raw)
        if let p = scannedSealed {
            statusText = tr("Scellé identifié : \(p.name)")
        } else if let s = parsedSlab {
            statusText = tr("Certificat détecté : \(s.company) #\(s.certNumber)")
        } else {
            statusText = tr("Code lu : \(raw)")
        }
    }
}
