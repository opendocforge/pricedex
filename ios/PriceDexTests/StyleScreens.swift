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
        try await drawSealed(in: folder, store: store, nav: nav)
        appearance.setStyle(.bourse)
        appearance.setDark(false)
        nav.tab = 0
    }

    /// Des scellés de formes différentes (caisse, display haut, coffret large) : posés sur l'étagère de l'accueil,
    /// entiers dans la collection et sur leur fiche. Retirés ensuite.
    private func drawSealed(in folder: String, store: PriceDexStore, nav: AppNavigation) async throws {
        Appearance.shared.setStyle(.vitrine)
        Appearance.shared.setDark(false)
        let wanted = ["pkmn-sealed-648466", "pkmn-sealed-242436", "pkmn-sealed-199466"]
        let entries = try wanted.map { id in
            try store.engine.addSealedToCollection(input: FfiAddSealedRequest(
                catalogId: id, language: "FR", quantity: 1, purchasePriceCents: 10_000, purchaseCurrency: "EUR", notes: nil
            ))
        }
        store.refreshPortfolio()
        let all = store.ownedItems
        let sealed = wanted.compactMap { id in all.first { $0.entry.catalogId == id } }
        XCTAssertEqual(sealed.count, wanted.count)
        for (rank, item) in sealed.enumerated() {
            await CardTones.shared.load(item.imageUrl)
            let price = formatGalleryPrice(item.valueCents, currency: "EUR")
            try await draw(
                "\(folder)/scelle-\(rank + 1)-etagere.png",
                ScrollView(.horizontal) {
                    ShelfPage(item: item, price: price, onOpen: {}).containerRelativeFrame([.horizontal, .vertical])
                }
                .background(Obsidian.background),
                height: 520
            )
        }
        nav.tab = 0
        try await draw("\(folder)/scelle-accueil.png", ContentView().environmentObject(store).environmentObject(nav))
        for style in AppStyle.allCases {
            Appearance.shared.setStyle(style)
            try await draw(
                "\(folder)/scelle-\(style.rawValue)-objets.png",
                ScrollView {
                    VStack(spacing: 20) {
                        HStack(spacing: 8) { ForEach(sealed) { OwnedArtwork(item: $0, cornerRadius: 7) } }
                        HStack(spacing: 8) { ForEach(sealed) { OwnedArtwork(item: $0, cornerRadius: 3, showsName: false).frame(width: 44, height: 61) } }
                        ForEach(sealed) { ScanAlternativeRow(title: $0.title, subtitle: $0.subtitle, imageUrl: $0.imageUrl, product: true) {} }
                    }
                    .padding(16)
                }
                .background(Obsidian.background)
            )
            try await draw("\(folder)/scelle-\(style.rawValue)-fiche.png", SealedDetailSheetView(sealedId: wanted[0]).environmentObject(store))
        }
        for entry in entries { _ = try store.engine.removeCollectionEntry(entryId: entry) }
        store.refreshPortfolio()
    }

    /// Écrans qu'on n'atteint qu'avec un appareil photo ou un fichier, et l'index des espèces.
    func testDrawScannerImportAndSpecies() async throws {
        guard let folder = ProcessInfo.processInfo.environment["PEPITE_CAPTURES"] else { throw XCTSkip("captures non demandées") }
        let store = PriceDexStore.shared
        func screen<Content: View>(_ content: Content) -> some View {
            content.environmentObject(store).environmentObject(AppNavigation.shared)
        }
        func panel<Content: View>(_ content: Content) -> some View {
            screen(content.frame(maxHeight: .infinity, alignment: .bottom).background(Color.gray))
        }
        Appearance.shared.setStyle(.bourse)
        Appearance.shared.setDark(false)
        let movers: [WidgetContent.Mover] = [
            .init(id: "1", name: "Dracaufeu-ex", price: "142,00 €", change: "+12,4 %", up: true),
            .init(id: "2", name: "Amphinobi et Zoroark-GX", price: "1 238,50 €", change: "+108,1 %", up: true),
            .init(id: "3", name: "Pikachu", price: nil, change: "−6,3 %", up: false),
        ]
        func widget<Content: View>(_ content: Content, width: CGFloat) -> some View {
            content.padding(16).frame(width: width, height: 158).background(RoundedRectangle(cornerRadius: 22).fill(.black))
        }
        try await draw("\(folder)/ecran-widgets.png", VStack(alignment: .leading, spacing: 20) {
            HStack(spacing: 20) {
                widget(FollowedSetCard(set: .init(id: "a", name: "Écarlate et Violet : Flammes Obsidiennes", owned: 128, total: 230, percent: 56)), width: 158)
                widget(FollowedSetCard(set: nil), width: 158)
            }
            widget(PriceMoversCard(movers: movers), width: 338)
            widget(PriceMoversCard(movers: []), width: 338)
        }.frame(maxWidth: .infinity, maxHeight: .infinity).background(Color.gray))
        try await draw("\(folder)/ecran-especes.png", screen(NavigationStack { SpeciesIndexView() }))
        let accuracy = FfiPriceAccuracy(medianPercent: 23, compared: 4_526, fromDay: "2026-12-23", toDay: "2026-12-24", levels: [
            FfiLevelAccuracy(level: 3, label: "Cote fiable", medianPercent: 13, compared: 1_460),
            FfiLevelAccuracy(level: 2, label: "Cote correcte", medianPercent: 22, compared: 1_758),
            FfiLevelAccuracy(level: 1, label: "Cote fragile", medianPercent: 58, compared: 1_308),
        ])
        try await draw("\(folder)/ecran-precision.png",
                       screen(ScrollView { PriceAccuracyContent(accuracy: accuracy).padding(16) }.background(Obsidian.background)))

        let photo = UIGraphicsImageRenderer(size: CGSize(width: 63, height: 88)).image { context in
            UIColor.lightGray.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 63, height: 88))
        }
        func result(_ cardId: String, confidence: Float, slab: FfiSlabLabel? = nil) throws -> some View {
            let card = try store.engine.getCardDetail(cardId: cardId).card
            let others = try store.engine.searchCards(query: card.name, limit: 4).filter { $0.id != cardId }
            let candidates = ([card] + others).enumerated().map { rank, found in
                FfiScanCandidate(
                    cardId: found.id, name: found.name, number: found.number, confidence: rank == 0 ? confidence : 0.2,
                    matchedByOcr: false, imageUrl: found.imageUrl, setName: "", language: rank == 0 ? "DE" : nil
                )
            }
            return panel(ScanResultPanel(
                scan: IdentifiedScan(card: photo, candidates: candidates, detectedName: card.name, detectedNumber: nil, slab: slab),
                picked: nil, outlineFound: true, refreshKey: 0, maxHeight: 640, onRescan: {}, onOpenCard: { _ in }, onAdded: { _ in }
            ))
        }
        try await draw("\(folder)/ecran-scan.png", try result("pkmn-sv08.5-001", confidence: 0.95))
        try await draw("\(folder)/ecran-scan-incertain.png", try result("pkmn-base1-4", confidence: 0.4))
        let slab = FfiSlabLabel(company: "PSA", grade: 9, certNumber: "12345678")
        try await draw("\(folder)/ecran-scan-gradee.png", try result("pkmn-base1-4", confidence: 0.97, slab: slab))
        let boxes = try store.engine.listSealedProducts().filter { $0.marketPriceEurCents != nil }.prefix(3)
        for (name, confidence) in [("scelle", Float(0.95)), ("scelle-incertain", 0.4)] {
            let candidates = boxes.map { FfiSealedCandidate(product: $0, confidence: confidence) }
            try await draw("\(folder)/ecran-scan-\(name).png", panel(SealedResultPanel(
                candidates: candidates, maxHeight: 640, onRescan: {}, onOpenSealed: { _ in }, onAdded: { _ in }
            )))
        }

        try await draw("\(folder)/ecran-import.png", screen(CollectionImportView()))
        let file = "Nom;Extension;Numéro;Quantité;Langue\nDracaufeu;Set de Base;4/102;1;FR\nNoeunoeuf;Évolutions Prismatiques;1/131;3;FR\nPikachu;;;1;FR\nCarte inventée;;999/999;1;FR\n"
        let review = ImportReview(rows: try await store.readCollectionFile(Data(file.utf8)))
        try await draw("\(folder)/ecran-import-relecture.png", screen(CollectionImportView(review: review)))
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
