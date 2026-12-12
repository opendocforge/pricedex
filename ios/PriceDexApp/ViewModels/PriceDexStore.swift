import Foundation
import SwiftUI

@MainActor
final class PriceDexStore: ObservableObject {
    let engine: PriceDexEngine

    @Published var portfolio: FfiPortfolioSummary
    @Published var sets: [FfiCardSet] = []
    @Published var alerts: [FfiTriggeredAlert] = []
    @Published var searchQuery: String = ""
    @Published var cards: [FfiCard] = []
    @Published var trade: FfiTradeBalance
    @Published var tradeQrUri: String?

    init() {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
        let dbPath = docs.appendingPathComponent("pricedex.db").path
        self.engine = try! PriceDexEngine(dbPath: dbPath)

        // Merge bundled TCGdex FR/EN/JP snapshot once
        if let bundleSnapshot = Bundle.main.path(forResource: "pricedex-catalog", ofType: "db") {
            _ = try? engine.mergeCatalogSnapshot(snapshotPath: bundleSnapshot)
        }

        self.portfolio = try! engine.getPortfolioSummary(currency: "EUR", binderId: nil)
        self.sets = (try? engine.listSets()) ?? []
        self.alerts = (try? engine.checkTriggeredAlerts()) ?? []
        self.cards = (try? engine.searchCards(query: "", limit: 80)) ?? []
        self.trade = try! engine.createTradeSession(currency: "EUR")
    }

    func search(_ query: String) {
        searchQuery = query
        cards = (try? engine.searchCards(query: query, limit: 80)) ?? []
    }

    func addCard(_ card: FfiCard) {
        let req = FfiAddCardRequest(
            catalogId: card.id,
            binderId: "binder-default-151-fr",
            language: "FR",
            finish: "alt_art",
            condition: "NM",
            gradedCompany: nil,
            gradedScore: nil,
            gradedCert: nil,
            quantity: 1,
            purchasePriceCents: card.marketPriceEurCents,
            purchaseCurrency: "EUR",
            notes: nil
        )
        _ = try? engine.addCardToCollection(input: req)
        refreshPortfolio()
    }

    func addBinderSlot(_ slot: FfiBinderSlot) {
        let req = FfiAddCardRequest(
            catalogId: slot.cardId,
            binderId: "binder-default-151-fr",
            language: "FR",
            finish: "normal",
            condition: "NM",
            gradedCompany: nil,
            gradedScore: nil,
            gradedCert: nil,
            quantity: 1,
            purchasePriceCents: slot.marketPriceEurCents,
            purchaseCurrency: "EUR",
            notes: nil
        )
        _ = try? engine.addCardToCollection(input: req)
        refreshPortfolio()
    }

    func addScannedCard(_ candidate: FfiScanCandidate) {
        let req = FfiAddCardRequest(
            catalogId: candidate.cardId,
            binderId: "binder-default-151-fr",
            language: "FR",
            finish: "alt_art",
            condition: "NM",
            gradedCompany: nil,
            gradedScore: nil,
            gradedCert: nil,
            quantity: 1,
            purchasePriceCents: nil,
            purchaseCurrency: "EUR",
            notes: "Ajouté par scanner"
        )
        _ = try? engine.addCardToCollection(input: req)
        refreshPortfolio()
    }

    func refreshPortfolio() {
        if let summary = try? engine.getPortfolioSummary(currency: "EUR", binderId: nil) {
            portfolio = summary
        }
        alerts = (try? engine.checkTriggeredAlerts()) ?? []
    }

    func addTradeItem(side: String, catalogId: String, name: String, cents: Int64) {
        if let updated = try? engine.addTradeItem(
            sessionId: trade.sessionId,
            side: side,
            catalogId: catalogId,
            displayName: name,
            unitValueCents: cents,
            quantity: 1
        ) {
            trade = updated
            tradeQrUri = try? engine.getTradeQrUri(sessionId: trade.sessionId)
        }
    }

    func importTradeQr(_ uri: String) {
        if let imported = try? engine.importTradeQrUri(qrUri: uri) {
            trade = imported
            tradeQrUri = uri
        }
    }
}
