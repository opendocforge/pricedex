import Foundation

/// Valeurs partagées entre l'app et le widget. Une extension ne voit pas les
/// `UserDefaults.standard` de l'app : il faut l'App Group déclaré dans les deux entitlements.
enum WidgetSnapshot {
    static let appGroup = "group.fr.pricedex.app"
    static let widgetKind = "PriceDexPortfolioWidget"
    static let valueKey = "pricedex_widget_value"
    static let roiKey = "pricedex_widget_roi"
    static let privacyKey = "pricedex_widget_privacy"

    /// Repli sur `.standard` si l'App Group n'est pas configuré (le widget restera alors vide).
    static var defaults: UserDefaults {
        UserDefaults(suiteName: appGroup) ?? .standard
    }
}
