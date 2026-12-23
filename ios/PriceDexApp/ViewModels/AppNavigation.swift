import SwiftUI

/// Écrans ouverts depuis les onglets Collection et Plus, ou depuis les raccourcis de l'accueil.
enum AppRoute: Hashable {
    case set(String)
    /// Classeur ouvert page par page (style Classeur).
    case binder(String)
    /// Gradées ou scellés rangés hors des classeurs (style Classeur).
    case loose(sealed: Bool)
    case species
    case wishlist
    case duplicates
    case alerts
    case trade
    case accuracy
}

/// Carte à montrer dans une feuille (`.sheet(item:)`).
struct CardRef: Identifiable, Hashable {
    let id: String
}

/// Onglet affiché et écrans demandés d'un onglet à l'autre.
@MainActor
final class AppNavigation: ObservableObject {
    /// Partagé avec les notifications, qui arrivent hors des écrans.
    static let shared = AppNavigation()

    @Published var tab = 0
    /// Écran à ouvrir dans l'onglet Collection.
    @Published var collectionJump: AppRoute?
    /// Écran à ouvrir dans l'onglet Plus.
    @Published var plusJump: AppRoute?
    /// Prise en main : au premier lancement, puis sur demande (« Revoir le tuto »).
    @Published var showOnboarding = !UserDefaults.standard.bool(forKey: PrefKeys.onboardingDone)
    @Published var showCloudSheet = false
    @Published var showImportSheet = false
    /// Champ de recherche de la Collection à activer (la recherche vit dans l'onglet Collection).
    @Published var focusSearch = false

    /// Fiche demandée par une notification d'alerte.
    @Published var cardToOpen: CardRef?

    func openCard(_ id: String) {
        showCloudSheet = false
        showImportSheet = false
        cardToOpen = CardRef(id: id)
    }

    /// Widget touché.
    func follow(_ link: WidgetLink) {
        switch link {
        case .card(let id): openCard(id)
        case .set(let id):
            showCloudSheet = false
            showImportSheet = false
            cardToOpen = nil
            openInCollection(.set(id))
        }
    }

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
        case .binder(let id): OpenBinderView(setId: id)
        case .loose(let sealed): LooseItemsView(sealed: sealed)
        case .species: SpeciesIndexView()
        case .wishlist: WishlistView()
        case .duplicates: DuplicatesView()
        case .alerts: PriceAlertsView()
        case .trade: TradeRoomView()
        case .accuracy: PriceAccuracyView()
        }
    }
}
