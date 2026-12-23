import SwiftUI

/// Ce que valent nos cotes face aux ventes suivantes, et comment on le mesure.
struct PriceAccuracyView: View {
    @EnvironmentObject var store: PriceDexStore
    @State private var accuracy: FfiPriceAccuracy?

    var body: some View {
        ScrollView {
            if let accuracy {
                PriceAccuracyContent(accuracy: accuracy)
                    .padding(16)
            }
        }
        .background(Obsidian.background)
        .navigationTitle("Précision des prix")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { accuracy = store.engine.priceAccuracy() }
    }
}

struct PriceAccuracyContent: View {
    let accuracy: FfiPriceAccuracy

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: formatPercent(accuracy.medianPercent))
                    .font(.app(size: 44, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                Text("Une fois sur deux, les ventes suivantes sont à moins de \(formatPercent(accuracy.medianPercent)) de notre cote.")
                    .font(.app(.body))
                    .foregroundStyle(Obsidian.textPrimary)
                Text(verbatim: period)
                    .font(.app(.footnote))
                    .foregroundStyle(Obsidian.textMuted)
            }
            if !accuracy.levels.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    SectionLabel(text: "Selon la confiance affichée")
                    ForEach(accuracy.levels, id: \.level) { level in
                        if level.level != accuracy.levels.first?.level {
                            Divider().overlay(Obsidian.borderSubtle)
                        }
                        HStack(spacing: 10) {
                            ConfidenceBars(level: Int(level.level), color: Obsidian.textPrimary, size: 14)
                                .accessibilityHidden(true)
                            Text(verbatim: level.label)
                                .font(.app(.body))
                            Spacer(minLength: 8)
                            Text(verbatim: formatPercent(level.medianPercent))
                                .font(.app(.body, .semibold))
                        }
                        .foregroundStyle(Obsidian.textPrimary)
                        .padding(.vertical, 12)
                        .accessibilityElement(children: .combine)
                    }
                }
            }
            paragraph("Comment on mesure", Text("Chaque jour, on compare la cote de la veille à la moyenne des ventes que Cardmarket publie ensuite, pour toutes les cartes à 2 € et plus qui se sont vendues."))
            paragraph("Ce que ce chiffre ne dit pas", Text("Cardmarket mélange les états et les langues dans ses moyennes : une carte abîmée, vendue moins cher, compte ici comme un écart. Pour une carte en bon état, il est sans doute plus petit. Les produits scellés ne sont pas mesurés : leurs ventes ne sont pas publiées."))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func paragraph(_ title: String, _ text: Text) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            SectionLabel(text: title)
            text
                .font(.app(.subheadline))
                .foregroundStyle(Obsidian.textSecondary)
        }
    }

    private var period: String {
        let compared = formatCount(accuracy.compared)
        let from = formatLongDay(accuracy.fromDay)
        let to = formatLongDay(accuracy.toDay)
        return from == to ? tr("\(compared) comparaisons, le \(to)") : tr("\(compared) comparaisons, du \(from) au \(to)")
    }
}

/// « 23 % » ou « 23% », selon la langue de l'app.
func formatPercent(_ value: UInt32) -> String {
    (Double(value) / 100).formatted(.percent.precision(.fractionLength(0)).locale(AppLanguage.locale))
}

/// « 2026-12-24 » → « 24 décembre ».
private func formatLongDay(_ isoDay: String) -> String {
    guard let date = isoDayParser.date(from: isoDay) else { return isoDay }
    return date.formatted(.dateTime.day().month(.wide).locale(AppLanguage.locale))
}
