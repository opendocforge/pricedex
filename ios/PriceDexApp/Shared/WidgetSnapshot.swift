import Foundation

/// Valeurs partagées entre l'app et ses widgets. Une extension ne voit pas les
/// `UserDefaults.standard` de l'app : il faut l'App Group déclaré dans les deux entitlements.
enum WidgetSnapshot {
    static let appGroup = "group.fr.pepite.app"
    /// Valeur de la collection. Enregistré par les widgets déjà posés : ne pas le changer.
    static let widgetKind = "PriceDexPortfolioWidget"
    static let setKind = "PepiteFollowedSetWidget"
    static let moversKind = "PepitePriceMoversWidget"
    static let valueKey = "pricedex_widget_value"
    static let roiKey = "pricedex_widget_roi"
    static let privacyKey = "pricedex_widget_privacy"
    static let contentKey = "pepite_widget_content"

    /// Repli sur `.standard` si l'App Group n'est pas configuré (le widget restera alors vide).
    static var defaults: UserDefaults {
        UserDefaults(suiteName: appGroup) ?? .standard
    }

    static func save(_ content: WidgetContent) {
        if let data = try? JSONEncoder().encode(content) { defaults.set(data, forKey: contentKey) }
    }

    static func load() -> WidgetContent {
        defaults.data(forKey: contentKey).flatMap { try? JSONDecoder().decode(WidgetContent.self, from: $0) } ?? WidgetContent()
    }
}

/// Ce que montrent « Extension suivie » et « Hausses et baisses », prêt à afficher.
struct WidgetContent: Codable, Equatable {
    struct FollowedSet: Codable, Equatable {
        let id: String
        let name: String
        let owned: Int
        let total: Int
        let percent: Int
    }

    struct Mover: Codable, Equatable, Identifiable {
        let id: String
        let name: String
        /// nil en mode discret.
        let price: String?
        let change: String
        let up: Bool
    }

    var set: FollowedSet?
    var movers: [Mover] = []
}

/// Écran qu'un widget ouvre dans l'app.
enum WidgetLink: Equatable {
    case card(String)
    case set(String)

    var url: URL? {
        var parts = URLComponents()
        parts.scheme = "pepite"
        switch self {
        case .card(let id): (parts.host, parts.path) = ("carte", "/" + id)
        case .set(let id): (parts.host, parts.path) = ("extension", "/" + id)
        }
        return parts.url
    }

    init?(_ url: URL) {
        guard url.scheme == "pepite", url.path.count > 1 else { return nil }
        let id = String(url.path.dropFirst())
        switch url.host {
        case "carte": self = .card(id)
        case "extension": self = .set(id)
        default: return nil
        }
    }
}
