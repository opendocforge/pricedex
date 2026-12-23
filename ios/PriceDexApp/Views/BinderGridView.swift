import SwiftUI

/// Onglet Collection : tes objets dans la présentation du style, extensions par série (logos,
/// époques, progression) et listes (wishlist, doublons, échanges, alertes). Son champ de recherche cherche aussi les cartes et
/// les scellés du catalogue.
struct BinderGridView: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation

    @State private var path: [AppRoute] = []
    /// Onglet choisi ; sans choix, tes objets, ou les extensions tant que la collection est vide.
    @State private var chosenView: HubView?
    @State private var selectedCard: CardRef?
    @State private var selectedSealed: SealedRef?
    @State private var setSearch = ""
    @FocusState private var searchFocused: Bool
    @State private var selectedGame: String?
    @State private var gameSets: [FfiCardSet]?
    @State private var collapsed: Set<String> = []
    @State private var ownedBySet: [String: UInt32] = [:]
    @State private var wishlistCount = 0
    @State private var duplicatesCount = 0
    @State private var alertCount = 0
    @State private var speciesCounts = ""

    @State private var showLanguages = false

    /// Ligne de la liste des extensions : en-tête de série ou extension.
    private enum SetListItem: Identifiable {
        case header(name: String, count: Int)
        case set(FfiCardSet)

        var id: String {
            switch self {
            case .header(let name, _): "hdr_\(name)"
            case .set(let s): s.id
            }
        }
    }

    private var filteredSets: [FfiCardSet] {
        let base = gameSets ?? store.sets
        let q = setSearch.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return base }
        return base.filter {
            $0.name.localizedCaseInsensitiveContains(q) || $0.nameEn.localizedCaseInsensitiveContains(q)
                || $0.code.localizedCaseInsensitiveContains(q) || $0.series.localizedCaseInsensitiveContains(q)
        }
    }

    /// Séries de la plus récente à la plus ancienne (date médiane de leurs extensions, pour qu'une
    /// série de promos étalée sur vingt ans ne passe pas devant l'époque en cours) ; celles d'Asie ensuite.
    private func groupedSets(_ sets: [FfiCardSet]) -> [(name: String, sets: [FfiCardSet])] {
        func median(_ list: [FfiCardSet]) -> String {
            let dates = list.compactMap(\.releaseDate).sorted()
            return dates.isEmpty ? "" : dates[dates.count / 2]
        }
        return Dictionary(grouping: sets) { $0.series.isEmpty ? "Autres extensions" : $0.series }
            .map { (name: $0.key, sets: $0.value) }
            .sorted { a, b in
                let ra = languageRank(a.sets[0].id), rb = languageRank(b.sets[0].id)
                if ra != rb { return ra < rb }
                let ma = median(a.sets), mb = median(b.sets)
                return ma != mb ? ma > mb : a.name < b.name
            }
    }

    private var hubView: HubView {
        let tabs = HubView.tabs(Appearance.shared.style)
        if let view = chosenView ?? (store.ownedItems.isEmpty ? .sets : nil), tabs.contains(view) { return view }
        return tabs[0]
    }

    private var title: String {
        switch Appearance.shared.style {
        case .bourse: return tr("Collection")
        case .vitrine:
            let count = Int(store.portfolio.totalItems)
            return count > 0 ? itemCountLabel(count) : tr("Collection")
        case .classeur: return tr("Mon étagère")
        }
    }

    var body: some View {
        let hubView = hubView
        NavigationStack(path: $path) {
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 6) {
                        HubTabBar(selected: hubView) { chosenView = $0 }
                        switch hubView {
                        case .shelf, .cards, .sealed:
                            OwnedView(view: hubView, onOpen: open)
                        case .sets:
                            VStack(alignment: .leading, spacing: 10) { extensions(proxy) }.padding(16)
                        case .lists:
                            lists.padding(16)
                        }
                    }
                    .padding(.bottom, 24)
                }
            }
            .background(Obsidian.background)
            .navigationTitle(title)
            .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button(action: askSearch) { Image(systemName: "magnifyingglass") }
                        .accessibilityLabel("Rechercher une carte ou un coffret (151, Pikachu, ETB…)")
                }
            }
            .sheet(item: $selectedCard) { CardDetailSheetView(cardId: $0.id).environmentObject(store) }
            .sheet(item: $selectedSealed) { SealedDetailSheetView(sealedId: $0.id).environmentObject(store) }
            .onAppear {
                refreshCounts()
                consumeJump()
                consumeSearchFocus()
            }
            .onChange(of: nav.collectionJump) { _, _ in consumeJump() }
            .onChange(of: setSearch) { _, query in store.search(query) }
            .onChange(of: nav.focusSearch) { _, _ in consumeSearchFocus() }
            .onChange(of: store.portfolio.totalItems) { _, _ in refreshCounts() }
            .sheet(isPresented: $showLanguages) { LanguagePacksView().environmentObject(store) }
            .onChange(of: store.sets.count) {
                // La langue filtrée vient d'être retirée : la liste complète revient.
                if !catalogFilters(store.sets).contains(where: { $0.code == selectedGame }) { selectedGame = nil }
            }
            .onChange(of: selectedGame) { _, game in
                gameSets = game.map { (try? store.engine.listSetsByGame(game: $0)) ?? store.sets }
            }
        }
    }

    private func open(_ item: OwnedItem) {
        if item.isCard { selectedCard = CardRef(id: item.entry.catalogId) } else { selectedSealed = SealedRef(id: item.entry.catalogId) }
    }

    private func askSearch() {
        chosenView = .sets
        path = []
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { searchFocused = true }
    }

    // MARK: - Extensions

    @ViewBuilder
    private func extensions(_ proxy: ScrollViewProxy) -> some View {
        let groups = groupedSets(filteredSets)
        let items: [SetListItem] = groups.flatMap { group -> [SetListItem] in
            let header = SetListItem.header(name: group.name, count: group.sets.count)
            return collapsed.contains(group.name) ? [header] : [header] + group.sets.map { SetListItem.set($0) }
        }

        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(Obsidian.textMuted)
            TextField("Carte, scellé ou extension (Dracaufeu, 151, ETB…)", text: $setSearch)
                .font(.app(.subheadline))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .focused($searchFocused)
            if !setSearch.isEmpty {
                Button { setSearch = "" } label: {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(Obsidian.textMuted)
                }
                .accessibilityLabel("Effacer")
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(Obsidian.surface)
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(Obsidian.border, lineWidth: 1))
        .clipShape(RoundedRectangle(cornerRadius: 12))

        if isSearching {
            searchResults
        } else {
            setList(groups: groups, items: items, proxy: proxy)
        }
    }

    private var isSearching: Bool {
        !setSearch.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// Recherche fusionnée : les extensions trouvées en tête, puis les cartes et les scellés du
    /// catalogue (avec leurs filtres Cartes / Scellés et jeu), comme sur Android.
    @ViewBuilder
    private var searchResults: some View {
        let found = filteredSets.sorted { ($0.releaseDate ?? "") > ($1.releaseDate ?? "") }.prefix(20)
        if !found.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(Array(found), id: \.id) { set in
                        Button { path.append(.set(set.id)) } label: {
                            HStack(spacing: 8) {
                                SetLogoView(set: set).frame(width: 34, height: 22)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(set.name)
                                        .font(.app(.caption, .semibold))
                                        .foregroundStyle(Obsidian.textPrimary)
                                        .lineLimit(1)
                                    Text(set.code)
                                        .font(.app(.caption2))
                                        .foregroundStyle(Obsidian.textMuted)
                                }
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 7)
                            .background(Obsidian.surface)
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        CatalogView()
    }

    @ViewBuilder
    private func setList(groups: [(name: String, sets: [FfiCardSet])], items: [SetListItem], proxy: ScrollViewProxy) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(catalogFilters(store.sets), id: \.label) { game in
                    FilterChip(label: game.label, active: selectedGame == game.code) { selectedGame = game.code }
                }
                if !store.languagePacks.isEmpty {
                    FilterChip(label: "Autres langues", active: false) { showLanguages = true }
                }
            }
        }

        // Accès direct à une époque : la liste défile jusqu'à sa série.
        if groups.count > 1 {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(groups, id: \.name) { group in
                        Button {
                            collapsed.remove(group.name)
                            withAnimation { proxy.scrollTo("hdr_\(group.name)", anchor: .top) }
                        } label: {
                            Text(group.name)
                                .font(.app(.caption2))
                                .lineLimit(1)
                                .foregroundStyle(Obsidian.textSecondary)
                                .padding(.horizontal, 11)
                                .padding(.vertical, 5)
                                .background(Obsidian.surface)
                                .overlay(Capsule().stroke(Obsidian.borderSubtle, lineWidth: 1))
                                .clipShape(Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }

        LazyVStack(spacing: 8) {
            ForEach(items) { item in
                switch item {
                case .header(let name, let count):
                    seriesHeader(name: name, count: count)
                case .set(let set):
                    setRow(set)
                }
            }
        }
    }

    private func seriesHeader(name: String, count: Int) -> some View {
        let isCollapsed = collapsed.contains(name)
        return Button {
            if isCollapsed { collapsed.remove(name) } else { collapsed.insert(name) }
        } label: {
            HStack(spacing: 6) {
                Text(name)
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(1)
                Spacer()
                Text(count > 1 ? "\(count) extensions" : "\(count) extension")
                    .font(.app(.caption2))
                    .foregroundStyle(Obsidian.textMuted)
                Image(systemName: isCollapsed ? "chevron.down" : "chevron.up")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(Obsidian.textMuted)
            }
            .padding(.top, 6)
            .padding(.bottom, 2)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint(isCollapsed ? "Afficher" : "Masquer")
    }

    private func setRow(_ set: FfiCardSet) -> some View {
        let owned = Int(ownedBySet[set.id] ?? 0)
        let total = max(Int(set.totalCards), 1)
        let pct = min(Double(owned) / Double(total), 1)
        let details = [
            cardsCountLabel(Int(set.totalCards)),
            releaseLabel(set),
            singleLanguage(set.id).map(languageFlag),
        ]
        .compactMap { $0 }
        .joined(separator: ", ")

        return NavigationLink(value: AppRoute.set(set.id)) {
            VStack(alignment: .leading, spacing: 7) {
                HStack(spacing: 12) {
                    SetLogoView(set: set).id(set.id)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(set.name)
                            .font(.app(.subheadline, .semibold))
                            .foregroundStyle(Obsidian.textPrimary)
                            .lineLimit(1)
                        HStack(spacing: 6) {
                            Text(String(set.code.prefix(8)))
                                .font(.app(size: 10, .bold))
                                .foregroundStyle(Obsidian.textSecondary)
                                .padding(.horizontal, 4)
                                .padding(.vertical, 1)
                                .overlay(RoundedRectangle(cornerRadius: 4).stroke(Obsidian.border, lineWidth: 1))
                            Text(details)
                                .font(.app(.caption2))
                                .foregroundStyle(Obsidian.textMuted)
                                .lineLimit(1)
                        }
                    }
                    Spacer(minLength: 4)
                    if owned > 0 {
                        StatusPill(text: "\(owned)/\(set.totalCards)", color: Obsidian.gain)
                    }
                    Image(systemName: "chevron.right")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(Obsidian.textMuted)
                }
                if owned > 0 {
                    Capsule()
                        .fill(Obsidian.surfaceElevated)
                        .frame(height: 3)
                        .overlay(alignment: .leading) {
                            GeometryReader { geo in
                                Capsule().fill(Obsidian.accent).frame(width: geo.size.width * pct)
                            }
                        }
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 11)
            .background(Obsidian.surface)
            .overlay(
                RoundedRectangle(cornerRadius: 14)
                    .stroke(owned > 0 ? Obsidian.accent.opacity(0.45) : Obsidian.border, lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 14))
        }
        .buttonStyle(.plain)
    }

    // MARK: - Mes listes

    private var lists: some View {
        let columns = [GridItem(.flexible(), spacing: 8), GridItem(.flexible(), spacing: 8)]
        return LazyVGrid(columns: columns, spacing: 8) {
            ListTile(symbol: "pawprint.fill", tint: Obsidian.accent, title: "Index des espèces",
                     subtitle: speciesCounts, route: .species)
            ListTile(symbol: "heart.fill", tint: Obsidian.danger, title: "Wishlist",
                     subtitle: wishlistCount > 1 ? tr("\(wishlistCount) cartes suivies") : tr("\(wishlistCount) carte suivie"),
                     route: .wishlist)
            ListTile(symbol: "square.on.square", tint: Obsidian.sky, title: "Doublons",
                     subtitle: duplicatesCount > 1 ? tr("\(duplicatesCount) cartes en double") : tr("\(duplicatesCount) carte en double"),
                     route: .duplicates)
            ListTile(symbol: "arrow.left.arrow.right", tint: Obsidian.accent, title: "Échanger",
                     subtitle: "Équilibre un échange par QR code", route: .trade)
            ListTile(symbol: "bell.badge", tint: Obsidian.accent, title: "Alertes de prix",
                     subtitle: alertCount > 1 ? tr("\(alertCount) actives") : alertCount == 1 ? tr("1 active") : tr("Sois prévenu quand une cote bouge"),
                     route: .alerts)
        }
    }

    // MARK: - Données

    private func refreshCounts() {
        ownedBySet = (try? store.engine.ownedCardCountBySet()) ?? [:]
        wishlistCount = ((try? store.engine.listWishlist()) ?? []).count
        duplicatesCount = ((try? store.engine.listDuplicates()) ?? []).count
        alertCount = ((try? store.engine.listPriceAlerts()) ?? []).filter { !$0.triggered }.count
        speciesCounts = store.analytics.map { tr("\(Int($0.pokedexOwned)) sur \(Int($0.pokedexTotal))") } ?? ""
    }

    /// Ouvre l'écran demandé par l'accueil ou le menu Plus.
    private func consumeJump() {
        guard let route = nav.collectionJump else { return }
        nav.collectionJump = nil
        if case .set = route { chosenView = .sets }
        path = [route]
    }

    /// Recherche demandée depuis un autre onglet (accueil, prise en main) : champ prêt à taper.
    private func consumeSearchFocus() {
        guard nav.focusSearch else { return }
        nav.focusSearch = false
        askSearch()
    }
}

private struct ListTile: View {
    let symbol: String
    let tint: Color
    let title: String
    let subtitle: String
    let route: AppRoute

    var body: some View {
        NavigationLink(value: route) {
            VStack(alignment: .leading, spacing: 6) {
                Image(systemName: symbol)
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(tint)
                uiText(title)
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                uiText(subtitle)
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textMuted)
                    .lineLimit(2, reservesSpace: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(Obsidian.surface)
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(Obsidian.border, lineWidth: 1))
            .clipShape(RoundedRectangle(cornerRadius: 14))
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Détail d'une extension

struct SetDetailView: View {
    @EnvironmentObject var store: PriceDexStore
    let setId: String

    @State private var slots: [FfiBinderSlot] = []
    @State private var onlyMissing = false
    @State private var selected: CardRef?
    @AppStorage(PrefKeys.gridCols) private var gridCols = 3
    @AppStorage(PrefKeys.gridList) private var listMode = false
    @AppStorage(PrefKeys.pinnedSet) private var pinnedSetId = ""

    private var cardSet: FfiCardSet? { store.sets.first { $0.id == setId } }

    var body: some View {
        let owned = slots.filter { $0.ownedQuantity > 0 }.count
        let progress = Double(owned) / Double(max(slots.count, 1))
        let visible = onlyMissing ? slots.filter { $0.ownedQuantity == 0 } : slots
        let cols = min(max(gridCols, 2), 4)
        let pinned = pinnedSetId == setId

        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let info = cardSet {
                    HStack(spacing: 12) {
                        SetLogoView(set: info).id(info.id)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(info.series.isEmpty ? info.code : info.series)
                                .font(.app(.caption)).foregroundStyle(Obsidian.textMuted).lineLimit(1)
                            Text([cardsCountLabel(Int(info.totalCards)), releaseLabel(info)]
                                .compactMap { $0 }.joined(separator: ", "))
                                .font(.app(.caption)).foregroundStyle(Obsidian.textSecondary)
                        }
                    }
                }

                HairlineCard {
                    HStack(alignment: .firstTextBaseline) {
                        Text("\(owned)")
                            .font(.app(size: 28, .semibold)).monospacedDigit()
                            .foregroundStyle(Obsidian.textPrimary)
                        Text("/ \(slots.count) cartes")
                            .font(.app(.subheadline)).foregroundStyle(Obsidian.textMuted)
                        Spacer()
                        StatusPill(text: "\(Int(progress * 100)) %", color: Obsidian.textPrimary)
                    }
                    GeometryReader { geo in
                        ZStack(alignment: .leading) {
                            Capsule().fill(Obsidian.surfaceElevated)
                            Capsule().fill(Obsidian.accent).frame(width: geo.size.width * progress)
                        }
                    }
                    .frame(height: 6)
                    Toggle(isOn: $onlyMissing) {
                        Text("Afficher uniquement les manquantes")
                            .font(.app(.subheadline)).foregroundStyle(Obsidian.textSecondary)
                    }
                    .tint(Obsidian.accent)
                }

                if listMode {
                    LazyVStack(spacing: 6) {
                        ForEach(visible, id: \.cardId) { slot in
                            BinderCardRow(slot: slot, onOpen: { selected = CardRef(id: slot.cardId) }, onQuickAdd: { quickAdd(slot) })
                        }
                    }
                } else {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: cols), spacing: 8) {
                        ForEach(visible, id: \.cardId) { slot in
                            BinderCardTile(slot: slot, compact: cols == 4,
                                           onOpen: { selected = CardRef(id: slot.cardId) },
                                           onQuickAdd: { quickAdd(slot) })
                        }
                    }
                }
            }
            .padding(16)
        }
        .background(Obsidian.background)
        .navigationTitle(cardSet?.name ?? setId)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button {
                    pinnedSetId = pinned ? "" : setId
                    store.updateWidgets()
                } label: {
                    Image(systemName: pinned ? "pin.fill" : "pin")
                }
                .accessibilityLabel(pinned ? "Désépingler" : "Épingler à l'accueil")
                Button {
                    listMode.toggle()
                } label: {
                    Image(systemName: listMode ? "square.grid.2x2" : "list.bullet")
                }
                .accessibilityLabel(listMode ? "Afficher en grille" : "Afficher en liste")
                if !listMode {
                    Button {
                        gridCols = cols >= 4 ? 2 : cols + 1
                    } label: {
                        Text("\(cols) col.").font(.app(.caption, .semibold))
                    }
                    .accessibilityLabel("\(cols) colonnes")
                }
            }
        }
        .sheet(item: $selected, onDismiss: reload) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .onAppear(perform: reload)
    }

    private func reload() {
        slots = (try? store.engine.getBinderGrid(setId: setId)) ?? []
    }

    private func quickAdd(_ slot: FfiBinderSlot) {
        if store.addBinderSlot(slot) { reload() }
    }
}

/// Case de la grille : carte grisée tant qu'elle manque, ajout rapide en bas à droite.
struct BinderCardTile: View {
    let slot: FfiBinderSlot
    let compact: Bool
    let onOpen: () -> Void
    let onQuickAdd: () -> Void

    var body: some View {
        let owned = slot.ownedQuantity > 0
        // En 4 colonnes, « 001 » au lieu de « 001/165 » : le prix garde sa place.
        let number = compact ? (slot.number.components(separatedBy: "/").first ?? slot.number) : slot.number
        VStack(alignment: .leading, spacing: 4) {
            CardArtwork(url: slot.imageUrl, name: slot.name, dimmed: !owned)
                .overlay(alignment: .topTrailing) {
                    if owned {
                        Text("×\(slot.ownedQuantity)")
                            .font(.app(size: 11, .bold)).monospacedDigit()
                            .foregroundStyle(Obsidian.onAccent)
                            .padding(.horizontal, 4)
                            .padding(.vertical, 1)
                            .background(Obsidian.accent)
                            .clipShape(RoundedRectangle(cornerRadius: 4))
                            .padding(3)
                    }
                }
                .overlay(alignment: .bottomTrailing) {
                    if !owned {
                        Button(action: onQuickAdd) {
                            Image(systemName: "plus")
                                .font(.system(size: 12, weight: .bold))
                                .foregroundStyle(Obsidian.accent)
                                .padding(4)
                                .background(Obsidian.background.opacity(0.8))
                                .clipShape(RoundedRectangle(cornerRadius: 6))
                        }
                        .buttonStyle(.plain)
                        .padding(3)
                        .accessibilityLabel("Ajout rapide")
                    }
                }
            Text(slot.name)
                .font(.app(size: 11, .semibold))
                .foregroundStyle(owned ? Obsidian.textPrimary : Obsidian.textMuted)
                .lineLimit(1)
            HStack(spacing: 4) {
                Text(number)
                    .font(.app(size: 11))
                    .foregroundStyle(Obsidian.textMuted)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let price = slot.marketPriceEurCents {
                    Text(compact ? formatCompactEuro(price) : "\(priceFlag(slot.cardId)) \(formatCompactEuro(price))")
                        .font(.app(size: 11, .semibold)).monospacedDigit()
                        .foregroundStyle(Obsidian.gain)
                        .lineLimit(1)
                        .fixedSize()
                }
            }
        }
        .padding(5)
        .background(Obsidian.surface)
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(owned ? Obsidian.accent.opacity(0.55) : Obsidian.border, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .contentShape(RoundedRectangle(cornerRadius: 10))
        .onTapGesture(perform: onOpen)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }
}

/// Ligne de la vue en liste.
struct BinderCardRow: View {
    let slot: FfiBinderSlot
    let onOpen: () -> Void
    let onQuickAdd: () -> Void

    var body: some View {
        let owned = slot.ownedQuantity > 0
        HStack(spacing: 10) {
            CardArtwork(url: slot.imageUrl, name: "", dimmed: !owned, cornerRadius: 4)
                .frame(width: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(slot.name)
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(owned ? Obsidian.textPrimary : Obsidian.textSecondary)
                    .lineLimit(1)
                Text([slot.number, slot.rarity].filter { !$0.isEmpty }.joined(separator: ", "))
                    .font(.app(.caption2))
                    .foregroundStyle(Obsidian.textMuted)
                    .lineLimit(1)
            }
            Spacer()
            VStack(alignment: .trailing, spacing: 2) {
                if let price = slot.marketPriceEurCents {
                    Text("\(priceFlag(slot.cardId)) \(formatCompactEuro(price))")
                        .font(.app(.caption, .semibold)).monospacedDigit()
                        .foregroundStyle(Obsidian.gain)
                }
                if owned {
                    Text("×\(slot.ownedQuantity)")
                        .font(.app(.caption2, .bold))
                        .foregroundStyle(Obsidian.accent)
                }
            }
            if !owned {
                Button(action: onQuickAdd) {
                    Image(systemName: "plus")
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(Obsidian.accent)
                        .frame(width: 28, height: 28)
                        .background(Obsidian.surfaceElevated)
                        .overlay(RoundedRectangle(cornerRadius: 8).stroke(Obsidian.border, lineWidth: 1))
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Ajout rapide")
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(Obsidian.surface)
        .overlay(
            RoundedRectangle(cornerRadius: 12)
                .stroke(owned ? Obsidian.accent.opacity(0.45) : Obsidian.border, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .contentShape(RoundedRectangle(cornerRadius: 12))
        .onTapGesture(perform: onOpen)
    }
}
