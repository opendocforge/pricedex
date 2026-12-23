import Observation
import SwiftUI
import UIKit

/// Teinte de chaque carte montrée par la Vitrine, calculée une fois par image (moteur `cardTone`).
@MainActor
@Observable
final class CardTones {
    static let shared = CardTones()

    private var known: [String: VitrineTone] = [:]

    subscript(imageUrl: String?) -> VitrineTone? { imageUrl.flatMap { known[$0] } }

    /// Lit une petite version de l'image (souvent déjà en cache) et en tire la teinte.
    @discardableResult
    func load(_ imageUrl: String?) async -> VitrineTone? {
        guard let imageUrl else { return nil }
        if let tone = known[imageUrl] { return tone }
        for url in cardImageCandidates(imageUrl) {
            guard let (data, _) = try? await URLSession.shared.data(from: url) else { return nil }
            guard let tone = await runInBackground({ Self.tone(of: data) }) else { continue }
            known[imageUrl] = tone
            return tone
        }
        return nil
    }

    private nonisolated static func tone(of data: Data) -> VitrineTone? {
        guard let image = UIImage(data: data)?.cgImage else { return nil }
        let width = 72, height = 100
        var pixels = Data(count: width * height * 4)
        // Rouge, vert, bleu, opacité : l'ordre attendu par le moteur.
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return false }
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        guard drawn else { return nil }
        let light = cardTone(rgba: pixels, width: UInt32(width), dark: false)
        let dark = cardTone(rgba: pixels, width: UInt32(width), dark: true)
        return VitrineTone(lightGround: light.ground, lightGlow: light.glow, darkGround: dark.ground, darkGlow: dark.glow)
    }
}
