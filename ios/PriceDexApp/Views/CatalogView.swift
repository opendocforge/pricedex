import SwiftUI

/// Recherche dans le catalogue (cartes et produits scellés, filtrés par jeu), affichée dans
/// l'onglet Collection sous les extensions trouvées.
struct CatalogView: View {
    @EnvironmentObject var store: PriceDexStore
    @State private var selected: CardRef?
    @State private var scope = 0 // 0 = cartes, 1 = scellés
    @State private var sealedProducts: [FfiSealedProduct] = []
    @State private var sealedBySeries = false
    @State private var sealedCategory: String?
    @State private var sealedGroups: [SealedGroup] = []
    @State private var groupingInProgress = false
    @State private var pendingSealed: FfiSealedProduct?
    @State private var selectedSealed: SealedRef?
    @State private var feedback: String?

    private let sealedCategories: [(code: String?, label: String)] = [
        (nil, "Tout"),
        ("booster_box", "Displays"),
        ("elite_trainer_box", "ETB"),
        ("booster_bundle", "Bundles"),
        ("collection_box", "Coffrets"),
        ("tin", "Pokébox / Tins"),
        ("blister", "Boosters / Decks"),
        ("case", "Cases"),
    ]

    private var filteredSealed: [FfiSealedProduct] {
        let terms = store.searchQuery.lowercased().split(whereSeparator: \.isWhitespace).map(String.init)
        let category = sealedBySeries ? nil : sealedCategory
        let game = store.selectedGame
        let base = sealedProducts.filter { p -> Bool in
            if let game, sealedGameCode(p.id) != game { return false }
            if let category, p.category != category { return false }
            if terms.isEmpty { return true }
            let hay = "\(p.name) \(p.nameEn) \(sealedCategoryLabel(p.category)) \(p.eanBarcode ?? "")".lowercased()
            return terms.allSatisfy { hay.contains($0) }
        }
        guard category == nil && terms.isEmpty else { return base }
        // Sans filtre : produits japonais et cases en fin de liste.
        func rank(_ p: FfiSealedProduct) -> Int {
            (singleLanguage(p.id) != nil ? 2 : 0) + (p.category == "case" ? 1 : 0)
        }
        return base.enumerated()
            .sorted { rank($0.element) != rank($1.element) ? rank($0.element) < rank($1.element) : $0.offset < $1.offset }
            .map(\.element)
    }

    private var groupingKey: String {
        "\(sealedBySeries)|\(store.searchQuery)|\(store.selectedGame ?? "")|\(sealedProducts.count)"
    }

    /// Résultats affichés dans l'onglet Collection quand la recherche n'est pas vide : la
    /// requête vient du champ de recherche de la Collection (`store.searchQuery`).
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Picker("Rechercher", selection: $scope) {
                Text("Cartes").tag(0)
                Text("Scellés").tag(1)
            }
            .pickerStyle(.segmented)

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(catalogFilters(store.sets), id: \.label) { game in
                        FilterChip(label: game.label, active: store.selectedGame == game.code, filled: true) {
                            store.setGame(game.code)
                        }
                    }
                }
            }

            if let fb = feedback {
                Text(fb).font(.app(.caption, .semibold)).foregroundStyle(Obsidian.gain)
            }

            if scope == 0 {
                cardList
            } else {
                sealedSection
            }
        }
        .sheet(item: $selected) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .sheet(item: $selectedSealed) { ref in
            SealedDetailSheetView(sealedId: ref.id).environmentObject(store)
        }
        .confirmationDialog(
            pendingSealed?.name ?? "",
            isPresented: Binding(get: { pendingSealed != nil }, set: { if !$0 { pendingSealed = nil } }),
            titleVisibility: .visible
        ) {
            ForEach(pendingSealed.map { copyLanguages($0.id, chosen: $0.language) } ?? [], id: \.self) { lang in
                Button("Ajouter en \(languageFlag(lang)) \(lang)") {
                    if let product = pendingSealed { addSealed(product, language: lang) }
                }
            }
            Button("Annuler", role: .cancel) {}
        }
        .onChange(of: scope) { _, newScope in
            if newScope == 1 && sealedProducts.isEmpty {
                sealedProducts = (try? store.engine.listSealedProducts()) ?? []
            }
        }
        .task(id: groupingKey) { await regroup() }
    }

    // MARK: - Cartes

    private var cardList: some View {
        LazyVStack(spacing: 8) {
            ForEach(store.cards, id: \.id) { card in
                HStack(spacing: 12) {
                    CardThumb(url: card.imageUrl)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(card.name)
                            .font(.app(.subheadline, .semibold))
                            .foregroundStyle(Obsidian.textPrimary)
                            .lineLimit(1)
                        Text(verbatim: [card.number, card.rarity].filter { !$0.isEmpty }.joined(separator: " · "))
                            .font(.app(.caption))
                            .foregroundStyle(Obsidian.textMuted)
                            .lineLimit(1)
                        if let price = card.marketPriceEurCents {
                            HStack(spacing: 6) {
                                // Drapeau de la langue dont la cote est affichée.
                                Text("\(priceFlag(card.id)) \(formatEuro(price))")
                                    .font(.app(.subheadline, .semibold)).monospacedDigit()
                                    .foregroundStyle(Obsidian.textPrimary)
                                ConfidenceMark(confidence: card.priceConfidence)
                                Text("Cardmarket")
                                    .font(.app(.caption2)).foregroundStyle(Obsidian.textMuted)
                            }
                        }
                    }
                    Spacer()
                    Button { store.addCard(card) } label: {
                        Image(systemName: "plus")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundStyle(Obsidian.onAccent)
                            .frame(width: 34, height: 34)
                            .background(Obsidian.accent)
                            .clipShape(Circle())
                    }
                    .accessibilityLabel("Ajout rapide")
                }
                .padding(10)
                .background(Obsidian.surface)
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(Obsidian.border, lineWidth: 1))
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .contentShape(RoundedRectangle(cornerRadius: 12))
                .onTapGesture { selected = CardRef(id: card.id) }
            }
        }
    }

    // MARK: - Scellés

    @ViewBuilder
    private var sealedSection: some View {
        let products = filteredSealed

        // Scellés rangés par type de produit ou par série (extension reconnue dans le nom).
        HStack(spacing: 6) {
            FilterChip(label: "Par type", active: !sealedBySeries, filled: true) { sealedBySeries = false }
            FilterChip(label: "Par série", active: sealedBySeries, filled: true) { sealedBySeries = true }
        }
        if !sealedBySeries {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(sealedCategories, id: \.label) { cat in
                        FilterChip(label: cat.label, active: sealedCategory == cat.code) { sealedCategory = cat.code }
                    }
                }
            }
        }

        Text(products.count > 1 ? "\(formatCount(products.count)) produits scellés" : "\(products.count) produit scellé")
            .font(.app(.caption))
            .foregroundStyle(Obsidian.textMuted)

        if products.isEmpty {
            Text("Essaie « ETB », « Display », « 151 », « Bundle » ou réinitialise les filtres.")
                .font(.app(.subheadline))
                .foregroundStyle(Obsidian.textSecondary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 24)
        } else if sealedBySeries {
            if groupingInProgress && sealedGroups.isEmpty {
                ProgressView().frame(maxWidth: .infinity).padding(.vertical, 24)
            }
            LazyVStack(alignment: .leading, spacing: 8) {
                ForEach(sealedGroups) { group in
                    HStack {
                        Text(group.title.uppercased())
                            .font(.app(size: 11, .semibold))
                            .tracking(1.1)
                            .foregroundStyle(Obsidian.accent)
                            .lineLimit(1)
                        Spacer()
                        Text([group.subtitle, "\(group.products.count)"].compactMap { $0 }.joined(separator: " · "))
                            .font(.app(.caption2))
                            .foregroundStyle(Obsidian.textMuted)
                    }
                    .padding(.top, 6)
                    ForEach(group.products, id: \.id) { product in
                        sealedRow(product)
                    }
                }
            }
        } else {
            LazyVStack(spacing: 8) {
                ForEach(products, id: \.id) { product in
                    sealedRow(product)
                }
            }
        }
    }

    private func sealedRow(_ product: FfiSealedProduct) -> some View {
        HStack(spacing: 12) {
            ZStack {
                Obsidian.surfaceElevated
                if let s = sealedImageUrl(product.id), let u = URL(string: s) {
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
            .frame(width: 48, height: 48)
            .clipShape(RoundedRectangle(cornerRadius: 8))

            VStack(alignment: .leading, spacing: 3) {
                Text(product.name)
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(2)
                Text("\(languageFlag(product.language)) \(sealedCategoryLabel(product.category))")
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textMuted)
                    .lineLimit(1)
                if let price = product.marketPriceEurCents {
                    HStack(spacing: 6) {
                        Text(product.marketPriceIsEstimate ? "≈ \(formatEuro(price))" : formatEuro(price))
                            .font(.app(.subheadline, .semibold)).monospacedDigit()
                            .foregroundStyle(product.marketPriceIsEstimate ? Obsidian.textSecondary : Obsidian.textPrimary)
                        ConfidenceMark(confidence: product.priceConfidence)
                    }
                }
            }
            Spacer()
            Button { pendingSealed = product } label: {
                Image(systemName: "plus")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(Obsidian.accent)
                    .frame(width: 34, height: 34)
                    .overlay(Circle().stroke(Obsidian.accent.opacity(0.6), lineWidth: 1))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Ajouter ce produit scellé")
        }
        .padding(10)
        .background(Obsidian.surface)
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(Obsidian.border, lineWidth: 1))
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .contentShape(RoundedRectangle(cornerRadius: 12))
        .onTapGesture { selectedSealed = SealedRef(id: product.id) }
    }

    /// Rangement par série, calculé hors du fil principal (plusieurs milliers de produits).
    private func regroup() async {
        guard sealedBySeries, !sealedProducts.isEmpty else { return }
        let products = filteredSealed
        let sets = store.sets
        groupingInProgress = true
        let groups = await runInBackground {
            groupSealedBySet(products, sets: sets, otherLabel: "Autres produits")
        }
        if !Task.isCancelled { sealedGroups = groups }
        groupingInProgress = false
    }

    private func addSealed(_ product: FfiSealedProduct, language: String) {
        let req = FfiAddSealedRequest(
            catalogId: product.id,
            language: language,
            quantity: 1,
            purchasePriceCents: product.marketPriceEurCents,
            purchaseCurrency: "EUR",
            notes: nil
        )
        do {
            _ = try store.engine.addSealedToCollection(input: req)
            feedback = tr("✓ \(product.name) ajouté à ta collection")
            store.refreshPortfolio()
        } catch {
            store.addCardError = tr("\(product.name) n'a pas été ajouté à la collection : \(PriceDexStore.describe(error))")
        }
    }
}
