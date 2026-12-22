import Foundation

// Scanner une pile de cartes : chaque ajout ramène à la visée, et la séance garde la liste.

/// Carte ajoutée depuis l'ouverture du scanner.
struct ScannedCard: Identifiable, Equatable {
    let entryId: String
    let cardId: String
    let name: String
    /// Version, langue et état, tels qu'enregistrés.
    let summary: String
    let imageUrl: String?
    let quantity: Int
    let unitCents: Int64?
    var isSealed = false

    var id: String { entryId }
    var valueCents: Int64? { unitCents.map { $0 * Int64(quantity) } }

    init(entryId: String, cardId: String, name: String, summary: String, imageUrl: String?, quantity: Int, unitCents: Int64?, isSealed: Bool = false) {
        self.entryId = entryId
        self.cardId = cardId
        self.name = name
        self.summary = summary
        self.imageUrl = imageUrl
        self.quantity = quantity
        self.unitCents = unitCents
        self.isSealed = isSealed
    }

    /// Carte telle que `request` vient de l'enregistrer.
    init(entryId: String, detail: FfiCardDetail, request: FfiAddCardRequest) {
        let version = detail.variantPrices.count > 1 ? detail.variantPrices.first { $0.finish == request.finish }?.label : nil
        let graded = detail.gradedEstimates.first { $0.company == request.gradedCompany && $0.grade == request.gradedScore }
        let grade = request.gradedScore.map { "\(request.gradedCompany ?? "") \(gradeText($0))" }
        self.init(
            entryId: entryId,
            cardId: detail.card.id,
            name: detail.card.name,
            summary: [version, request.language, grade ?? request.condition].compactMap { $0 }.joined(separator: ", "),
            imageUrl: detail.card.imageUrl,
            quantity: Int(request.quantity),
            unitCents: request.gradedCompany == nil
                ? suggestedCents(detail, finish: request.finish, condition: request.condition)
                : graded?.estimatedEurCents
        )
    }
}

extension Array where Element == ScannedCard {
    var cardCount: Int { reduce(0) { $0 + $1.quantity } }
    var totalCents: Int64 { reduce(0) { $0 + ($1.valueCents ?? 0) } }
}

/// Prix proposé pour une version dans un état donné, d'après sa cote.
func suggestedCents(_ detail: FfiCardDetail, finish: String, condition: String) -> Int64? {
    guard let price = detail.variantPrices.first(where: { $0.finish == finish })?.priceCents, price > 0 else { return nil }
    let percent = detail.conditionPrices.first { $0.condition == condition }?.multiplierPercent ?? 100
    return (price * Int64(percent) + 50) / 100
}

/// Après un ajout, la carte est encore devant l'appareil : sans attendre, elle serait photographiée et
/// ajoutée une seconde fois. La prise de vue automatique reprend quand elle est partie, ou quand une
/// autre a pris une place nettement différente.
struct NextCardGate {
    private(set) var waiting = false
    private var restingAt: [CGPoint]?
    private var goneSince: TimeInterval?

    mutating func arm() {
        waiting = true
        restingAt = nil
        goneSince = nil
    }

    /// Vrai tant qu'il ne faut pas déclencher. `corners` : coins de la carte vue à l'instant `now` (s).
    mutating func blocks(_ corners: [CGPoint]?, frameWidth: CGFloat, now: TimeInterval) -> Bool {
        guard waiting else { return false }
        guard let corners else {
            let since = goneSince ?? now
            goneSince = since
            waiting = now - since < 0.35
            return waiting
        }
        goneSince = nil
        let start = restingAt ?? corners
        restingAt = start
        var moved: CGFloat = 0
        for (a, b) in zip(start, corners) {
            let dx = a.x - b.x
            let dy = a.y - b.y
            moved = max(moved, (dx * dx + dy * dy).squareRoot())
        }
        waiting = moved < frameWidth * 0.25
        return waiting
    }
}
