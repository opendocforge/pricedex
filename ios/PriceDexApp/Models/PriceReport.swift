import Foundation

// Signalement d'un prix faux, envoyé au serveur Pépite sans compte ni rien qui désigne la personne.
// Mêmes champs que `PriceReports.kt` sur Android.

/// Le prix mis en cause : ce qui était affiché, et d'où il venait.
struct ReportedPrice: Equatable {
    let itemKind: String
    let catalogId: String
    let name: String
    let shownCents: Int64?
    let source: String?
    let recordedAtIso: String?
}

enum PriceReportReason: String, CaseIterable, Identifiable {
    case tooHigh = "too_high", tooLow = "too_low", wrongItem = "wrong_item", other

    var id: String { rawValue }

    var label: String {
        switch self {
        case .tooHigh: tr("Prix trop élevé")
        case .tooLow: tr("Prix trop bas")
        case .wrongItem: tr("Prix d'un autre article")
        case .other: tr("Autre")
        }
    }
}

struct PriceReport: Codable, Equatable, Identifiable {
    static let maxComment = 500

    /// Tiré au sort : un envoi répété n'est compté qu'une fois.
    let id: UUID
    let itemKind: String
    let catalogId: String
    let name: String
    let reason: String
    let shownCents: Int64?
    let expectedCents: Int64?
    let source: String?
    let recordedAt: String?
    let comment: String?
    let app: String

    enum CodingKeys: String, CodingKey {
        case id, name, reason, source, comment, app
        case itemKind = "item_kind", catalogId = "catalog_id", shownCents = "shown_cents"
        case expectedCents = "expected_cents", recordedAt = "recorded_at"
    }

    init(price: ReportedPrice, reason: PriceReportReason, expectedCents: Int64?, comment: String, version: String, id: UUID = UUID()) {
        let known = { (cents: Int64?) in cents.flatMap { $0 > 0 ? $0 : nil } }
        let text = String(comment.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.maxComment))
        self.id = id
        itemKind = price.itemKind
        catalogId = price.catalogId
        name = price.name
        self.reason = reason.rawValue
        shownCents = known(price.shownCents)
        self.expectedCents = known(expectedCents)
        source = price.source
        recordedAt = price.recordedAtIso
        self.comment = text.isEmpty ? nil : text
        app = "iOS \(version)"
    }

    /// Refusé pour de bon : le renvoyer n'y changerait rien. Un serveur pas encore à jour répond 404.
    static func isRefused(_ status: Int) -> Bool {
        (400..<500).contains(status) && ![404, 408, 429].contains(status)
    }
}

/// Signalements pas encore reçus par le serveur, gardés sur le téléphone.
struct PendingPriceReports {
    private static let key = "pending_price_reports"
    /// Au-delà, les plus anciens sont abandonnés.
    private static let limit = 50
    let defaults: UserDefaults

    init(_ defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    var all: [PriceReport] {
        defaults.data(forKey: Self.key).flatMap { try? JSONDecoder().decode([PriceReport].self, from: $0) } ?? []
    }

    func add(_ report: PriceReport) { save(Array((all + [report]).suffix(Self.limit))) }

    func remove(_ report: PriceReport) { save(all.filter { $0.id != report.id }) }

    private func save(_ reports: [PriceReport]) {
        if reports.isEmpty { return defaults.removeObject(forKey: Self.key) }
        if let data = try? JSONEncoder().encode(reports) { defaults.set(data, forKey: Self.key) }
    }
}
