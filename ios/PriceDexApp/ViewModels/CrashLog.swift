import Foundation
import MetricKit
import SwiftUI
import UIKit

/// Rapports de plantage locaux, sans service tiers (comme `CrashLog` sur Android).
///
/// - MetricKit remet au lancement suivant le diagnostic d'un plantage (pile d'appels, signal,
///   version de l'app, modèle d'appareil) : il est gardé dans un fichier privé.
/// - Une exception Objective-C non rattrapée est aussi écrite sur le moment.
///
/// L'app propose ensuite d'envoyer le rapport (feuille de partage) ou de l'ignorer. Il ne contient
/// jamais de données de collection.
final class CrashLog: NSObject, ObservableObject, MXMetricManagerSubscriber {
    static let shared = CrashLog()

    /// Le rapport laissé par une session précédente, s'il y en a un.
    @Published var pendingReport: String?

    private static let maxChars = 60_000

    private static var fileURL: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("last-crash.txt")
    }

    func install() {
        MXMetricManager.shared.add(self)
        NSSetUncaughtExceptionHandler { exception in
            CrashLog.writeException(exception)
        }
        pendingReport = try? String(contentsOf: Self.fileURL, encoding: .utf8)
    }

    func discard() {
        try? FileManager.default.removeItem(at: Self.fileURL)
        pendingReport = nil
    }

    // MARK: MetricKit

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        let crashes = payloads.flatMap { $0.crashDiagnostics ?? [] }
        guard !crashes.isEmpty else { return }
        var report = Self.header()
        for crash in crashes {
            report += String(decoding: crash.jsonRepresentation(), as: UTF8.self)
            report += "\n\n"
        }
        Self.save(report)
        DispatchQueue.main.async { self.pendingReport = String(report.prefix(Self.maxChars)) }
    }

    // MARK: Écriture

    private static func writeException(_ exception: NSException) {
        var report = header()
        report += "Exception: \(exception.name.rawValue)\n"
        report += "Raison: \(exception.reason ?? "?")\n\n"
        report += exception.callStackSymbols.joined(separator: "\n")
        save(report)
    }

    private static func header() -> String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        let device = UIDevice.current
        return """
        Pépite (fr.pepite.app) \(version) (\(build))
        Date: \(ISO8601DateFormatter().string(from: Date()))
        Appareil: \(device.model), \(device.systemName) \(device.systemVersion)

        """
    }

    private static func save(_ report: String) {
        try? String(report.prefix(maxChars)).write(to: fileURL, atomically: true, encoding: .utf8)
    }
}

/// Feuille de partage système pour envoyer un texte (rapport de plantage).
struct ShareTextSheet: UIViewControllerRepresentable {
    let text: String

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [text], applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// Feuille de partage système pour un fichier (export du compte, export CSV).
struct ShareFileSheet: UIViewControllerRepresentable {
    let url: URL

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url], applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
