import SwiftUI

// Le haut de la fiche carte dans les trois styles : la carte, son prix, sa place.

private let cardRatio: CGFloat = 88.0 / 63.0

/// La cote, réduite si elle est trop longue ; un tiret sans cote (la raison est écrite plus bas).
private struct PriceText: View {
    let cents: Int64?
    let font: Font

    var body: some View {
        Text(verbatim: cents.map { formatEuro($0) } ?? "—")
            .font(font).monospacedDigit()
            .foregroundStyle(cents == nil ? Obsidian.textMuted : Obsidian.textPrimary)
            .lineLimit(1)
            .minimumScaleFactor(0.55)
    }
}

/// La carte, à toucher pour la voir en grand.
private struct HeroCard: View {
    let card: FfiCard
    let width: CGFloat
    let cornerRadius: CGFloat
    let onZoom: () -> Void

    var body: some View {
        Button(action: onZoom) {
            CardArtwork(url: card.imageUrl, name: card.name, cornerRadius: cornerRadius).frame(width: width, height: width * cardRatio)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(verbatim: card.name))
        .accessibilityHint("Voir la carte en grand")
    }
}

/// Les langues dans lesquelles on peut voir la carte : toucher un drapeau change l'image et le nom.
struct PrintedLanguages: View {
    let printed: [FfiPrintedCard]
    let shown: String?
    let onShow: (String) -> Void

    var body: some View {
        if printed.count > 1 {
            HStack(spacing: 2) {
                ForEach(printed, id: \.language) { card in
                    let active = card.language == shown
                    Button { onShow(card.language) } label: {
                        Text(verbatim: languageFlag(card.language))
                            .font(.system(size: 22))
                            .frame(width: 42, height: 42)
                            .background(active ? Obsidian.surfaceElevated : .clear, in: Circle())
                            .overlay(Circle().strokeBorder(active ? Obsidian.textPrimary : .clear, lineWidth: 2))
                            .frame(width: 48, height: 48)
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text("Voir la carte en \(languageName(card.language, in: AppLanguage.locale))"))
                    .accessibilityAddTraits(active ? .isSelected : [])
                }
            }
        }
    }
}

private func daysText(_ amount: String, _ days: Int) -> String {
    days > 1 ? tr("\(amount) en \(days) jours") : tr("\(amount) en \(days) jour")
}

/// Bourse : la carte à gauche, tout ce qui s'écrit à droite.
struct BourseHero: View {
    let page: CardPage
    let languages: PrintedLanguages
    let onZoom: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            facts
            languages.padding(.leading, -6)
        }
        .padding(.horizontal, 20)
        .padding(.top, 8)
    }

    private var facts: some View {
        HStack(alignment: .bottom, spacing: 20) {
            HeroCard(card: page.card, width: 152, cornerRadius: 8, onZoom: onZoom)
            VStack(alignment: .leading, spacing: 0) {
                Text(verbatim: page.card.name)
                    .font(.app(size: 26, .semibold)).tracking(-0.7)
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(3)
                    .minimumScaleFactor(0.8)
                    .accessibilityAddTraits(.isHeader)
                Text(verbatim: [page.setName, page.numberLine, page.rarity].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: "\n"))
                    .font(.app(.subheadline))
                    .foregroundStyle(Obsidian.textSecondary)
                    .padding(.top, 6)
                PriceText(cents: page.priceCents, font: .app(size: 34, .semibold)).tracking(-1.2).padding(.top, 12)
                ConfidenceLine(confidence: page.card.priceConfidence)
                if let recent = page.recent {
                    Text(verbatim: daysText(formatGain(recent.cents), recent.days))
                        .font(.app(.subheadline, .medium)).monospacedDigit()
                        .foregroundStyle(gainColor(recent.cents))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// Vitrine : la carte en grand, qui suit l'inclinaison du téléphone, et un prix d'affiche.
struct VitrineHero: View {
    let page: CardPage
    let languages: PrintedLanguages
    let onZoom: () -> Void

    /// Un prix long est réduit pour laisser la place au nom.
    private var priceSize: CGFloat {
        GiantPrice.size(of: page.priceCents.map { formatEuro($0) } ?? "—", width: 190, maxHeight: 62)
    }

    var body: some View {
        VStack(spacing: 0) {
            Button(action: onZoom) {
                HoloCard(url: page.card.imageUrl, name: page.card.name, gilded: rarityTier(page.card.rarity) == .top)
            }
            .buttonStyle(.plain)
            .accessibilityHint("Voir la carte en grand")
            .containerRelativeFrame(.horizontal) { width, _ in min(width * 0.79, 320) }
            .padding(.top, 8)
            .padding(.bottom, 16)
            languages.padding(.bottom, 8)
            HStack(alignment: .bottom, spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(verbatim: page.card.name)
                        .font(.app(size: 26, .bold))
                        .foregroundStyle(Obsidian.textPrimary)
                        .lineLimit(2)
                        .minimumScaleFactor(0.8)
                        .accessibilityAddTraits(.isHeader)
                    Text(verbatim: [page.setName, page.numberLine, page.rarity].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: "\n"))
                        .font(.app(.subheadline))
                        .foregroundStyle(Obsidian.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                PriceText(cents: page.priceCents, font: .display(size: priceSize)).fixedSize()
            }
            ConfidenceLine(confidence: page.card.priceConfidence)
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.top, 6)
            if let range = page.range { PriceRangeBar(range: range).padding(.top, 22) }
        }
        .padding(.horizontal, 20)
    }
}

private struct PriceRangeBar: View {
    let range: PriceRange

    var body: some View {
        VStack(spacing: 4) {
            GeometryReader { geo in
                let radius: CGFloat = 11
                let x = radius + (geo.size.width - 2 * radius) * range.fraction
                ZStack(alignment: .leading) {
                    Capsule().fill(Obsidian.textPrimary.opacity(0.3)).frame(height: 6)
                    Capsule().fill(Obsidian.textPrimary).frame(width: x, height: 6)
                    Circle().fill(Obsidian.textPrimary).frame(width: radius * 2, height: radius * 2).offset(x: x - radius)
                }
                .frame(height: geo.size.height)
            }
            .frame(height: 24)
            HStack {
                Text("Le plus bas : \(formatEuro(range.lowCents))")
                Spacer()
                Text("Sommet relevé : \(formatEuro(range.highCents))")
            }
            .font(.app(.subheadline)).monospacedDigit()
            .foregroundStyle(Obsidian.textPrimary)
            .lineLimit(1)
            .minimumScaleFactor(0.7)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("La cote, \(formatEuro(range.priceCents)), se situe entre le prix le plus bas en vente, \(formatEuro(range.lowCents)), et le plus haut relevé, \(formatEuro(range.highCents))."))
    }
}

/// Classeur : la carte sort de sa pochette ; en dessous, sa page et sa case.
struct ClasseurHero: View {
    let page: CardPage
    let languages: PrintedLanguages
    let onZoom: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            ZStack(alignment: .top) {
                HeroCard(card: page.card, width: 236, cornerRadius: 11, onZoom: onZoom)
                    .shadow(color: .black.opacity(0.22), radius: 6, y: 3)
                    .padding(.top, 4)
                sleeve.frame(maxHeight: .infinity, alignment: .bottom)
            }
            .frame(maxWidth: .infinity)
            .frame(height: 322, alignment: .top)
            .clipped()
            // La partie de la carte cachée par la feuille ne doit pas capter les touches.
            .contentShape(Rectangle())
            facts
        }
    }

    /// Le plastique de la pochette, ouvert en haut, fermé par le bord de la feuille.
    private var sleeve: some View {
        // En sombre, la feuille et le fond se ressemblent : le bord prend la teinte des filets.
        let edge = Obsidian.isDark ? Obsidian.border : Obsidian.surface
        return RoundedRectangle(cornerRadius: 10)
            .fill(Obsidian.surface.opacity(0.42))
            .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(edge.opacity(0.95), lineWidth: 2))
            .frame(width: 276, height: 96)
            .frame(height: 76, alignment: .top)
            .clipped()
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private var facts: some View {
        VStack(alignment: .leading, spacing: 14) {
            languages.frame(maxWidth: .infinity).padding(.bottom, -6)
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: page.card.name)
                        .font(.app(size: 28, .bold))
                        .lineLimit(2)
                        .minimumScaleFactor(0.8)
                        .accessibilityAddTraits(.isHeader)
                    Text(verbatim: [page.rarity, page.numberLine].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: "\n")).font(.app(.body))
                }
                .foregroundStyle(Obsidian.textPrimary)
                .frame(maxWidth: .infinity, alignment: .leading)
                VStack(alignment: .trailing, spacing: 0) {
                    PriceText(cents: page.priceCents, font: .app(size: 28, .bold))
                    ConfidenceLine(confidence: page.card.priceConfidence)
                    if let recent = page.recent {
                        Text(verbatim: daysText(formatPercent(recent.percent), recent.days))
                            .font(.app(.body, .semibold)).monospacedDigit()
                            .foregroundStyle(gainColor(recent.cents))
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                    }
                }
                .frame(maxWidth: 190, alignment: .trailing)
                .fixedSize(horizontal: true, vertical: false)
            }
            if let place = page.place { PlaceStrip(place: place, setName: page.setName ?? "") }
        }
        .padding(.horizontal, 20)
        .padding(.top, 14)
        .background(Obsidian.surface)
    }
}

private struct PlaceStrip: View {
    let place: BinderPlace
    let setName: String

    var body: some View {
        // Sans classeur commencé pour cette extension, pas de couleur : la bande reste neutre.
        let ink = place.color.map { Color(hex: $0.onFill) } ?? Obsidian.textPrimary
        HStack(spacing: 10) {
            Image(systemName: "mappin.and.ellipse").font(.system(size: 20, weight: .semibold)).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 0) {
                Text("Classeur \(setName)").font(.app(.body, .bold)).lineLimit(1)
                Text("page \(place.page), case \(place.pocket)").font(.app(.body)).monospacedDigit()
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(ink)
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .background(place.color.map { Color(hex: $0.fill) } ?? Obsidian.surfaceElevated, in: RoundedRectangle(cornerRadius: 12))
        .accessibilityElement(children: .combine)
    }
}

/// Carte en grand : son reflet holo suit l'inclinaison du téléphone. Vue à part : elle seule se redessine.
private struct HoloCard: View {
    let url: String?
    let name: String
    let gilded: Bool
    @StateObject private var tilt = DeviceTilt()

    var body: some View {
        CardArtwork(url: url, name: name, cornerRadius: 16)
            .overlay(
                LinearGradient(
                    colors: [.clear, Color(hex: 0xD4AF6A).opacity(0.22), Color(hex: 0x10B981).opacity(0.27), Color(hex: 0x38BDF8).opacity(0.19), .clear],
                    startPoint: UnitPoint(x: tilt.x * 0.55, y: tilt.y * 0.55),
                    endPoint: UnitPoint(x: 1 + tilt.x * 0.55, y: 1 + tilt.y * 0.55)
                )
                .blendMode(.screen)
                .clipShape(RoundedRectangle(cornerRadius: 16))
            )
            .overlay {
                if gilded {
                    RoundedRectangle(cornerRadius: 16)
                        .strokeBorder(LinearGradient(colors: goldGradientColors, startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 3)
                }
            }
            .rotation3DEffect(.degrees(Double(tilt.x * 14)), axis: (x: 0, y: 1, z: 0))
            .rotation3DEffect(.degrees(Double(-tilt.y * 10)), axis: (x: 1, y: 0, z: 0))
            .shadow(color: .black.opacity(0.35), radius: 20, y: 12)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(verbatim: name))
            .onAppear { tilt.start() }
            .onDisappear { tilt.stop() }
    }
}

/// La carte en plein écran ; toucher n'importe où la referme.
struct FullscreenCard: View {
    @Environment(\.dismiss) private var dismiss
    let card: FfiCard

    var body: some View {
        Button { dismiss() } label: {
            CardArtwork(url: card.imageUrl, name: card.name, cornerRadius: 20)
                .padding(20)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .overlay(alignment: .topTrailing) {
            Image(systemName: "xmark")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(.white)
                .padding(20)
                .allowsHitTesting(false)
        }
        .accessibilityLabel(Text(verbatim: card.name))
        .accessibilityHint("Fermer")
        .presentationBackground(Color(hex: 0x050507).opacity(0.94))
    }
}
