import SwiftUI

struct CardDetailSheetView: View {
    @EnvironmentObject var store: PriceDexStore
    @Environment(\.dismiss) private var dismiss

    let cardId: String
    @State private var detail: FfiCardDetail?
    @State private var selectedLang = "FR"
    @State private var selectedFinish = "normal"
    @State private var selectedCondition = "NM"
    @State private var selectedGrade = "Brute"
    @State private var purchaseText = ""
    @State private var feedback: String?
    @State private var addError: String?
    @State private var tiltX: CGFloat = 0
    @State private var tiltY: CGFloat = 0

    var body: some View {
        NavigationStack {
            ScrollView {
                if let d = detail {
                    let condPrice = d.conditionPrices.first(where: { $0.condition == selectedCondition })?.priceCents
                        ?? d.card.marketPriceEurCents ?? 0

                    VStack(alignment: .leading, spacing: 16) {
                        HStack(alignment: .top) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(d.card.nameFr)
                                    .font(.title3.weight(.semibold))
                                    .foregroundStyle(Obsidian.textPrimary)
                                Text("#\(d.card.number) · \(d.card.rarity)\(d.card.illustrator.map { " · \($0)" } ?? "")")
                                    .font(.caption)
                                    .foregroundStyle(Obsidian.textMuted)
                            }
                            Spacer()
                            Button {
                                _ = try? store.engine.toggleWishlist(cardId: cardId, language: selectedLang, targetPriceCents: condPrice > 0 ? condPrice : nil)
                                reload()
                                store.refreshPortfolio()
                            } label: {
                                Image(systemName: d.inWishlist ? "heart.fill" : "heart")
                                    .foregroundStyle(d.inWishlist ? Obsidian.danger : Obsidian.textSecondary)
                                    .padding(10)
                                    .background(d.inWishlist ? Obsidian.dangerTint : Obsidian.surfaceElevated)
                                    .clipShape(RoundedRectangle(cornerRadius: 10))
                            }
                        }

                        // Carte HD avec effet holo interactif au glisser
                        HStack {
                            Spacer()
                            CardThumb(url: d.card.imageUrl, width: 185)
                                .overlay(
                                    LinearGradient(
                                        colors: [.clear, Color(hex: 0xD4AF6A).opacity(0.28), Color(hex: 0x10B981).opacity(0.28), .clear],
                                        startPoint: UnitPoint(x: 0.2 + tiltX * 0.4, y: 0.2 + tiltY * 0.4),
                                        endPoint: UnitPoint(x: 0.8 + tiltX * 0.4, y: 0.8 + tiltY * 0.4)
                                    )
                                    .blendMode(.screen)
                                    .clipShape(RoundedRectangle(cornerRadius: 8))
                                )
                                .rotation3DEffect(.degrees(Double(tiltX * 14)), axis: (x: 0, y: 1, z: 0))
                                .rotation3DEffect(.degrees(Double(-tiltY * 10)), axis: (x: 1, y: 0, z: 0))
                                .gesture(
                                    DragGesture()
                                        .onChanged { v in
                                            tiltX = max(-1, min(1, v.translation.width / 120))
                                            tiltY = max(-1, min(1, v.translation.height / 120))
                                        }
                                        .onEnded { _ in
                                            withAnimation(.spring()) { tiltX = 0; tiltY = 0 }
                                        }
                                )
                            Spacer()
                        }

                        // Provenance et fraîcheur de la cote
                        let provenance = Self.priceProvenance(source: d.priceSource, recordedAtIso: d.priceRecordedAtIso)
                        Text(provenance.text)
                            .font(.caption)
                            .foregroundStyle(provenance.stale ? Obsidian.danger : Obsidian.textMuted)
                            .frame(maxWidth: .infinity)

                        // Liens directs Cardmarket / eBay Vendus / Vinted
                        let encodedQ = "\(d.card.nameFr) \(d.card.number.split(separator: "/").first ?? "")"
                            .addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? ""
                        HStack(spacing: 8) {
                            if let u = URL(string: "https://www.cardmarket.com/fr/Pokemon/Products/Search?searchString=\(encodedQ)") {
                                Link("Cardmarket", destination: u)
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(Obsidian.accent)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 8)
                                    .background(Obsidian.surfaceElevated)
                                    .clipShape(RoundedRectangle(cornerRadius: 9))
                            }
                            if let u = URL(string: "https://www.ebay.fr/sch/i.html?_nkw=\(encodedQ)&LH_Sold=1&LH_Complete=1") {
                                Link("eBay Vendus", destination: u)
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(Obsidian.accent)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 8)
                                    .background(Obsidian.surfaceElevated)
                                    .clipShape(RoundedRectangle(cornerRadius: 9))
                            }
                            if let u = URL(string: "https://www.vinted.fr/catalog?search_text=\(encodedQ)") {
                                Link("Vinted", destination: u)
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(Obsidian.accent)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 8)
                                    .background(Obsidian.surfaceElevated)
                                    .clipShape(RoundedRectangle(cornerRadius: 9))
                            }
                        }

                        // Cotes + Historique réel
                        HairlineCard {
                            HStack(alignment: .bottom) {
                                VStack(alignment: .leading, spacing: 2) {
                                    SectionLabel(text: "Cote \(selectedCondition)")
                                    Text(formatEuro(condPrice))
                                        .font(.system(size: 28, weight: .bold, design: .rounded))
                                        .monospacedDigit()
                                        .foregroundStyle(Obsidian.textPrimary)
                                }
                                Spacer()
                                if let usd = d.usdMarketCents {
                                    StatusPill(text: String(format: "US $%.2f", Double(usd) / 100.0), color: Obsidian.textSecondary)
                                }
                            }
                            if d.history.count >= 2 {
                                PortfolioSparkline(points: d.history.map { Double($0.priceCents) / 100.0 })
                                    .frame(height: 70)
                            }
                        }

                        // Variantes & Estimations Gradées
                        if !d.variantPrices.isEmpty {
                            SectionLabel(text: "Cotes par variante")
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 8) {
                                    ForEach(d.variantPrices, id: \.finish) { vp in
                                        Button {
                                            selectedFinish = vp.finish
                                            purchaseText = String(format: "%.2f", Double(vp.priceCents) / 100.0)
                                        } label: {
                                            VStack(alignment: .leading, spacing: 2) {
                                                Text(vp.label).font(.caption2).foregroundStyle(Obsidian.textSecondary)
                                                Text(vp.isEstimate ? "≈ \(formatEuro(vp.priceCents))" : formatEuro(vp.priceCents))
                                                    .font(.caption.bold())
                                                    .foregroundStyle(vp.isEstimate ? Obsidian.textSecondary : Obsidian.textPrimary)
                                            }
                                            .padding(.horizontal, 10)
                                            .padding(.vertical, 7)
                                            .background(selectedFinish == vp.finish ? Obsidian.accentTint : Obsidian.surface)
                                            .overlay(RoundedRectangle(cornerRadius: 9).stroke(selectedFinish == vp.finish ? Obsidian.accent : Obsidian.border, lineWidth: 1))
                                            .clipShape(RoundedRectangle(cornerRadius: 9))
                                        }
                                    }
                                }
                            }
                        }

                        if d.variantPrices.contains(where: { $0.isEstimate }) {
                            Text("≈ estimation à partir de la finition du catalogue ; les autres prix sont des cotes relevées.")
                                .font(.caption)
                                .foregroundStyle(Obsidian.textMuted)
                        }

                        if !d.gradedEstimates.isEmpty {
                            SectionLabel(text: "Estimations gradées (PSA · PCA · BGS · CGC)")
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 8) {
                                    ForEach(d.gradedEstimates, id: \.label) { g in
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(g.label).font(.caption2.bold()).foregroundStyle(Obsidian.accent)
                                            Text(formatEuro(g.estimatedEurCents)).font(.caption.bold()).foregroundStyle(Obsidian.textPrimary)
                                        }
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 7)
                                        .background(Obsidian.surface)
                                        .overlay(RoundedRectangle(cornerRadius: 9).stroke(Obsidian.border, lineWidth: 1))
                                        .clipShape(RoundedRectangle(cornerRadius: 9))
                                    }
                                }
                            }
                        }

                        // État (barème estimé à partir de la cote NM)
                        SectionLabel(text: "État (estimation)")
                        HStack(spacing: 6) {
                            ForEach(d.conditionPrices, id: \.condition) { cp in
                                let active = selectedCondition == cp.condition
                                Button {
                                    selectedCondition = cp.condition
                                    purchaseText = String(format: "%.2f", Double(cp.priceCents) / 100.0)
                                } label: {
                                    VStack(spacing: 2) {
                                        Text(cp.condition).font(.caption.bold())
                                        Text("\(cp.multiplierPercent)%").font(.system(size: 11))
                                    }
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 8)
                                    .foregroundStyle(active ? Obsidian.accent : Obsidian.textSecondary)
                                    .background(active ? Obsidian.accentTint : Obsidian.surface)
                                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(active ? Obsidian.accent : Obsidian.border, lineWidth: 1))
                                    .clipShape(RoundedRectangle(cornerRadius: 8))
                                }
                            }
                        }

                        // Langue gratuite (FR / EN / JP)
                        SectionLabel(text: "Langue (FR / EN / JP gratuits)")
                        Picker("Langue", selection: $selectedLang) {
                            Text("FR").tag("FR")
                            Text("EN").tag("EN")
                            Text("JP").tag("JP")
                        }
                        .pickerStyle(.segmented)

                        HStack(spacing: 10) {
                            TextField("Prix achat (€)", text: $purchaseText)
                                .keyboardType(.decimalPad)
                                .padding(10)
                                .background(Obsidian.surface)
                                .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
                                .foregroundStyle(Obsidian.textPrimary)

                            Button("Ajouter") {
                                let cents = Double(purchaseText.replacingOccurrences(of: ",", with: ".")).map { Int64(($0 * 100).rounded()) }
                                let req = FfiAddCardRequest(
                                    catalogId: cardId,
                                    binderId: nil,
                                    language: selectedLang,
                                    finish: selectedFinish,
                                    condition: selectedCondition,
                                    gradedCompany: selectedGrade == "PSA 10" ? "PSA" : nil,
                                    gradedScore: selectedGrade == "PSA 10" ? 10.0 : nil,
                                    gradedCert: nil,
                                    quantity: 1,
                                    purchasePriceCents: cents,
                                    purchaseCurrency: "EUR",
                                    notes: nil
                                )
                                do {
                                    _ = try store.engine.addCardToCollection(input: req)
                                    addError = nil
                                    feedback = "Ajoutée (\(selectedLang) · \(selectedCondition))"
                                } catch {
                                    feedback = nil
                                    addError = "Ajout impossible : \(PriceDexStore.describe(error))"
                                }
                                reload()
                                store.refreshPortfolio()
                            }
                            .buttonStyle(PrimaryButtonStyle())
                        }

                        if let fb = feedback {
                            Text(fb).font(.caption).foregroundStyle(Obsidian.gain)
                        }
                        if let err = addError {
                            Text(err).font(.caption).foregroundStyle(Obsidian.danger)
                        }

                        if !d.ownedCopies.isEmpty {
                            SectionLabel(text: "Mes exemplaires")
                            ForEach(d.ownedCopies, id: \.entryId) { copy in
                                HairlineCard(padding: 12) {
                                    HStack {
                                        Text("×\(copy.quantity) · \(copy.language) · \(copy.gradedLabel ?? copy.condition)")
                                            .font(.subheadline).foregroundStyle(Obsidian.textPrimary)
                                        Spacer()
                                        Button("Vendue") {
                                            if let sold = try? store.engine.markEntrySoldWithFees(
                                                entryId: copy.entryId,
                                                soldPriceCents: condPrice,
                                                feesCents: 0,
                                                currency: "EUR"
                                            ) {
                                                addError = nil
                                                feedback = "Vendue · Profit net : \(formatEuro(sold.realizedProfitCents))"
                                                reload()
                                                store.refreshPortfolio()
                                            }
                                        }
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(Obsidian.accent)
                                    }
                                }
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .background(Obsidian.background)
            .navigationTitle("Fiche Carte")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Fermer") { dismiss() }
                }
            }
            .onAppear {
                reload()
                // Finition du catalogue proposée par défaut à l'ajout.
                if let finish = detail?.defaultFinish { selectedFinish = finish }
            }
        }
        .preferredColorScheme(.dark)
    }

    /// « Cardmarket · tendance · relevé le 12/12/2026 » ; signale un prix de plus de 7 jours.
    static func priceProvenance(source: String?, recordedAtIso: String?) -> (text: String, stale: Bool) {
        let label: String
        switch source {
        case "cardmarket_trend": label = "Cardmarket · tendance"
        case "cardmarket_floor_nm": label = "Cardmarket · prix bas NM"
        case "ebay_sold_avg": label = "eBay · ventes conclues"
        case "tcgplayer_market": label = "TCGplayer · market"
        case "mercari_jp": label = "Mercari JP"
        case .none: return ("Aucune cote relevée pour cette carte", false)
        case .some(let other): label = other
        }
        let parser = ISO8601DateFormatter()
        parser.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        guard let iso = recordedAtIso,
              let date = parser.date(from: iso) ?? ISO8601DateFormatter().date(from: iso) else {
            return (label, false)
        }
        let formatter = DateFormatter()
        formatter.dateFormat = "dd/MM/yyyy"
        let ageDays = Int(Date().timeIntervalSince(date) / 86_400)
        if ageDays > 7 {
            return ("\(label) · relevé le \(formatter.string(from: date)) (il y a \(ageDays) j)", true)
        }
        return ("\(label) · relevé le \(formatter.string(from: date))", false)
    }

    private func reload() {
        detail = try? store.engine.getCardDetail(cardId: cardId)
        if purchaseText.isEmpty, let c = detail?.card.marketPriceEurCents {
            purchaseText = String(format: "%.2f", Double(c) / 100.0)
        }
    }
}
