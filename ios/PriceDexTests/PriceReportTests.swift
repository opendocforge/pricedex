import XCTest
@testable import PriceDex

/// Un signalement ne contient que l'article, le prix et ce que la personne a écrit, et ne se perd pas.
final class PriceReportTests: XCTestCase {
    private let price = ReportedPrice(
        itemKind: "card", catalogId: "pkmn-sv02-203", name: "Magicarpe", shownCents: 40_623, source: "cardmarket", recordedAtIso: "2026-12-23T13:44:00Z"
    )

    private func fields(_ report: PriceReport) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(report)) as? [String: Any])
    }

    func testItSaysWhatIsWrongAndNothingElse() throws {
        let sent = try fields(PriceReport(price: price, reason: .tooHigh, expectedCents: 24_000, comment: " vendue 240 € hier ", version: "0.18.0"))
        XCTAssertEqual(Set(sent.keys), ["id", "item_kind", "catalog_id", "name", "reason", "shown_cents", "expected_cents", "source", "recorded_at", "comment", "app"])
        XCTAssertEqual(sent["reason"] as? String, "too_high")
        XCTAssertEqual(sent["comment"] as? String, "vendue 240 € hier")
        XCTAssertEqual(sent["app"] as? String, "iOS 0.18.0")

        let short = try fields(PriceReport(price: price, reason: .other, expectedCents: 0, comment: "  ", version: "0.18.0"))
        XCTAssertNil(short["expected_cents"])
        XCTAssertNil(short["comment"])
    }

    func testItWaitsOnThePhoneUntilTheServerHasIt() throws {
        let suite = "essai-signalements-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let reports = (0..<2).map { _ in PriceReport(price: price, reason: .tooLow, expectedCents: nil, comment: "", version: "0.18.0") }
        reports.forEach { PendingPriceReports(defaults).add($0) }
        XCTAssertEqual(PendingPriceReports(defaults).all, reports)
        PendingPriceReports(defaults).remove(reports[0])
        XCTAssertEqual(PendingPriceReports(defaults).all, [reports[1]])
        PendingPriceReports(defaults).remove(reports[1])
        XCTAssertTrue(PendingPriceReports(defaults).all.isEmpty)
    }

    func testASleepingServerIsTriedAgain() {
        XCTAssertTrue([400, 413, 422].allSatisfy(PriceReport.isRefused))
        XCTAssertFalse([404, 408, 429, 500, 503].contains(where: PriceReport.isRefused))
    }
}
