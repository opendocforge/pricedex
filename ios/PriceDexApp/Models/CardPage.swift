import Foundation

// Le haut de la fiche carte : ce qu'il montre, quel que soit le style. Mêmes règles que
// `CardDetailHero.kt` et `CardDetailCopies.kt` sur Android.

/// Où la carte se range dans le classeur de son extension (page et case comptées à partir de 1).
struct BinderPlace: Equatable {
    let page: Int
    let pocket: Int
    let color: DividerColor?
}

/// Variation de la cote entre deux jours relevés.
struct RecentChange: Equatable {
    let cents: Int64
    let percent: Double
    let days: Int
}

/// Où se situe la cote entre le prix le plus bas en vente et le plus haut relevé.
struct PriceRange: Equatable {
    let lowCents: Int64
    let highCents: Int64
    let priceCents: Int64

    var fraction: Double { min(max(Double(priceCents - lowCents) / Double(highCents - lowCents), 0), 1) }
}

struct CardPage {
    let detail: FfiCardDetail
    let setName: String?
    let recent: RecentChange?
    let range: PriceRange?
    let place: BinderPlace?

    var card: FfiCard { detail.card }
    var priceCents: Int64? { card.marketPriceEurCents.flatMap { $0 > 0 ? $0 : nil } }
    var numberLine: String {
        [card.number, card.illustrator].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
    }
    var rarity: String? { rarityTier(card.rarity) == .unknown ? nil : card.rarity }
}

/// Variation sur `days` jours, seulement entre des cotes relevées (pas les moyennes d'amorce).
func recentChange(_ chart: FfiPriceChart?, days: Int64 = 7) -> RecentChange? {
    let points = (chart?.points ?? [])
        .filter { !$0.estimated && ($0.priceCents ?? 0) > 0 }
        .sorted { $0.epochDay < $1.epochDay }
    guard let last = points.last, let lastCents = last.priceCents,
          let from = points.last(where: { $0.epochDay <= last.epochDay - days }) ?? points.first,
          let fromCents = from.priceCents, last.epochDay > from.epochDay else { return nil }
    let delta = lastCents - fromCents
    return RecentChange(cents: delta, percent: Double(delta) * 100 / Double(fromCents), days: Int(last.epochDay - from.epochDay))
}

/// `nil` tant qu'il n'y a pas deux jours relevés, ou si la cote passe sous le prix le plus bas.
func priceRange(_ chart: FfiPriceChart?, priceCents: Int64?, floorCents: Int64?) -> PriceRange? {
    let prices = (chart?.points ?? []).filter { !$0.estimated }.compactMap(\.priceCents).filter { $0 > 0 }
    guard let price = priceCents, let floor = floorCents, floor > 0, prices.count >= 2 else { return nil }
    let high = max(prices.max() ?? 0, price)
    return floor <= price && high > floor ? PriceRange(lowCents: floor, highCents: high, priceCents: price) : nil
}

/// Prix d'achat moyen d'un exemplaire brut ; `nil` si aucun n'est renseigné.
func averagePurchaseCents(_ copies: [FfiOwnedCopy]) -> Int64? {
    var count: Int64 = 0
    var sum: Int64 = 0
    for copy in copies where copy.gradedLabel == nil {
        guard let paid = copy.purchasePriceCents, paid > 0 else { continue }
        count += Int64(copy.quantity)
        sum += paid * Int64(copy.quantity)
    }
    return count == 0 ? nil : sum / count
}

/// Centimes saisis au clavier (« 12,50 » ou « 12.50 ») ; `nil` si le champ est vide ou illisible.
func parseEuroCents(_ text: String) -> Int64? {
    let clean = text.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ",", with: ".")
    guard let euros = Double(clean), euros.isFinite, abs(euros) < 1_000_000_000 else { return nil }
    return max(Int64((euros * 100).rounded()), 0)
}

/// Nom complet d'un état de carte (sigles Cardmarket, identiques dans les deux langues).
func conditionName(_ code: String) -> String {
    switch code {
    case "MT", "M": "Mint"
    case "NM": "Near Mint"
    case "EX": "Excellent"
    case "GD": "Good"
    case "LP": "Light Played"
    case "PL": "Played"
    case "PO": "Poor"
    default: code
    }
}
