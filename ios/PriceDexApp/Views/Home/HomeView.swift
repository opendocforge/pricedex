import SwiftUI

/// Période de la courbe de l'accueil.
enum HomeRange: CaseIterable, Identifiable {
    case week, month, quarter, year

    var id: Self { self }

    var days: UInt32 {
        switch self {
        case .week: 7
        case .month: 30
        case .quarter: 90
        case .year: 365
        }
    }

    var label: String {
        switch self {
        case .week: tr("7J")
        case .month: tr("30J")
        case .quarter: tr("90J")
        case .year: tr("1A")
        }
    }

    var next: HomeRange {
        let all = Self.allCases
        return all[((all.firstIndex(of: self) ?? 0) + 1) % all.count]
    }

    /// « +12,40 € (+3,1 %) en 30 jours ».
    func change(_ amount: String) -> String {
        switch self {
        case .week: tr("\(amount) en 7 jours")
        case .month: tr("\(amount) en 30 jours")
        case .quarter: tr("\(amount) en 90 jours")
        case .year: tr("\(amount) en un an")
        }
    }
}

/// Tout ce que l'accueil montre, quel que soit le style.
struct HomeData {
    /// Objets de la collection, déjà dans l'ordre choisi.
    let items: [OwnedItem]
    let binders: [SetBinder]
    let summary: FfiPortfolioSummary
    let currency: String
    let privacy: Bool
    /// Vide sans historique réel : on n'invente pas de courbe.
    let history: [FfiPortfolioPoint]
    let range: HomeRange
    let realizedCents: Int64
    let counts: HomeCounts

    var total: String { money(summary.totalMarketValueCents) }

    /// Gain sur la période, sinon depuis l'achat ; en centimes et en pourcentage.
    var change: (cents: Int64, percent: Double) {
        if let first = history.first?.marketValueCents, let last = history.last?.marketValueCents, first > 0 {
            return (last - first, Double(last - first) * 100 / Double(first))
        }
        return (summary.unrealizedPnlCents, Double(summary.roiPercent))
    }

    var changeText: String {
        if privacy { return tr("Montants masqués") }
        let (cents, percent) = change
        let amount = "\(formatGain(cents, currency: currency)) (\(formatPercent(percent)))"
        return history.isEmpty ? tr("\(amount) depuis l'achat") : range.change(amount)
    }

    var changeColor: Color { privacy ? Obsidian.textMuted : gainColor(change.cents) }
    var curveDescription: String { tr("Courbe de la valeur : \(changeText)") }

    func money(_ cents: Int64) -> String { formatMoney(cents, currency: currency, hidden: privacy) }
}

struct HomeActions {
    let onRange: (HomeRange) -> Void
    let onOpen: (OwnedItem) -> Void
    let onOpenCard: (String) -> Void
    let onRemove: (OwnedItem) -> Void
}

/// Accueil : les mêmes données et les mêmes actions, dans la mise en page du style choisi.
struct PortfolioView: View {
    @EnvironmentObject var store: PriceDexStore
    @AppStorage(HomeSort.storageKey) private var sort = HomeSort.valueDesc
    @State private var range = HomeRange.month
    @State private var history: [FfiPortfolioPoint] = []
    @State private var realizedCents: Int64 = 0
    @State private var counts = HomeCounts()
    @State private var selectedCard: CardRef?
    @State private var selectedSealed: SealedRef?

    private struct HistoryKey: Equatable {
        let range: HomeRange
        let currency: String
        let revision: Int
    }

    var body: some View {
        let data = HomeData(
            items: sortedForHome(store.ownedItems, sort),
            binders: store.binders,
            summary: store.portfolio,
            currency: store.selectedCurrency,
            privacy: store.privacyMode,
            history: history,
            range: range,
            realizedCents: realizedCents,
            counts: counts
        )
        let actions = HomeActions(
            onRange: { range = $0 },
            onOpen: { item in
                if item.isCard { selectedCard = CardRef(id: item.entry.catalogId) } else { selectedSealed = SealedRef(id: item.entry.catalogId) }
            },
            onOpenCard: { selectedCard = CardRef(id: $0) },
            onRemove: { store.removeItem($0) }
        )
        Group {
            switch Appearance.shared.style {
            case .bourse: BourseHome(data: data, actions: actions)
            case .vitrine: VitrineHome(data: data, actions: actions)
            case .classeur: ClasseurHome(data: data, actions: actions)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Obsidian.background)
        .refreshable { await sync() }
        .task { await sync() }
        .task(id: HistoryKey(range: range, currency: store.selectedCurrency, revision: store.revision)) { await loadFigures() }
        .onAppear { store.refreshPortfolio() }
        .sheet(item: $selectedCard) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .sheet(item: $selectedSealed) { ref in
            SealedDetailSheetView(sealedId: ref.id).environmentObject(store)
        }
    }

    private func sync() async {
        await store.syncPricesFromNetwork()
        if store.isCloudLoggedIn { await store.syncCloudCollection() }
    }

    /// Courbe, bénéfice réalisé et comptes des raccourcis : lus hors du fil principal.
    private func loadFigures() async {
        let ref = EngineRef(engine: store.engine)
        let days = range.days
        let currency = store.selectedCurrency
        let points = await runInBackground {
            (try? ref.engine.getPortfolioHistoryInCurrency(days: days, currency: currency)) ?? []
        }
        guard !Task.isCancelled else { return }
        history = points.count >= 2 && points.contains { $0.marketValueCents > 0 } ? points : []
        let realized = await runInBackground {
            ref.engine.convertEurCents(
                amountEurCents: (try? ref.engine.getPortfolioAnalytics())?.realizedProfitCents ?? 0, toCurrency: currency
            )
        }
        let next = await runInBackground {
            HomeCounts(
                wishlist: ((try? ref.engine.listWishlist()) ?? []).count,
                duplicates: ((try? ref.engine.listDuplicates()) ?? []).count,
                alerts: ((try? ref.engine.listPriceAlerts()) ?? []).count
            )
        }
        guard !Task.isCancelled else { return }
        realizedCents = realized
        counts = next
    }
}

// MARK: - Éléments communs

/// En-tête : recherche, marque au centre, alertes (point rouge quand un seuil est atteint).
struct HomeHeader: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation

    var body: some View {
        HStack {
            Button { nav.openSearch() } label: {
                Image(systemName: "magnifyingglass").frame(width: 44, height: 44)
            }
            .accessibilityLabel("Rechercher une carte ou un coffret (151, Pikachu, ETB…)")
            Spacer()
            HStack(spacing: 8) {
                PriceDexMark().frame(width: 28, height: 28)
                Text(verbatim: "Pépite").font(.app(size: 20, .bold)).tracking(-0.5)
            }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            Spacer()
            Button { nav.openInPlus(.alerts) } label: {
                Image(systemName: "bell")
                    .overlay(alignment: .topTrailing) {
                        if !store.alerts.isEmpty {
                            Circle().fill(Obsidian.danger).frame(width: 8, height: 8).offset(x: 2, y: -1)
                        }
                    }
                    .frame(width: 44, height: 44)
            }
            .accessibilityLabel("Alertes de prix")
        }
        .font(.system(size: 19, weight: .medium))
        .foregroundStyle(Obsidian.textPrimary)
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
    }
}

struct PrivacyButton: View {
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        Button { store.togglePrivacy() } label: {
            Image(systemName: store.privacyMode ? "eye.slash" : "eye")
                .font(.system(size: 18, weight: .medium))
                .foregroundStyle(Obsidian.textSecondary)
                .frame(width: 44, height: 44)
        }
        .accessibilityLabel("Mode discret")
    }
}

/// Texte « Valeur décroissante ⌄ » qui ouvre les ordres possibles.
struct SortMenu: View {
    @AppStorage(HomeSort.storageKey) private var sort = HomeSort.valueDesc

    var body: some View {
        Menu {
            Picker("Trier", selection: $sort) {
                ForEach(HomeSort.allCases) { Text(verbatim: $0.label).tag($0) }
            }
        } label: {
            HStack(spacing: 4) {
                Text(verbatim: sort.label).font(.app(.subheadline)).lineLimit(1)
                Image(systemName: "chevron.down").font(.system(size: 11, weight: .semibold))
            }
            .foregroundStyle(Obsidian.textSecondary)
            .padding(.horizontal, 12)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .accessibilityLabel("Trier")
        .accessibilityValue(Text(verbatim: sort.label))
    }
}

/// Périodes en texte simple, la choisie en gras ; toute la case est touchable.
struct RangeRow: View {
    let selected: HomeRange
    let onSelect: (HomeRange) -> Void

    var body: some View {
        HStack(spacing: 0) {
            ForEach(HomeRange.allCases) { range in
                let active = range == selected
                Button { onSelect(range) } label: {
                    Text(verbatim: range.label)
                        .font(.app(size: 14, active ? .bold : .medium))
                        .foregroundStyle(active ? Obsidian.textPrimary : Obsidian.textMuted)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
            }
        }
        .padding(.horizontal, 12)
    }
}

/// Seuils d'alerte atteints et premiers pas (masquables) ; rien quand il n'y a rien à dire.
struct HomeNotices: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation
    @AppStorage(PrefKeys.firstStepsHidden) private var firstStepsHidden = false
    @AppStorage(PrefKeys.firstScanDone) private var firstScanDone = false
    let counts: HomeCounts

    private var steps: [FirstStep] {
        [
            FirstStep(label: "Scanner une carte", done: firstScanDone) { nav.tab = 2 },
            FirstStep(label: "Ajouter une carte à ta collection", done: store.portfolio.totalItems > 0) { nav.openSearch() },
            FirstStep(label: "Ajouter une carte à tes souhaits", done: counts.wishlist > 0) { nav.openSearch() },
            FirstStep(label: "Créer une alerte de prix", done: counts.alerts > 0) { nav.openInPlus(.alerts) },
            FirstStep(label: "Activer la synchronisation", done: store.isCloudLoggedIn) { nav.showCloudSheet = true },
        ]
    }

    var body: some View {
        let steps = steps
        VStack(spacing: 12) {
            if !store.alerts.isEmpty { alertsReached }
            if !firstStepsHidden && steps.contains(where: { !$0.done }) {
                FirstStepsCard(steps: steps) { firstStepsHidden = true }
            }
        }
    }

    private var alertsReached: some View {
        Button { nav.openInPlus(.alerts) } label: {
            VStack(alignment: .leading, spacing: 3) {
                Text(store.alerts.count > 1 ? "\(store.alerts.count) alertes de cote atteintes" : "\(store.alerts.count) alerte de cote atteinte")
                    .font(.app(.headline))
                    .foregroundStyle(Obsidian.textPrimary)
                ForEach(store.alerts.prefix(2), id: \.alertId) { alert in
                    let price = formatMoney(alert.currentPriceCents, currency: alert.currency, hidden: store.privacyMode)
                    let threshold = formatMoney(alert.thresholdCents, currency: alert.currency, hidden: store.privacyMode)
                    Text("\(alert.cardName) : \(price) (seuil \(threshold))")
                        .font(.app(.footnote))
                        .foregroundStyle(Obsidian.textSecondary)
                        .lineLimit(1)
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Obsidian.surface)
            .clipShape(RoundedRectangle(cornerRadius: 16))
        }
        .buttonStyle(.plain)
    }
}

/// Bas de l'accueil : répartition, raccourcis, date des cotes.
struct HomeFooter: View {
    @EnvironmentObject var store: PriceDexStore
    @AppStorage(PrefKeys.cardGoals) private var goalsRaw = ""
    @AppStorage(PrefKeys.pinnedSet) private var pinnedSetId = ""
    let data: HomeData

    private var goals: Set<CardGoal> {
        Set(goalsRaw.split(separator: ",").compactMap { CardGoal(rawValue: String($0)) })
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            if data.summary.totalItems > 0 { AllocationSection(data: data) }
            HomeShortcuts(
                goals: goals, counts: data.counts,
                pinnedSetName: pinnedSetId.isEmpty ? nil : store.sets.first { $0.id == pinnedSetId }?.name
            )
            PriceDateLine()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Une barre découpée par part de valeur, puis les montants.
private struct AllocationSection: View {
    let data: HomeData

    var body: some View {
        let summary = data.summary
        let parts: [(id: Int, cents: Int64, opacity: Double)] = [
            (0, summary.singlesValueCents, 1), (1, summary.gradedValueCents, 0.5), (2, summary.sealedValueCents, 0.22),
        ]
        let shown = parts.filter { $0.cents > 0 }
        let total = shown.reduce(0) { $0 + Double($1.cents) }
        VStack(alignment: .leading, spacing: 14) {
            if total > 0 {
                GeometryReader { geo in
                    let width = max(geo.size.width - 3 * CGFloat(shown.count - 1), 0)
                    HStack(spacing: 3) {
                        ForEach(shown, id: \.id) { part in
                            Rectangle().fill(Obsidian.accent.opacity(part.opacity)).frame(width: width * Double(part.cents) / total)
                        }
                    }
                }
                .frame(height: 10)
                .clipShape(Capsule())
                .accessibilityHidden(true)
            }
            Grid(alignment: .leading, horizontalSpacing: 24, verticalSpacing: 14) {
                GridRow {
                    figure("Brutes", data.money(summary.singlesValueCents), dot: 1)
                    figure("Gradées", data.money(summary.gradedValueCents), dot: 0.5)
                }
                GridRow {
                    figure("Scellé", data.money(summary.sealedValueCents), dot: 0.22)
                    figure(
                        "Réalisé", data.privacy ? data.money(0) : formatGain(data.realizedCents, currency: data.currency),
                        color: data.privacy ? Obsidian.textPrimary : gainColor(data.realizedCents)
                    )
                }
            }
        }
    }

    private func figure(_ label: String, _ amount: String, dot: Double? = nil, color: Color = Obsidian.textPrimary) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            HStack(spacing: 6) {
                if let dot { Circle().fill(Obsidian.accent.opacity(dot)).frame(width: 9, height: 9) }
                uiText(label).font(.app(.subheadline)).foregroundStyle(Obsidian.textSecondary)
            }
            Text(verbatim: amount)
                .font(.app(.subheadline, .semibold)).monospacedDigit()
                .foregroundStyle(color)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

/// Date des cotes ; un tap relance l'actualisation.
private struct PriceDateLine: View {
    @EnvironmentObject var store: PriceDexStore

    private var text: String {
        if store.isSyncingPrices { return tr("Synchro…") }
        guard let day = store.priceFeedDay else { return tr("Pas encore de cotes. Touche pour les charger.") }
        return store.priceSyncFailed ? tr("Hors ligne, cotes du \(day)") : tr("Cotes du \(day)")
    }

    var body: some View {
        Button { Task { await store.syncPricesFromNetwork() } } label: {
            Text(verbatim: text)
                .font(.app(.footnote))
                .foregroundStyle(store.priceSyncFailed && !store.isSyncingPrices ? Obsidian.danger : Obsidian.textMuted)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Actualiser les cotes")
    }
}

/// Collection vide : inviter à ajouter une première carte.
struct EmptyCollection: View {
    @EnvironmentObject var nav: AppNavigation

    var body: some View {
        VStack(spacing: 10) {
            Text("Ta collection est prête").font(.app(.headline)).foregroundStyle(Obsidian.textPrimary)
            Text("Scanne ta première carte ou recherche-la parmi 55 000+ cartes (FR/EN/JP) et 4 200+ coffrets & scellés.")
                .font(.app(.subheadline))
                .foregroundStyle(Obsidian.textSecondary)
                .multilineTextAlignment(.center)
            Button("Ajouter ma première carte") { nav.openSearch() }.buttonStyle(PrimaryButtonStyle())
            Button { nav.showImportSheet = true } label: {
                Text("Importer ma collection")
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .frame(minHeight: 44)
            }
            .buttonStyle(.plain)
        }
        .padding(22)
        .frame(maxWidth: .infinity)
        .background(Obsidian.surface)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }
}
