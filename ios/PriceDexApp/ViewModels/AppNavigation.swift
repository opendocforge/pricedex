import SwiftUI

/// Écrans ouverts depuis les onglets Collection et Plus, ou depuis les raccourcis de l'accueil.
enum AppRoute: Hashable {
    case set(String)
    case wishlist
    case duplicates
    case alerts
    case trade
}

/// Carte à montrer dans une feuille (`.sheet(item:)`).
struct CardRef: Identifiable, Hashable {
    let id: String
}

/// Onglet affiché et écrans demandés d'un onglet à l'autre.
@MainActor
final class AppNavigation: ObservableObject {
    @Published var tab = 0
    /// Écran à ouvrir dans l'onglet Collection.
    @Published var collectionJump: AppRoute?
    /// Écran à ouvrir dans l'onglet Plus.
    @Published var plusJump: AppRoute?
    /// Prise en main : au premier lancement, puis sur demande (« Revoir le tuto »).
    @Published var showOnboarding = !UserDefaults.standard.bool(forKey: PrefKeys.onboardingDone)
    @Published var showCloudSheet = false
    /// Champ de recherche de la Collection à activer (la recherche vit dans l'onglet Collection).
    @Published var focusSearch = false

    func openSearch() {
        focusSearch = true
        tab = 1
    }

    func openInCollection(_ route: AppRoute) {
        collectionJump = route
        tab = 1
    }

    func openInPlus(_ route: AppRoute) {
        plusJump = route
        tab = 4
    }
}

/// Destination commune aux piles de navigation des onglets.
struct RouteDestination: View {
    let route: AppRoute

    var body: some View {
        switch route {
        case .set(let id): SetDetailView(setId: id)
        case .wishlist: WishlistView()
        case .duplicates: DuplicatesView()
        case .alerts: PriceAlertsView()
        case .trade: TradeRoomView()
        }
    }
}
