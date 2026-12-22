import SwiftUI
import WidgetKit

struct PriceDexWidgetEntry: TimelineEntry {
    let date: Date
    let valueText: String
    let roiPercent: Double
    let privacyMode: Bool
}

struct PriceDexWidgetProvider: TimelineProvider {
    func placeholder(in context: Context) -> PriceDexWidgetEntry {
        PriceDexWidgetEntry(date: Date(), valueText: "1 420,00 €", roiPercent: 14.2, privacyMode: false)
    }

    func getSnapshot(in context: Context, completion: @escaping (PriceDexWidgetEntry) -> Void) {
        completion(loadEntry())
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<PriceDexWidgetEntry>) -> Void) {
        let entry = loadEntry()
        let next = Calendar.current.date(byAdding: .hour, value: 2, to: Date()) ?? Date()
        completion(Timeline(entries: [entry], policy: .after(next)))
    }

    private func loadEntry() -> PriceDexWidgetEntry {
        let d = WidgetSnapshot.defaults
        let privacy = d.bool(forKey: WidgetSnapshot.privacyKey)
        let value = d.string(forKey: WidgetSnapshot.valueKey) ?? "0,00 €"
        let roi = d.double(forKey: WidgetSnapshot.roiKey)
        return PriceDexWidgetEntry(
            date: Date(),
            valueText: privacy ? "••••••" : value,
            roiPercent: roi,
            privacyMode: privacy
        )
    }
}

struct PriceDexWidgetView: View {
    let entry: PriceDexWidgetEntry

    private var gain: String {
        let english = Bundle.main.preferredLocalizations.first?.hasPrefix("en") == true
        return String(format: "%+.1f %%", locale: Locale(identifier: english ? "en_GB" : "fr_FR"), entry.roiPercent)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(verbatim: "PÉPITE")
                .font(.system(size: 10, weight: .bold))
                .tracking(1.2)
                .foregroundStyle(.white)
            Text(entry.valueText)
                .font(.system(size: 24, weight: .bold, design: .rounded))
                .monospacedDigit()
                .foregroundStyle(.white)
                .minimumScaleFactor(0.7)
            (entry.privacyMode ? Text("Mode discret") : Text(verbatim: gain))
                .font(.caption.weight(.semibold))
                .foregroundStyle(entry.privacyMode ? Color(red: 0.56, green: 0.56, blue: 0.58) : (entry.roiPercent >= 0 ? Color(red: 0.20, green: 0.83, blue: 0.60) : Color(red: 0.97, green: 0.44, blue: 0.44)))
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .padding(14)
        .containerBackground(Color.black, for: .widget)
    }
}

struct ContentEntry: TimelineEntry {
    let date: Date
    let content: WidgetContent
}

/// L'app redessine les widgets quand quelque chose change : pas de réveil régulier.
struct ContentProvider: TimelineProvider {
    private static let sample = WidgetContent(
        set: .init(id: "", name: "151", owned: 128, total: 207, percent: 62),
        movers: [
            .init(id: "1", name: "Dracaufeu", price: "142,00 €", change: "+12,4 %", up: true),
            .init(id: "2", name: "Mentali", price: "38,50 €", change: "+8,1 %", up: true),
            .init(id: "3", name: "Pikachu", price: "9,20 €", change: "−6,3 %", up: false),
        ]
    )

    func placeholder(in context: Context) -> ContentEntry { ContentEntry(date: Date(), content: Self.sample) }

    func getSnapshot(in context: Context, completion: @escaping (ContentEntry) -> Void) {
        let content = WidgetSnapshot.load()
        // Dans la galerie des widgets, un exemple parle mieux qu'un widget vide.
        completion(ContentEntry(date: Date(), content: context.isPreview && content == WidgetContent() ? Self.sample : content))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<ContentEntry>) -> Void) {
        completion(Timeline(entries: [ContentEntry(date: Date(), content: WidgetSnapshot.load())], policy: .never))
    }
}

struct FollowedSetWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: WidgetSnapshot.setKind, provider: ContentProvider()) { entry in
            FollowedSetCard(set: entry.content.set)
                .containerBackground(Color.black, for: .widget)
                .widgetURL(entry.content.set.flatMap { WidgetLink.set($0.id).url })
        }
        .configurationDisplayName("Extension suivie")
        .description("Où tu en es dans l'extension épinglée.")
        .supportedFamilies([.systemSmall])
    }
}

struct PriceMoversWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: WidgetSnapshot.moversKind, provider: ContentProvider()) { entry in
            PriceMoversCard(movers: entry.content.movers)
                .containerBackground(Color.black, for: .widget)
        }
        .configurationDisplayName("Hausses et baisses")
        .description("Tes cartes qui ont le plus bougé en 30 jours.")
        .supportedFamilies([.systemMedium])
    }
}

@main
struct PepiteWidgets: WidgetBundle {
    var body: some Widget {
        PriceDexWidget()
        FollowedSetWidget()
        PriceMoversWidget()
    }
}

struct PriceDexWidget: Widget {
    let kind = WidgetSnapshot.widgetKind

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: PriceDexWidgetProvider()) { entry in
            PriceDexWidgetView(entry: entry)
        }
        .configurationDisplayName("Patrimoine Pépite")
        .description("Suis la valeur de ta collection TCG depuis ton écran d'accueil.")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}
