import SwiftUI

/// Accueil « Bourse » : la valeur, sa courbe avec les cartes là où elles sont arrivées, puis les cartes.
struct BourseHome: View {
    @EnvironmentObject var nav: AppNavigation
    let data: HomeData
    let actions: HomeActions
    @State private var toRemove: OwnedItem?

    /// Cartes montrées sur l'accueil ; les autres sont dans Collection.
    private static let cards = 30

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                HomeHeader()
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(verbatim: data.total)
                            .font(.app(size: 42, .semibold)).monospacedDigit()
                            .tracking(-1.2)
                            .foregroundStyle(Obsidian.textPrimary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                        Text(verbatim: data.changeText)
                            .font(.app(.headline, .medium)).monospacedDigit()
                            .foregroundStyle(data.changeColor)
                    }
                    Spacer(minLength: 0)
                    PrivacyButton()
                }
                .padding(.leading, 20)
                .padding(.trailing, 8)
                .padding(.top, 8)

                if !data.history.isEmpty {
                    ValueCurve(points: data.history, description: data.curveDescription, fillOpacity: 0.05, pins: data.items)
                        .frame(height: 152)
                        .padding(.top, 4)
                    RangeRow(selected: data.range, onSelect: actions.onRange)
                } else if data.summary.totalItems > 0 {
                    Text("Pas encore d'historique : la courbe apparaît après quelques jours de cotes.")
                        .font(.app(.subheadline))
                        .foregroundStyle(Obsidian.textSecondary)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 14)
                }

                HomeNotices(counts: data.counts).padding(.horizontal, 20).padding(.top, 12)

                if data.items.isEmpty {
                    EmptyCollection().padding(20)
                } else {
                    HStack {
                        Text("Ma collection")
                            .font(.app(size: 22, .semibold))
                            .foregroundStyle(Obsidian.textPrimary)
                            .accessibilityAddTraits(.isHeader)
                        Spacer(minLength: 0)
                        SortMenu()
                    }
                    .padding(.leading, 20)
                    .padding(.trailing, 8)
                    .padding(.top, 8)
                    cardRow
                }

                HomeFooter(data: data).padding(.horizontal, 20).padding(.top, 24)
            }
            .padding(.bottom, 24)
        }
        .removeItemAlert($toRemove, onConfirm: actions.onRemove)
    }

    private var cardRow: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            LazyHStack(alignment: .top, spacing: 12) {
                ForEach(data.items.prefix(Self.cards)) { item in
                    Button { actions.onOpen(item) } label: { LargeCard(item: item, data: data) }
                        .buttonStyle(.plain)
                        .removable(item, $toRemove)
                }
                Button { nav.tab = 1 } label: {
                    Text(data.summary.totalItems > 1
                        ? "Voir tes \(Int(data.summary.totalItems)) objets"
                        : "Voir ta collection (\(Int(data.summary.totalItems)) objet)")
                        .font(.app(.headline))
                        .foregroundStyle(Obsidian.textPrimary)
                        .multilineTextAlignment(.center)
                        .padding(12)
                        .frame(width: 120, height: 223)
                        .background(Obsidian.surface)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 20)
        }
        .frame(height: 262)
    }
}

private struct LargeCard: View {
    let item: OwnedItem
    let data: HomeData

    var body: some View {
        VStack(spacing: 8) {
            OwnedArtwork(item: item).frame(width: 160, height: 223)
            HStack(spacing: 8) {
                Text(verbatim: item.valueCents > 0 || data.privacy ? data.money(item.valueCents) : tr("Sans cote"))
                    .foregroundStyle(Obsidian.textPrimary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                // Variation relevée sur la semaine ; rien tant qu'il n'y a pas deux jours de cotes.
                if let delta = item.deltaPercent {
                    Text(verbatim: formatPercent(delta)).foregroundStyle(gainColor(delta))
                }
            }
            .font(.app(size: 14, .semibold)).monospacedDigit()
            .lineLimit(1)
        }
        .frame(width: 160)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(verbatim: accessibleText))
    }

    private var accessibleText: String {
        let price = item.valueCents > 0 || data.privacy ? data.money(item.valueCents) : tr("Sans cote")
        return [item.title, price, item.deltaPercent.map(formatPercent)].compactMap { $0 }.joined(separator: ", ")
    }
}
