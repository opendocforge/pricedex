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
    @State private var chart: FfiPriceChart?
    @State private var place: (page: Int, pocket: Int)?
    @State private var binders: [FfiBinder] = []
    @State private var showAdd = false
    @State private var showFullscreen = false
    @State private var copyToSell: CopyRef?
    /// Langue touchée dans la fiche ; `nil` tant que l'app choisit.
    @State private var chosenLanguage: String?
    /// Dernière action faite ou refusée, affichée quelques secondes au-dessus de la barre du bas.
    @State private var feedback: String?

    private struct CopyRef: Identifiable {
        let copy: FfiOwnedCopy
        var id: String { copy.entryId }
    }

    private struct LoadKey: Equatable {
        let subject: String?
        let cardId: String
        let style: AppStyle
    }

    /// Langue dans laquelle la carte est montrée.
    private var shownLanguage: String? { chosenLanguage ?? detail?.shownLanguage }

    /// La fiche, avec le nom et l'image de la carte dans la langue montrée.
    private var shown: FfiCardDetail? {
        guard var shown = detail else { return nil }
        if let printed = shown.printed.first(where: { $0.language == shownLanguage }) {
            shown.card.name = printed.name
            shown.card.imageUrl = printed.imageUrl
        }
        return shown
    }

    init(cardId: String) {
        self.cardId = cardId
        self._currentId = State(initialValue: cardId)
    }

    var body: some View {
        let style = Appearance.shared.style
        NavigationStack {
            ScrollView {
                if let d = shown { content(d, style: style) }
            }
            .background(Obsidian.background)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if let d = detail { bottomBar(d) }
            }
            .navigationTitle("Fiche carte")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Fermer") { dismiss() }
                }
                if let d = detail {
                    ToolbarItem(placement: .topBarTrailing) { wishButton(d) }
                }
            }
            .onAppear { if detail == nil { load(currentId) } }
        }
        .sheet(isPresented: $showAdd) {
            if let d = detail { AddCopySheet(detail: d, binders: binders, language: chosenLanguage, onAdd: add) }
        }
        .sheet(item: $copyToSell) { ref in
            // La valeur de cet exemplaire (état ou note), à défaut la cote de la carte.
            let each = ref.copy.valueCents.map { $0 / max(Int64(ref.copy.quantity), 1) }
            SoldCopySheet(suggestedCents: each ?? detail?.card.marketPriceEurCents ?? 0) { sold, fees in
                sell(ref.copy, soldCents: sold, feesCents: fees)
            }
        }
        .fullScreenCover(isPresented: $showFullscreen) {
            if let d = shown { FullscreenCard(card: d.card) }
        }
        // Vitrine : la fiche, et l'app derrière elle, prennent la couleur de la carte.
        .task(id: LoadKey(subject: shown?.card.imageUrl, cardId: currentId, style: style)) {
            guard style == .vitrine, let tone = await CardTones.shared.load(shown?.card.imageUrl), !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.35)) { Appearance.shared.showOpenCardTone(tone) }
        }
        // Classeur : la page et la case de la carte dans son extension.
        .task(id: LoadKey(subject: detail?.card.setId, cardId: currentId, style: style)) {
            guard style == .classeur, let setId = detail?.card.setId else { return }
            let ref = EngineRef(engine: store.engine)
            let slots = await runInBackground { (try? ref.engine.getBinderGrid(setId: setId)) ?? [] }
            if !Task.isCancelled { place = BinderPages(slots: slots).locate(currentId) }
        }
        .task(id: feedback) {
            guard feedback != nil, (try? await Task.sleep(for: .seconds(5))) != nil else { return }
            feedback = nil
        }
        .onDisappear { Appearance.shared.showOpenCardTone(nil) }
    }

    private func page(_ d: FfiCardDetail) -> CardPage {
        let set = store.sets.first { $0.id == d.card.setId }
        return CardPage(
            detail: d,
            setName: set?.name,
            recent: recentChange(chart),
            range: priceRange(chart, priceCents: d.card.marketPriceEurCents, floorCents: d.floorEurCents),
            place: place.map {
                BinderPlace(page: $0.page + 1, pocket: $0.pocket + 1, color: store.binders.first { $0.id == d.card.setId }?.color)
            }
        )
    }

    @ViewBuilder
    private func content(_ d: FfiCardDetail, style: AppStyle) -> some View {
        let page = page(d)
        let zoom = { showFullscreen = true }
        let languages = PrintedLanguages(printed: d.printed, shown: shownLanguage) { chosenLanguage = $0 }
        VStack(spacing: 0) {
            switch style {
            case .bourse: BourseHero(page: page, languages: languages, onZoom: zoom)
            case .vitrine: VitrineHero(page: page, languages: languages, onZoom: zoom)
            case .classeur: ClasseurHero(page: page, languages: languages, onZoom: zoom)
            }
            VStack(alignment: .leading, spacing: 16) {
                if page.priceCents == nil {
                    Text(verbatim: Self.noPriceText(d))
                        .font(.app(.subheadline))
                        .foregroundStyle(Obsidian.textSecondary)
                }
                // Ce qui compte d'abord : la courbe pour la Bourse, l'exemplaire pour les deux autres.
                if style != .bourse { copies(d) }
                // Courbe de la cote, ventes du jour et prix le plus bas (historique publié chaque jour).
                MarketPriceChartView(
                    itemKind: "card", catalogId: d.card.id,
                    boughtCents: averagePurchaseCents(d.ownedCopies),
                    severalBought: d.ownedCopies.reduce(0) { $0 + Int($1.quantity) } > 1,
                    onChart: { chart = $0 }
                )
                if style == .bourse { copies(d) }
                priceSources(d)
                // Même illustration dans les autres langues : une ligne chacune, la plus ressemblante.
                if !versions.isEmpty {
                    VStack(spacing: 8) {
                        ForEach(oneByLanguage(versions), id: \.id) { otherVersionRow($0) }
                    }
                }
                if let threshold = alertThresholdCents { quickAlertCard(d, threshold: threshold) }
                marketLinks(d)
                priceTables(d)
            }
            .padding(.horizontal, 20)
            .padding(.top, 16)
            .padding(.bottom, 20)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(style == .classeur ? Obsidian.surface : .clear)
        }
    }

    @ViewBuilder
    private func copies(_ d: FfiCardDetail) -> some View {
        if !d.ownedCopies.isEmpty {
            OwnedCopies(copies: d.ownedCopies, onSold: { copyToSell = CopyRef(copy: $0) }, onRemove: remove)
        }
    }

    /// Toujours visible, quelle que soit la position dans la fiche.
    private func bottomBar(_ d: FfiCardDetail) -> some View {
        VStack(spacing: 0) {
            if let feedback {
                Text(verbatim: feedback)
                    .font(.app(.subheadline, .medium))
                    .foregroundStyle(Obsidian.textPrimary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 10)
                    .background(Obsidian.surfaceElevated)
            }
            CardActionBar(copies: d.ownedCopies, onAdd: { showAdd = true }, onSold: { copyToSell = CopyRef(copy: $0) })
        }
        .onChange(of: feedback) { _, message in
            if let message { UIAccessibility.post(notification: .announcement, argument: message) }
        }
    }

    private func wishButton(_ d: FfiCardDetail) -> some View {
        Button {
            let price = (d.card.marketPriceEurCents ?? 0) > 0 ? d.card.marketPriceEurCents : nil
            let language = chosenLanguage ?? defaultAddLanguage(forCardId: d.card.setId)
            _ = try? store.engine.toggleWishlist(cardId: currentId, language: language, targetPriceCents: price)
            reloadDetail()
            store.refreshPortfolio()
        } label: {
            Image(systemName: d.inWishlist ? "heart.fill" : "heart")
                .foregroundStyle(d.inWishlist ? Obsidian.danger : Obsidian.textPrimary)
        }
        .accessibilityLabel(d.inWishlist ? "Ne plus souhaiter la carte" : "Souhaiter la carte")
    }

    /// « Voir la version japonaise » : même illustration, autre impression.
    private func otherVersionRow(_ other: FfiCard) -> some View {
        let language = singleLanguage(other.setId)
        let setCode = other.setId.split(separator: "-", maxSplits: language == nil ? 1 : 2).last.map(String.init) ?? other.setId
        let setName = store.sets.first(where: { $0.id == other.setId })?.name ?? setCode
        let sub = [setName, other.number, other.marketPriceEurCents.map { formatEuro($0) }]
            .compactMap { $0 }
            .filter { !$0.isEmpty }
            .joined(separator: ", ")
        return Button {
            load(other.id)
        } label: {
            HStack(spacing: 12) {
                CardThumb(url: other.imageUrl, width: 34)
                VStack(alignment: .leading, spacing: 2) {
                    Text(Self.otherVersionTitle(language))
                        .font(.app(.subheadline, .semibold))
                        .foregroundStyle(Obsidian.textPrimary)
                    Text(sub).font(.app(.caption)).foregroundStyle(Obsidian.textMuted).lineLimit(1)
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

    private static func otherVersionTitle(_ language: String?) -> LocalizedStringKey {
        switch language {
        case "JP": "Voir la version japonaise"
        case "KR": "Voir la version coréenne"
        case "TW": "Voir la version en chinois traditionnel"
        case "ZH": "Voir la version en chinois simplifié"
        default: "Voir la version française"
        }
    }

    // MARK: - Cote

    /// D'où vient la cote : chaque source connue, sa date, et le lien pour signaler une erreur.
    @ViewBuilder
    private func priceSources(_ d: FfiCardDetail) -> some View {
        let estimated = d.priceSource == "cardmarket_estimate"
        let rows: [(label: String, value: String)] = [
            d.trendEurCents.map { (estimated ? tr("Cardmarket, estimation") : tr("Cardmarket, tendance"), formatEuro($0)) },
            d.floorEurCents.map { (tr("Cardmarket, le plus bas"), formatEuro($0)) },
            d.usdMarketCents.map { (tr("TCGplayer, États-Unis"), formatMoney($0, currency: "USD")) },
        ].compactMap { $0 }
        if !rows.isEmpty {
            let provenance = Self.priceProvenance(source: d.priceSource, recordedAtIso: d.priceRecordedAtIso, noPriceReason: d.noPriceReason)
            VStack(alignment: .leading, spacing: 0) {
                ForEach(rows, id: \.label) { row in
                    LedgerRow(label: row.label, value: row.value, last: row.label == rows.last?.label)
                }
                Text(verbatim: provenance.text)
                    .font(.app(.footnote))
                    .foregroundStyle(provenance.stale ? Obsidian.danger : Obsidian.textMuted)
                    .padding(.top, 4)
                if estimated {
                    Text("La tendance du jour est faussée par une vente atypique : cette cote est la médiane des autres prix connus.")
                        .font(.app(.footnote))
                        .foregroundStyle(Obsidian.textMuted)
                }
                Button {
                    if let url = priceIssueURL(d, shownCents: d.card.marketPriceEurCents) { openURL(url) }
                } label: {
                    Text("Signaler une erreur de prix")
                        .font(.app(.subheadline))
                        .underline()
                        .foregroundStyle(Obsidian.textSecondary)
                        .frame(minHeight: 44)
                }
                .buttonStyle(.plain)
            }
        }
    }

    /// Prix par état, par version et par note ; « ≈ » devant ce qui est calculé et non relevé.
    @ViewBuilder
    private func priceTables(_ d: FfiCardDetail) -> some View {
        if (d.card.marketPriceEurCents ?? 0) > 0, !d.conditionPrices.isEmpty {
            CollapsibleSection("Prix par état (estimation)", initiallyExpanded: false) {
                HStack(spacing: 6) {
                    ForEach(d.conditionPrices, id: \.condition) { option in
                        PriceCell(label: option.condition, price: formatCompactEuro(option.priceCents), estimate: false, fills: true)
                            .accessibilityLabel(Text(verbatim: "\(conditionName(option.condition)), \(formatEuro(option.priceCents))"))
                    }
                }
            }
        }
        if d.variantPrices.count > 1 {
            CollapsibleSection("Prix par version", initiallyExpanded: false) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(d.variantPrices, id: \.finish) { version in
                            PriceCell(
                                label: version.usMarket ? tr("\(version.label), É.-U.") : version.label,
                                price: version.priceCents.map(formatEuro) ?? "—",
                                estimate: false
                            )
                        }
                    }
                }
                if d.variantPrices.contains(where: \.usMarket) {
                    Text("É.-U. : prix du marché américain (TCGplayer), converti en euros.")
                        .font(.app(.footnote))
                        .foregroundStyle(Obsidian.textMuted)
                }
            }
        }
        if !d.gradedEstimates.isEmpty {
            CollapsibleSection("Prix des cartes gradées", initiallyExpanded: false) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(d.gradedEstimates, id: \.label) { PriceCell(label: $0.label, price: formatEuro($0.estimatedEurCents), estimate: $0.isEstimate) }
                    }
                }
                if d.gradedEstimates.contains(where: \.isEstimate) {
                    Text("≈ estimation : prix brut × un coefficient selon la note. Les autres prix sont des ventes gradées relevées.")
                        .font(.app(.footnote))
                        .foregroundStyle(Obsidian.textMuted)
                }
            }
        }
    }

    /// Alerte en un geste, préremplie un peu sous la cote.
    private func quickAlertCard(_ d: FfiCardDetail, threshold: Int64) -> some View {
        HairlineCard {
            Text("M'alerter si le prix passe sous")
                .font(.app(.subheadline, .semibold))
                .foregroundStyle(Obsidian.textPrimary)
            HStack(spacing: 8) {
                stepperButton("minus", label: "Baisser le seuil") {
                    let step = alertStepCents(threshold)
                    alertThresholdCents = max(threshold - alertStepCents(threshold - 1), step)
                }
                Text(formatEuro(threshold))
                    .font(.app(.headline))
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
                        .font(.app(.caption))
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
                linkChip("Vinted", color: Obsidian.textSecondary) {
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
            .font(.app(.caption, .semibold))
            .foregroundStyle(color)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
            .background(Obsidian.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 9))
        }
        .buttonStyle(.plain)
    }

    // MARK: - Actions

    private func add(_ request: FfiAddCardRequest) {
        change(tr("Ajout impossible")) {
            _ = try store.engine.addCardToCollection(input: request)
            return tr("Ajoutée (\(request.language), \(request.condition))")
        }
    }

    private func sell(_ copy: FfiOwnedCopy, soldCents: Int64, feesCents: Int64) {
        change(tr("Vente non enregistrée")) {
            let sold = try store.engine.markEntrySoldWithFees(entryId: copy.entryId, soldPriceCents: soldCents, feesCents: feesCents, currency: "EUR")
            return tr("Vendue, profit net : \(formatEuro(sold.realizedProfitCents))")
        }
    }

    private func remove(_ copy: FfiOwnedCopy) {
        change(tr("Suppression impossible")) {
            _ = try store.engine.removeCollectionEntry(entryId: copy.entryId)
            return tr("Exemplaire retiré de la collection")
        }
    }

    /// Applique un changement de la collection, relit la carte, et dit ce qui s'est passé.
    private func change(_ failure: String, _ action: () throws -> String) {
        do {
            feedback = try action()
            reloadDetail()
            store.refreshPortfolio()
        } catch {
            feedback = "\(failure) : \(PriceDexStore.describe(error))"
        }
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
            feedback = tr("Alerte non créée : \(PriceDexStore.describe(error))")
        }
    }

    // MARK: - Chargement

    /// Charge une carte (celle demandée ou sa version dans l'autre langue).
    private func load(_ id: String) {
        guard let loaded = try? store.engine.getCardDetail(cardId: id) else { return }
        currentId = id
        chosenLanguage = nil
        detail = loaded
        versions = (try? store.engine.listCardVersions(cardId: id)) ?? []
        cardAlerts = activeAlerts(for: id)
        binders = (try? store.engine.listBinders()) ?? []
        chart = nil
        place = nil
        alertThresholdCents = loaded.card.marketPriceEurCents.flatMap { $0 > 0 ? suggestedAlertThreshold($0) : nil }
        feedback = nil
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
        let title = "Prix erroné : " + [d.card.name, numberTag(d.card.number)].compactMap { $0 }.joined(separator: " ")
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

    /// Pourquoi la carte n'a pas de cote, avec celle de la version japonaise comme repère quand elle existe.
    static func noPriceText(_ d: FfiCardDetail) -> String {
        let reason = priceProvenance(source: nil, recordedAtIso: nil, noPriceReason: d.noPriceReason).text
        guard let reference = d.japaneseReference?.marketPriceEurCents else { return reason }
        return reason + ". " + tr("La version japonaise vaut \(formatEuro(reference)) : c'est un repère, il ne compte pas dans ton total.")
    }

    /// « Cardmarket, tendance, relevé le 12/12/2026 » ; signale un prix de plus de 7 jours.
    static func priceProvenance(source: String?, recordedAtIso: String?, noPriceReason: String? = nil) -> (text: String, stale: Bool) {
        let label: String
        switch source {
        case "cardmarket_trend": label = tr("Cardmarket, tendance")
        case "cardmarket_estimate": label = tr("Cardmarket, estimation")
        case "cardmarket_floor_nm": label = tr("Cardmarket, le plus bas")
        case "ebay_sold_avg": label = tr("eBay, ventes conclues")
        case "tcgplayer_market": label = tr("TCGplayer, États-Unis")
        case "mercari_jp": label = "Mercari JP"
        case .none:
            switch noPriceReason {
            case "pocket": return (tr("Carte du jeu mobile Pocket : elle ne se vend pas, donc pas de cote"), false)
            case "language": return (tr("Pas encore de cote pour les cartes de cette langue"), false)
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
            return (tr("\(label), relevé le \(formatter.string(from: date)) (il y a \(ageDays) j)"), true)
        }
        return (tr("\(label), relevé le \(formatter.string(from: date))"), false)
    }
}

/// Un prix d'un tableau de la fiche.
private struct PriceCell: View {
    let label: String
    let price: String
    let estimate: Bool
    var fills = false

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(verbatim: label).font(.app(.caption)).foregroundStyle(Obsidian.textSecondary)
            Text(verbatim: estimate ? "≈ \(price)" : price)
                .font(.app(.footnote, .semibold)).monospacedDigit()
                .foregroundStyle(estimate ? Obsidian.textSecondary : Obsidian.textPrimary)
        }
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .padding(.horizontal, 9)
        .padding(.vertical, 8)
        .frame(maxWidth: fills ? .infinity : nil, alignment: .leading)
        .background(Obsidian.surfaceElevated, in: RoundedRectangle(cornerRadius: 10))
        .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
        .accessibilityElement(children: .combine)
    }
}
