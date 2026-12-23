import Foundation

// Style « Classeur » : une extension devient un classeur de pages de neuf cases. Mêmes règles que
// `BinderBook.kt` sur Android.

/// Classeur d'une extension commencée, avec la couleur de son intercalaire.
struct SetBinder: Identifiable, Equatable {
    let set: FfiCardSet
    let owned: Int
    var color: DividerColor
    /// Valeur des cartes brutes possédées, dans la devise affichée.
    let valueCents: Int64
    /// Les plus chères d'abord.
    let topItems: [OwnedItem]

    var id: String { self.set.id }
    var total: Int { max(Int(set.totalCards), owned) }
    var progress: Double { total == 0 ? 0 : Double(owned) / Double(total) }
    var missing: Int { total - owned }

    var percent: Int { completionPercent(owned: owned, total: total) }
}

/// « 16 % » ; jamais « 0 % » pour une extension commencée ni « 100 % » avant la dernière carte.
func completionPercent(owned: Int, total: Int) -> Int {
    if owned == 0 || total == 0 { return 0 }
    if owned >= total { return 100 }
    return min(max(Int((Double(owned) / Double(total) * 100).rounded()), 1), 99)
}

/// Extension montrée par le widget : celle épinglée depuis sa page ; à défaut, la plus avancée de
/// celles qui restent à finir.
func followedSet(pinnedId: String, sets: [FfiCardSet], ownedBySet: [String: UInt32]) -> WidgetContent.FollowedSet? {
    func of(_ set: FfiCardSet) -> WidgetContent.FollowedSet {
        let owned = Int(ownedBySet[set.id] ?? 0)
        let total = max(Int(set.totalCards), owned)
        return .init(id: set.id, name: set.name, owned: owned, total: total, percent: completionPercent(owned: owned, total: total))
    }
    if let pinned = sets.first(where: { $0.id == pinnedId }) { return of(pinned) }
    let started = sets.filter { (ownedBySet[$0.id] ?? 0) > 0 }.map(of).sorted { a, b in
        let (x, y) = (a.owned * b.total, b.owned * a.total)
        return x != y ? x > y : a.owned > b.owned
    }
    return started.first { $0.owned < $0.total } ?? started.first
}

/// Un classeur par extension commencée, le plus avancé d'abord. La couleur suit l'ordre d'arrivée
/// dans la collection : compléter une page ne change pas la couleur des autres classeurs. Seule
/// exception, deux des premiers classeurs (côte à côte à l'écran) n'ont jamais la même.
func setBinders(items: [OwnedItem], sets: [FfiCardSet], ownedBySet: [String: UInt32]) -> [SetBinder] {
    let bySet = Dictionary(grouping: items.filter { $0.isCard && $0.setId != nil }) { $0.setId ?? "" }
    let firstSeen = bySet.mapValues { $0.map(\.entry.addedAtUnix).min() ?? 0 }
    let arrival = firstSeen.sorted { a, b in a.value != b.value ? a.value < b.value : a.key < b.key }
    let colorRank = Dictionary(uniqueKeysWithValues: arrival.enumerated().map { ($0.element.key, $0.offset) })
    var binders: [SetBinder] = sets.compactMap { set in
        guard let cards = bySet[set.id], let owned = ownedBySet[set.id], owned > 0 else { return nil }
        let raw = cards.filter { !$0.isGraded }
        return SetBinder(
            set: set,
            owned: Int(owned),
            color: DividerColor.all[(colorRank[set.id] ?? 0) % DividerColor.all.count],
            valueCents: raw.reduce(0) { $0 + $1.valueCents },
            topItems: raw.sorted { $0.valueCents > $1.valueCents }
        )
    }
    binders.sort { a, b in a.progress != b.progress ? a.progress > b.progress : a.owned > b.owned }
    var taken = Set<DividerColor>()
    for i in binders.indices.prefix(DividerColor.all.count) where !taken.insert(binders[i].color).inserted {
        guard let free = DividerColor.all.first(where: { !taken.contains($0) }) else { break }
        taken.insert(free)
        binders[i].color = free
    }
    return binders
}

/// Pages d'un classeur : les cartes dans l'ordre des numéros, neuf par page.
struct BinderPages: Equatable {
    static let pockets = 9
    let slots: [FfiBinderSlot]

    var count: Int { (slots.count + Self.pockets - 1) / Self.pockets }

    func page(_ index: Int) -> [FfiBinderSlot] {
        Array(slots.dropFirst(index * Self.pockets).prefix(Self.pockets))
    }

    /// La page la mieux remplie : celle qu'on a envie de voir en ouvrant.
    func fullest() -> Int {
        var best = 0, bestCount = -1
        for index in 0..<count {
            let owned = page(index).filter { $0.ownedQuantity > 0 }.count
            if owned > bestCount { (best, bestCount) = (index, owned) }
        }
        return best
    }

    /// Page et case (à partir de 0) d'une carte, ou `nil` si elle n'est pas dans ce classeur.
    func locate(_ cardId: String) -> (page: Int, pocket: Int)? {
        slots.firstIndex { $0.cardId == cardId }.map { ($0 / Self.pockets, $0 % Self.pockets) }
    }

    /// Ce qu'il manque à une page : nombre de cartes, somme des cotes connues, cotes inconnues.
    func missing(_ index: Int) -> MissingCards {
        let empty = page(index).filter { $0.ownedQuantity == 0 }
        return MissingCards(
            cards: empty.count,
            cents: empty.reduce(0) { $0 + ($1.marketPriceEurCents ?? 0) },
            unpriced: empty.filter { ($0.marketPriceEurCents ?? 0) <= 0 }.count
        )
    }
}

struct MissingCards: Equatable {
    let cards: Int
    let cents: Int64
    let unpriced: Int
}

private let nameBreaks = [" à ", " de ", " du ", " des ", " et ", " of ", " and ", " & ", " : ", ": ", " – ", " - ", " ("]

/// « Évolutions à Paldea » → « Évolutions », « Collection McDonald's 2021 » → « McDonald's 2021 » :
/// le nom qui tient sur un dos ou un intercalaire.
func shortSetName(_ name: String, max length: Int = 11) -> String {
    let own = name.hasPrefix("Collection ") ? String(name.dropFirst("Collection ".count)) : name
    if own.count <= length { return own }
    let cuts = nameBreaks.compactMap { own.range(of: $0)?.lowerBound }
        .filter { own.distance(from: own.startIndex, to: $0) >= 4 }
    let head = cuts.min().map { String(own[..<$0]) } ?? own
    if head.count <= length { return head }
    // Autant de mots entiers que possible.
    let start = head.prefix(length + 1)
    let words = start.lastIndex(of: " ").map { String(start[..<$0]) } ?? ""
    return words.count >= 4 ? words : head
}

/// « #4/102 », ou `nil` pour les cartes sans numéro (énergies, anciennes cartes japonaises).
func numberTag(_ number: String) -> String? { number.isEmpty ? nil : "#\(number)" }

/// « Smogo (4/102) », ou le nom seul.
func nameWithNumber(_ name: String, _ number: String) -> String { number.isEmpty ? name : "\(name) (\(number))" }
