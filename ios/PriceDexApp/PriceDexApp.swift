import SwiftUI

@main
struct PriceDexApp: App {
    @StateObject private var store = PriceDexStore()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(store)
        }
    }
}

struct ContentView: View {
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        TabView {
            PortfolioView()
                .tabItem { Label("Portfolio", systemImage: "chart.line.uptrend.xyaxis") }
            BinderGridView()
                .tabItem { Label("Classeur", systemImage: "square.grid.3x3.fill") }
            ScannerView()
                .tabItem { Label("Scanner", systemImage: "camera.viewfinder") }
            CatalogView()
                .tabItem { Label("Catalogue", systemImage: "magnifyingglass") }
            TradeView()
                .tabItem { Label("Échange", systemImage: "arrow.left.arrow.right") }
        }
    }
}

struct PortfolioView: View {
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        NavigationStack {
            List {
                if !store.alerts.isEmpty {
                    Section("Alertes de prix") {
                        ForEach(store.alerts, id: \.alertId) { alert in
                            Text("🔔 \(alert.catalogId) : \(formatCents(alert.currentPriceCents))")
                                .font(.subheadline.bold())
                        }
                    }
                }
                Section("Valeur totale (\(store.portfolio.currency))") {
                    Text(formatCents(store.portfolio.totalMarketValueCents))
                        .font(.largeTitle.bold())
                    LabeledContent("P&L latent", value: "\(formatCents(store.portfolio.unrealizedPnlCents)) (\(String(format: "%.1f", store.portfolio.roiPercent))%)")
                    LabeledContent("Liquidité moyenne", value: "\(store.portfolio.averageLiquidityScore) / 100")
                }
                Section("Répartition") {
                    LabeledContent("Cartes brutes", value: formatCents(store.portfolio.singlesValueCents))
                    LabeledContent("Cartes gradées", value: formatCents(store.portfolio.gradedValueCents))
                    LabeledContent("Produits scellés", value: formatCents(store.portfolio.sealedValueCents))
                }
            }
            .navigationTitle("PriceDex")
            .onAppear { store.refreshPortfolio() }
        }
    }
}

struct CatalogView: View {
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        NavigationStack {
            List(store.cards, id: \.id) { card in
                HStack(spacing: 10) {
                    if let urlStr = card.imageUrl, let url = URL(string: urlStr) {
                        AsyncImage(url: url) { phase in
                            switch phase {
                            case .success(let img):
                                img.resizable().scaledToFill()
                            default:
                                Color.secondary.opacity(0.2)
                            }
                        }
                        .frame(width: 44, height: 62)
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        Text("\(card.nameFr) (\(card.number))")
                            .font(.headline)
                        Text("\(card.rarity) · \(card.illustrator ?? card.setId)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        if let price = card.marketPriceEurCents {
                            Text("Cote FR : \(formatCents(price)) · \(card.sales30d) ventes/30j")
                                .font(.subheadline)
                        }
                    }
                    Spacer()
                    Button("+1") { store.addCard(card) }
                        .buttonStyle(.borderedProminent)
                }
            }
            .searchable(text: Binding(
                get: { store.searchQuery },
                set: { store.search($0) }
            ), prompt: "Rechercher hors-ligne...")
            .navigationTitle("Catalogue")
        }
    }
}

struct TradeView: View {
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Text("Salon \(store.trade.roomCode)")
                    .font(.title2.bold())
                GroupBox {
                    HStack {
                        VStack(alignment: .leading, spacing: 8) {
                            LabeledContent("Mon côté", value: formatCents(store.trade.myTotalCents))
                            LabeledContent("Partenaire", value: formatCents(store.trade.partnerTotalCents))
                            Divider()
                            Text(store.trade.verdict).font(.headline)
                        }
                        if let qr = store.tradeQrUri {
                            QrCodeImageView(content: qr, size: 100)
                        }
                    }
                }
                HStack {
                    Button("+ Ma carte") {
                        store.addTradeItem(side: "mine", catalogId: "pkmn-sv3pt5-199", name: "Dracaufeu ex", cents: 19800)
                    }
                    .buttonStyle(.borderedProminent)

                    Button("+ Partenaire") {
                        store.addTradeItem(side: "partner", catalogId: "sealed-sv3pt5-etb-fr", name: "ETB 151 FR", cents: 13200)
                    }
                    .buttonStyle(.bordered)
                }
                Spacer()
            }
            .padding()
            .navigationTitle("Mode Échange")
        }
    }
}

private func formatCents(_ cents: Int64) -> String {
    String(format: "%.2f €", Double(cents) / 100.0)
}
