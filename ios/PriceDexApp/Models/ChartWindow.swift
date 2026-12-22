import Foundation

extension [FfiChartPoint] {
    /// Points depuis `from`. Les prix américains ne sont relevés qu'une fois par semaine : sans deux
    /// points, le relevé d'avant sert de départ.
    func window(from: Int64) -> [FfiChartPoint] {
        let inside = filter { $0.epochDay >= from }
        if inside.filter({ $0.priceCents != nil }).count >= 2 { return inside }
        let before = last { $0.epochDay < from && $0.priceCents != nil }
        return [before].compactMap { $0 } + inside
    }
}
