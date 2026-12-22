import SwiftUI
import UserNotifications

@main
struct PriceDexApp: App {
    @StateObject private var store = PriceDexStore.shared
    @StateObject private var nav = AppNavigation.shared
    @Environment(\.scenePhase) private var scenePhase
    /// Apparence choisie dans Plus : clair par défaut.
    @AppStorage(themeDarkKey) private var themeDark = false

    init() {
        // Rapports de plantage locaux (MetricKit) : proposés à l'envoi au lancement suivant.
        CrashLog.shared.install()
        // Avant la fin du lancement, sinon la notification qui a ouvert l'app serait perdue.
        UNUserNotificationCenter.current().delegate = NotificationTaps.shared

        // Couleurs dynamiques : barres claires en mode clair, noires en mode sombre.
        let tab = UITabBarAppearance()
        tab.configureWithOpaqueBackground()
        tab.backgroundColor = ObsidianUI.navBackground
        tab.shadowColor = ObsidianUI.border
        UITabBar.appearance().standardAppearance = tab
        UITabBar.appearance().scrollEdgeAppearance = tab

        let nav = UINavigationBarAppearance()
        nav.configureWithOpaqueBackground()
        nav.backgroundColor = ObsidianUI.background
        nav.shadowColor = .clear
        nav.titleTextAttributes = [.foregroundColor: ObsidianUI.textPrimary]
        nav.largeTitleTextAttributes = [.foregroundColor: ObsidianUI.textPrimary]
        UINavigationBar.appearance().standardAppearance = nav
        UINavigationBar.appearance().scrollEdgeAppearance = nav
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(store)
                .environmentObject(nav)
                .preferredColorScheme(themeDark ? .dark : .light)
                .tint(Obsidian.accent)
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { PriceRefreshTask.schedule() }
        }
        .backgroundTask(.appRefresh(PriceRefreshTask.identifier)) {
            await PriceRefreshTask.schedule()
            await PriceDexStore.shared.syncPricesFromNetwork()
        }
    }
}

struct ContentView: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation
    @ObservedObject private var crashLog = CrashLog.shared
    @State private var crashReportToShare: String?
    @AppStorage(themeDarkKey) private var themeDark = false

    var body: some View {
        TabView(selection: $nav.tab) {
            PortfolioView(onSearch: { nav.openSearch() })
                .tabItem { Label("Accueil", systemImage: "chart.line.uptrend.xyaxis") }
                .tag(0)
            BinderGridView()
                .tabItem { Label("Collection", systemImage: "square.grid.2x2") }
                .tag(1)
            // Le Scanner, seul accès à l'appareil photo : rond plein dans la barre d'onglets.
            ScannerView()
                .tabItem {
                    Label {
                        Text("Scanner")
                    } icon: {
                        Image(uiImage: scannerTabImage(dark: themeDark)).renderingMode(.original)
                    }
                }
                .tag(2)
            // La recherche est dans l'onglet Collection ; ici, les hausses et baisses du marché.
            TrendsView()
                .tabItem { Label("Tendances", systemImage: "chart.bar.xaxis") }
                .tag(3)
            PlusView()
                .tabItem { Label("Plus", systemImage: "slider.horizontal.3") }
                .tag(4)
        }
        .overlay(alignment: .top) {
            if store.isInstallingCatalog {
                // Premier lancement : le catalogue complet s'installe pendant que l'app est utilisable.
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("Installation du catalogue (57 757 cartes)…")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(Obsidian.textPrimary)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(Capsule().fill(Obsidian.surfaceElevated))
                .overlay(Capsule().stroke(Obsidian.border, lineWidth: 1))
                .padding(.top, 4)
                .transition(.opacity)
            }
        }
        .alert("Catalogue", isPresented: Binding(
            get: { store.catalogError != nil },
            set: { if !$0 { store.catalogError = nil } }
        )) {
            Button("Réessayer") { store.retryCatalogInstall() }
            Button("Plus tard", role: .cancel) {}
        } message: {
            Text(store.catalogError ?? "")
        }
        .alert("Pépite s'est fermée", isPresented: Binding(
            get: { crashLog.pendingReport != nil && crashReportToShare == nil },
            set: { if !$0 && crashReportToShare == nil { crashLog.discard() } }
        )) {
            Button("Envoyer le rapport") {
                crashReportToShare = crashLog.pendingReport
                crashLog.discard()
            }
            Button("Ignorer", role: .cancel) { crashLog.discard() }
        } message: {
            Text("L'app s'est fermée de façon inattendue lors de ta dernière visite. Le rapport ne contient que des informations techniques, aucune donnée de ta collection.")
        }
        .sheet(isPresented: Binding(
            get: { crashReportToShare != nil },
            set: { if !$0 { crashReportToShare = nil } }
        )) {
            ShareTextSheet(text: crashReportToShare ?? "")
        }
        .alert("Ajout impossible", isPresented: Binding(
            get: { store.addCardError != nil },
            set: { if !$0 { store.addCardError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(store.addCardError ?? "")
        }
        .sheet(item: $nav.cardToOpen) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .sheet(isPresented: $nav.showCloudSheet) {
            CloudSyncSheetView().environmentObject(store)
        }
        .fullScreenCover(isPresented: $nav.showOnboarding) {
            OnboardingView { exit in
                nav.showOnboarding = false
                switch exit {
                case .home: nav.tab = 0
                case .scanner: nav.tab = 2
                case .search: nav.openSearch()
                }
            }
            .preferredColorScheme(themeDark ? .dark : .light)
        }
    }
}

// MARK: - Portfolio

enum PortfolioRange: String, CaseIterable, Identifiable {
    case week = "7J", month = "30J", quarter = "90J", year = "1A"
    var id: String { rawValue }
    var label: String.LocalizationValue {
        switch self { case .week: "7 j"; case .month: "30 j"; case .quarter: "90 j"; case .year: "1 an" }
    }
    var days: UInt32 {
        switch self { case .week: 7; case .month: 30; case .quarter: 90; case .year: 365 }
    }
}

struct PortfolioView: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation
    var onSearch: () -> Void = {}
    @State private var range: PortfolioRange = .month
    @State private var selectedCardId: String?
    @State private var gridMode = true
    /// Courbe dépliée d'office pour qui investit ou vend ; repliée sinon (la valeur reste affichée).
    @State private var chartOpened = false
    @State private var counts = HomeCounts()
    @AppStorage(PrefKeys.cardGoals) private var goalsRaw = ""
    @AppStorage(PrefKeys.firstStepsHidden) private var firstStepsHidden = false
    @AppStorage(PrefKeys.firstScanDone) private var firstScanDone = false
    @AppStorage(PrefKeys.pinnedSet) private var pinnedSetId = ""

    private var goals: Set<CardGoal> {
        Set(goalsRaw.split(separator: ",").compactMap { CardGoal(rawValue: String($0)) })
    }

    private var chartExpanded: Bool {
        chartOpened || goals.isEmpty || goals.contains(.invest) || goals.contains(.sell)
    }

    private let columns = [
        GridItem(.flexible(), spacing: 8),
        GridItem(.flexible(), spacing: 8),
        GridItem(.flexible(), spacing: 8),
    ]

    /// Vraie courbe historique calculée depuis `price_quotes` en SQLite dans la devise sélectionnée.
    private var history: [FfiPortfolioPoint] {
        (try? store.engine.getPortfolioHistoryInCurrency(days: range.days, currency: store.selectedCurrency)) ?? []
    }

    /// `nil` sans historique réel (moins de 2 points, ou que des zéros) : on n'invente pas de courbe.
    private func series(_ pts: [FfiPortfolioPoint]) -> [Double]? {
        let divisor: Double = store.selectedCurrency == "JPY" ? 1.0 : 100.0
        let vals = pts.map { Double($0.marketValueCents) / divisor }
        guard vals.count >= 2, vals.contains(where: { $0 > 0 }) else { return nil }
        return vals
    }

    /// Variation sur la période si l'historique existe, sinon depuis l'achat.
    private func change(_ pts: [FfiPortfolioPoint], hasCurve: Bool) -> (cents: Int64, pct: Double, label: String) {
        if hasCurve, let first = pts.first?.marketValueCents, let last = pts.last?.marketValueCents, first > 0 {
            return (last - first, Double(last - first) * 100 / Double(first), tr(range.label))
        }
        return (store.portfolio.unrealizedPnlCents, Double(store.portfolio.roiPercent), tr("depuis l'achat"))
    }

    private var sortedEntries: [FfiPortfolioEntry] {
        store.portfolio.entries.sorted { $0.totalMarketValueCents > $1.totalMarketValueCents }
    }

    var body: some View {
        let pts = history
        let curve = series(pts)
        let delta = change(pts, hasCurve: curve != nil)
        let up = delta.cents >= 0

        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    header

                    // Recherche rapide : ouvre l'onglet Recherche.
                    Button(action: onSearch) {
                        HStack(spacing: 10) {
                            Image(systemName: "magnifyingglass").foregroundStyle(Obsidian.textMuted)
                            Text("Chercher une carte ou un coffret")
                                .font(.subheadline)
                                .foregroundStyle(Obsidian.textMuted)
                            Spacer()
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)
                        .background(Obsidian.surface)
                        .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)

                    // Valeur en grand et variation
                    VStack(alignment: .leading, spacing: 2) {
                        Text(formatMoney(store.portfolio.totalMarketValueCents, currency: store.selectedCurrency, hidden: store.privacyMode))
                            .font(.system(size: 38, weight: .bold))
                            .tracking(-1)
                            .monospacedDigit()
                            .foregroundStyle(Obsidian.textPrimary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                        HStack(spacing: 0) {
                            Text(verbatim: store.privacyMode ? "••••" : "\(up ? "+" : "")\(formatMoney(delta.cents, currency: store.selectedCurrency)) (\(String(format: "%@%.1f %%", locale: AppLanguage.locale, up ? "+" : "", delta.pct)))")
                                .fontWeight(.semibold)
                                .monospacedDigit()
                                .foregroundStyle(store.privacyMode ? Obsidian.textMuted : (up ? Obsidian.gain : Obsidian.danger))
                            Text(" · \(delta.label)")
                                .foregroundStyle(Obsidian.textMuted)
                        }
                        .font(.subheadline)
                    }
                    .padding(.top, 4)

                    HomeShortcuts(goals: goals, counts: counts, pinnedSetName: pinnedSetName)

                    // Courbe pleine largeur et périodes : seulement sur un historique réel.
                    if !chartExpanded {
                        Button("Voir la courbe") { withAnimation { chartOpened = true } }
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Obsidian.textSecondary)
                    } else if let points = curve {
                        PortfolioSparkline(points: points, color: Obsidian.accent, baseline: Obsidian.border)
                            .frame(height: 110)
                        HStack {
                            ForEach(PortfolioRange.allCases) { r in
                                let active = range == r
                                Button { range = r } label: {
                                    Text(tr(r.label))
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(active ? Obsidian.textPrimary : Obsidian.textMuted)
                                        .padding(.horizontal, 16)
                                        .padding(.vertical, 8)
                                        .background(active ? Obsidian.surface : Color.clear)
                                        .clipShape(Capsule())
                                }
                                .buttonStyle(.plain)
                                .accessibilityAddTraits(active ? .isSelected : [])
                                if r != PortfolioRange.allCases.last { Spacer() }
                            }
                        }
                    } else {
                        Text("Pas encore d'historique : la courbe apparaît après quelques jours de cotes.")
                            .font(.footnote)
                            .foregroundStyle(Obsidian.textSecondary)
                    }

                    // Répartition, à plat
                    VStack(spacing: 0) {
                        Divider().overlay(Obsidian.borderSubtle)
                        HStack {
                            AllocationColumn(label: "Brutes", cents: store.portfolio.singlesValueCents)
                            Spacer()
                            AllocationColumn(label: "Gradées", cents: store.portfolio.gradedValueCents)
                            Spacer()
                            AllocationColumn(label: "Scellé", cents: store.portfolio.sealedValueCents)
                            // 0 = aucun volume de ventes connu : on n'affiche pas de score inventé.
                            if store.portfolio.averageLiquidityScore > 0 {
                                Spacer()
                                VStack(alignment: .leading, spacing: 1) {
                                    Text("Liquidité").font(.caption).foregroundStyle(Obsidian.textMuted)
                                    Text("\(store.portfolio.averageLiquidityScore)/100")
                                        .font(.subheadline.weight(.semibold)).monospacedDigit()
                                        .foregroundStyle(Obsidian.textPrimary)
                                }
                            }
                        }
                        .padding(.vertical, 12)
                        Divider().overlay(Obsidian.borderSubtle)
                    }

                    // Alertes
                    if !store.alerts.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(store.alerts.count > 1 ? "\(store.alerts.count) alertes atteintes" : "1 alerte atteinte")
                                .font(.subheadline.weight(.bold))
                                .foregroundStyle(Obsidian.textPrimary)
                            ForEach(store.alerts, id: \.alertId) { alert in
                                HStack {
                                    Text(alert.cardName).font(.footnote).foregroundStyle(Obsidian.textSecondary).lineLimit(1)
                                    Spacer()
                                    Text(formatMoney(alert.currentPriceCents, currency: alert.currency, hidden: store.privacyMode))
                                        .font(.footnote.weight(.semibold)).monospacedDigit()
                                        .foregroundStyle(Obsidian.textPrimary)
                                }
                            }
                        }
                        .padding(14)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Obsidian.surface)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                    }

                    // Premiers pas (facultatifs, masquables) : sans classement ni points.
                    if !firstStepsHidden && firstSteps.contains(where: { !$0.done }) {
                        FirstStepsCard(steps: firstSteps) { firstStepsHidden = true }
                    }

                    // Ma collection : grande galerie 3 colonnes, triée par valeur
                    HStack(alignment: .bottom) {
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Ma collection")
                                .font(.title3.weight(.bold))
                                .foregroundStyle(Obsidian.textPrimary)
                            Text(store.portfolio.totalItems > 1 ? "\(Int(store.portfolio.totalItems)) objets · triés par valeur" : "\(Int(store.portfolio.totalItems)) objet")
                                .font(.caption)
                                .foregroundStyle(Obsidian.textMuted)
                        }
                        Spacer()
                        HStack(spacing: 16) {
                            Button { gridMode = true } label: {
                                Image(systemName: "square.grid.2x2")
                                    .foregroundStyle(gridMode ? Obsidian.textPrimary : Obsidian.textMuted)
                            }
                            .accessibilityLabel("Galerie")
                            .accessibilityAddTraits(gridMode ? .isSelected : [])
                            Button { gridMode = false } label: {
                                Image(systemName: "list.bullet")
                                    .foregroundStyle(gridMode ? Obsidian.textMuted : Obsidian.textPrimary)
                            }
                            .accessibilityLabel("Liste")
                            .accessibilityAddTraits(gridMode ? [] : .isSelected)
                        }
                        .font(.system(size: 18, weight: .medium))
                    }
                    .padding(.top, 6)

                    if sortedEntries.isEmpty {
                        VStack(spacing: 10) {
                            Text("Ta collection est prête")
                                .font(.headline).foregroundStyle(Obsidian.textPrimary)
                            Text("Cherche une carte ou scanne-la pour l'ajouter et suivre sa cote.")
                                .font(.footnote).foregroundStyle(Obsidian.textSecondary)
                                .multilineTextAlignment(.center)
                            Button("Ajouter ma première carte", action: onSearch)
                                .buttonStyle(PrimaryButtonStyle())
                        }
                        .padding(22)
                        .frame(maxWidth: .infinity)
                        .background(Obsidian.surface)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                    } else if gridMode {
                        LazyVGrid(columns: columns, spacing: 8) {
                            ForEach(sortedEntries, id: \.entryId) { entry in
                                galleryTile(entry)
                            }
                        }
                    } else {
                        LazyVStack(spacing: 0) {
                            ForEach(sortedEntries, id: \.entryId) { entry in
                                listRow(entry)
                                Divider().overlay(Obsidian.borderSubtle)
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 24)
            }
            .background(Obsidian.background)
            .toolbar(.hidden, for: .navigationBar)
            .sheet(isPresented: Binding(
                get: { selectedCardId != nil },
                set: { if !$0 { selectedCardId = nil } }
            )) {
                if let id = selectedCardId {
                    CardDetailSheetView(cardId: id).environmentObject(store)
                }
            }
            .refreshable {
                await store.syncPricesFromNetwork()
                if store.isCloudLoggedIn { await store.syncCloudCollection() }
            }
            .task {
                await store.syncPricesFromNetwork()
                if store.isCloudLoggedIn { await store.syncCloudCollection() }
            }
            .onAppear {
                store.refreshPortfolio()
                refreshCounts()
            }
            .onChange(of: store.portfolio) { _, _ in refreshCounts() }
            .onChange(of: selectedCardId) { _, id in if id == nil { refreshCounts() } }
        }
    }

    private var pinnedSetName: String? {
        pinnedSetId.isEmpty ? nil : store.sets.first { $0.id == pinnedSetId }?.name
    }

    private var firstSteps: [FirstStep] {
        [
            FirstStep(label: "Scanner une carte", done: firstScanDone) { nav.tab = 2 },
            FirstStep(label: "Ajouter une carte à ta collection", done: store.portfolio.totalItems > 0, action: onSearch),
            FirstStep(label: "Ajouter une carte à tes souhaits", done: counts.wishlist > 0, action: onSearch),
            FirstStep(label: "Créer une alerte de prix", done: counts.alerts > 0) { nav.openInPlus(.alerts) },
            FirstStep(label: "Activer la synchronisation", done: store.isCloudLoggedIn) { nav.showCloudSheet = true },
        ]
    }

    private func refreshCounts() {
        counts = HomeCounts(
            wishlist: ((try? store.engine.listWishlist()) ?? []).count,
            duplicates: ((try? store.engine.listDuplicates()) ?? []).count,
            alerts: ((try? store.engine.listPriceAlerts()) ?? []).count
        )
    }

    /// En-tête : logo + date des cotes (un tap rafraîchit), devise, Discret et Cloud à droite.
    private var header: some View {
        HStack(spacing: 10) {
            Button {
                Task { await store.syncPricesFromNetwork() }
            } label: {
                HStack(spacing: 10) {
                    PriceDexMark()
                        .frame(width: 28, height: 28)
                        .accessibilityLabel("Pépite")
                    if store.isSyncingPrices {
                        ProgressView().controlSize(.small)
                    } else {
                        Text("Cotes du \(store.shortPriceFeedDate)")
                            .font(.footnote)
                            .foregroundStyle(Obsidian.textMuted)
                    }
                }
            }
            .buttonStyle(.plain)
            Spacer()
            Menu {
                ForEach(["EUR", "USD", "CHF", "GBP", "JPY", "CAD"], id: \.self) { cur in
                    Button {
                        store.setCurrency(cur)
                    } label: {
                        Label(cur, systemImage: store.selectedCurrency == cur ? "checkmark" : "")
                    }
                }
            } label: {
                Text(store.selectedCurrency)
                    .font(.caption.weight(.bold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .padding(.horizontal, 9)
                    .padding(.vertical, 5)
                    .background(Obsidian.surface)
                    .clipShape(Capsule())
            }
            Button {
                store.togglePrivacy()
            } label: {
                Image(systemName: store.privacyMode ? "eye.slash" : "eye")
                    .foregroundStyle(Obsidian.textPrimary)
            }
            .accessibilityLabel("Mode discret")
            Button {
                nav.showCloudSheet = true
            } label: {
                Image(systemName: store.isCloudLoggedIn ? "checkmark.icloud" : "icloud")
                    .foregroundStyle(store.isCloudLoggedIn ? Obsidian.gain : Obsidian.textPrimary)
            }
            .accessibilityLabel("Synchronisation cloud")
        }
        .font(.system(size: 18, weight: .medium))
    }

    private func artwork(for entry: FfiPortfolioEntry) -> (name: String, url: String?) {
        if let card = store.ownedCardIndex[entry.catalogId] {
            return (card.name, card.imageUrl)
        }
        if let box = store.sealedIndex[entry.catalogId] {
            return (box.name, sealedImageUrl(box.id))
        }
        return (entry.catalogId, nil)
    }

    private func galleryTile(_ entry: FfiPortfolioEntry) -> some View {
        let art = artwork(for: entry)
        let isCard = entry.itemKind == "card"
        let pnlUp = (entry.unrealizedPnlCents ?? 0) >= 0
        // Le fond fixe le format carte (63×88) ; l'image le remplit sans le déformer.
        return Obsidian.surfaceElevated
            .aspectRatio(63.0 / 88.0, contentMode: .fit)
            .overlay {
                if let s = art.url, let u = URL(string: s) {
                    AsyncImage(url: u) { phase in
                        if case .success(let img) = phase {
                            img.resizable().scaledToFill()
                        } else {
                            Text(art.name)
                                .font(.caption2).foregroundStyle(Obsidian.textMuted)
                                .multilineTextAlignment(.center).padding(6)
                        }
                    }
                } else {
                    Text(art.name)
                        .font(.caption2).foregroundStyle(Obsidian.textMuted)
                        .multilineTextAlignment(.center).padding(6)
                }
            }
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
        .overlay(alignment: .topLeading) {
            if entry.quantity > 1 || !isCard {
                Text([isCard ? nil : "BOX", entry.quantity > 1 ? "×\(entry.quantity)" : nil].compactMap { $0 }.joined(separator: " "))
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .padding(.horizontal, 5).padding(.vertical, 2)
                    .background(Obsidian.background.opacity(0.85))
                    .clipShape(RoundedRectangle(cornerRadius: 6))
                    .padding(5)
            }
        }
        .overlay(alignment: .bottomTrailing) {
            HStack(spacing: 4) {
                Text(store.privacyMode ? "••••" : formatMoney(entry.totalMarketValueCents, currency: store.selectedCurrency))
                    .font(.system(size: 11, weight: .bold)).monospacedDigit()
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(1)
                Circle().fill(pnlUp ? Obsidian.gain : Obsidian.danger).frame(width: 6, height: 6)
            }
            .padding(.horizontal, 6).padding(.vertical, 3)
            .background(Obsidian.background.opacity(0.85))
            .clipShape(RoundedRectangle(cornerRadius: 7))
            .padding(5)
        }
        .contentShape(RoundedRectangle(cornerRadius: 10))
        .onTapGesture { if isCard { selectedCardId = entry.catalogId } }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(verbatim: "\(art.name), \(store.privacyMode ? tr("montant masqué") : formatMoney(entry.totalMarketValueCents, currency: store.selectedCurrency))"))
    }

    private func listRow(_ entry: FfiPortfolioEntry) -> some View {
        let art = artwork(for: entry)
        return HStack(spacing: 12) {
            CardThumb(url: art.url, width: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(art.name)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(1)
                Text("×\(entry.quantity)")
                    .font(.caption).foregroundStyle(Obsidian.textMuted)
            }
            Spacer()
            VStack(alignment: .trailing, spacing: 2) {
                Text(formatMoney(entry.totalMarketValueCents, currency: store.selectedCurrency, hidden: store.privacyMode))
                    .font(.subheadline.weight(.bold)).monospacedDigit()
                    .foregroundStyle(Obsidian.textPrimary)
                if let pnl = entry.unrealizedPnlCents {
                    Text(store.privacyMode ? "•••" : "\(pnl >= 0 ? "+" : "")\(formatMoney(pnl, currency: store.selectedCurrency))")
                        .font(.caption).monospacedDigit()
                        .foregroundStyle(store.privacyMode ? Obsidian.textMuted : (pnl >= 0 ? Obsidian.gain : Obsidian.danger))
                }
            }
        }
        .padding(.vertical, 10)
        .contentShape(Rectangle())
        .onTapGesture { if entry.itemKind == "card" { selectedCardId = entry.catalogId } }
    }
}

private struct AllocationColumn: View {
    @EnvironmentObject var store: PriceDexStore
    let label: String
    let cents: Int64

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            uiText(label).font(.caption).foregroundStyle(Obsidian.textMuted)
            Text(formatMoney(cents, currency: store.selectedCurrency, hidden: store.privacyMode))
                .font(.subheadline.weight(.semibold)).monospacedDigit()
                .foregroundStyle(Obsidian.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
    }
}

/// Visuel d'un coffret : identifiant TCGplayer en fin d'id (même règle que sur Android).
func sealedImageUrl(_ sealedId: String) -> String? {
    guard let tail = sealedId.split(separator: "-").last, tail.count >= 4, tail.allSatisfy(\.isNumber) else { return nil }
    return "https://tcgplayer-cdn.tcgplayer.com/product/\(tail)_in_400x400.jpg"
}

struct CardThumb: View {
    let url: String?
    var width: CGFloat = 44

    var body: some View {
        Group {
            if let s = url, let u = URL(string: s) {
                AsyncImage(url: u) { phase in
                    if case .success(let img) = phase {
                        img.resizable().scaledToFill()
                    } else {
                        Obsidian.surfaceElevated
                    }
                }
            } else {
                Obsidian.surfaceElevated
            }
        }
        .frame(width: width, height: width * 88 / 63)
        .clipShape(RoundedRectangle(cornerRadius: 6))
        .overlay(RoundedRectangle(cornerRadius: 6).stroke(Obsidian.border, lineWidth: 0.5))
    }
}
