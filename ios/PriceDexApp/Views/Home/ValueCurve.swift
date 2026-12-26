import SwiftUI

extension CurveShape {
    var path: Path {
        Path { path in
            guard let start = coords.first else { return }
            path.move(to: start)
            for (a, b) in zip(coords, coords.dropFirst()) {
                let mid = (a.x + b.x) / 2
                path.addCurve(to: b, control1: CGPoint(x: mid, y: a.y), control2: CGPoint(x: mid, y: b.y))
            }
        }
    }
}

/// Courbe de la valeur ; les cartes de `pins` y sont épinglées le jour de leur arrivée.
struct ValueCurve: View {
    let points: [FfiPortfolioPoint]
    /// Lu par VoiceOver à la place du dessin.
    let description: String
    var color: Color = Obsidian.accent
    var lineWidth: CGFloat = 2
    var fillOpacity: Double = 0
    var pins: [OwnedItem] = []
    var bottomInset: CGFloat = 10

    private static let pin = CGSize(width: 30, height: 42)
    private static let stem: CGFloat = 12

    var body: some View {
        GeometryReader { geo in
            let (shape, pinned) = layout(in: geo.size)
            let line = shape.path
            ZStack(alignment: .topLeading) {
                if fillOpacity > 0, let first = shape.coords.first, let last = shape.coords.last {
                    Path { area in
                        area.addPath(line)
                        area.addLine(to: CGPoint(x: last.x, y: geo.size.height))
                        area.addLine(to: CGPoint(x: first.x, y: geo.size.height))
                        area.closeSubpath()
                    }
                    .fill(color.opacity(fillOpacity))
                }
                line.stroke(color, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round, lineJoin: .round))
                ForEach(pinned) { spot in
                    // Le centre reste à l'écran ; la tige part du point réel de la courbe.
                    let margin = Self.pin.width / 2 + 4
                    let x = min(max(spot.x, margin), geo.size.width - margin)
                    let y = shape.y(at: x)
                    Path { stem in
                        stem.move(to: CGPoint(x: x, y: y))
                        stem.addLine(to: CGPoint(x: x, y: y - Self.stem))
                    }
                    .stroke(color, lineWidth: 1.2)
                    Circle().fill(color).frame(width: 5.2, height: 5.2).position(x: x, y: y)
                    OwnedArtwork(item: spot.item, cornerRadius: 3, showsName: false)
                        .frame(width: Self.pin.width, height: Self.pin.height)
                        .overlay { if spot.item.isCard { RoundedRectangle(cornerRadius: 3).stroke(Obsidian.background, lineWidth: 1) } }
                        .position(x: x, y: y - Self.stem - Self.pin.height / 2)
                }
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: description))
    }

    /// Sans carte épinglée, la courbe prend toute la hauteur.
    private func layout(in size: CGSize) -> (CurveShape, [CurvePin]) {
        let bottom = size.height - bottomInset
        let withRoom = CurveShape(points: points, width: size.width, top: Self.pin.height + Self.stem + 4, bottom: bottom)
        let pinned = pinnedItems(pins, on: withRoom, spacing: Self.pin.width + 8)
        return pinned.isEmpty
            ? (CurveShape(points: points, width: size.width, top: 10, bottom: bottom), [])
            : (withRoom, pinned)
    }
}

/// Mini-courbe d'une ligne de la collection ; rien avec moins de deux relevés.
struct TrendLine: View {
    let values: [Double]
    let color: Color

    var body: some View {
        GeometryReader { geo in
            Path { path in
                guard values.count >= 2, let low = values.min(), let high = values.max() else { return }
                let inset: CGFloat = 2
                for (i, value) in values.enumerated() {
                    let level = high > low ? CGFloat((value - low) / (high - low)) : 0.5
                    let point = CGPoint(
                        x: CGFloat(i) * geo.size.width / CGFloat(values.count - 1),
                        y: geo.size.height - inset - level * (geo.size.height - inset * 2)
                    )
                    if i == 0 { path.move(to: point) } else { path.addLine(to: point) }
                }
            }
            .stroke(color, style: StrokeStyle(lineWidth: 1.6, lineCap: .round, lineJoin: .round))
        }
        .accessibilityHidden(true)
    }
}

/// Visuel d'un objet au format carte : une carte remplit le cadre, un produit scellé s'y pose en entier.
/// En petit (sans nom), le produit se passe de fond.
struct OwnedArtwork: View {
    let item: OwnedItem
    var cornerRadius: CGFloat = 8
    var showsName = true

    var body: some View {
        let framed = item.isCard || showsName
        let ground = framed ? Obsidian.surfaceElevated : Color.clear
        ground
            .aspectRatio(63.0 / 88.0, contentMode: .fit)
            .overlay {
                if item.isCard {
                    CardImage(item.imageUrl) { name }.id(item.imageUrl)
                } else if framed {
                    ProductPhoto(item.imageUrl, large: cornerRadius >= 8) { photo in
                        if let photo {
                            Image(uiImage: photo).resizable().scaledToFit().padding(cornerRadius * 1.3)
                        } else {
                            name
                        }
                    }
                } else {
                    ProductImage(url: item.imageUrl)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
    }

    @ViewBuilder
    private var name: some View {
        if showsName {
            Text(verbatim: item.name)
                .font(.app(.caption2))
                .foregroundStyle(Obsidian.textMuted)
                .multilineTextAlignment(.center)
                .padding(6)
        }
    }
}

/// Couleur d'une variation : hausse, baisse, ou neutre à zéro.
func gainColor(_ value: Double) -> Color {
    value < 0 ? Obsidian.danger : (value > 0 ? Obsidian.gain : Obsidian.textMuted)
}

func gainColor(_ cents: Int64) -> Color { gainColor(Double(cents)) }

extension View {
    /// Appui long sur un objet : proposer de le retirer, après confirmation.
    func removable(_ item: OwnedItem, _ toRemove: Binding<OwnedItem?>) -> some View {
        contextMenu {
            Button("Retirer de ma collection", systemImage: "trash", role: .destructive) { toRemove.wrappedValue = item }
        }
    }

    func removeItemAlert(_ toRemove: Binding<OwnedItem?>, onConfirm: @escaping (OwnedItem) -> Void) -> some View {
        alert(
            "Retirer de ta collection ?",
            isPresented: Binding(get: { toRemove.wrappedValue != nil }, set: { if !$0 { toRemove.wrappedValue = nil } }),
            presenting: toRemove.wrappedValue
        ) { item in
            Button("Supprimer", role: .destructive) { onConfirm(item) }
            Button("Annuler", role: .cancel) {}
        } message: { item in
            Text("Supprimer « \(item.name) » de ton patrimoine ?")
        }
    }
}
