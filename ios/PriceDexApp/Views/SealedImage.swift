import SwiftUI
import UIKit

// Les produits scellés : montrés entiers et sans leur fond blanc, jamais recadrés comme une carte.

/// Adresses à essayer pour la photo d'un produit : la grande quand elle doit remplir l'écran, puis la petite.
func productPhotoCandidates(_ address: String?, large: Bool) -> [URL] {
    guard let address, let url = URL(string: address) else { return [] }
    let small = "_in_400x400.jpg"
    guard large, address.hasSuffix(small) else { return [url] }
    let big = String(address.dropLast(small.count)) + "_in_1000x1000.jpg"
    return [URL(string: big), url].compactMap { $0 }
}

/// Pixels d'une image ramenée à `width` × `height` : rouge, vert, bleu, opacité, l'ordre attendu par le moteur.
func rgbaPixels(_ image: CGImage, width: Int, height: Int) -> Data? {
    var pixels = Data(count: width * height * 4)
    let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
        guard let context = CGContext(
            data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else { return false }
        context.interpolationQuality = .high
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        return true
    }
    return drawn ? pixels : nil
}

/// Photos de produits sans leur fond blanc (moteur `cutOutProduct`), calculées une fois et gardées en mémoire.
@MainActor
final class ProductPhotos {
    static let shared = ProductPhotos()

    private let photos = NSCache<NSURL, UIImage>()

    private init() { photos.totalCostLimit = 64 * 1_024 * 1_024 }

    func cached(_ candidates: [URL]) -> UIImage? {
        for url in candidates {
            if let photo = photos.object(forKey: url as NSURL) { return photo }
        }
        return nil
    }

    func load(_ candidates: [URL]) async -> UIImage? {
        for url in candidates {
            if let known = photos.object(forKey: url as NSURL) { return known }
            guard let (data, _) = try? await URLSession.shared.data(from: url) else { return nil }
            guard let photo = await runInBackground({ Self.cutOut(data) }) else { continue }
            let cost = Int(photo.size.width * photo.size.height) * 4
            photos.setObject(photo, forKey: url as NSURL, cost: cost)
            return photo
        }
        return nil
    }

    /// Une photo sans fond blanc reste telle quelle.
    private nonisolated static func cutOut(_ data: Data) -> UIImage? {
        guard let photo = UIImage(data: data)?.cgImage else { return nil }
        // Assez pour l'écran, vite détouré.
        let scale = min(1, 800 / Double(max(photo.width, photo.height)))
        let width = max(Int(Double(photo.width) * scale), 1)
        let height = max(Int(Double(photo.height) * scale), 1)
        guard let pixels = rgbaPixels(photo, width: width, height: height),
              let cut = cutOutProduct(rgba: pixels, width: UInt32(width)),
              let provider = CGDataProvider(data: cut.rgba as CFData),
              let image = CGImage(
                  width: Int(cut.width), height: Int(cut.height), bitsPerComponent: 8, bitsPerPixel: 32,
                  bytesPerRow: Int(cut.width) * 4, space: CGColorSpaceCreateDeviceRGB(),
                  bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.last.rawValue),
                  provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent
              )
        else { return UIImage(cgImage: photo) }
        return UIImage(cgImage: image)
    }
}

/// Donne à `content` la photo détourée d'un produit, ou rien tant qu'elle manque.
struct ProductPhoto<Content: View>: View {
    private let candidates: [URL]
    private let content: (UIImage?) -> Content
    @State private var loaded: UIImage?

    init(_ address: String?, large: Bool = false, @ViewBuilder content: @escaping (UIImage?) -> Content) {
        candidates = productPhotoCandidates(address, large: large)
        self.content = content
    }

    var body: some View {
        content(loaded ?? ProductPhotos.shared.cached(candidates))
            .task(id: candidates) {
                loaded = nil
                loaded = await ProductPhotos.shared.load(candidates)
            }
    }
}

/// Photo d'un produit, entière ; un colis dessiné quand elle manque.
struct ProductImage: View {
    let url: String?
    var large = false

    var body: some View {
        ProductPhoto(url, large: large) { photo in
            if let photo {
                Image(uiImage: photo).resizable().scaledToFit()
            } else {
                RoundedRectangle(cornerRadius: 8)
                    .fill(Obsidian.surfaceElevated)
                    .overlay { Image(systemName: "shippingbox").foregroundStyle(Obsidian.textMuted) }
            }
        }
    }
}

/// Un produit debout, à sa taille naturelle dans `room`, avec son ombre au pied : c'est elle qui le pose, sans cadre.
struct StandingProduct: View {
    let photo: UIImage?
    let room: CGSize

    static func size(of photo: UIImage?, in room: CGSize) -> CGSize {
        let shape = photo.map { $0.size.width / max($0.size.height, 1) } ?? 1
        let width = min(room.width, room.height * shape)
        return CGSize(width: width, height: width / max(shape, 0.01))
    }

    var body: some View {
        let size = Self.size(of: photo, in: room)
        ZStack(alignment: .bottom) {
            if let photo {
                shadow(width: size.width)
                Image(uiImage: photo).resizable()
            } else {
                Image(systemName: "shippingbox")
                    .font(.system(size: 72))
                    .foregroundStyle(Obsidian.textSecondary)
            }
        }
        .frame(width: size.width, height: size.height)
    }

    private func shadow(width: CGFloat) -> some View {
        let height: CGFloat = 24
        return Ellipse()
            .fill(EllipticalGradient(
                stops: [
                    .init(color: .black.opacity(0.6), location: 0),
                    .init(color: .black.opacity(0.32), location: 0.6),
                    .init(color: .clear, location: 1),
                ],
                center: .center
            ))
            .frame(width: width * 1.1, height: height)
            .offset(y: 11)
    }
}

/// La planche de l'étagère, sur toute la largeur : le dessus éclairé, puis le chant dans l'ombre.
private struct Plank: View {
    let color: Color
    static let height: CGFloat = 34
    static let bottom: CGFloat = 6

    var body: some View {
        VStack(spacing: 0) {
            LinearGradient(colors: [color.opacity(0.55), color], startPoint: .top, endPoint: .bottom)
                .frame(height: Self.height * 0.5)
            Color.black.opacity(0.42).frame(height: Self.height * 0.28)
            LinearGradient(colors: [.black.opacity(0.25), .clear], startPoint: .top, endPoint: .bottom)
        }
        .frame(height: Self.height)
        .accessibilityHidden(true)
    }
}

/// Accueil « Vitrine » : un produit scellé posé sur l'étagère, son prix géant derrière.
struct ShelfPage: View {
    let item: OwnedItem
    let price: String
    let onOpen: () -> Void

    /// Le produit est posé un peu en arrière du chant de la planche.
    private static let productBottom: CGFloat = 26

    var body: some View {
        let tone = CardTones.shared[item.imageUrl] ?? Appearance.shared.tone
        let glow = Color(hex: tone.glow(dark: Appearance.shared.darkMode))
        GeometryReader { geo in
            let stage = geo.size.height
            let room = CGSize(width: geo.size.width * 0.84, height: stage * 0.68)
            ProductPhoto(item.imageUrl, large: true) { photo in
                let top = stage - Self.productBottom - StandingProduct.size(of: photo, in: room).height
                let digits = GiantPrice.digitsBottom(of: price, width: geo.size.width, maxHeight: stage * 0.46)
                ZStack {
                    GiantPrice(text: price, color: glow, width: geo.size.width, maxHeight: stage * 0.46)
                        .frame(maxHeight: .infinity, alignment: .top)
                        // Le haut du produit recouvre toujours un peu le prix, comme une carte : le prix descend
                        // avec les produits bas.
                        .offset(y: min(max(top - digits, 0), stage * 0.3))
                        .slidesBehind()
                    Plank(color: glow)
                        .padding(.bottom, Plank.bottom)
                        .frame(maxHeight: .infinity, alignment: .bottom)
                    Button(action: onOpen) {
                        StandingProduct(photo: photo, room: room).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text(verbatim: item.title))
                    .padding(.bottom, Self.productBottom)
                    .frame(maxHeight: .infinity, alignment: .bottom)
                }
                .frame(width: geo.size.width, height: stage)
            }
        }
    }
}
