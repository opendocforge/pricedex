import SwiftUI

// MARK: - Wishlist

struct WishlistView: View {
    @EnvironmentObject var store: PriceDexStore
    @State private var items: [FfiWishlistItem] = []
    @State private var selected: CardRef?

    var body: some View {
        List {
            if items.isEmpty {
                EmptyListMessage(text: "Ta wishlist est vide. Ouvre une carte et touche le cœur pour la suivre.")
            }
            ForEach(items, id: \.self) { item in
                CardListRow(card: item.card,
                            detail: item.targetPriceCents.map { tr("Objectif \(formatEuro($0)) · \(item.language)") } ?? item.language)
                    .contentShape(Rectangle())
                    .onTapGesture { selected = CardRef(id: item.card.id) }
                    .swipeActions {
                        Button("Retirer", role: .destructive) {
                            _ = try? store.engine.toggleWishlist(cardId: item.card.id, language: item.language, targetPriceCents: nil)
                            reload()
                        }
                    }
                    .listRowBackground(Obsidian.background)
                    .listRowSeparatorTint(Obsidian.borderSubtle)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Obsidian.background)
        .navigationTitle("Wishlist")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $selected, onDismiss: reload) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .onAppear(perform: reload)
    }

    private func reload() {
        items = (try? store.engine.listWishlist()) ?? []
    }
}

// MARK: - Doublons

struct DuplicatesView: View {
    @EnvironmentObject var store: PriceDexStore
    @State private var slots: [FfiBinderSlot] = []
    @State private var selected: CardRef?

    var body: some View {
        List {
            if slots.isEmpty {
                EmptyListMessage(text: "Aucun doublon pour le moment.")
            }
            ForEach(slots, id: \.cardId) { slot in
                HStack(spacing: 12) {
                    CardThumb(url: slot.imageUrl, width: 40)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(slot.name)
                            .font(.app(.subheadline, .semibold))
                            .foregroundStyle(Obsidian.textPrimary)
                            .lineLimit(1)
                        Text(slot.number).font(.app(.caption)).foregroundStyle(Obsidian.textMuted)
                    }
                    Spacer()
                    VStack(alignment: .trailing, spacing: 2) {
                        Text("×\(slot.ownedQuantity)")
                            .font(.app(.subheadline, .bold))
                            .foregroundStyle(Obsidian.accent)
                        if let price = slot.marketPriceEurCents {
                            Text("\(priceFlag(slot.cardId)) \(formatCompactEuro(price))")
                                .font(.app(.caption)).monospacedDigit()
                                .foregroundStyle(Obsidian.gain)
                        }
                    }
                }
                .contentShape(Rectangle())
                .onTapGesture { selected = CardRef(id: slot.cardId) }
                .listRowBackground(Obsidian.background)
                .listRowSeparatorTint(Obsidian.borderSubtle)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Obsidian.background)
        .navigationTitle("Doublons")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $selected, onDismiss: reload) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .onAppear(perform: reload)
    }

    private func reload() {
        slots = (try? store.engine.listDuplicates()) ?? []
    }
}

// MARK: - Alertes de prix

struct PriceAlertsView: View {
    @EnvironmentObject var store: PriceDexStore
    @State private var alerts: [FfiPriceAlert] = []
    @State private var selected: CardRef?

    var body: some View {
        List {
            if alerts.isEmpty {
                EmptyListMessage(text: "Aucune alerte. Ouvre la fiche d'une carte pour être prévenu quand sa cote passe sous un seuil.")
            }
            ForEach(alerts, id: \.alertId) { alert in
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(alert.cardName)
                            .font(.app(.subheadline, .semibold))
                            .foregroundStyle(Obsidian.textPrimary)
                            .lineLimit(1)
                        Text(alert.direction == "below" ? "Sous \(formatMoney(alert.thresholdCents, currency: alert.currency))" : "Au-dessus de \(formatMoney(alert.thresholdCents, currency: alert.currency))")
                            .font(.app(.caption))
                            .foregroundStyle(Obsidian.textMuted)
                    }
                    Spacer()
                    VStack(alignment: .trailing, spacing: 2) {
                        if let current = alert.currentPriceCents {
                            Text(formatMoney(current, currency: alert.currency))
                                .font(.app(.subheadline, .semibold)).monospacedDigit()
                                .foregroundStyle(Obsidian.textPrimary)
                        }
                        if alert.triggered {
                            StatusPill(text: tr("Atteinte"), color: Obsidian.gain)
                        }
                    }
                }
                .contentShape(Rectangle())
                .onTapGesture { selected = CardRef(id: alert.catalogId) }
                .swipeActions {
                    Button("Supprimer", role: .destructive) {
                        _ = try? store.engine.deletePriceAlert(alertId: alert.alertId)
                        reload()
                        store.refreshPortfolio()
                    }
                }
                .listRowBackground(Obsidian.background)
                .listRowSeparatorTint(Obsidian.borderSubtle)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Obsidian.background)
        .navigationTitle("Alertes de prix")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $selected, onDismiss: reload) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .onAppear(perform: reload)
        .task {
            // Alertes posées avant l'arrivée des notifications sur iPhone.
            guard !alerts.isEmpty else { return }
            await PriceAlertNotifier.requestPermission()
            await PriceAlertNotifier.notifyNewAlerts(engine: store.engine)
        }
    }

    private func reload() {
        alerts = (try? store.engine.listPriceAlerts()) ?? []
    }
}

// MARK: - Briques

struct CardListRow: View {
    let card: FfiCard
    var detail: String? = nil

    var body: some View {
        HStack(spacing: 12) {
            CardThumb(url: card.imageUrl, width: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(card.name)
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .lineLimit(1)
                Text([card.number, detail].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textMuted)
                    .lineLimit(1)
            }
            Spacer()
            if let price = card.marketPriceEurCents {
                ConfidenceMark(confidence: card.priceConfidence)
                Text("\(priceFlag(card.id)) \(formatCompactEuro(price))")
                    .font(.app(.subheadline, .semibold)).monospacedDigit()
                    .foregroundStyle(Obsidian.gain)
            }
        }
    }
}

struct EmptyListMessage: View {
    let text: String

    var body: some View {
        uiText(text)
            .font(.app(.subheadline))
            .foregroundStyle(Obsidian.textSecondary)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 28)
            .listRowBackground(Obsidian.background)
            .listRowSeparator(.hidden)
    }
}
