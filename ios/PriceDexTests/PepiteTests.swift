import SwiftUI
import UserNotifications
import XCTest
@testable import PriceDex

/// Règles propres à l'app iPhone (le moteur a ses propres tests, en Rust). Lancés en français :
/// voir `-testLanguage fr` dans la CI.
@MainActor
final class FormatTests: XCTestCase {
    /// Espaces insécables (fines ou non) ramenées à une espace simple.
    private func plain(_ s: String) -> String {
        s.replacingOccurrences(of: "\u{202F}", with: " ").replacingOccurrences(of: "\u{00A0}", with: " ")
    }

    func testAmountsHaveAThousandsSeparator() {
        XCTAssertEqual(plain(formatEuro(1_234_567)), "12 345,67 €")
        XCTAssertEqual(plain(formatMoney(57_742, currency: "JPY")), "57 742 ¥")
        XCTAssertEqual(formatMoney(1_234_567, currency: "EUR", hidden: true), "••••••")
    }

    func testCompactPricesStayShort() {
        XCTAssertEqual(plain(formatCompactEuro(450)), "4,50 €")
        XCTAssertEqual(plain(formatCompactEuro(1_250)), "12,5 €")
        XCTAssertEqual(plain(formatCompactEuro(123_456)), "1 235 €")
    }

    func testTheLanguagePrintedOnTheCardWinsOverTheUsualOne() {
        func found(_ id: String, _ language: String?) -> FfiScanCandidate {
            FfiScanCandidate(cardId: id, name: "", number: "", confidence: 0.9, matchedByOcr: true,
                             imageUrl: nil, setName: "", language: language)
        }
        let scan = IdentifiedScan(card: UIImage(), candidates: [found("pkmn-base1-4", "DE"), found("pkmn-base1-5", nil)],
                                  detectedName: nil, detectedNumber: nil)
        XCTAssertEqual(scan.language(forCardId: "pkmn-base1-4"), "DE")
        // Une autre carte choisie à la main : la photo, elle, est toujours celle d'une carte allemande.
        XCTAssertEqual(scan.language(forCardId: "pkmn-xy1-1"), "DE")
        XCTAssertEqual(scan.language(forCardId: "pkmn-jp-SV2a-6"), "JP")
    }

    func testCardsWithoutPriceSayWhy() {
        let pocket = CardDetailSheetView.priceProvenance(source: nil, recordedAtIso: nil, noPriceReason: "pocket")
        XCTAssertEqual(pocket.text, "Carte du jeu mobile Pocket : elle ne se vend pas, donc pas de cote")
        XCTAssertFalse(pocket.stale)
        let unknown = CardDetailSheetView.priceProvenance(source: nil, recordedAtIso: nil, noPriceReason: "unknown")
        XCTAssertEqual(unknown.text, "Aucune cote relevée pour cette carte")
    }

    func testEstimatedAndOldPricesAreLabelled() {
        let now = ISO8601DateFormatter().string(from: Date())
        let fresh = CardDetailSheetView.priceProvenance(source: "cardmarket_estimate", recordedAtIso: now)
        XCTAssertTrue(fresh.text.hasPrefix("Cardmarket, estimation, relevé le "), fresh.text)
        XCTAssertFalse(fresh.stale)
        let old = CardDetailSheetView.priceProvenance(source: "cardmarket_trend", recordedAtIso: "2026-01-02T10:00:00Z")
        XCTAssertTrue(old.stale)
        XCTAssertTrue(old.text.contains("02/01/2026"), old.text)
    }
}

final class TrendChoicesTests: XCTestCase {
    private func item(_ id: String) -> FfiTrendItem {
        FfiTrendItem(itemKind: "card", catalogId: id, name: id, subtitle: "", imageUrl: nil, sealedCategory: nil,
                     fromCents: 1_000, toCents: 1_500, deltaPercent: 50, fromHistory: false)
    }

    private func group(_ days: UInt32, up: [String], down: [String] = []) -> FfiTrendGroup {
        FfiTrendGroup(family: "cards", windowDays: days, risers: up.map(item), fallers: down.map(item))
    }

    func testEmptyWindowsAreNotOffered() {
        XCTAssertEqual(TrendChoices([], family: "cards").windows, [])
        XCTAssertEqual(TrendChoices([group(7, up: []), group(30, up: ["a"])], family: "cards").windows, [30])
        XCTAssertEqual(TrendChoices([group(7, up: ["a"])], family: "sealed").windows, [])
    }

    func testThirtyDaysIdenticalToSevenIsHidden() {
        let same = TrendChoices([group(7, up: ["a", "b"]), group(30, up: ["a", "b"])], family: "cards")
        XCTAssertEqual(same.windows, [7])
        let different = TrendChoices([group(7, up: ["a", "b"]), group(30, up: ["b", "a"])], family: "cards")
        XCTAssertEqual(different.windows, [7, 30])
        XCTAssertEqual(different.risers(30).map(\.catalogId), ["b", "a"])
    }
}

final class PriceAlertTests: XCTestCase {
    private func makeEngine() throws -> PriceDexEngine {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).db")
        addTeardownBlock { try? FileManager.default.removeItem(at: file) }
        return try PriceDexEngine(dbPath: file.path)
    }

    private func feed(cents: Int, minutes: Double) -> String {
        // Après les prix de départ d'une base neuve, datés de sa création.
        let date = ISO8601DateFormatter().string(from: Date(timeIntervalSinceNow: minutes * 60))
        return """
        {"version":1,"generated_at":"\(date)","source":"test","entries":[{"i":"pkmn-base1-4","t":\(cents)}]}
        """
    }

    /// Un seuil franchi est annoncé une fois, puis de nouveau seulement après être repassé au-dessus.
    func testEachCrossingIsAnnouncedOnce() throws {
        let engine = try makeEngine()
        _ = try engine.applyPriceFeedJson(json: feed(cents: 30_000, minutes: 1))
        _ = try engine.createPriceAlert(catalogId: "pkmn-base1-4", language: "FR", direction: "below",
                                        thresholdCents: 20_000, currency: "EUR")
        XCTAssertEqual(try engine.takeNewAlerts().count, 0)
        _ = try engine.applyPriceFeedJson(json: feed(cents: 15_000, minutes: 2))
        XCTAssertEqual(try engine.takeNewAlerts().map(\.catalogId), ["pkmn-base1-4"])
        XCTAssertEqual(try engine.takeNewAlerts().count, 0)
        _ = try engine.applyPriceFeedJson(json: feed(cents: 30_000, minutes: 3))
        XCTAssertEqual(try engine.takeNewAlerts().count, 0)
        _ = try engine.applyPriceFeedJson(json: feed(cents: 15_000, minutes: 4))
        XCTAssertEqual(try engine.takeNewAlerts().count, 1)
    }

    func testNotificationNamesTheCardAndOpensIt() {
        let content = PriceAlertNotifier.content(for: FfiTriggeredAlert(
            alertId: "a1", catalogId: "pkmn-base1-4", direction: "below", thresholdCents: 20_000,
            currentPriceCents: 15_000, currency: "EUR", cardName: "Dracaufeu #4/102"
        ))
        XCTAssertEqual(content.title, "Dracaufeu #4/102")
        XCTAssertTrue(content.body.contains("150,00"), content.body)
        XCTAssertTrue(content.body.contains("sous ton seuil de 200,00"), content.body)
        XCTAssertEqual(content.userInfo[PriceAlertNotifier.cardKey] as? String, "pkmn-base1-4")
    }

    @MainActor
    func testOpeningACardClosesTheCloudSheet() {
        let nav = AppNavigation()
        nav.showCloudSheet = true
        nav.openCard("pkmn-base1-4")
        XCTAssertFalse(nav.showCloudSheet)
        XCTAssertEqual(nav.cardToOpen?.id, "pkmn-base1-4")
    }
}

final class EnglishTests: XCTestCase {
    /// Les phrases avec une valeur ne sont traduites que si le type inséré correspond à la clé.
    func testPhrasesWithValuesAreTranslated() throws {
        let path = try XCTUnwrap(Bundle.main.path(forResource: "en", ofType: "lproj"))
        let en = try XCTUnwrap(Bundle(path: path))
        XCTAssertEqual(String(localized: "\(3) cartes suivies", bundle: en), "3 cards followed")
        XCTAssertEqual(String(localized: "Cote à \("12 €"), sous ton seuil de \("15 €")", bundle: en),
                       "Price at 12 €, below your threshold of 15 €")
        XCTAssertEqual(String(localized: "Mot de passe oublié ?", bundle: en), "Forgot your password?")
        XCTAssertEqual(String(localized: "Page \(2) sur \(14), \(30)/\(126) cartes", bundle: en), "Page 2 of 14, 30/126 cards")
        XCTAssertEqual(String(localized: "\("+1,20 €") en \(7) jours", bundle: en), "+1,20 € in 7 days")
    }

    /// Sans son fichier, une police est remplacée en silence par celle du système.
    func testEveryStyleFontIsInTheApp() {
        let names = AppStyle.allCases.flatMap { style in
            [Font.Weight.regular, .medium, .semibold, .bold].map { AppFont.name(style, $0) }
        }
        for name in names + [AppFont.display] {
            XCTAssertNotNil(UIFont(name: name, size: 12), name)
        }
    }

    func testPrivacyManifestIsInTheApp() {
        XCTAssertNotNil(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
    }

    func testLargeProductPhotoComesFirst() {
        let small = "https://tcgplayer-cdn.tcgplayer.com/product/543210_in_400x400.jpg"
        let large = "https://tcgplayer-cdn.tcgplayer.com/product/543210_in_1000x1000.jpg"
        XCTAssertEqual(productPhotoCandidates(small, large: true).map(\.absoluteString), [large, small])
        XCTAssertEqual(productPhotoCandidates(small, large: false).map(\.absoluteString), [small])
        XCTAssertTrue(productPhotoCandidates(nil, large: true).isEmpty)
    }

    /// Un carré rouge sur fond blanc : le fond s'en va, le produit garde ses couleurs.
    func testProductPhotoLosesItsWhiteBackground() throws {
        let side = 200
        var pixels = Data(repeating: 255, count: side * side * 4)
        for y in 60..<140 {
            for x in 50..<150 {
                let at = (y * side + x) * 4
                pixels[at] = 200
                pixels[at + 1] = 20
                pixels[at + 2] = 30
            }
        }
        let cut = try XCTUnwrap(cutOutProduct(rgba: pixels, width: UInt32(side)))
        XCTAssertEqual(Double(cut.width), 100, accuracy: 4)
        XCTAssertEqual(Double(cut.height), 80, accuracy: 4)
        let middle = (Int(cut.height) / 2 * Int(cut.width) + Int(cut.width) / 2) * 4
        XCTAssertEqual(Array(cut.rgba[middle..<middle + 4]), [200, 20, 30, 255])
    }
}
