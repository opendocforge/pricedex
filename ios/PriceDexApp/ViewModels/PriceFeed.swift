import Foundation

/// Fichiers du flux publié chaque jour sur la branche `price-feed` (même source que sur Android) :
/// historique des cotes par extension, tendances du marché.
actor PriceFeedClient {
    static let shared = PriceFeedClient()
    static let baseURL = "https://raw.githubusercontent.com/opendocforge/pricedex/price-feed/"

    private var cache: [String: (fetchedAt: Date, body: String)] = [:]

    /// Lit un fichier du flux (`trends.json`, `history/pkmn-sv03.5.json`…), gardé 30 minutes en
    /// mémoire. `nil` hors ligne ou si le fichier n'existe pas encore (premiers jours du flux).
    func fetch(_ path: String, maxAge: TimeInterval = 30 * 60) async -> String? {
        if let cached = cache[path], Date().timeIntervalSince(cached.fetchedAt) < maxAge {
            return cached.body
        }
        guard let url = URL(string: Self.baseURL + path) else { return nil }
        var request = URLRequest(url: url)
        request.timeoutInterval = 15
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        do {
            let (data, response) = try await URLSession.shared.data(for: request)
            guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
                  let body = String(data: data, encoding: .utf8) else {
                return cache[path]?.body
            }
            cache[path] = (Date(), body)
            return body
        } catch {
            return cache[path]?.body
        }
    }
}

/// Moteur passé à un calcul hors du fil principal : le moteur Rust accepte les appels de
/// plusieurs fils (ses accès à la base sont protégés).
struct EngineRef: @unchecked Sendable {
    let engine: PriceDexEngine
}
