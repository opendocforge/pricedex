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

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("PRICEDEX")
                .font(.system(size: 10, weight: .bold))
                .tracking(1.2)
                .foregroundStyle(Color(red: 0.92, green: 0.70, blue: 0.03))
            Text(entry.valueText)
                .font(.system(size: 24, weight: .bold, design: .rounded))
                .monospacedDigit()
                .foregroundStyle(.white)
                .minimumScaleFactor(0.7)
            Text(entry.privacyMode ? "Mode discret" : String(format: "%@%.1f %%", entry.roiPercent >= 0 ? "+" : "", entry.roiPercent))
                .font(.caption.weight(.semibold))
                .foregroundStyle(entry.privacyMode ? .gray : (entry.roiPercent >= 0 ? Color(red: 0.20, green: 0.83, blue: 0.60) : Color(red: 0.96, green: 0.25, blue: 0.37)))
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .padding(14)
        .containerBackground(Color(red: 0.035, green: 0.035, blue: 0.043), for: .widget)
    }
}

@main
struct PriceDexWidget: Widget {
    let kind = WidgetSnapshot.widgetKind

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: PriceDexWidgetProvider()) { entry in
            PriceDexWidgetView(entry: entry)
        }
        .configurationDisplayName("Patrimoine PriceDex")
        .description("Suis la valeur de ta collection TCG depuis ton écran d'accueil.")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}
