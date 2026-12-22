import SwiftUI
import XCTest
@testable import PriceDex

/// Images des écrans dans les trois styles, en clair et en sombre : pour les regarder après un
/// changement et pour les fiches des stores. Sauté sans dossier de sortie ; la CI le donne avec
/// `TEST_RUNNER_PEPITE_CAPTURES=<dossier>`, sur un simulateur rempli d'une collection de démonstration.
@MainActor
final class StyleScreens: XCTestCase {
    func testDrawTheThreeStyles() async throws {
        guard let folder = ProcessInfo.processInfo.environment["PEPITE_CAPTURES"] else { throw XCTSkip("captures non demandées") }
        let store = PriceDexStore.shared
        let nav = AppNavigation.shared
        nav.showOnboarding = false
        UserDefaults.standard.set(true, forKey: PrefKeys.firstStepsHidden)
        store.refreshPortfolio()
        let card = try XCTUnwrap(store.ownedItems.filter(\.isCard).max { $0.valueCents < $1.valueCents })
        let appearance = Appearance.shared
        for style in AppStyle.allCases {
            for dark in [false, true] {
                appearance.setStyle(style)
                appearance.setDark(dark)
                let name = "\(style.rawValue)-\(dark ? "sombre" : "clair")"
                for (tab, screen) in [(0, "accueil"), (1, "collection"), (4, "plus")] {
                    nav.tab = tab
                    try await draw("\(folder)/\(name)-\(screen).png", ContentView().environmentObject(store).environmentObject(nav))
                }
                try await draw(
                    "\(folder)/\(name)-fiche.png",
                    CardDetailSheetView(cardId: card.entry.catalogId).environmentObject(store).environmentObject(nav),
                    height: 1_700
                )
            }
        }
        appearance.setStyle(.bourse)
        appearance.setDark(false)
        nav.tab = 0
    }

    /// Affiche la vue dans sa propre fenêtre, laisse aux images le temps d'arriver, puis l'enregistre.
    private func draw<Screen: View>(_ path: String, _ screen: Screen, height: CGFloat? = nil) async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        if let height { window.frame.size.height = height }
        window.windowLevel = .alert + 1
        window.rootViewController = UIHostingController(rootView: screen.preferredColorScheme(Appearance.shared.colorScheme))
        window.makeKeyAndVisible()
        BarAppearance.refresh()
        try await Task.sleep(for: .seconds(5))
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        try XCTUnwrap(image.pngData()).write(to: URL(fileURLWithPath: path))
        window.isHidden = true
    }
}
