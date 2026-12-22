import XCTest
@testable import PriceDex

/// Import : rien d'incertain n'entre dans la collection sans que l'utilisateur ait désigné la carte.
final class CollectionImportTests: XCTestCase {
    private func item(_ id: String, owned: Bool = false) -> FfiImportItem {
        FfiImportItem(
            catalogId: id, itemKind: "card", name: "Salamèche", origin: "151, 004/165", imageUrl: nil,
            finish: "normal", details: "FR, NM", alreadyOwned: owned
        )
    }

    private func row(_ quality: FfiImportMatch, _ item: FfiImportItem?, others: [FfiImportItem] = [], quantity: UInt32 = 1) -> FfiImportRow {
        FfiImportRow(
            line: 2, written: "Salamèche, 4", quality: quality, item: item, alternatives: others, language: "FR",
            condition: "NM", gradedCompany: nil, gradedScore: nil, gradedCert: nil, quantity: quantity,
            purchasePriceCents: nil, purchaseCurrency: "EUR", acquiredAt: nil, notes: nil
        )
    }

    private var review: ImportReview {
        ImportReview(rows: [
            row(.sure, item("a"), quantity: 3),
            row(.sure, item("b", owned: true)),
            row(.check, item("c"), others: [item("d")]),
            row(.check, item("e")),
            row(.notFound, nil)
        ])
    }

    func testOnlySureCardsNotAlreadyOwnedAreKeptAtFirst() {
        var review = self.review
        XCTAssertEqual(review.kept, [0])
        XCTAssertEqual(review.cardCount, 3)
        XCTAssertEqual(review.leftCount, 4)
        XCTAssertEqual(review.lines(.ready), [0, 1])
        XCTAssertEqual(review.lines(.check), [2, 3])
        XCTAssertEqual(review.lines(.missing), [4])
        review.toggle(1)
        XCTAssertEqual(review.kept, [0, 1])
        review.toggle(0)
        XCTAssertEqual(review.kept, [1])
    }

    func testChoosingACardSettlesItsLine() {
        var review = self.review
        review.choose(review.rows[2].candidates[1], for: 2)
        XCTAssertEqual(review.lines(.ready), [0, 1, 2])
        XCTAssertEqual(review.keptRows.map { $0.item?.catalogId }, ["a", "d"])
        review.acceptAll()
        XCTAssertEqual(review.lines(.check), [])
        XCTAssertEqual(review.keptRows.map { $0.item?.catalogId }, ["a", "d", "e"])
    }
}
