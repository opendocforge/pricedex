import SwiftUI

struct CardDetailSheetView: View {
    @EnvironmentObject var store: PriceDexStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL

    let cardId: String
    /// Carte affichée : celle demandée, ou sa version dans l'autre langue.
    @State private var currentId: String
    @State private var detail: FfiCardDetail?
    @State private var versions: [FfiCard] = []
    @State private var cardAlerts: [FfiPriceAlert] = []
    @State private var alertThresholdCents: Int64?
    @State private var selectedLang = "FR"
    @State private var selectedFinish = "normal"
    @State private var selectedCondition = "NM"
    @State private var purchaseText = ""
    @State private var feedback: String?
    @State private var addError: String?

    init(cardId: String) {
        self.cardId = cardId
        self._currentId = State(initialValue: cardId)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                if let d = detail {
                    content(d)
                        .padding(16)
                }
            }
            .background(Obsidian.background)
            .navigationTitle("Fiche carte")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Fermer") { dismiss() }
                }
            }
            .onAppear { load(currentId) }
        }
    }

    @ViewBuilder
    private func content(_ d: FfiCardDetail) -> some View {
        let tier = rarityTier(d.card.rarity)
        let nmPrice = d.card.marketPriceEurCents

        VStack(alignment: .leading, spacing: 16) {
            header(d)

            if tier != .unknown {
                RarityBadge(label: d.card.rarity, tier: tier)
            }

            if let fb = feedback {
                Text(fb).font(.caption.weight(.semibold)).foregroundStyle(Obsidian.gain)
            }

            // Carte HD avec effet holo à l'inclinaison ; cadre doré pour les plus rares.
            HStack {
                Spacer()
                HoloCard(url: d.card.imageUrl, name: d.card.name, gilded: tier == .top)
                Spacer()
            }

            // Même illustration dans l'autre langue (FR ↔ JP).
            if let other = versions.first {
                otherVersionRow(other)
            }

            priceBlock(d, nmPrice: nmPrice)

            if let threshold = alertThresholdCents {
                quickAlertCard(d, threshold: threshold)
            }

            marketLinks(d)

            if !d.conditionPrices.isEmpty {
                CollapsibleSection("Par état (estimation)", initiallyExpanded: true) {
                    HStack(spacing: 6) {
                        ForEach(d.conditionPrices, id: \.condition) { cp in
                            let active = selectedCondition == cp.condition
                            Button {
                                selectedCondition = cp.condition
                                purchaseText = cp.priceCents > 0 ? String(format: "%.2f", Double(cp.priceCents) / 100.0) : ""
                            } label: {
                                VStack(spacing: 2) {
                                    Text(cp.condition).font(.caption.bold())
                                    Text(formatCompactEuro(cp.priceCents)).font(.system(size: 11)).monospacedDigit()
                                }
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 8)
                                .foregroundStyle(active ? Obsidian.accent : Obsidian.textSecondary)
                                .background(active ? Obsidian.accentTint : Obsidian.surface)
                                .overlay(RoundedRectangle(cornerRadius: 8).stroke(active ? Obsidian.accent : Obsidian.border, lineWidth: 1))
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }

            if !d.variantPrices.isEmpty {
                CollapsibleSection("Par variante", initiallyExpanded: false) {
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
                                .buttonStyle(.plain)
                            }
                        }
                    }
                    if d.variantPrices.contains(where: { $0.isEstimate }) {
                        Text("≈ estimation à partir de la finition du catalogue ; les autres prix sont des cotes relevées.")
                            .font(.caption)
                            .foregroundStyle(Obsidian.textMuted)
                    }
                }
            }

            if !d.gradedEstimates.isEmpty {
                CollapsibleSection("Estimations gradées", initiallyExpanded: false) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(d.gradedEstimates, id: \.label) { g in
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(g.label).font(.caption2.bold()).foregroundStyle(Obsidian.accent)
                                    Text(g.isEstimate ? "≈ \(formatEuro(g.estimatedEurCents))" : formatEuro(g.estimatedEurCents))
                                        .font(.caption.bold())
                                        .foregroundStyle(g.isEstimate ? Obsidian.textSecondary : Obsidian.textPrimary)
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 7)
                                .background(Obsidian.surface)
                                .overlay(RoundedRectangle(cornerRadius: 9).stroke(Obsidian.border, lineWidth: 1))
                                .clipShape(RoundedRectangle(cornerRadius: 9))
                            }
                        }
                    }
                    if d.gradedEstimates.contains(where: { $0.isEstimate }) {
                        Text("≈ estimation : prix brut × un coefficient selon la note. Les autres prix sont des ventes gradées relevées.")
                            .font(.caption2)
                            .foregroundStyle(Obsidian.textMuted)
                    }
                }
            }

            addSection(d)

            if !d.ownedCopies.isEmpty {
                SectionLabel(text: "Mes exemplaires")
                ForEach(d.ownedCopies, id: \.entryId) { copy in
                    HairlineCard(padding: 12) {
                        HStack {
                            Text("×\(copy.quantity) · \(copy.language) · \(copy.gradedLabel ?? copy.condition)")
                                .font(.subheadline).foregroundStyle(Obsidian.textPrimary)
                            Spacer()
                            Button("Vendue") {
                                let soldCents = d.conditionPrices.first(where: { $0.condition == copy.condition })?.priceCents
                                    ?? nmPrice ?? 0
                                if let sold = try? store.engine.markEntrySoldWithFees(
                                    entryId: copy.entryId,
                                    soldPriceCents: soldCents,
                                    feesCents: 0,
                                    currency: "EUR"
                                ) {
                                    addError = nil
                                    feedback = tr("Vendue · Profit net : \(formatEuro(sold.realizedProfitCents))")
                                    reloadDetail()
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
    }

    // MARK: - En-tête

    private func header(_ d: FfiCardDetail) -> some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 3) {
                Text(d.card.name)
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(2)
                let meta = ["#\(d.card.number)", d.card.setId.hasPrefix("pkmn-jp-") ? "JP" : nil, d.card.illustrator]
                    .compactMap { $0 }
                    .joined(separator: " · ")
                Text(meta)
                    .font(.caption)
                    .foregroundStyle(Obsidian.textMuted)
                    .lineLimit(1)
            }
            Spacer()
            Button {
                _ = try? store.engine.toggleWishlist(
                    cardId: currentId,
                    language: selectedLang,
                    targetPriceCents: (d.card.marketPriceEurCents ?? 0) > 0 ? d.card.marketPriceEurCents : nil
                )
                reloadDetail()
                store.refreshPortfolio()
            } label: {
                Image(systemName: d.inWishlist ? "heart.fill" : "heart")
                    .foregroundStyle(d.inWishlist ? Obsidian.danger : Obsidian.textSecondary)
                    .padding(10)
                    .background(d.inWishlist ? Obsidian.dangerTint : Obsidian.surfaceElevated)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
            }
            .accessibilityLabel(d.inWishlist ? "Retirer de la wishlist" : "Ajouter à la wishlist")
        }
    }

    /// « Voir la version japonaise » : même illustration, autre impression.
    private func otherVersionRow(_ other: FfiCard) -> some View {
        let japanese = other.setId.hasPrefix("pkmn-jp-")
        let setCode = japanese ? String(other.setId.dropFirst("pkmn-jp-".count)) : String(other.setId.dropFirst("pkmn-".count)).uppercased()
        let setName = store.sets.first(where: { $0.id == other.setId })?.name ?? setCode
        let sub = [setName, "#\(other.number)", other.marketPriceEurCents.map { formatEuro($0) }]
            .compactMap { $0 }
            .joined(separator: " · ")
        return Button {
            load(other.id)
        } label: {
            HStack(spacing: 12) {
                CardThumb(url: other.imageUrl, width: 34)
                VStack(alignment: .leading, spacing: 2) {
                    Text(japanese ? "Voir la version japonaise" : "Voir la version française")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Obsidian.textPrimary)
                    Text(sub).font(.caption).foregroundStyle(Obsidian.textMuted).lineLimit(1)
                }
                Spacer()
                Image(systemName: "chevron.right").foregroundStyle(Obsidian.textMuted)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(Obsidian.surfaceElevated)
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(Obsidian.border, lineWidth: 1))
            .clipShape(RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
    }

    // MARK: - Cote

    private func priceBlock(_ d: FfiCardDetail, nmPrice: Int64?) -> some View {
        let provenance = Self.priceProvenance(source: d.priceSource, recordedAtIso: d.priceRecordedAtIso, noPriceReason: d.noPriceReason)
        let estimated = d.priceSource == "cardmarket_estimate"
        var sources: [(String, String)] = []
        if let t = d.trendEurCents { sources.append((estimated ? tr("Cardmarket · estimation") : tr("Cardmarket · tendance"), formatEuro(t))) }
        if let f = d.floorEurCents { sources.append((tr("Cardmarket · prix le plus bas"), formatEuro(f))) }
        if let u = d.usdMarketCents { sources.append((tr("TCGplayer · marché US"), formatMoney(u, currency: "USD"))) }

        return HairlineCard {
            VStack(alignment: .leading, spacing: 2) {
                SectionLabel(text: "Cote marché (NM)")
                // Sans cote, un tiret plutôt qu'un « 0,00 € » vert trompeur.
                Text(nmPrice.map { formatEuro($0) } ?? "—")
                    .font(.system(size: 28, weight: .bold, design: .rounded))
                    .monospacedDigit()
                    .foregroundStyle(nmPrice == nil ? Obsidian.textMuted : Obsidian.gain)
                Text(provenance.text)
                    .font(.caption)
                    .foregroundStyle(provenance.stale ? Obsidian.danger : Obsidian.textMuted)
                if estimated {
                    Text("La tendance du jour est faussée par une vente atypique : cette cote est la médiane des autres prix connus.")
                        .font(.caption2)
                        .foregroundStyle(Obsidian.textMuted)
                }
            }
            // Courbe de la cote, ventes du jour et prix le plus bas (historique publié chaque jour).
            MarketPriceChartView(itemKind: "card", catalogId: d.card.id)
            if !sources.isEmpty {
                Divider().overlay(Obsidian.borderSubtle)
                ForEach(sources, id: \.0) { row in
                    HStack {
                        Text(row.0).font(.caption).foregroundStyle(Obsidian.textSecondary)
                        Spacer()
                        Text(row.1).font(.subheadline.weight(.semibold)).monospacedDigit().foregroundStyle(Obsidian.textPrimary)
                    }
                }
            }
            Button("Signaler une erreur de prix") {
                if let url = priceIssueURL(d, shownCents: nmPrice) { openURL(url) }
            }
            .font(.caption.weight(.medium))
            .foregroundStyle(Obsidian.textSecondary)
        }
    }

    /// Alerte en un geste, préremplie un peu sous la cote.
    private func quickAlertCard(_ d: FfiCardDetail, threshold: Int64) -> some View {
        HairlineCard {
            Text("M'alerter si le prix passe sous")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Obsidian.textPrimary)
            HStack(spacing: 8) {
                stepperButton("minus", label: "Baisser le seuil") {
                    let step = alertStepCents(threshold)
                    alertThresholdCents = max(threshold - alertStepCents(threshold - 1), step)
                }
                Text(formatEuro(threshold))
                    .font(.headline)
                    .monospacedDigit()
                    .foregroundStyle(Obsidian.textPrimary)
                    .frame(maxWidth: .infinity)
                stepperButton("plus", label: "Monter le seuil") {
                    alertThresholdCents = threshold + alertStepCents(threshold)
                }
                Button("Créer") { createQuickAlert(d, cents: threshold) }
                    .buttonStyle(PrimaryButtonStyle())
            }
            ForEach(cardAlerts, id: \.alertId) { alert in
                HStack {
                    Text(alert.direction == "below" ? "Alerte active : sous \(formatEuro(alert.thresholdCents))" : "Alerte active : au-dessus de \(formatEuro(alert.thresholdCents))")
                        .font(.caption)
                        .foregroundStyle(Obsidian.textSecondary)
                    Spacer()
                    Button {
                        _ = try? store.engine.deletePriceAlert(alertId: alert.alertId)
                        cardAlerts.removeAll { $0.alertId == alert.alertId }
                        store.refreshPortfolio()
                    } label: {
                        Image(systemName: "xmark").font(.caption).foregroundStyle(Obsidian.textMuted)
                    }
                    .accessibilityLabel("Supprimer l'alerte")
                }
            }
        }
    }

    private func stepperButton(_ symbol: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(Obsidian.textPrimary)
                .frame(width: 34, height: 34)
                .background(Obsidian.surfaceElevated)
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
                .clipShape(RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    /// Liens directs vers les marchés : Cardmarket et TCGplayer (moteur), eBay et Vinted (recherche).
    private func marketLinks(_ d: FfiCardDetail) -> some View {
        let query = "\(d.card.name) \(d.card.number.split(separator: "/").first.map(String.init) ?? d.card.number)"
        let encoded = query.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? ""
        return VStack(spacing: 8) {
            // Fiche Cardmarket exacte quand l'identifiant du produit est connu, sinon une recherche.
            MarketLinkButtons(itemKind: "card", catalogId: d.card.id)
            HStack(spacing: 6) {
                linkChip("eBay", color: Obsidian.textSecondary) {
                    open("https://www.ebay.fr/sch/i.html?_nkw=\(encoded)")
                }
                linkChip(tr("eBay vendus"), color: Obsidian.textSecondary) {
                    open("https://www.ebay.fr/sch/i.html?_nkw=\(encoded)&LH_Sold=1&LH_Complete=1")
                }
                linkChip("Vinted", color: Obsidian.sky) {
                    open("https://www.vinted.fr/catalog?search_text=\(encoded)")
                }
            }
        }
    }

    private func linkChip(_ title: String, color: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 4) {
                Text(title)
                Image(systemName: "arrow.up.right").font(.system(size: 10, weight: .semibold))
            }
            .font(.caption.weight(.semibold))
            .foregroundStyle(color)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
            .background(Obsidian.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 9))
        }
        .buttonStyle(.plain)
    }

    // MARK: - Ajout

    private func addSection(_ d: FfiCardDetail) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionLabel(text: "Ajouter à ma collection")
            Picker("Langue", selection: $selectedLang) {
                Text("FR").tag("FR")
                Text("EN").tag("EN")
                Text("JP").tag("JP")
            }
            .pickerStyle(.segmented)

            HStack(spacing: 10) {
                TextField("Prix d'achat (€)", text: $purchaseText)
                    .keyboardType(.decimalPad)
                    .padding(10)
                    .background(Obsidian.surface)
                    .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
                    .foregroundStyle(Obsidian.textPrimary)

                Button("Ajouter \(selectedCondition)") { addCopy() }
                    .buttonStyle(PrimaryButtonStyle())
            }
            if let err = addError {
                Text(err).font(.caption).foregroundStyle(Obsidian.danger)
            }
        }
    }

    private func addCopy() {
        let cents = Double(purchaseText.replacingOccurrences(of: ",", with: ".")).map { Int64(($0 * 100).rounded()) }
        let req = FfiAddCardRequest(
            catalogId: currentId,
            binderId: nil,
            language: selectedLang,
            finish: selectedFinish,
            condition: selectedCondition,
            gradedCompany: nil,
            gradedScore: nil,
            gradedCert: nil,
            quantity: 1,
            purchasePriceCents: cents,
            purchaseCurrency: "EUR",
            notes: nil
        )
        do {
            _ = try store.engine.addCardToCollection(input: req)
            addError = nil
            feedback = tr("Ajoutée (\(selectedLang) · \(selectedCondition))")
        } catch {
            feedback = nil
            addError = tr("Ajout impossible : \(PriceDexStore.describe(error))")
        }
        reloadDetail()
        store.refreshPortfolio()
    }

    private func createQuickAlert(_ d: FfiCardDetail, cents: Int64) {
        do {
            _ = try store.engine.createPriceAlert(
                catalogId: currentId,
                language: "FR",
                direction: "below",
                thresholdCents: cents,
                currency: "EUR"
            )
            cardAlerts = activeAlerts(for: currentId)
            feedback = tr("Alerte active : \(d.card.name) sous \(formatEuro(cents))")
            store.refreshPortfolio()
            Task {
                await PriceAlertNotifier.requestPermission()
                await PriceAlertNotifier.notifyNewAlerts(engine: store.engine)
            }
        } catch {
            feedback = nil
            addError = tr("Alerte non créée : \(PriceDexStore.describe(error))")
        }
    }

    // MARK: - Chargement

    /// Charge une carte (celle demandée ou sa version dans l'autre langue).
    private func load(_ id: String) {
        guard let loaded = try? store.engine.getCardDetail(cardId: id) else { return }
        currentId = id
        detail = loaded
        versions = (try? store.engine.listCardVersions(cardId: id)) ?? []
        cardAlerts = activeAlerts(for: id)
        selectedLang = defaultAddLanguage(forCardId: loaded.card.setId)
        selectedFinish = loaded.defaultFinish
        selectedCondition = "NM"
        purchaseText = loaded.card.marketPriceEurCents.map { String(format: "%.2f", Double($0) / 100.0) } ?? ""
        alertThresholdCents = loaded.card.marketPriceEurCents.flatMap { $0 > 0 ? suggestedAlertThreshold($0) : nil }
        feedback = nil
        addError = nil
    }

    private func reloadDetail() {
        if let loaded = try? store.engine.getCardDetail(cardId: currentId) { detail = loaded }
    }

    private func activeAlerts(for id: String) -> [FfiPriceAlert] {
        ((try? store.engine.listPriceAlerts()) ?? []).filter { $0.catalogId == id && !$0.triggered }
    }

    private func open(_ string: String) {
        if let url = URL(string: string) { openURL(url) }
    }

    /// Ticket GitHub prérempli pour signaler une cote erronée.
    private func priceIssueURL(_ d: FfiCardDetail, shownCents: Int64?) -> URL? {
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?"
        let title = "Prix erroné : \(d.card.name) #\(d.card.number)"
        let body = """
        Carte : \(d.card.name)
        Identifiant : \(d.card.id)
        Prix affiché : \(shownCents.map { formatEuro($0) } ?? "—")
        Source : \(d.priceSource ?? "-")
        Relevé : \(d.priceRecordedAtIso ?? "-")
        Application : iOS \(version)

        Ce qui ne va pas (prix attendu, lien vers une vente récente…) :

        """
        var components = URLComponents(string: "https://github.com/opendocforge/pricedex/issues/new")
        components?.queryItems = [URLQueryItem(name: "title", value: title), URLQueryItem(name: "body", value: body)]
        return components?.url
    }

    /// « Cardmarket · tendance · relevé le 12/12/2026 » ; signale un prix de plus de 7 jours.
    static func priceProvenance(source: String?, recordedAtIso: String?, noPriceReason: String? = nil) -> (text: String, stale: Bool) {
        let label: String
        switch source {
        case "cardmarket_trend": label = tr("Cardmarket · tendance")
        case "cardmarket_estimate": label = tr("Cardmarket · estimation")
        case "cardmarket_floor_nm": label = tr("Cardmarket · prix le plus bas")
        case "ebay_sold_avg": label = tr("eBay · ventes conclues")
        case "tcgplayer_market": label = "TCGplayer · market"
        case "mercari_jp": label = "Mercari JP"
        case .none:
            switch noPriceReason {
            case "japanese": return (tr("Cote non disponible pour les cartes japonaises"), false)
            case "pocket": return (tr("Carte du jeu mobile Pocket : elle ne se vend pas, donc pas de cote"), false)
            default: return (tr("Aucune cote relevée pour cette carte"), false)
            }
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
            return (tr("\(label) · relevé le \(formatter.string(from: date)) (il y a \(ageDays) j)"), true)
        }
        return (tr("\(label) · relevé le \(formatter.string(from: date))"), false)
    }
}

/// Carte en grand : son reflet holo suit l'inclinaison du téléphone. Aucun geste sur l'image, sinon
/// le doigt posé dessus empêcherait la fiche de défiler. Vue à part : elle seule se redessine.
private struct HoloCard: View {
    let url: String?
    let name: String
    let gilded: Bool
    @StateObject private var tilt = DeviceTilt()

    var body: some View {
        CardThumb(url: url, width: 190)
            .overlay(
                LinearGradient(
                    colors: [.clear, Color(hex: 0xD4AF6A).opacity(0.28), Color(hex: 0x10B981).opacity(0.28), .clear],
                    startPoint: UnitPoint(x: 0.2 + tilt.x * 0.4, y: 0.2 + tilt.y * 0.4),
                    endPoint: UnitPoint(x: 0.8 + tilt.x * 0.4, y: 0.8 + tilt.y * 0.4)
                )
                .blendMode(.screen)
                .clipShape(RoundedRectangle(cornerRadius: 6))
            )
            .overlay {
                if gilded {
                    RoundedRectangle(cornerRadius: 7)
                        .stroke(LinearGradient(colors: goldGradientColors, startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 3)
                        .padding(-2)
                }
            }
            .rotation3DEffect(.degrees(Double(tilt.x * 14)), axis: (x: 0, y: 1, z: 0))
            .rotation3DEffect(.degrees(Double(-tilt.y * 10)), axis: (x: 1, y: 0, z: 0))
            .accessibilityLabel(Text(verbatim: name))
            .onAppear { tilt.start() }
            .onDisappear { tilt.stop() }
    }
}
