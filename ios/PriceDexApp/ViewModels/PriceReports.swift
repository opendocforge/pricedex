import Foundation

/// Envoie les signalements de prix en attente : tout de suite, puis à chaque ouverture de l'app
/// tant que le serveur ne les a pas reçus (hors ligne, serveur en veille).
@MainActor
final class PriceReports {
    static let shared = PriceReports()

    private let pending = PendingPriceReports()
    private var isSending = false

    func send(_ report: PriceReport) {
        pending.add(report)
        Task { await flush() }
    }

    func flush() async {
        guard !isSending else { return }
        isSending = true
        defer { isSending = false }
        // Relu à chaque tour : un signalement ajouté pendant l'envoi part à la suite.
        while let next = pending.all.first {
            guard let status = await post(next), (200..<300).contains(status) || PriceReport.isRefused(status) else { return }
            pending.remove(next)
        }
    }

    private func post(_ report: PriceReport) async -> Int? {
        guard let url = URL(string: PriceDexStore.defaultApiBaseURL + "/api/v1/price-reports"),
              let body = try? JSONEncoder().encode(report) else { return nil }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = body
        // Le serveur met jusqu'à une minute à sortir de veille.
        request.timeoutInterval = 65
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(pricedexUserAgent, forHTTPHeaderField: "User-Agent")
        guard let (_, response) = try? await URLSession.shared.data(for: request) else { return nil }
        return (response as? HTTPURLResponse)?.statusCode
    }
}
