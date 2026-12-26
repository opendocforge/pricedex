import SwiftUI

// Haut de l'onglet Collection : ce que l'on possède, présenté selon le style choisi.

enum HubView: Hashable {
    case shelf, cards, sets, sealed, lists

    /// Onglets d'un style, le premier ouvert d'office. Seule la Bourse sépare les scellés, les deux
    /// autres les montrent avec le reste.
    static func tabs(_ style: AppStyle) -> [HubView] {
        switch style {
        case .bourse: [.cards, .sets, .sealed, .lists]
        case .vitrine: [.shelf, .cards, .sets, .lists]
        case .classeur: [.shelf, .sets, .lists]
        }
    }

    func label(_ style: AppStyle) -> String {
        switch self {
        case .shelf: tr("Étagère")
        case .cards: style == .vitrine ? tr("Mes objets") : tr("Cartes")
        case .sets: tr("Extensions")
        case .sealed: tr("Scellés")
        case .lists: tr("Listes")
        }
    }
}

struct HubTabBar: View {
    let selected: HubView
    let onSelect: (HubView) -> Void

    var body: some View {
        let style = Appearance.shared.style
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 0) {
                ForEach(HubView.tabs(style), id: \.self) { view in
                    let active = view == selected
                    Button { onSelect(view) } label: {
                        Text(verbatim: view.label(style))
                            .font(.app(.body, active ? .semibold : .regular))
                            .foregroundStyle(active ? Obsidian.textPrimary : Obsidian.textMuted)
                            .frame(minHeight: 46)
                            .overlay(alignment: .bottom) {
                                Rectangle().fill(active ? Obsidian.textPrimary : .clear).frame(height: 2)
                            }
                            .padding(.horizontal, 11)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(active ? .isSelected : [])
                }
            }
            .padding(.horizontal, 9)
        }
        .background(alignment: .bottom) { Rectangle().fill(Obsidian.borderSubtle).frame(height: 1) }
    }
}

/// Les objets possédés : sur l'étagère, ou dans la mise en page du style.
struct OwnedView: View {
    @EnvironmentObject var store: PriceDexStore
    @AppStorage(HomeSort.storageKey) private var sort = HomeSort.valueDesc
    let view: HubView
    let onOpen: (OwnedItem) -> Void
    @State private var toRemove: OwnedItem?

    var body: some View {
        let items = sortedForHome(store.ownedItems, sort)
        Group {
            if items.isEmpty {
                EmptyCollection().padding(20)
            } else {
                if view == .shelf {
                    Shelf(items: items, onOpen: onOpen)
                } else if Appearance.shared.style == .vitrine {
                    ShowcaseWall(items: items, onOpen: onOpen, toRemove: $toRemove)
                } else {
                    OwnedList(items: items.filter { $0.isCard == (view != .sealed) }, onOpen: onOpen, toRemove: $toRemove)
                }
            }
        }
        .removeItemAlert($toRemove) { store.removeItem($0) }
    }
}

// MARK: - Bourse : une ligne par objet

struct OwnedList: View {
    @EnvironmentObject var store: PriceDexStore
    let items: [OwnedItem]
    let onOpen: (OwnedItem) -> Void
    @Binding var toRemove: OwnedItem?

    var body: some View {
        let count = items.reduce(0) { $0 + Int($1.entry.quantity) }
        let value = formatMoney(items.reduce(0) { $0 + $1.valueCents }, currency: store.selectedCurrency, hidden: store.privacyMode)
        LazyVStack(spacing: 0) {
            HStack {
                Text(verbatim: "\(itemCountLabel(count)), \(value)")
                    .font(.app(.subheadline)).monospacedDigit()
                    .foregroundStyle(Obsidian.textSecondary)
                    .lineLimit(1)
                Spacer(minLength: 0)
                SortMenu()
            }
            .padding(.leading, 20)
            .padding(.trailing, 8)
            ForEach(items) { item in
                Button { onOpen(item) } label: { OwnedRow(item: item) }
                    .buttonStyle(.plain)
                    .removable(item, $toRemove)
            }
        }
    }
}

func itemCountLabel(_ count: Int) -> String { count > 1 ? tr("\(count) objets") : tr("\(count) objet") }

private struct OwnedRow: View {
    @EnvironmentObject var store: PriceDexStore
    let item: OwnedItem

    var body: some View {
        let priced = item.valueCents > 0 || store.privacyMode
        HStack(spacing: 12) {
            OwnedArtwork(item: item, cornerRadius: 3, showsName: false).frame(width: 44, height: 61)
            VStack(alignment: .leading, spacing: 2) {
                // Le nom d'un scellé commence par son extension : ce qu'il est vient après.
                Text(verbatim: item.title).font(.app(.headline, .semibold)).foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(item.isCard ? 1 : 3)
                Text(verbatim: item.subtitle).font(.app(.footnote)).foregroundStyle(Obsidian.textMuted)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !item.trend.isEmpty {
                TrendLine(values: item.trend, color: item.deltaPercent.map(gainColor) ?? Obsidian.textMuted).frame(width: 48, height: 26)
            }
            VStack(alignment: .trailing, spacing: 2) {
                HStack(spacing: 5) {
                    if priced && !store.privacyMode { ConfidenceMark(confidence: item.confidence) }
                    Text(verbatim: priced ? formatMoney(item.valueCents, currency: store.selectedCurrency, hidden: store.privacyMode) : tr("Sans cote"))
                        .font(.app(.subheadline, .semibold))
                        .foregroundStyle(priced ? Obsidian.textPrimary : Obsidian.textMuted)
                }
                if let delta = item.deltaPercent {
                    Text(verbatim: formatPercent(delta)).font(.app(.footnote, .medium)).foregroundStyle(gainColor(delta))
                }
            }
            .monospacedDigit()
            .lineLimit(1)
            .fixedSize()
            .frame(minWidth: 76, alignment: .trailing)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 7)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Vitrine : un mur de cartes

private enum WallFilter: CaseIterable {
    case all, graded, sealed

    var label: String {
        switch self {
        case .all: tr("Tout")
        case .graded: tr("Gradées")
        case .sealed: tr("Scellés")
        }
    }

    func keeps(_ item: OwnedItem) -> Bool {
        switch self {
        case .all: true
        case .graded: item.isGraded
        case .sealed: !item.isCard
        }
    }
}

private struct ShowcaseWall: View {
    let items: [OwnedItem]
    let onOpen: (OwnedItem) -> Void
    @Binding var toRemove: OwnedItem?
    @State private var filter = WallFilter.all
    @State private var large = false

    private static let gap: CGFloat = 8

    var body: some View {
        let filters = WallFilter.allCases.filter { f in items.contains(where: f.keeps) }
        let active = filters.contains(filter) ? filter : .all
        let shown = items.filter(active.keeps)
        // La première carte vaut quatre cases ; en trois colonnes, deux petites la bordent.
        let lead = large || shown.count < 3 ? 1 : 3
        VStack(alignment: .leading, spacing: Self.gap) {
            // Sans filtre à proposer, le tri prend leur place : une ligne au lieu de deux.
            let filterable = filters.count > 1
            HStack(spacing: 0) {
                if filterable {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 0) {
                            ForEach(filters, id: \.self) { f in chip(f, active: f == active) }
                        }
                    }
                } else {
                    SortMenu()
                    Spacer(minLength: 0)
                }
                Button { withAnimation { large.toggle() } } label: {
                    Text(large ? "Plus petit" : "Plus grand")
                        .font(.app(.body, .semibold))
                        .foregroundStyle(Obsidian.textPrimary)
                        .padding(.horizontal, 12)
                        .frame(minHeight: 46)
                }
            }
            if filterable { SortMenu() }
            if lead == 1, let first = shown.first {
                card(first, big: true)
            } else if shown.count >= 3 {
                leadRow(shown)
            }
            LazyVGrid(
                columns: Array(repeating: GridItem(.flexible(), spacing: Self.gap), count: large ? 2 : 3),
                spacing: Self.gap
            ) {
                ForEach(shown.dropFirst(lead)) { card($0, big: false) }
            }
        }
        .padding(.horizontal, 12)
    }

    /// Une grande carte de deux cases sur deux, et deux petites empilées à côté.
    private func leadRow(_ shown: [OwnedItem]) -> some View {
        Color.clear
            // Hauteur : deux petites cartes et leur écart, au format 63 × 88.
            .aspectRatio(CGSize(width: 63 * 3, height: 88 * 2), contentMode: .fit)
            .overlay(alignment: .topLeading) {
                GeometryReader { geo in
                    let small = (geo.size.width - Self.gap * 2) / 3
                    HStack(alignment: .top, spacing: Self.gap) {
                        card(shown[0], big: true).frame(width: small * 2 + Self.gap)
                        VStack(spacing: Self.gap * 88 / 63) {
                            card(shown[1], big: false)
                            card(shown[2], big: false)
                        }
                        .frame(width: small)
                    }
                }
            }
    }

    private func chip(_ f: WallFilter, active: Bool) -> some View {
        Button { filter = f } label: {
            Text(verbatim: f.label)
                .font(.app(.body, active ? .bold : .regular))
                .foregroundStyle(active ? Obsidian.onAccent : Obsidian.textPrimary)
                .padding(.horizontal, 14)
                .frame(minHeight: 44)
                .background(active ? Obsidian.accent : .clear, in: Capsule())
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private func card(_ item: OwnedItem, big: Bool) -> some View {
        Button { onOpen(item) } label: { WallCard(item: item, big: big) }
            .buttonStyle(.plain)
            .removable(item, $toRemove)
    }
}

private struct WallCard: View {
    @EnvironmentObject var store: PriceDexStore
    let item: OwnedItem
    let big: Bool

    var body: some View {
        let priced = item.valueCents > 0 && !store.privacyMode
        let spoken = [item.title, formatMoney(item.valueCents, currency: store.selectedCurrency), item.confidence?.label]
        OwnedArtwork(item: item, cornerRadius: big ? 12 : 7)
            .overlay(alignment: .bottomLeading) {
                if priced {
                    HStack(spacing: 5) {
                        Text(verbatim: formatGalleryPrice(item.valueCents, currency: store.selectedCurrency))
                            .font(.app(size: big ? 20 : 14, .bold)).monospacedDigit()
                            .foregroundStyle(Obsidian.onAccent)
                            .lineLimit(1)
                        ConfidenceMark(confidence: item.confidence, color: Obsidian.onAccent, size: big ? 14 : 10)
                    }
                    .padding(.horizontal, 8)
                    .padding(.vertical, 2)
                    .background(Obsidian.accent, in: RoundedRectangle(cornerRadius: 6))
                    .padding(6)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(verbatim: priced ? spoken.compactMap { $0 }.joined(separator: ", ") : item.title))
    }
}

// MARK: - Vitrine et Classeur : une étagère

private struct Shelf: View {
    @EnvironmentObject var store: PriceDexStore
    let items: [OwnedItem]
    let onOpen: (OwnedItem) -> Void
    @State private var chosenId: String?
    @State private var width: CGFloat = 0

    private static let gap: CGFloat = 6

    var body: some View {
        let binders = store.binders
        let graded = items.filter(\.isGraded)
        let sealed = items.filter { !$0.isCard }
        VStack(alignment: .leading, spacing: 0) {
            if let chosen = binders.first(where: { $0.id == chosenId }) ?? binders.first {
                spines(binders, chosen: chosen)
                // La planche.
                Rectangle()
                    .fill(Obsidian.isDark ? Obsidian.border : Obsidian.textPrimary)
                    .frame(height: 14)
                ChosenBinder(binder: chosen, onOpen: onOpen).padding(.horizontal, 20).padding(.top, 16)
            }
            if !graded.isEmpty || !sealed.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    Text("Hors classeur")
                        .font(.app(.title3, .bold))
                        .foregroundStyle(Obsidian.textPrimary)
                        .accessibilityAddTraits(.isHeader)
                    if !graded.isEmpty { looseRow("Gradées", graded, route: .loose(sealed: false)) }
                    if !sealed.isEmpty { looseRow("Scellés", sealed, route: .loose(sealed: true)) }
                }
                .padding(.horizontal, 20)
                .padding(.top, 22)
            }
        }
        .background { GeometryReader { geo in Color.clear.onAppear { width = geo.size.width } } }
    }

    private func spines(_ binders: [SetBinder], chosen: SetBinder) -> some View {
        let even = (width - 40 - Self.gap * CGFloat(binders.count - 1)) / CGFloat(max(binders.count, 1))
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(alignment: .bottom, spacing: Self.gap) {
                ForEach(Array(binders.enumerated()), id: \.element.id) { index, binder in
                    Spine(binder: binder, active: binder.id == chosen.id, index: index, width: min(max(even, 68), 80)) {
                        withAnimation(.easeOut(duration: 0.18)) { chosenId = binder.id }
                    }
                }
            }
            .padding(.horizontal, 20)
        }
        .frame(height: 306, alignment: .bottom)
        .padding(.top, 14)
    }

    private func looseRow(_ label: String, _ items: [OwnedItem], route: AppRoute) -> some View {
        NavigationLink(value: route) {
            HStack {
                uiText(label).font(.app(.body))
                Spacer()
                Text(verbatim: formatMoney(items.reduce(0) { $0 + $1.valueCents }, currency: store.selectedCurrency, hidden: store.privacyMode))
                    .font(.app(.headline, .bold)).monospacedDigit()
                Image(systemName: "chevron.right").font(.system(size: 13, weight: .semibold)).foregroundStyle(Obsidian.textMuted)
            }
            .foregroundStyle(Obsidian.textPrimary)
            .frame(minHeight: 52)
            .overlay(alignment: .bottom) { Rectangle().fill(Obsidian.border).frame(height: 1) }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// Étiquettes de papier : les mêmes en clair et en sombre.
private let paper = Color(hex: 0xFBFCFD)
private let paperInk = Color(hex: 0x1D2A44)

private struct Spine: View {
    let binder: SetBinder
    let active: Bool
    let index: Int
    let width: CGFloat
    let onSelect: () -> Void

    private static let heights: [CGFloat] = [290, 274, 282, 266, 278]

    var body: some View {
        // Les classeurs des grosses extensions sont plus épais.
        let thickness = min(max(0.86 + CGFloat(binder.total) / 900, 0.86), 1.2)
        let height = active ? 302 : Self.heights[index % Self.heights.count]
        // Entre le logo et le pourcentage.
        let nameLength = height - 110
        Button(action: onSelect) {
            ZStack(alignment: .bottom) {
                Color(hex: binder.color.pale)
                Color(hex: binder.color.fill).frame(height: height * min(max(binder.progress, 0.02), 1))
                VStack(spacing: 0) {
                    SpineLogo(set: binder.set)
                    Text(verbatim: shortSetName(binder.set.name, max: 15))
                        .font(.app(size: 18, .bold))
                        .lineLimit(1)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(paper, in: RoundedRectangle(cornerRadius: 5))
                        .frame(width: nameLength)
                        .rotationEffect(.degrees(90))
                        .frame(width: 32, height: nameLength)
                        .frame(maxHeight: .infinity)
                    Text(verbatim: "\(binder.percent) %")
                        .font(.app(size: 15, .bold)).monospacedDigit()
                        .lineLimit(1)
                        .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                        .background(paper, in: RoundedRectangle(cornerRadius: 5))
                        .fixedSize()
                        .padding(.bottom, 14)
                }
                .foregroundStyle(paperInk)
                .frame(width: width * thickness)
            }
            .frame(width: width * thickness, height: height)
            .clipShape(UnevenRoundedRectangle(topLeadingRadius: 8, topTrailingRadius: 8))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("\(binder.set.name), complété à \(binder.percent.formatted(.percent.locale(AppLanguage.locale)))"))
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

/// Logo de l'extension, droit, en haut de la tranche. Rien sans logo ou sans réseau : le nom suffit.
private struct SpineLogo: View {
    @State private var url: String?
    private static let height: CGFloat = 46

    init(set: FfiCardSet) {
        self._url = State(initialValue: set.logoUrl)
    }

    var body: some View {
        if let address = url, let u = URL(string: address) {
            AsyncImage(url: u) { phase in
                switch phase {
                case .success(let image):
                    image.resizable().scaledToFit()
                        .padding(3)
                        .background(paper, in: RoundedRectangle(cornerRadius: 5))
                case .failure:
                    Color.clear.onAppear {
                        url = address.contains("/fr/") ? address.replacingOccurrences(of: "/fr/", with: "/en/") : nil
                    }
                default:
                    Color.clear
                }
            }
            .frame(height: Self.height, alignment: .top)
            .padding(.horizontal, 4)
            .padding(.top, 8)
        }
    }
}

private struct ChosenBinder: View {
    @EnvironmentObject var store: PriceDexStore
    let binder: SetBinder
    let onOpen: (OwnedItem) -> Void
    /// Cartes manquantes à moins de 1 €, avec le classeur compté.
    @State private var cheap: (setId: String, count: Int)?

    private struct Key: Equatable {
        let setId: String
        let revision: Int
    }

    private var missingText: String {
        let missing = binder.missing
        if missing == 0 { return tr("Classeur complet.") }
        if let cheap, cheap.setId == binder.id, cheap.count > 0 {
            return tr("Il en manque \(missing), dont \(cheap.count) à moins de 1 €.")
        }
        return tr("Il en manque \(missing).")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: binder.set.name)
                        .font(Appearance.shared.style == .vitrine ? .display(size: 30) : .app(.title2, .bold))
                    Text("\(binder.owned) cartes sur \(binder.total)").font(.app(.body))
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Text(verbatim: formatMoney(binder.valueCents, currency: store.selectedCurrency, hidden: store.privacyMode))
                    .font(.app(.title3, .bold)).monospacedDigit()
                    .lineLimit(1)
            }
            HStack(spacing: 8) {
                ForEach(0..<4, id: \.self) { i in
                    if binder.topItems.indices.contains(i) {
                        let item = binder.topItems[i]
                        Button { onOpen(item) } label: { OwnedArtwork(item: item, cornerRadius: 5) }
                            .buttonStyle(.plain)
                            .accessibilityLabel(Text(verbatim: item.title))
                    } else {
                        Obsidian.surfaceElevated
                            .aspectRatio(63.0 / 88.0, contentMode: .fit)
                            .clipShape(RoundedRectangle(cornerRadius: 5))
                    }
                }
            }
            Text(verbatim: missingText).font(.app(.body))
            NavigationLink(value: AppRoute.binder(binder.id)) {
                Text("Ouvrir le classeur")
                    .font(.app(.headline, .bold))
                    .foregroundStyle(Obsidian.onAccent)
                    .frame(maxWidth: .infinity, minHeight: 50)
                    .background(Obsidian.accent, in: RoundedRectangle(cornerRadius: 12))
            }
            .buttonStyle(.plain)
        }
        .foregroundStyle(Obsidian.textPrimary)
        .padding(18)
        .background(Obsidian.surface, in: RoundedRectangle(cornerRadius: 14))
        .task(id: Key(setId: binder.id, revision: store.revision)) {
            let ref = EngineRef(engine: store.engine)
            let setId = binder.id
            let count = await runInBackground {
                ((try? ref.engine.getBinderGrid(setId: setId)) ?? [])
                    .filter { $0.ownedQuantity == 0 && (1..<100).contains($0.marketPriceEurCents ?? 0) }.count
            }
            if !Task.isCancelled { cheap = (setId, count) }
        }
    }
}

// MARK: - Écrans ouverts depuis l'étagère

/// Gradées ou scellés, hors classeur.
struct LooseItemsView: View {
    @EnvironmentObject var store: PriceDexStore
    @AppStorage(HomeSort.storageKey) private var sort = HomeSort.valueDesc
    let sealed: Bool
    @State private var toRemove: OwnedItem?
    @State private var selectedCard: CardRef?
    @State private var selectedSealed: SealedRef?

    var body: some View {
        ScrollView {
            OwnedList(
                items: sortedForHome(store.ownedItems, sort).filter { sealed ? !$0.isCard : $0.isGraded },
                onOpen: { item in
                    if item.isCard { selectedCard = CardRef(id: item.entry.catalogId) } else { selectedSealed = SealedRef(id: item.entry.catalogId) }
                },
                toRemove: $toRemove
            )
            .padding(.bottom, 24)
        }
        .background(Obsidian.background)
        .navigationTitle(sealed ? "Scellés" : "Gradées")
        .navigationBarTitleDisplayMode(.inline)
        .removeItemAlert($toRemove) { store.removeItem($0) }
        .sheet(item: $selectedCard) { CardDetailSheetView(cardId: $0.id).environmentObject(store) }
        .sheet(item: $selectedSealed) { SealedDetailSheetView(sealedId: $0.id).environmentObject(store) }
    }
}

/// Un classeur ouvert, page par page ; les intercalaires passent à un autre.
struct OpenBinderView: View {
    @EnvironmentObject var store: PriceDexStore
    @Environment(\.dismiss) private var dismiss
    @State var setId: String
    @State private var selectedCard: CardRef?

    var body: some View {
        let binder = store.binders.first { $0.id == setId }
        ScrollView {
            if let binder {
                VStack(spacing: 18) {
                    BinderSpread(
                        binders: store.binders, selected: binder,
                        onSelect: { setId = $0.id }, onOpenCard: { selectedCard = CardRef(id: $0) }
                    )
                    NavigationLink(value: AppRoute.set(binder.id)) {
                        Text("Voir toutes les cartes")
                            .font(.app(.headline, .bold))
                            .foregroundStyle(Obsidian.textPrimary)
                            .frame(maxWidth: .infinity, minHeight: 50)
                            .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(Obsidian.accent, lineWidth: 2))
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .padding(.horizontal, 20)
                }
                .padding(.top, 8)
                .padding(.bottom, 24)
            }
        }
        .background(Obsidian.background)
        .navigationTitle(binder?.set.name ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $selectedCard) { CardDetailSheetView(cardId: $0.id).environmentObject(store) }
        // Dernière carte retirée : le classeur n'existe plus.
        .onChange(of: binder == nil) { _, gone in if gone { dismiss() } }
    }
}
