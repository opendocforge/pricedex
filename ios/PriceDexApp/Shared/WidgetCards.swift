import SwiftUI

// Contenu des widgets. Compilé aussi dans l'app, pour que les captures de la CI le dessinent.
// Chaque phrase a sa traduction dans les deux `en.lproj` : celui de l'app et celui du widget.

private enum WidgetColors {
    static let muted = Color(red: 0.63, green: 0.63, blue: 0.67)
    static let track = Color(red: 0.17, green: 0.17, blue: 0.18)
    static let gain = Color(red: 0.20, green: 0.83, blue: 0.60)
    static let loss = Color(red: 0.97, green: 0.44, blue: 0.44)
}

/// Avancement de l'extension épinglée.
struct FollowedSetCard: View {
    let set: WidgetContent.FollowedSet?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Extension suivie").font(.caption).foregroundStyle(WidgetColors.muted).lineLimit(1)
            Spacer(minLength: 0)
            if let set {
                Text(verbatim: set.name).font(.subheadline.weight(.semibold)).lineLimit(2).minimumScaleFactor(0.85)
                Text(verbatim: "\(set.percent) %").font(.system(size: 26, weight: .bold)).monospacedDigit()
                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Capsule().fill(WidgetColors.track)
                        Capsule().fill(.white).frame(width: geo.size.width * CGFloat(set.percent) / 100)
                    }
                }
                .frame(height: 6)
                .accessibilityHidden(true)
                Text("\(Int(set.owned)) / \(Int(set.total)) cartes")
                    .font(.caption).monospacedDigit().foregroundStyle(WidgetColors.muted).lineLimit(1)
            } else {
                Text("Ajoute une carte, ou épingle une extension depuis sa page.").font(.footnote).minimumScaleFactor(0.85)
                Spacer(minLength: 0)
            }
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }
}

/// Cartes de la collection qui ont le plus bougé en 30 jours.
struct PriceMoversCard: View {
    static let shown = 3
    let movers: [WidgetContent.Mover]

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Hausses et baisses, 30 jours").font(.caption).foregroundStyle(WidgetColors.muted).lineLimit(1)
            if movers.isEmpty {
                Spacer(minLength: 0)
                Text("Aucune de tes cartes n'a encore bougé de prix.").font(.footnote)
                Spacer(minLength: 0)
            } else {
                ForEach(movers.prefix(Self.shown)) { mover in
                    if let url = WidgetLink.card(mover.id).url {
                        Link(destination: url) { row(mover) }
                    } else {
                        row(mover)
                    }
                }
            }
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    private func row(_ mover: WidgetContent.Mover) -> some View {
        HStack(spacing: 8) {
            Text(verbatim: mover.name).font(.subheadline).lineLimit(1)
            Spacer(minLength: 0)
            if let price = mover.price {
                Text(verbatim: price).font(.caption).monospacedDigit().foregroundStyle(WidgetColors.muted).lineLimit(1).fixedSize()
            }
            Text(verbatim: mover.change)
                .font(.subheadline.weight(.semibold)).monospacedDigit()
                .foregroundStyle(mover.up ? WidgetColors.gain : WidgetColors.loss)
                .lineLimit(1).fixedSize()
                .frame(minWidth: 68, alignment: .trailing)
        }
        .frame(maxHeight: .infinity)
    }
}
