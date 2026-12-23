import Foundation

// Ce que les trois styles montrent : les objets de la collection, leur variation, leur tri.
// Mêmes règles que `OwnedItems.kt` et `PortfolioParts.kt` sur Android.

/// Un objet de la collection, prêt à afficher.
struct OwnedItem: Identifiable, Equatable {
    let entry: FfiPortfolioEntry
    let name: String
    /// Numéro de la carte ; vide pour un scellé.
    let number: String
    let setId: String?
    /// Extension d'une carte (avec sa note), ou type de scellé.
    let subtitle: String
    let imageUrl: String?
    let change: FfiPriceChange?
    var quoteConfidence: FfiPriceConfidence? = nil

    var id: String { entry.entryId }
    var isCard: Bool { entry.itemKind == "card" }
    var isGraded: Bool { entry.gradedLabel != nil }
    var title: String { entry.quantity > 1 ? "\(name) ×\(entry.quantity)" : name }
    var valueCents: Int64 { entry.totalMarketValueCents }

    /// Celle de la carte brute ne dit rien d'une carte gradée, ni d'une reverse ou d'une 1re édition.
    private var ownChange: FfiPriceChange? { isGraded || entry.otherVersion ? nil : change }

    /// Fiabilité de la cote ; inconnue pour une carte gradée ou une autre version.
    var confidence: FfiPriceConfidence? { isGraded || entry.otherVersion ? nil : quoteConfidence }

    /// Variation relevée.
    var deltaPercent: Double? { ownChange?.deltaPercent.map(Double.init) }

    /// Mini-courbe, seulement avec au moins deux jours relevés.
    var trend: [Double] {
        guard let points = ownChange?.points, points.count >= 2 else { return [] }
        return points.map(Double.init)
    }
}

func priceChangeKey(_ itemKind: String, _ catalogId: String) -> String { "\(itemKind):\(catalogId)" }

func ownedItems(
    entries: [FfiPortfolioEntry],
    cards: [String: FfiCard],
    sealed: [String: FfiSealedProduct],
    sets: [FfiCardSet],
    changes: [String: FfiPriceChange]
) -> [OwnedItem] {
    let setNames = Dictionary(sets.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
    return entries.map { entry in
        let card = entry.itemKind == "card" ? cards[entry.catalogId] : nil
        let box = entry.itemKind == "card" ? nil : sealed[entry.catalogId]
        let parts = [entry.gradedLabel, card.flatMap { setNames[$0.setId] }, box.map { sealedCategoryLabel($0.category) }]
        return OwnedItem(
            entry: entry,
            name: card?.name ?? box?.name ?? entry.catalogId,
            number: card?.number ?? "",
            setId: card?.setId,
            subtitle: parts.compactMap { $0 }.joined(separator: ", "),
            imageUrl: entry.imageUrl ?? card?.imageUrl ?? box.flatMap { sealedImageUrl($0.id) },
            change: changes[priceChangeKey(entry.itemKind, entry.catalogId)],
            quoteConfidence: card?.priceConfidence ?? box?.priceConfidence
        )
    }
}

/// « +12,4 % », « −2,1 % ».
func formatPercent(_ percent: Double) -> String {
    let sign = abs(percent) < 0.05 ? "" : (percent < 0 ? "−" : "+")
    return sign + abs(percent).formatted(.number.precision(.fractionLength(1)).locale(AppLanguage.locale)) + " %"
}

/// « +86,23 € », « −4,10 € », « 0,00 € ».
func formatGain(_ cents: Int64, currency: String = "EUR") -> String {
    let sign = cents < 0 ? "−" : (cents > 0 ? "+" : "")
    return sign + formatMoney(abs(cents), currency: currency)
}

/// Prix court d'une vignette : « 4,50 € », « 406 € », « — » sans cote.
func formatGalleryPrice(_ minorUnits: Int64, currency: String) -> String {
    if minorUnits <= 0 { return "—" }
    if currency == "JPY" { return formatMoney(minorUnits, currency: currency) }
    let symbol = ["USD": "$", "GBP": "£", "CHF": "CHF", "CAD": "CA$"][currency] ?? "€"
    let digits = minorUnits < 1_000 ? 2 : 0
    let amount = (Double(minorUnits) / 100).formatted(.number.precision(.fractionLength(digits)).locale(AppLanguage.locale))
    return "\(amount) \(symbol)"
}

/// Ordre des objets, mémorisé entre deux lancements (mêmes clés que sur Android).
enum HomeSort: String, CaseIterable, Identifiable {
    case valueDesc = "value_desc", valueAsc = "value_asc", recent, oldest, name, gain

    static let storageKey = "home_sort"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .valueDesc: tr("Valeur décroissante")
        case .valueAsc: tr("Valeur croissante")
        case .recent: tr("Ajout récent")
        case .oldest: tr("Ajout ancien")
        case .name: tr("Nom (A → Z)")
        case .gain: tr("Plus-value")
        }
    }
}

func sortedForHome(_ items: [OwnedItem], _ mode: HomeSort) -> [OwnedItem] {
    switch mode {
    case .valueDesc:
        return items.sorted { $0.valueCents > $1.valueCents }
    case .valueAsc:
        // Les objets sans cote (0) passent après les autres, pas en tête.
        return items.sorted { a, b in
            (a.valueCents <= 0) != (b.valueCents <= 0) ? b.valueCents <= 0 : a.valueCents < b.valueCents
        }
    case .recent:
        return items.sorted { a, b in
            a.entry.addedAtUnix != b.entry.addedAtUnix ? a.entry.addedAtUnix > b.entry.addedAtUnix : a.valueCents > b.valueCents
        }
    case .oldest:
        return items.sorted { a, b in
            a.entry.addedAtUnix != b.entry.addedAtUnix ? a.entry.addedAtUnix < b.entry.addedAtUnix : a.valueCents > b.valueCents
        }
    case .name:
        let french = Locale(identifier: "fr_FR")
        return items.sorted {
            $0.name.compare($1.name, options: [.caseInsensitive, .diacriticInsensitive], range: nil, locale: french) == .orderedAscending
        }
    case .gain:
        // Sans prix d'achat, pas de plus-value connue : ces lignes passent en dernier.
        return items.sorted { a, b in
            switch (a.entry.unrealizedPnlCents, b.entry.unrealizedPnlCents) {
            case let (x?, y?): x > y
            case (_?, nil): true
            default: false
            }
        }
    }
}
