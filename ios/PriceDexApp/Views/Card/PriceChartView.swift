import Charts
import SwiftUI

/// Fenêtres du graphique : 1 semaine, 1, 3 et 6 mois, 1 an, tout l'historique.
private enum ChartRange: String, CaseIterable, Identifiable {
    case week = "1S", month = "1M", quarter = "3M", half = "6M", year = "1A", all = "MAX"

    var id: String { rawValue }

    var days: Int64? {
        switch self {
        case .week: 7
        case .month: 30
        case .quarter: 91
        case .half: 182
        case .year: 365
        case .all: nil
        }
    }
}

/// Marché tracé : la cote européenne, ou les ventes américaines relevées depuis février 2024.
private enum ChartMarket: String, CaseIterable {
    case europe = "Europe", us = "États-Unis"
}

/// Courbe de prix d'une carte ou d'un scellé (même rendu que sur Android) : la cote du jour
/// (ligne), la moyenne des ventes Cardmarket du jour (points) et le prix le plus bas proposé
/// (tirets).
///
/// Les cotes déjà en base s'affichent tout de suite ; l'historique publié chaque jour sur la
/// branche `price-feed` (`history/<extension>.json`) est lu ensuite et complète la courbe, avec les
/// prix américains (`us/<extension>.json`).
struct MarketPriceChartView: View {
    @EnvironmentObject var store: PriceDexStore
    let itemKind: String
    let catalogId: String
    /// Prix d'achat moyen d'un exemplaire, tracé sur la courbe.
    var boughtCents: Int64?
    var severalBought = false
    /// Reçoit la courbe chargée : la fiche en tire la variation récente.
    var onChart: (FfiPriceChart) -> Void = { _ in }

    @State private var chart: FfiPriceChart?
    @State private var chosenMarket: ChartMarket?
    @State private var range: ChartRange = .all
    @State private var selectedDate: Date?

    var body: some View {
        Group {
            if let chart {
                if chart.usPoints.count >= 2 {
                    markets(chart)
                } else {
                    content(chart, boughtCents: boughtCents)
                }
            }
        }
        .task(id: catalogId) { await load() }
    }

    /// Relevés européens à partir desquels la courbe se suffit à elle-même.
    private static let enoughDays = 14

    private func markets(_ chart: FfiPriceChart) -> some View {
        // La cote européenne n'est relevée que depuis peu : l'américaine montre l'évolution en attendant.
        let recent = chart.points.filter { !$0.estimated }.count < Self.enoughDays
        let market = chosenMarket ?? (recent ? .us : .europe)
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                ForEach(ChartMarket.allCases, id: \.self) { m in
                    FilterChip(label: m.rawValue, active: market == m) {
                        chosenMarket = m
                        selectedDate = nil
                    }
                }
            }
            if market == .us {
                content(Self.american(chart), boughtCents: nil)
            } else {
                content(chart, boughtCents: boughtCents)
            }
        }
    }

    /// Un autre marché : ni l'offre la plus basse de Cardmarket, ni le prix payé ici.
    private static func american(_ chart: FfiPriceChart) -> FfiPriceChart {
        var us = chart
        us.points = chart.usPoints
        us.lowCents = nil
        us.source = "us"
        return us
    }

    @MainActor
    private func load() async {
        let ref = EngineRef(engine: store.engine)
        let kind = itemKind
        let id = catalogId
        func show(_ daily: String?, _ us: String?) async {
            let loaded = await runInBackground {
                try? ref.engine.getPriceChart(itemKind: kind, catalogId: id, historyJson: daily, usHistoryJson: us)
            }
            guard let loaded, !Task.isCancelled else { return }
            chart = loaded
            onChart(loaded)
        }
        await show(nil, nil)
        let dailyPath = ref.engine.priceHistoryPath(itemKind: kind, catalogId: id)
        let usPath = ref.engine.usHistoryPath(itemKind: kind, catalogId: id)
        async let usFile = PriceFeedClient.shared.fetch(usPath)
        let daily = await PriceFeedClient.shared.fetch(dailyPath)
        if daily != nil { await show(daily, nil) }
        if let us = await usFile { await show(daily, us) }
    }

    @ViewBuilder
    private func content(_ chart: FfiPriceChart, boughtCents: Int64?) -> some View {
        let all = chart.points.sorted { $0.epochDay < $1.epochDay }
        let visible = Self.window(all, range: range)
        let line = visible.filter { $0.priceCents != nil }
        let first = line.first?.priceCents
        let last = line.last?.priceCents
        let up = first == nil || last == nil || (last ?? 0) >= (first ?? 0)
        // Seul le texte dit la hausse ou la baisse en couleur ; la courbe reste à l'encre.
        let trend: Color = line.count < 2 || first == last ? Obsidian.textPrimary : (up ? Obsidian.gain : Obsidian.danger)
        let color = Obsidian.textPrimary
        let selected = selectedDate.flatMap { Self.nearest(visible, to: $0) }

        VStack(alignment: .leading, spacing: 8) {
            headline(selected: selected, line: line, first: first, last: last, color: trend)

            if visible.isEmpty {
                Text("Pas encore de cote pour ce produit.")
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textMuted)
                    .frame(maxWidth: .infinity, minHeight: 120)
            } else {
                plot(visible: visible, line: line, lowCents: chart.lowCents, boughtCents: boughtCents, color: color, selected: selected)
                    .frame(height: 170)
                    // VoiceOver ne voit pas le dessin : il lit ce résumé à la place.
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Self.summary(line: line, first: first, last: last))
            }

            HStack {
                ForEach(ChartRange.allCases) { r in
                    let active = r == range
                    Button {
                        range = r
                        selectedDate = nil
                    } label: {
                        uiText(r.rawValue)
                            .font(.app(.caption, active ? .bold : .medium))
                            .foregroundStyle(active ? Obsidian.textPrimary : Obsidian.textMuted)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(active ? Obsidian.accentTint : .clear)
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(active ? .isSelected : [])
                    if r != ChartRange.allCases.last { Spacer(minLength: 0) }
                }
            }

            legend(visible: visible, line: chart.source == "us" ? "Ventes aux États-Unis" : "Cote", hasLow: chart.lowCents != nil, color: color)

            Text(Self.caption(chart, points: all))
                .font(.app(.caption2))
                .foregroundStyle(Obsidian.textMuted)
        }
    }

    /// Le point touché, sinon la variation sur la période affichée.
    @ViewBuilder
    private func headline(selected: FfiChartPoint?, line: [FfiChartPoint], first: Int64?, last: Int64?, color: Color) -> some View {
        HStack(spacing: 8) {
            if let sel = selected {
                Text(verbatim: "\(Self.dayLabel(sel.day)), \(sel.priceCents.map { formatEuro($0) } ?? "—")")
                    .font(.app(.caption, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                if let sales = sel.salesCents {
                    Text("ventes \(formatEuro(sales))")
                        .font(.app(.caption2))
                        .foregroundStyle(Obsidian.textSecondary)
                }
                if sel.estimated {
                    Text("moyenne").font(.app(.caption2)).foregroundStyle(Obsidian.textMuted)
                }
            } else if let first, let last, line.count >= 2 {
                let delta = last - first
                let pct = first > 0 ? Double(delta) * 100 / Double(first) : 0
                Text(verbatim: "\(formatGain(delta)) (\(formatPercent(pct)))")
                    .font(.app(.caption, .semibold))
                    .monospacedDigit()
                    .foregroundStyle(color)
                Text("depuis le \(Self.dayLabel(line[0].day))")
                    .font(.app(.caption2))
                    .foregroundStyle(Obsidian.textMuted)
            } else {
                Text("Historique en construction")
                    .font(.app(.caption2))
                    .foregroundStyle(Obsidian.textMuted)
            }
        }
        .frame(minHeight: 18)
    }

    private func plot(visible: [FfiChartPoint], line: [FfiChartPoint], lowCents: Int64?, boughtCents: Int64?, color: Color, selected: FfiChartPoint?) -> some View {
        let values = visible.flatMap { [$0.priceCents, $0.salesCents].compactMap { $0 } } + [lowCents].compactMap { $0 }
        var lo = Double(values.min() ?? 0) / 100
        var hi = Double(values.max() ?? 100) / 100
        if hi <= lo {
            let margin = max(1, hi / 10)
            hi += margin
            lo = max(0, lo - margin)
        } else {
            let pad = (hi - lo) * 0.08
            hi += pad
            lo = max(0, lo - pad)
        }
        // Prix d'achat trop loin de la cote : le montrer écraserait la courbe.
        let span = hi - lo
        let bought = boughtCents.map(Self.euros).flatMap { $0 >= lo - span * 2 && $0 <= hi + span * 2 ? $0 : nil }
        if let bought {
            lo = min(lo, bought)
            hi = max(hi, bought)
        }
        let (bottom, top) = (lo, hi)
        let sales = visible.filter { $0.salesCents != nil }
        // Étiquette du prix payé du côté du trait où la courbe ne passe pas, pour ne pas la cacher.
        let recent = line.suffix(max(1, line.count / 3))
        let curveAbove = recent.filter { Self.euros($0.priceCents ?? 0) > (bought ?? 0) }.count * 2 > recent.count

        return Chart {
            ForEach(line, id: \.epochDay) { p in
                AreaMark(
                    x: .value("Jour", Self.date(p)),
                    yStart: .value("Bas", bottom),
                    yEnd: .value("Cote", Self.euros(p.priceCents ?? 0))
                )
                .foregroundStyle(LinearGradient(colors: [color.opacity(0.16), color.opacity(0)], startPoint: .top, endPoint: .bottom))
                LineMark(x: .value("Jour", Self.date(p)), y: .value("Cote", Self.euros(p.priceCents ?? 0)))
                    .foregroundStyle(color)
                    .lineStyle(StrokeStyle(lineWidth: 2.2, lineCap: .round, lineJoin: .round))
                if p.estimated || line.count == 1 {
                    // Point d'amorce (moyenne 30 ou 7 jours) : un rond creux.
                    PointMark(x: .value("Jour", Self.date(p)), y: .value("Cote", Self.euros(p.priceCents ?? 0)))
                        .symbol {
                            Circle()
                                .strokeBorder(color, lineWidth: 1.5)
                                .background(Circle().fill(line.count == 1 ? color : Obsidian.background))
                                .frame(width: 8, height: 8)
                        }
                }
            }
            // Ventes du jour (moyenne Cardmarket) : un point par jour.
            ForEach(sales, id: \.epochDay) { p in
                PointMark(x: .value("Jour", Self.date(p)), y: .value("Ventes", Self.euros(p.salesCents ?? 0)))
                    .foregroundStyle(Obsidian.textSecondary.opacity(0.75))
                    .symbolSize(24)
            }
            // Prix le plus bas proposé : tirets et étiquette à gauche, loin des derniers points.
            if let lowCents {
                RuleMark(y: .value("Le plus bas", Self.euros(lowCents)))
                    .foregroundStyle(Obsidian.textMuted)
                    .lineStyle(StrokeStyle(lineWidth: 1.2, dash: [6, 4]))
                    .annotation(position: .top, alignment: .leading) {
                        Text("le plus bas : \(formatEuro(lowCents))")
                            .font(.app(size: 10))
                            .foregroundStyle(Obsidian.textMuted)
                            .padding(.horizontal, 3)
                            .background(Obsidian.surface.opacity(0.88), in: RoundedRectangle(cornerRadius: 3))
                    }
            }
            // Prix payé : trait fin à l'encre, étiquette à droite.
            if let bought, let cents = boughtCents {
                RuleMark(y: .value("Achat", bought))
                    .foregroundStyle(color.opacity(0.45))
                    .lineStyle(StrokeStyle(lineWidth: 1))
                    .annotation(position: curveAbove ? .bottom : .top, alignment: .trailing) {
                        Text(severalBought ? "Achat moyen \(formatEuro(cents))" : "Achetée \(formatEuro(cents))")
                            .font(.app(size: 11, .semibold))
                            .foregroundStyle(color)
                            .padding(.horizontal, 3)
                            .background(Obsidian.background.opacity(0.88), in: RoundedRectangle(cornerRadius: 3))
                    }
            }
            // Jour touché : repère vertical.
            if let selected {
                RuleMark(x: .value("Jour", Self.date(selected)))
                    .foregroundStyle(Obsidian.textMuted)
                    .lineStyle(StrokeStyle(lineWidth: 1))
            }
        }
        .chartYScale(domain: bottom...top)
        .chartXSelection(value: $selectedDate)
        .chartXAxis {
            AxisMarks(values: .automatic(desiredCount: 4)) { _ in
                AxisValueLabel(format: .dateTime.day().month(.abbreviated))
                    .foregroundStyle(Obsidian.textMuted)
            }
        }
        .chartYAxis {
            AxisMarks(position: .leading, values: .automatic(desiredCount: 3)) { value in
                AxisGridLine().foregroundStyle(Obsidian.borderSubtle)
                AxisValueLabel {
                    if let euros = value.as(Double.self) {
                        Text(formatCompactEuro(Int64((euros * 100).rounded())))
                            .font(.app(size: 10))
                            .foregroundStyle(Obsidian.textMuted)
                    }
                }
            }
        }
    }

    /// Légende : ce que montrent la ligne, les points et les tirets.
    private func legend(visible: [FfiChartPoint], line: String, hasLow: Bool, color: Color) -> some View {
        HStack(spacing: 14) {
            legendItem(line) { Rectangle().fill(color).frame(width: 14, height: 2) }
            if visible.contains(where: { $0.salesCents != nil }) {
                legendItem("Ventes du jour") { Circle().fill(Obsidian.textSecondary).frame(width: 6, height: 6) }
            }
            if hasLow {
                legendItem("Prix le plus bas") {
                    HStack(spacing: 2) {
                        ForEach(0..<3, id: \.self) { _ in Rectangle().fill(Obsidian.textMuted).frame(width: 3, height: 1.5) }
                    }
                }
            }
        }
        .accessibilityHidden(true)
    }

    private func legendItem<S: View>(_ label: String, @ViewBuilder swatch: () -> S) -> some View {
        HStack(spacing: 5) {
            swatch()
            uiText(label).font(.app(.caption2)).foregroundStyle(Obsidian.textSecondary)
        }
    }

    // MARK: - Calculs

    private static func window(_ all: [FfiChartPoint], range: ChartRange) -> [FfiChartPoint] {
        guard let days = range.days, let lastDay = all.last?.epochDay else { return all }
        return all.window(from: lastDay - days)
    }

    private static func nearest(_ points: [FfiChartPoint], to date: Date) -> FfiChartPoint? {
        let day = date.timeIntervalSince1970 / 86_400
        return points.min { abs(Double($0.epochDay) - day) < abs(Double($1.epochDay) - day) }
    }

    private static func date(_ p: FfiChartPoint) -> Date {
        Date(timeIntervalSince1970: TimeInterval(p.epochDay) * 86_400)
    }

    private static func euros(_ cents: Int64) -> Double { Double(cents) / 100 }

    /// « 2026-12-21 » → « 21/12/26 ».
    static func dayLabel(_ day: String) -> String {
        let parts = day.split(separator: "-")
        return parts.count == 3 ? "\(parts[2])/\(parts[1])/\(parts[0].suffix(2))" : day
    }

    private static func summary(line: [FfiChartPoint], first: Int64?, last: Int64?) -> String {
        guard let first, let last, line.count >= 2 else { return tr("Graphique des prix : historique en construction.") }
        let pct = first > 0 ? Double(last - first) * 100 / Double(first) : 0
        let change = formatPercent(pct)
        return tr("Graphique des prix : \(change) depuis le \(dayLabel(line[0].day)), de \(formatEuro(first)) à \(formatEuro(last)).")
    }

    /// Légende écrite : d'où viennent les points et depuis quand la cote est relevée.
    private static func caption(_ chart: FfiPriceChart, points: [FfiChartPoint]) -> String {
        switch chart.source {
        case "catalog":
            return tr("Valeur indicative du catalogue, figée : pas encore de cote de marché pour ce produit.")
        case "none":
            return tr("Pas encore de cote pour ce produit.")
        case "us", "tcgplayer":
            var parts = chart.source == "tcgplayer" ? [tr("Pas de cote Cardmarket pour ce produit.")] : []
            if let first = points.first(where: { $0.priceCents != nil }) {
                parts.append(tr("Prix des ventes sur TCGplayer (États-Unis), convertis en euros, relevés depuis le \(dayLabel(first.day))."))
            }
            return parts.joined(separator: " ")
        default:
            let recorded = points.filter { !$0.estimated && $0.priceCents != nil }
            var parts: [String] = []
            if recorded.count < 2 {
                parts.append(tr("Historique en construction : Pépite relève la cote chaque jour."))
            } else {
                parts.append(tr("Cote relevée chaque jour depuis le \(dayLabel(recorded[0].day)). Les points : moyenne des ventes Cardmarket du jour."))
            }
            if points.contains(where: { $0.estimated }) {
                parts.append(tr("Ronds creux : moyennes des ventes sur 30 et 7 jours, en attendant plus de relevés."))
            }
            return parts.joined(separator: " ")
        }
    }
}

/// Liens Cardmarket (fiche exacte quand elle est connue, sinon recherche) et TCGplayer.
struct MarketLinkButtons: View {
    @EnvironmentObject var store: PriceDexStore
    @Environment(\.openURL) private var openURL
    let itemKind: String
    let catalogId: String

    var body: some View {
        let links = store.engine.marketLinks(itemKind: itemKind, catalogId: catalogId)
        HStack(spacing: 8) {
            Button {
                if let url = URL(string: links.cardmarketUrl) { openURL(url) }
            } label: {
                Label(links.cardmarketExact ? "Voir sur Cardmarket" : "Chercher sur Cardmarket", systemImage: "cart")
                    .lineLimit(1)
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(PrimaryButtonStyle())
            if let tcg = links.tcgplayerUrl, let url = URL(string: tcg) {
                Button { openURL(url) } label: {
                    Text("TCGplayer").lineLimit(1).frame(maxWidth: .infinity)
                }
                .buttonStyle(GhostButtonStyle())
            }
        }
    }
}
