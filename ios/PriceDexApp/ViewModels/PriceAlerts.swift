import BackgroundTasks
import Foundation
import UIKit
import UserNotifications

/// Notifications des alertes de prix : une par seuil franchi, qui ouvre la bonne carte
/// (même règle que `PriceAlertWorker` sur Android).
enum PriceAlertNotifier {
    static let cardKey = "pepite_card"

    /// Demande l'autorisation au moment où elle sert : à la première alerte posée.
    static func requestPermission() async {
        _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
    }

    /// Annonce les seuils franchis depuis la dernière fois. Le moteur retient ce qui a été annoncé et
    /// réarme l'alerte quand le prix repasse de l'autre côté. Sans autorisation, rien n'est marqué
    /// comme annoncé : l'alerte partira dès que les notifications seront permises.
    static func notifyNewAlerts(engine: PriceDexEngine) async {
        let center = UNUserNotificationCenter.current()
        let status = await center.notificationSettings().authorizationStatus
        guard status == .authorized || status == .provisional else { return }
        for alert in (try? engine.takeNewAlerts()) ?? [] {
            try? await center.add(UNNotificationRequest(identifier: alert.alertId, content: content(for: alert), trigger: nil))
        }
    }

    static func content(for alert: FfiTriggeredAlert) -> UNMutableNotificationContent {
        let price = formatMoney(alert.currentPriceCents, currency: alert.currency)
        let threshold = formatMoney(alert.thresholdCents, currency: alert.currency)
        let content = UNMutableNotificationContent()
        content.title = alert.cardName
        content.body = alert.direction == "above"
            ? tr("Cote à \(price), au-dessus de ton seuil de \(threshold)")
            : tr("Cote à \(price), sous ton seuil de \(threshold)")
        content.sound = .default
        content.threadIdentifier = "price_alerts"
        content.userInfo = [cardKey: alert.catalogId]
        return content
    }
}

/// Toucher une notification ouvre la fiche de sa carte ; app ouverte, la bannière s'affiche aussi.
final class NotificationTaps: NSObject, UNUserNotificationCenterDelegate {
    static let shared = NotificationTaps()

    func userNotificationCenter(_ center: UNUserNotificationCenter,
                                willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .list, .sound])
    }

    // Variante avec rappel, et non `async` : iOS exige que la fin soit signalée sur le fil principal,
    // sinon l'app se ferme en s'ouvrant depuis la notification.
    func userNotificationCenter(_ center: UNUserNotificationCenter,
                                didReceive response: UNNotificationResponse,
                                withCompletionHandler completionHandler: @escaping () -> Void) {
        let card = response.notification.request.content.userInfo[PriceAlertNotifier.cardKey] as? String
        Task { @MainActor in
            if let card { AppNavigation.shared.openCard(card) }
            completionHandler()
        }
    }
}

/// Actualisation des cotes en arrière-plan, pour que les alertes partent sans ouvrir l'app.
/// iOS choisit le moment (souvent la nuit, sur secteur ou en Wi-Fi) : six heures est un minimum.
enum PriceRefreshTask {
    static let identifier = "fr.pepite.app.prices"

    static func schedule() {
        let request = BGAppRefreshTaskRequest(identifier: identifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 6 * 3_600)
        try? BGTaskScheduler.shared.submit(request)
    }
}
