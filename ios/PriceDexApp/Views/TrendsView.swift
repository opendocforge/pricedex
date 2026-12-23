import SwiftUI

/// Familles de l'onglet Tendances (mêmes codes que `trends.json`).
private let trendFamilies: [(code: String, label: String)] = [
    ("cards", "Cartes"),
    ("etb", "ETB"),
    ("displays", "Displays"),
    ("sealed", "Autres scellés"),
]

/// Onglet « Tendances » : les plus fortes hausses et baisses de prix des 7 ou 30 derniers jours,
/// par famille (cartes, ETB, displays, autres scellés). Le fichier `trends.json` est calculé
/// chaque jour par le flux de prix à partir de l'historique des cotes Cardmarket.
struct TrendsView: View {
    @EnvironmentObject var store: PriceDexStore

    @State private var groups: [FfiTrendGroup]?
    @State private var loading = true
    @State private var wantedFamily = "cards"
    @State private var wantedWindow = 7
    @State private var wantRisers = true
    @State private var selectedCard: CardRef?
    @State private var selectedSealed: SealedRef?

    var body: some View {
        let choices = Dictionary(uniqueKeysWithValues: trendFamilies.map { ($0.code, TrendChoices(groups ?? [], family: $0.code)) })
        let families = trendFamilies.filter { choices[$0.code]?.windows.isEmpty == false }
        // Le choix de l'utilisateur est gardé, mais jamais au prix d'un écran vide.
        let family = families.contains { $0.code == wantedFamily } ? wantedFamily : (families.first?.code ?? "")
        let current = choices[family]
        let windows = current?.windows ?? []
        let windowDays = windows.contains(wantedWindow) ? wantedWindow : (windows.first ?? 7)
        let risers = current?.risers(windowDays) ?? []
        let fallers = current?.fallers(windowDays) ?? []
        let showRisers = risers.isEmpty || fallers.isEmpty ? !risers.isEmpty : wantRisers
        let items = showRisers ? risers : fallers

        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Les plus fortes variations de prix, mises à jour chaque jour.")
                        .font(.app(.caption))
                        .foregroundStyle(Obsidian.textMuted)

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(families, id: \.code) { f in
                                FilterChip(label: f.label, active: family == f.code, filled: true) { wantedFamily = f.code }
                            }
                        }
                    }

                    if !items.isEmpty {
                        HStack(spacing: 8) {
                            Picker("Sens", selection: Binding(get: { showRisers }, set: { wantRisers = $0 })) {
                                if !risers.isEmpty { Text("Hausses").tag(true) }
                                if !fallers.isEmpty { Text("Baisses").tag(false) }
                            }
                            .pickerStyle(.segmented)
                            Picker("Période", selection: Binding(get: { windowDays }, set: { wantedWindow = $0 })) {
                                if windows.contains(7) { Text("7 j").tag(7) }
                                if windows.contains(30) { Text("30 j").tag(30) }
                            }
                            .pickerStyle(.segmented)
                            .frame(maxWidth: windows.count > 1 ? 130 : 70)
                        }
                    }

                    if groups == nil && loading {
                        ProgressView("Chargement des tendances…")
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 40)
                    } else if groups == nil {
                        emptyState("Tendances indisponibles hors ligne. Elles sont publiées chaque jour avec les prix.", retry: true)
                    } else if items.isEmpty {
                        emptyState("Pas encore assez d'historique pour cette famille : les tendances s'étoffent chaque jour.", retry: false)
                    } else {
                        LazyVStack(spacing: 8) {
                            ForEach(items, id: \.catalogId) { item in
                                Button {
                                    if item.itemKind == "sealed" {
                                        selectedSealed = SealedRef(id: item.catalogId)
                                    } else {
                                        selectedCard = CardRef(id: item.catalogId)
                                    }
                                } label: {
                                    TrendRow(item: item)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        Text("Variations de la cote Cardmarket, en euros. Information, pas un conseil en investissement : les variations passées ne présagent pas des prix futurs.")
                            .font(.app(.caption2))
                            .foregroundStyle(Obsidian.textMuted)
                            .padding(.top, 4)
                    }
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .navigationTitle("Tendances")
            .refreshable { await load(force: true) }
            .task { if groups == nil { await load(force: false) } }
            .sheet(item: $selectedCard) { ref in
                CardDetailSheetView(cardId: ref.id).environmentObject(store)
            }
            .sheet(item: $selectedSealed) { ref in
                SealedDetailSheetView(sealedId: ref.id).environmentObject(store)
            }
        }
    }

    private func emptyState(_ message: String, retry: Bool) -> some View {
        VStack(spacing: 12) {
            uiText(message)
                .font(.app(.subheadline))
                .foregroundStyle(Obsidian.textSecondary)
                .multilineTextAlignment(.center)
            if retry {
                Button("Réessayer") { Task { await load(force: true) } }
                    .buttonStyle(GhostButtonStyle())
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 40)
    }

    @MainActor
    private func load(force: Bool) async {
        loading = true
        defer { loading = false }
        guard let json = await PriceFeedClient.shared.fetch("trends.json", maxAge: force ? 0 : 30 * 60) else { return }
        let ref = EngineRef(engine: store.engine)
        if let parsed = await runInBackground({ try? ref.engine.parseTrends(json: json) }) {
            groups = parsed
        }
    }
}

/// Listes à proposer pour une famille : ni les listes vides, ni un 30 jours identique au 7 jours
/// (même règle que sur Android).
struct TrendChoices {
    let windows: [Int]
    private let byWindow: [Int: FfiTrendGroup]

    init(_ groups: [FfiTrendGroup], family: String) {
        let mine = Dictionary(groups.filter { $0.family == family }.map { (Int($0.windowDays), $0) },
                              uniquingKeysWith: { first, _ in first })
        func ids(_ g: FfiTrendGroup) -> [[String]] { [g.risers.map(\.catalogId), g.fallers.map(\.catalogId)] }
        func filled(_ days: Int) -> FfiTrendGroup? {
            mine[days].flatMap { $0.risers.isEmpty && $0.fallers.isEmpty ? nil : $0 }
        }
        let week = filled(7)
        let month = filled(30)
        var windows: [Int] = []
        if week != nil { windows.append(7) }
        if let month, week.map({ ids($0) != ids(month) }) ?? true { windows.append(30) }
        self.windows = windows
        self.byWindow = mine
    }

    func risers(_ window: Int) -> [FfiTrendItem] { byWindow[window]?.risers ?? [] }
    func fallers(_ window: Int) -> [FfiTrendItem] { byWindow[window]?.fallers ?? [] }
}

/// Ligne d'une tendance : visuel, nom, extension, cote de départ → cote actuelle, variation.
private struct TrendRow: View {
    let item: FfiTrendItem

    var body: some View {
        let up = item.deltaPercent >= 0
        let color = up ? Obsidian.gain : Obsidian.danger
        let sealed = item.itemKind == "sealed"
        let subtitle = sealed ? item.sealedCategory.map { sealedCategoryLabel($0) } ?? "" : item.subtitle

        HStack(spacing: 12) {
            if sealed {
                SealedThumb(sealedId: item.catalogId)
            } else {
                CardThumb(url: item.imageUrl)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(item.name)
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(2)
                if !subtitle.isEmpty {
                    Text(subtitle).font(.app(.caption2)).foregroundStyle(Obsidian.textMuted).lineLimit(1)
                }
                Text("\(formatEuro(item.fromCents)) → \(formatEuro(item.toCents))")
                    .font(.app(.caption2))
                    .monospacedDigit()
                    .foregroundStyle(Obsidian.textSecondary)
                if !item.fromHistory {
                    Text("Estimation : moyenne des ventes sur 7 j comparée à 30 j")
                        .font(.app(size: 10))
                        .foregroundStyle(Obsidian.textMuted)
                }
            }
            Spacer(minLength: 4)
            VStack(alignment: .trailing, spacing: 4) {
                Text(formatEuro(item.toCents))
                    .font(.app(.subheadline, .bold))
                    .monospacedDigit()
                    .foregroundStyle(Obsidian.textPrimary)
                HStack(spacing: 3) {
                    Image(systemName: up ? "arrow.up.right" : "arrow.down.right").font(.system(size: 10, weight: .bold))
                    Text(verbatim: "\(up ? "+" : "−")\(String(format: "%.1f %%", locale: AppLanguage.locale, Double(abs(item.deltaPercent))))")
                        .font(.app(.caption2, .bold))
                        .monospacedDigit()
                }
                .foregroundStyle(color)
                .padding(.horizontal, 6)
                .padding(.vertical, 2)
                .background(up ? Obsidian.gainTint : Obsidian.dangerTint)
                .clipShape(RoundedRectangle(cornerRadius: 6))
            }
        }
        .padding(10)
        .background(Obsidian.surface)
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(Obsidian.border, lineWidth: 1))
        .clipShape(RoundedRectangle(cornerRadius: 14))
        .contentShape(RoundedRectangle(cornerRadius: 14))
        .accessibilityElement(children: .combine)
    }
}

/// Visuel d'un produit scellé (image TCGplayer quand on la connaît).
struct SealedThumb: View {
    let sealedId: String
    var size: CGFloat = 52

    var body: some View {
        ZStack {
            Obsidian.surfaceElevated
            if let s = sealedImageUrl(sealedId), let u = URL(string: s) {
                AsyncImage(url: u) { phase in
                    if case .success(let img) = phase {
                        img.resizable().scaledToFit()
                    } else {
                        Image(systemName: "shippingbox").foregroundStyle(Obsidian.textMuted)
                    }
                }
            } else {
                Image(systemName: "shippingbox").foregroundStyle(Obsidian.textMuted)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .accessibilityHidden(true)
    }
}

/// Produit scellé à montrer dans une feuille.
struct SealedRef: Identifiable, Hashable {
    let id: String
}

/// Fiche d'un produit scellé : visuel, cote, courbe de prix, liens et ajout à la collection.
struct SealedDetailSheetView: View {
    @EnvironmentObject var store: PriceDexStore
    @Environment(\.dismiss) private var dismiss
    let sealedId: String

    @State private var product: FfiSealedProduct?
    @State private var feedback: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                if let p = product {
                    VStack(alignment: .leading, spacing: 16) {
                        HStack(alignment: .top, spacing: 14) {
                            SealedThumb(sealedId: p.id, size: 96)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(p.name)
                                    .font(.app(.headline))
                                    .foregroundStyle(Obsidian.textPrimary)
                                Text("\(languageFlag(p.language)) \(sealedCategoryLabel(p.category))")
                                    .font(.app(.caption))
                                    .foregroundStyle(Obsidian.textMuted)
                                if let price = p.marketPriceEurCents {
                                    Text(p.marketPriceIsEstimate ? "≈ \(formatEuro(price))" : formatEuro(price))
                                        .font(.app(size: 24, .bold))
                                        .monospacedDigit()
                                        .foregroundStyle(p.marketPriceIsEstimate ? Obsidian.textSecondary : Obsidian.gain)
                                    ConfidenceLine(confidence: p.priceConfidence)
                                }
                            }
                        }
                        if let fb = feedback {
                            Text(fb).font(.app(.caption, .semibold)).foregroundStyle(Obsidian.gain)
                        }
                        HairlineCard {
                            SectionLabel(text: "Évolution du prix")
                            MarketPriceChartView(itemKind: "sealed", catalogId: p.id)
                        }
                        MarketLinkButtons(itemKind: "sealed", catalogId: p.id)
                        if let price = p.marketPriceEurCents, price > 0 {
                            PriceReportLink(price: ReportedPrice(
                                itemKind: "sealed",
                                catalogId: p.id,
                                name: p.name,
                                shownCents: price,
                                source: nil,
                                recordedAtIso: nil
                            ))
                        }
                        Button {
                            add(p)
                        } label: {
                            Label("Ajouter à ma collection", systemImage: "plus").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(GhostButtonStyle())
                    }
                    .padding(16)
                } else {
                    Text("Produit introuvable dans le catalogue.")
                        .font(.app(.subheadline))
                        .foregroundStyle(Obsidian.textSecondary)
                        .padding(.vertical, 40)
                }
            }
            .background(Obsidian.background)
            .navigationTitle("Produit scellé")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Fermer") { dismiss() }
                }
            }
            .onAppear {
                if store.sealedIndex.isEmpty { store.refreshPortfolio() }
                product = store.sealedIndex[sealedId]
            }
        }
    }

    private func add(_ p: FfiSealedProduct) {
        let req = FfiAddSealedRequest(
            catalogId: p.id,
            language: p.language,
            quantity: 1,
            purchasePriceCents: p.marketPriceEurCents,
            purchaseCurrency: "EUR",
            notes: nil
        )
        do {
            _ = try store.engine.addSealedToCollection(input: req)
            feedback = tr("✓ \(p.name) ajouté à ta collection")
            store.refreshPortfolio()
        } catch {
            store.addCardError = tr("\(p.name) n'a pas été ajouté à la collection : \(PriceDexStore.describe(error))")
        }
    }
}
