import Foundation

/// Courbe de la valeur, placée selon les vraies dates (les relevés ne sont pas à intervalle
/// régulier). L'axe vertical va vers le bas, comme à l'écran.
struct CurveShape {
    let coords: [CGPoint]
    private let firstDay: Int64
    private let lastDay: Int64
    private let width: CGFloat

    init(points: [FfiPortfolioPoint], width: CGFloat, top: CGFloat, bottom: CGFloat) {
        let first = points.first?.epochDay ?? 0
        let last = points.last?.epochDay ?? 0
        let low = points.map(\.marketValueCents).min() ?? 0
        let high = points.map(\.marketValueCents).max() ?? 0
        firstDay = first
        lastDay = last
        self.width = width
        coords = points.map { p in
            // Valeur constante : une ligne à mi-hauteur, pas collée en bas.
            let level = high > low ? CGFloat(p.marketValueCents - low) / CGFloat(high - low) : 0.5
            return CGPoint(x: CurveShape.x(p.epochDay, first, last, width), y: bottom - level * (bottom - top))
        }
    }

    private static func x(_ day: Int64, _ first: Int64, _ last: Int64, _ width: CGFloat) -> CGFloat {
        CGFloat(day - first) / CGFloat(max(last - first, 1)) * width
    }

    func covers(_ epochDay: Int64) -> Bool { !coords.isEmpty && epochDay >= firstDay && epochDay <= lastDay }

    func x(at epochDay: Int64) -> CGFloat { Self.x(epochDay, firstDay, lastDay, width) }

    /// Hauteur de la courbe lissée à cette abscisse.
    func y(at x: CGFloat) -> CGFloat {
        guard let end = coords.firstIndex(where: { $0.x >= x }) else { return coords.last?.y ?? 0 }
        if end == 0 { return coords[0].y }
        let a = coords[end - 1], b = coords[end]
        let wanted = (x - a.x) / max(b.x - a.x, 0.001)
        var low: CGFloat = 0, high: CGFloat = 1
        for _ in 0..<16 {
            let t = (low + high) / 2
            if 1.5 * t * (1 - t) + t * t * t < wanted { low = t } else { high = t }
        }
        let t = (low + high) / 2
        return a.y + (b.y - a.y) * (3 - 2 * t) * t * t
    }
}

/// Carte épinglée sur la courbe, à l'abscisse du jour où elle a été ajoutée.
struct CurvePin: Identifiable {
    let item: OwnedItem
    let x: CGFloat
    var id: String { item.id }
}

/// Cartes à épingler là où elles ont été ajoutées : les plus chères de la période, trois au plus,
/// assez espacées pour ne pas se couvrir.
func pinnedItems(_ items: [OwnedItem], on shape: CurveShape, spacing: CGFloat, max count: Int = 3) -> [CurvePin] {
    var kept: [CurvePin] = []
    for item in items.filter({ $0.imageUrl != nil && $0.valueCents > 0 }).sorted(by: { $0.valueCents > $1.valueCents }) {
        if kept.count == count { break }
        let day = Int64((Double(item.entry.addedAtUnix) / 86_400).rounded(.down))
        guard shape.covers(day) else { continue }
        let x = shape.x(at: day)
        if kept.allSatisfy({ abs($0.x - x) >= spacing }) { kept.append(CurvePin(item: item, x: x)) }
    }
    return kept
}
