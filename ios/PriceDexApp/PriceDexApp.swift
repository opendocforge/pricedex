import SwiftUI
import UserNotifications

@main
struct PriceDexApp: App {
    @StateObject private var store = PriceDexStore.shared
    @StateObject private var nav = AppNavigation.shared
    @Environment(\.scenePhase) private var scenePhase

    init() {
        // Rapports de plantage locaux (MetricKit) : proposés à l'envoi au lancement suivant.
        CrashLog.shared.install()
        // Avant la fin du lancement, sinon la notification qui a ouvert l'app serait perdue.
        UNUserNotificationCenter.current().delegate = NotificationTaps.shared

        BarAppearance.install()
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(store)
                .environmentObject(nav)
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { PriceRefreshTask.schedule() }
        }
        .backgroundTask(.appRefresh(PriceRefreshTask.identifier)) {
            PriceRefreshTask.schedule()
            await PriceDexStore.shared.syncPricesFromNetwork()
        }
    }
}

struct ContentView: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation
    @ObservedObject private var crashLog = CrashLog.shared
    @State private var crashReportToShare: String?

    var body: some View {
        let appearance = Appearance.shared
        TabView(selection: $nav.tab) {
            PortfolioView()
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
                        Image(uiImage: scannerTabImage(appearance.colors)).renderingMode(.original)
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
                    Text("Installation du catalogue…")
                        .font(.app(.caption, .medium))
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
        .onOpenURL { url in
            if let link = WidgetLink(url) { nav.follow(link) }
        }
        .sheet(item: $nav.cardToOpen) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .sheet(isPresented: $nav.showCloudSheet) {
            CloudSyncSheetView().environmentObject(store)
        }
        .sheet(isPresented: $nav.showImportSheet) {
            CollectionImportView().environmentObject(store)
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
            .preferredColorScheme(appearance.colorScheme)
        }
        .font(.app(.body))
        .tint(Obsidian.accent)
        .preferredColorScheme(appearance.colorScheme)
        // Les barres du système ne suivent pas les couleurs d'elles-mêmes.
        .onChange(of: appearance.colors) { _, _ in BarAppearance.refresh() }
        .onChange(of: appearance.style) { _, _ in BarAppearance.refresh() }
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
