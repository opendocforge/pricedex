import SwiftUI
import UIKit

/// Accueil « Vitrine » : une carte en grand, son prix géant derrière, et l'app dans sa couleur.
struct VitrineHome: View {
    @EnvironmentObject var store: PriceDexStore
    let data: HomeData
    let actions: HomeActions

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                VStack(spacing: 0) {
                    // Le premier écran est la vitrine entière ; le reste de l'accueil vient en dessous.
                    VStack(spacing: 0) {
                        HomeHeader()
                        totalLine
                        if data.items.isEmpty {
                            EmptyCollection().padding(24).frame(maxHeight: .infinity)
                        } else {
                            Showcase(data: data, onOpen: actions.onOpen).frame(maxHeight: .infinity)
                        }
                        if !data.history.isEmpty { curve }
                    }
                    .frame(height: max(geo.size.height, 560))
                    HomeNotices(counts: data.counts).padding(.horizontal, 20).padding(.top, 16)
                    HomeFooter(data: data).padding(.horizontal, 20).padding(.vertical, 24)
                }
            }
        }
    }

    private var totalLine: some View {
        var line = AttributedString(tr("\(data.total) dans ta collection"))
        line.font = .app(.body)
        if let amount = line.range(of: data.total) { line[amount].font = .app(.body, .bold) }
        return Button { store.togglePrivacy() } label: {
            Text(line)
                .monospacedDigit()
                .foregroundStyle(Obsidian.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .frame(maxWidth: .infinity, minHeight: 36)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Mode discret")
    }

    private var curve: some View {
        ValueCurve(
            points: data.history, description: data.curveDescription,
            color: Obsidian.textPrimary, fillOpacity: 0.14, bottomInset: 38
        )
        .overlay(alignment: .bottomLeading) {
            Button { actions.onRange(data.range.next) } label: {
                Text(verbatim: data.changeText)
                    .font(.app(.headline)).monospacedDigit()
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(1)
                    .padding(.horizontal, 20)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Changer de période")
        }
        .frame(height: 104)
    }
}

/// Les cartes une par une ; la couleur de l'app suit celle qu'on regarde.
private struct Showcase: View {
    let data: HomeData
    let onOpen: (OwnedItem) -> Void
    @State private var currentId: String?

    private var index: Int { data.items.firstIndex { $0.id == currentId } ?? 0 }

    var body: some View {
        let index = index
        let current = data.items[index]
        VStack(spacing: 0) {
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 0) {
                    ForEach(Array(data.items.enumerated()), id: \.element.id) { position, item in
                        let price = data.privacy ? "•••" : formatGalleryPrice(item.valueCents, currency: data.currency)
                        Group {
                            if item.isCard {
                                ShowcasePage(item: item, price: price, leansLeft: position.isMultiple(of: 2), onOpen: { onOpen(item) })
                            } else {
                                ShelfPage(item: item, price: price, onOpen: { onOpen(item) })
                            }
                        }
                        .containerRelativeFrame([.horizontal, .vertical])
                    }
                }
                .scrollTargetLayout()
            }
            .scrollTargetBehavior(.paging)
            .scrollPosition(id: $currentId)
            // Pour qui ne balaie pas (lecteur d'écran, tremblements) : deux flèches.
            .overlay(alignment: .leading) { arrow("chevron.left", "Carte précédente", to: index - 1) }
            .overlay(alignment: .trailing) { arrow("chevron.right", "Carte suivante", to: index + 1) }

            // Le nom d'un scellé est long : deux lignes, réservées d'avance pour que la vitrine ne bouge pas en balayant.
            Text(verbatim: current.title)
                .font(.app(size: current.isCard ? 26 : 21, .bold))
                .foregroundStyle(Obsidian.textPrimary)
                .multilineTextAlignment(.center)
                .lineLimit(current.isCard ? 1 : 2)
                .minimumScaleFactor(0.7)
                .padding(.horizontal, 24)
                .frame(minHeight: data.items.allSatisfy(\.isCard) ? nil : 54)
                .accessibilityAddTraits(.isHeader)
            Text(verbatim: line(current))
                .font(.app(.body)).monospacedDigit()
                .foregroundStyle(Obsidian.textSecondary)
                .lineLimit(1)
                .padding(.horizontal, 24)
                .padding(.top, 2)
                .padding(.bottom, 8)
        }
        // La couleur de la carte en vue, puis celles de ses voisines pour qu'elles soient prêtes.
        .task(id: current.imageUrl) {
            if let tone = await CardTones.shared.load(current.imageUrl), !Task.isCancelled {
                withAnimation(.easeInOut(duration: 0.35)) { Appearance.shared.showHomeTone(tone) }
            }
            for neighbour in [index + 1, index - 1] where data.items.indices.contains(neighbour) {
                await CardTones.shared.load(data.items[neighbour].imageUrl)
            }
        }
    }

    /// « 406,23 €, +12,4 % en 7 jours », ou le prix et l'extension sans variation relevée.
    private func line(_ item: OwnedItem) -> String {
        let price = item.valueCents > 0 || data.privacy ? data.money(item.valueCents) : tr("Sans cote")
        var detail: String? = item.subtitle.isEmpty ? nil : item.subtitle
        if let delta = item.deltaPercent, let days = item.change.map({ Int($0.spanDays) }) {
            detail = days > 1 ? tr("\(formatPercent(delta)) en \(days) jours") : tr("\(formatPercent(delta)) en \(days) jour")
        }
        return [price, detail].compactMap { $0 }.joined(separator: ", ")
    }

    private func arrow(_ symbol: String, _ label: LocalizedStringKey, to target: Int) -> some View {
        let enabled = data.items.indices.contains(target)
        return Button {
            withAnimation { currentId = data.items[target].id }
        } label: {
            Image(systemName: symbol)
                .font(.system(size: 20, weight: .semibold))
                .foregroundStyle(Obsidian.textPrimary.opacity(enabled ? 1 : 0.3))
                .frame(width: 48, height: 48)
        }
        .disabled(!enabled)
        .accessibilityLabel(label)
        .padding(.horizontal, 4)
    }
}

private struct ShowcasePage: View {
    let item: OwnedItem
    let price: String
    let leansLeft: Bool
    let onOpen: () -> Void

    var body: some View {
        let tone = CardTones.shared[item.imageUrl] ?? Appearance.shared.tone
        let glow = Color(hex: tone.glow(dark: Appearance.shared.darkMode))
        GeometryReader { geo in
            let height = min(geo.size.height * 0.72, geo.size.width * 0.66 * 88 / 63)
            ZStack {
                GiantPrice(text: price, color: glow, width: geo.size.width, maxHeight: geo.size.height * 0.46)
                    .frame(maxHeight: .infinity, alignment: .top)
                    .slidesBehind()
                Button(action: onOpen) {
                    OwnedArtwork(item: item, cornerRadius: 12)
                        .frame(width: height * 63 / 88, height: height)
                        .rotationEffect(.degrees(leansLeft ? -4 : 3))
                        .shadow(color: .black.opacity(0.38), radius: 18, y: 12)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(verbatim: item.title))
                .frame(maxHeight: .infinity, alignment: .bottom)
                .padding(.bottom, 18)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
    }
}

extension View {
    /// Le prix glisse moins vite que l'objet : il reste derrière lui.
    func slidesBehind() -> some View {
        visualEffect { content, proxy in
            let x = proxy.frame(in: .scrollView(axis: .horizontal)).minX
            let away = Double(min(abs(x) / max(proxy.size.width, 1), 1))
            return content
                .offset(x: x * -0.35)
                .opacity(1.0 - away)
        }
    }
}

/// Prix géant derrière la carte, ajusté à la largeur ; le même prix est écrit en dessous.
struct GiantPrice: View {
    let text: String
    let color: Color
    let width: CGFloat
    let maxHeight: CGFloat

    var body: some View {
        Text(verbatim: text)
            .font(.display(size: Self.size(of: text, width: width - 24, maxHeight: maxHeight)))
            .foregroundStyle(color)
            .lineLimit(1)
            .fixedSize()
            .frame(width: width)
            .accessibilityHidden(true)
    }

    /// Où le bas des chiffres se fait recouvrir, depuis le haut du texte : un huitième de leur hauteur passe derrière.
    static func digitsBottom(of text: String, width: CGFloat, maxHeight: CGFloat) -> CGFloat {
        let font = displayFont(size(of: text, width: width - 24, maxHeight: maxHeight))
        return font.ascender - font.capHeight / 8
    }

    private static func displayFont(_ size: CGFloat) -> UIFont {
        UIFont(name: AppFont.display, size: size) ?? .systemFont(ofSize: size, weight: .black)
    }

    /// Plus grande taille qui tient dans la largeur et la hauteur données.
    static func size(of text: String, width: CGFloat, maxHeight: CGFloat) -> CGFloat {
        let reference: CGFloat = 100
        let font = displayFont(reference)
        let measured = (text as NSString).size(withAttributes: [.font: font]).width
        return max(min(reference * width / max(measured, 1), maxHeight), 1)
    }
}
