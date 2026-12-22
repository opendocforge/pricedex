import CoreMotion
import SwiftUI
import UIKit

/// Inclinaison du téléphone, lissée, entre -1 et 1 : elle fait vivre le reflet des cartes holo
/// (même effet que sur Android). Ces mesures ne demandent aucune autorisation et ne quittent pas l'app.
@MainActor
final class DeviceTilt: ObservableObject {
    @Published private(set) var x: CGFloat = 0
    @Published private(set) var y: CGFloat = 0
    private let motion = CMMotionManager()

    func start() {
        guard motion.isDeviceMotionAvailable, !motion.isDeviceMotionActive,
              !UIAccessibility.isReduceMotionEnabled else { return }
        motion.deviceMotionUpdateInterval = 1.0 / 30.0
        motion.startDeviceMotionUpdates(to: .main) { [weak self] data, _ in
            guard let gravity = data?.gravity else { return }
            // La file principale livre ces mesures : l'acteur principal est donc déjà le nôtre.
            MainActor.assumeIsolated { self?.follow(gravityX: gravity.x, gravityY: gravity.y) }
        }
    }

    func stop() {
        motion.stopDeviceMotionUpdates()
        x = 0
        y = 0
    }

    /// `gravityY` vaut environ -0,4 quand on tient le téléphone pour lire : c'est le repos.
    private func follow(gravityX: Double, gravityY: Double) {
        let nextX = x * 0.8 + max(-1, min(1, CGFloat(gravityX) * 1.6)) * 0.2
        let nextY = y * 0.8 + max(-1, min(1, CGFloat(-0.4 - gravityY) * 1.6)) * 0.2
        // Téléphone posé : rien à redessiner.
        guard abs(nextX - x) + abs(nextY - y) > 0.004 else { return }
        x = nextX
        y = nextY
    }
}
