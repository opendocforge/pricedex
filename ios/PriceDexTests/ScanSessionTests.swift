import XCTest
@testable import PriceDex

/// Scans enchaînés : jamais deux fois la même carte sans le vouloir, et une séance bien comptée.
final class ScanSessionTests: XCTestCase {
    private func card(_ x: CGFloat) -> [CGPoint] {
        [CGPoint(x: x, y: 0), CGPoint(x: x + 100, y: 0), CGPoint(x: x + 100, y: 140), CGPoint(x: x, y: 140)]
    }

    func testTheCardJustAddedIsNotPhotographedAgain() {
        var gate = NextCardGate()
        XCTAssertFalse(gate.blocks(card(50), frameWidth: 400, now: 0))
        gate.arm()
        // La même carte, posée au même endroit, à quelques tremblements près.
        XCTAssertTrue(gate.blocks(card(50), frameWidth: 400, now: 1))
        XCTAssertTrue(gate.blocks(card(58), frameWidth: 400, now: 5))
        // Une image où le contour manque ne suffit pas.
        XCTAssertTrue(gate.blocks(nil, frameWidth: 400, now: 5.1))
        XCTAssertTrue(gate.blocks(card(52), frameWidth: 400, now: 5.2))
        // Retirée pour de bon : la suivante peut être prise, même au même endroit.
        XCTAssertTrue(gate.blocks(nil, frameWidth: 400, now: 6))
        XCTAssertFalse(gate.blocks(nil, frameWidth: 400, now: 6.4))
        XCTAssertFalse(gate.blocks(card(50), frameWidth: 400, now: 6.5))
    }

    func testACardFarFromTheLastOneIsANewCard() {
        var gate = NextCardGate()
        gate.arm()
        XCTAssertTrue(gate.blocks(card(50), frameWidth: 400, now: 0))
        XCTAssertFalse(gate.blocks(card(200), frameWidth: 400, now: 0.1))
    }

    func testTheSessionCountsEveryCopy() {
        func scanned(_ id: String, _ quantity: Int, _ cents: Int64?) -> ScannedCard {
            ScannedCard(entryId: id, cardId: id, name: id, summary: "FR, NM", imageUrl: nil, quantity: quantity, unitCents: cents)
        }
        let cards = [scanned("a", 1, 1_250), scanned("b", 2, 300), scanned("c", 1, nil)]
        XCTAssertEqual(cards.cardCount, 4)
        XCTAssertEqual(cards.totalCents, 1_850)
    }

    /// Version, état et prix enregistrés : ceux qui étaient affichés.
    func testAScannedCardKeepsItsVersion() throws {
        let engine = try PriceDexEngine.openInMemory()
        engine.setLanguage(language: "fr")
        let feed = """
        {"version": 1, "generated_at": "\(ISO8601DateFormatter().string(from: Date()))", "source": "test",
         "entries": [{"i": "pkmn-base1-4", "t": 30000, "x": {"first_edition": 108000}}]}
        """
        _ = try engine.applyPriceFeedJson(json: feed)
        let detail = try engine.getCardDetail(cardId: "pkmn-base1-4")
        XCTAssertEqual(detail.variantPrices.map(\.finish), ["holo", "first_edition"])
        XCTAssertEqual(suggestedCents(detail, finish: "holo", condition: "NM"), 30_000)
        XCTAssertNil(suggestedCents(detail, finish: "poke_ball", condition: "NM"))
        let request = FfiAddCardRequest(
            catalogId: "pkmn-base1-4", binderId: nil, language: "FR", finish: "first_edition", condition: "NM",
            gradedCompany: nil, gradedScore: nil, gradedCert: nil, quantity: 2, purchasePriceCents: nil,
            purchaseCurrency: "EUR", notes: nil
        )
        let card = ScannedCard(entryId: "e", detail: detail, request: request)
        XCTAssertEqual(card.summary, "1re édition, FR, NM")
        XCTAssertEqual(card.valueCents, 200_000)
    }

    func testTheGradeReadOnTheLabelComesFirst() {
        let label = FfiSlabLabel(company: "PSA", grade: 9, certNumber: "91234567")
        XCTAssertEqual(SlabChoice(label).title, "PSA 9")
        XCTAssertEqual(SlabChoice(label, grade: 9.5).title, "PSA 9.5")
        XCTAssertEqual(SlabChoice.grades(for: label).prefix(3), [9, 10, 9.5])
        let unread = FfiSlabLabel(company: "PCA", grade: nil, certNumber: nil)
        XCTAssertNil(SlabChoice(unread).grade)
        XCTAssertEqual(SlabChoice(unread).title, "PCA")
        XCTAssertEqual(SlabChoice.grades(for: unread).first, 10)
    }
}
