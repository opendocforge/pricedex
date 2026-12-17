import SwiftUI

@main
struct PriceDexApp: App {
    @StateObject private var store = PriceDexStore()

    init() {
        let tab = UITabBarAppearance()
        tab.configureWithOpaqueBackground()
        tab.backgroundColor = UIColor(Obsidian.navBackground)
        tab.shadowColor = UIColor(Obsidian.border)
        UITabBar.appearance().standardAppearance = tab
        UITabBar.appearance().scrollEdgeAppearance = tab

        let nav = UINavigationBarAppearance()
        nav.configureWithOpaqueBackground()
        nav.backgroundColor = UIColor(Obsidian.background)
        nav.shadowColor = .clear
        nav.titleTextAttributes = [.foregroundColor: UIColor(Obsidian.textPrimary)]
        nav.largeTitleTextAttributes = [.foregroundColor: UIColor(Obsidian.textPrimary)]
        UINavigationBar.appearance().standardAppearance = nav
        UINavigationBar.appearance().scrollEdgeAppearance = nav
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(store)
                .preferredColorScheme(.dark)
                .tint(Obsidian.gold)
        }
    }
}

struct ContentView: View {
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        TabView {
            PortfolioView()
                .tabItem { Label("Accueil", systemImage: "chart.line.uptrend.xyaxis") }
            BinderGridView()
                .tabItem { Label("Collection", systemImage: "square.grid.2x2") }
            ScannerView()
                .tabItem { Label("Scanner", systemImage: "viewfinder") }
            CatalogView()
                .tabItem { Label("Recherche", systemImage: "magnifyingglass") }
            TradeView()
                .tabItem { Label("Plus", systemImage: "slider.horizontal.3") }
        }
        .alert("Ajout impossible", isPresented: Binding(
            get: { store.addCardError != nil },
            set: { if !$0 { store.addCardError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(store.addCardError ?? "")
        }
    }
}

// MARK: - Portfolio

enum PortfolioRange: String, CaseIterable, Identifiable {
    case week = "7J", month = "30J", quarter = "90J", year = "1A"
    var id: String { rawValue }
    var days: UInt32 {
        switch self { case .week: 7; case .month: 30; case .quarter: 90; case .year: 365 }
    }
}

struct PortfolioView: View {
    @EnvironmentObject var store: PriceDexStore
    @State private var range: PortfolioRange = .month
    @State private var showCloudSheet = false

    private var roi: Double { Double(store.portfolio.roiPercent) }
    private var trendColor: Color { roi >= 0 ? Obsidian.emerald : Obsidian.danger }

    /// Vraie courbe historique calculée depuis `price_quotes` en SQLite dans la devise sélectionnée.
    /// `nil` sans historique réel (moins de 2 points, ou que des zéros) : on n'invente pas de courbe.
    private var series: [Double]? {
        let divisor: Double = store.selectedCurrency == "JPY" ? 1.0 : 100.0
        let pts = (try? store.engine.getPortfolioHistoryInCurrency(days: range.days, currency: store.selectedCurrency)) ?? []
        let vals = pts.map { Double($0.marketValueCents) / divisor }
        guard vals.count >= 2, vals.contains(where: { $0 > 0 }) else { return nil }
        return vals
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    // Valeur totale
                    VStack(alignment: .leading, spacing: 6) {
                        SectionLabel(text: "Valeur du portefeuille · Cotes \(store.shortPriceFeedDate)")
                        Text(formatMoney(store.portfolio.totalMarketValueCents, currency: store.selectedCurrency, hidden: store.privacyMode))
                            .font(.system(size: 40, weight: .semibold, design: .rounded))
                            .monospacedDigit()
                            .foregroundStyle(Obsidian.textPrimary)
                        HStack(spacing: 8) {
                            StatusPill(
                                text: store.privacyMode ? "Discret" : String(format: "%@%.1f %%", roi >= 0 ? "+" : "", roi),
                                color: store.privacyMode ? Obsidian.textSecondary : trendColor
                            )
                            Text("\(formatMoney(store.portfolio.unrealizedPnlCents, currency: store.selectedCurrency, hidden: store.privacyMode)) latent")
                                .font(.footnote)
                                .foregroundStyle(Obsidian.textSecondary)
                        }
                    }

                    // Courbe : seulement sur un historique réel. Sans historique, la période
                    // ne changerait rien, donc on n'affiche que l'état vide.
                    HairlineCard {
                        if let points = series {
                            PortfolioSparkline(points: points, color: trendColor)
                                .frame(height: 140)
                            Picker("Période", selection: $range) {
                                ForEach(PortfolioRange.allCases) { Text($0.rawValue).tag($0) }
                            }
                            .pickerStyle(.segmented)
                        } else {
                            Text("Pas encore d'historique : la courbe apparaît après quelques jours de cotes.")
                                .font(.footnote)
                                .foregroundStyle(Obsidian.textSecondary)
                        }
                    }

                    // Alertes
                    if !store.alerts.isEmpty {
                        SectionLabel(text: "Alertes de prix")
                        HairlineCard {
                            ForEach(store.alerts, id: \.alertId) { alert in
                                HStack {
                                    Image(systemName: "bell.badge.fill").foregroundStyle(Obsidian.gold)
                                    Text(alert.catalogId).font(.subheadline).foregroundStyle(Obsidian.textPrimary)
                                    Spacer()
                                    Text(formatMoney(alert.currentPriceCents, currency: alert.currency, hidden: store.privacyMode))
                                        .font(.subheadline.weight(.semibold)).monospacedDigit()
                                        .foregroundStyle(Obsidian.gold)
                                }
                            }
                        }
                    }

                    // Répartition
                    SectionLabel(text: "Répartition")
                    HairlineCard {
                        AllocationRow(icon: "rectangle.portrait", label: "Cartes brutes",
                                      cents: store.portfolio.singlesValueCents, currency: store.selectedCurrency,
                                      hidden: store.privacyMode, color: Obsidian.emerald)
                        Divider().overlay(Obsidian.border)
                        AllocationRow(icon: "checkmark.seal", label: "Cartes gradées",
                                      cents: store.portfolio.gradedValueCents, currency: store.selectedCurrency,
                                      hidden: store.privacyMode, color: Obsidian.gold)
                        Divider().overlay(Obsidian.border)
                        AllocationRow(icon: "shippingbox", label: "Produits scellés",
                                      cents: store.portfolio.sealedValueCents, currency: store.selectedCurrency,
                                      hidden: store.privacyMode, color: Obsidian.textSecondary)
                    }

                    // 0 = aucun volume de ventes connu : on n'affiche pas de score inventé.
                    if store.portfolio.averageLiquidityScore > 0 {
                        HairlineCard {
                            HStack {
                                Image(systemName: "drop.fill").foregroundStyle(Obsidian.emerald)
                                Text("Liquidité moyenne").foregroundStyle(Obsidian.textSecondary)
                                Spacer()
                                Text("\(store.portfolio.averageLiquidityScore) / 100")
                                    .monospacedDigit().foregroundStyle(Obsidian.textPrimary)
                            }
                            .font(.subheadline)
                        }
                    }
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .navigationTitle("PriceDex")
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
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
                            .foregroundStyle(Obsidian.gold)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(Obsidian.goldTint)
                            .clipShape(Capsule())
                    }
                    Button {
                        store.togglePrivacy()
                    } label: {
                        Image(systemName: store.privacyMode ? "eye.slash.fill" : "eye")
                            .foregroundStyle(store.privacyMode ? Obsidian.gold : Obsidian.textSecondary)
                    }
                    Button {
                        showCloudSheet = true
                    } label: {
                        Image(systemName: store.isCloudLoggedIn ? "checkmark.icloud.fill" : "icloud")
                            .foregroundStyle(store.isCloudLoggedIn ? Obsidian.emerald : Obsidian.textSecondary)
                    }
                    Button {
                        Task { await store.syncPricesFromNetwork() }
                    } label: {
                        if store.isSyncingPrices {
                            ProgressView().tint(Obsidian.gold)
                        } else {
                            Image(systemName: "arrow.clockwise")
                        }
                    }
                }
            }
            .sheet(isPresented: $showCloudSheet) {
                CloudSyncSheetView().environmentObject(store)
            }
            .refreshable {
                await store.syncPricesFromNetwork()
                if store.isCloudLoggedIn { await store.syncCloudCollection() }
            }
            .task {
                await store.syncPricesFromNetwork()
                if store.isCloudLoggedIn { await store.syncCloudCollection() }
            }
            .onAppear { store.refreshPortfolio() }
        }
    }
}

private struct AllocationRow: View {
    let icon: String
    let label: String
    let cents: Int64
    let currency: String
    let hidden: Bool
    let color: Color

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 14, weight: .medium))
                .foregroundStyle(color)
                .frame(width: 32, height: 32)
                .background(color.opacity(0.12))
                .clipShape(RoundedRectangle(cornerRadius: 8))
            Text(label).font(.subheadline).foregroundStyle(Obsidian.textPrimary)
            Spacer()
            Text(formatMoney(cents, currency: currency, hidden: hidden))
                .font(.subheadline.weight(.semibold)).monospacedDigit()
                .foregroundStyle(Obsidian.textPrimary)
        }
    }
}

// MARK: - Catalogue

struct CatalogView: View {
    @EnvironmentObject var store: PriceDexStore
    @State private var selectedCardId: String?

    private let games: [(String?, String)] = [
        (nil, "Tous"),
        ("pokemon", "Pokémon"),
        ("one_piece", "One Piece"),
        ("lorcana", "Lorcana")
    ]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 10) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(games, id: \.1) { code, label in
                                let active = store.selectedGame == code
                                Button {
                                    store.setGame(code)
                                } label: {
                                    Text(label)
                                        .font(.caption.weight(active ? .semibold : .regular))
                                        .foregroundStyle(active ? Obsidian.gold : Obsidian.textSecondary)
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 6)
                                        .background(active ? Obsidian.goldTint : Obsidian.surface)
                                        .overlay(RoundedRectangle(cornerRadius: 9).stroke(active ? Obsidian.gold : Obsidian.border, lineWidth: 1))
                                        .clipShape(RoundedRectangle(cornerRadius: 9))
                                }
                            }
                        }
                    }

                    LazyVStack(spacing: 8) {
                        ForEach(store.cards, id: \.id) { card in
                            HStack(spacing: 12) {
                                CardThumb(url: card.imageUrl)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(card.nameFr)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Obsidian.textPrimary)
                                        .lineLimit(1)
                                    Text("\(card.number) · \(card.rarity)")
                                        .font(.caption)
                                        .foregroundStyle(Obsidian.textMuted)
                                        .lineLimit(1)
                                    if let price = card.marketPriceEurCents {
                                        HStack(spacing: 6) {
                                            Text(formatEuro(price))
                                                .font(.subheadline.weight(.semibold)).monospacedDigit()
                                                .foregroundStyle(Obsidian.textPrimary)
                                            Text("Cardmarket")
                                                .font(.caption2).foregroundStyle(Obsidian.textMuted)
                                        }
                                    }
                                }
                                Spacer()
                                Button { store.addCard(card) } label: {
                                    Image(systemName: "plus")
                                        .font(.system(size: 14, weight: .bold))
                                        .foregroundStyle(Obsidian.gold)
                                        .frame(width: 34, height: 34)
                                        .background(Obsidian.goldTint)
                                        .clipShape(RoundedRectangle(cornerRadius: 9))
                                }
                            }
                            .padding(10)
                            .background(Obsidian.surface)
                            .overlay(RoundedRectangle(cornerRadius: 12).stroke(Obsidian.border, lineWidth: 1))
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                            .onTapGesture { selectedCardId = card.id }
                        }
                    }
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .searchable(text: Binding(
                get: { store.searchQuery },
                set: { store.search($0) }
            ), prompt: "Dracaufeu, Luffy, Elsa, 199/165…")
            .navigationTitle("Catalogue")
            .sheet(isPresented: Binding(
                get: { selectedCardId != nil },
                set: { if !$0 { selectedCardId = nil } }
            )) {
                if let id = selectedCardId {
                    CardDetailSheetView(cardId: id).environmentObject(store)
                }
            }
        }
    }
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

// MARK: - Échange

struct TradeView: View {
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        let mine = store.trade.myTotalCents
        let partner = store.trade.partnerTotalCents
        let delta = partner - mine

        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack {
                        SectionLabel(text: "Salon")
                        Spacer()
                        StatusPill(text: store.trade.roomCode, color: Obsidian.gold)
                    }

                    HairlineCard {
                        HStack(alignment: .top) {
                            VStack(alignment: .leading, spacing: 12) {
                                TradeSide(label: "Mon côté", cents: mine)
                                TradeSide(label: "Partenaire", cents: partner)
                            }
                            Spacer()
                            if let qr = store.tradeQrUri {
                                QrCodeImageView(content: qr, size: 104)
                                    .padding(6)
                                    .background(Color.white)
                                    .clipShape(RoundedRectangle(cornerRadius: 10))
                            }
                        }
                        Divider().overlay(Obsidian.border)
                        HStack {
                            Image(systemName: delta >= 0 ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                                .foregroundStyle(delta >= 0 ? Obsidian.emerald : Obsidian.danger)
                            Text(store.trade.verdict)
                                .font(.subheadline.weight(.medium))
                                .foregroundStyle(Obsidian.textPrimary)
                        }
                        if mine > 0 || partner > 0 {
                            Button {
                                store.completeCurrentTrade()
                            } label: {
                                Label("Finaliser & transférer", systemImage: "checkmark.seal.fill")
                                    .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(GoldButtonStyle())
                        }
                    }

                    HStack(spacing: 10) {
                        Button {
                            store.addTradeItem(side: "mine", catalogId: "pkmn-sv03.5-199", name: "Dracaufeu ex", cents: 19800)
                        } label: { Label("Ma carte", systemImage: "plus").frame(maxWidth: .infinity) }
                        .buttonStyle(GoldButtonStyle())

                        Button {
                            store.addTradeItem(side: "partner", catalogId: "sealed-sv3pt5-etb-fr", name: "ETB 151 FR", cents: 13200)
                        } label: { Label("Partenaire", systemImage: "plus").frame(maxWidth: .infinity) }
                        .buttonStyle(GhostButtonStyle())
                    }

                    if !store.tradeHistory.isEmpty {
                        SectionLabel(text: "Journal des échanges")
                        ForEach(store.tradeHistory.prefix(5), id: \.id) { rec in
                            HairlineCard(padding: 12) {
                                HStack {
                                    Text(rec.roomCode).font(.caption.bold()).foregroundStyle(Obsidian.gold)
                                    Spacer()
                                    Text("\(formatEuro(rec.myTotalCents)) ⇄ \(formatEuro(rec.partnerTotalCents))")
                                        .font(.caption).foregroundStyle(Obsidian.emeraldBright)
                                }
                                Text("Reçu : \(rec.partnerSummary)")
                                    .font(.caption).foregroundStyle(Obsidian.textSecondary).lineLimit(1)
                            }
                        }
                    }
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .navigationTitle("Échange")
        }
    }
}

private struct TradeSide: View {
    let label: String
    let cents: Int64
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundStyle(Obsidian.textMuted)
            Text(formatEuro(cents))
                .font(.system(size: 22, weight: .semibold, design: .rounded)).monospacedDigit()
                .foregroundStyle(Obsidian.textPrimary)
        }
    }
}
