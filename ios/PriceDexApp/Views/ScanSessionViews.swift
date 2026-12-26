import SwiftUI

/// Bandeau sous l'appareil photo : dernière carte ajoutée, nombre et valeur ; il ouvre la liste.
struct ScanSessionStrip: View {
    let cards: [ScannedCard]
    let onOpen: () -> Void
    let onUndo: () -> Void

    var body: some View {
        if let last = cards.last {
            HStack(spacing: 12) {
                Button(action: onOpen) {
                    HStack(spacing: 12) {
                        CardArtwork(url: last.imageUrl, cornerRadius: 4, product: last.isSealed)
                            .frame(width: 32)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(verbatim: last.name)
                                .font(.app(.subheadline, .semibold))
                                .foregroundStyle(Obsidian.textPrimary)
                            Text(verbatim: scanSessionSummary(cards))
                                .font(.app(.footnote))
                                .foregroundStyle(Obsidian.textSecondary)
                        }
                        .lineLimit(1)
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHint("Voir les cartes scannées")
                Button(action: onUndo) {
                    Text("Annuler")
                        .font(.app(.subheadline, .semibold))
                        .foregroundStyle(Obsidian.textPrimary)
                        .frame(minWidth: 44, minHeight: 44)
                }
                .buttonStyle(.plain)
            }
            .padding(.leading, 10)
            .padding(.trailing, 14)
            .padding(.vertical, 6)
            .background(RoundedRectangle(cornerRadius: 16).fill(Obsidian.surfaceElevated))
        }
    }
}

private func scanSessionSummary(_ cards: [ScannedCard]) -> String {
    let count = cards.cardCount
    let label = count == 1 ? tr("1 ajout") : tr("\(count) ajouts")
    return cards.totalCents > 0 ? "\(label), \(formatEuro(cards.totalCents))" : label
}

/// Liste des cartes de la séance ; chacune peut être retirée de la collection.
struct ScanSessionSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var store: PriceDexStore
    @ObservedObject var model: PhotoScanModel
    @State private var opened: CardRef?
    @State private var openedSealed: CardRef?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(model.session.reversed()) { card in
                        row(card)
                            .listRowBackground(Obsidian.surface)
                    }
                } header: {
                    Text("\(scanSessionSummary(model.session)). Elles sont déjà dans ta collection.")
                        .font(.app(.footnote))
                        .foregroundStyle(Obsidian.textSecondary)
                        .textCase(nil)
                }
            }
            .scrollContentBackground(.hidden)
            .background(Obsidian.background)
            .navigationTitle("Cartes scannées")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Fermer") { dismiss() } }
            }
        }
        .sheet(item: $opened) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .sheet(item: $openedSealed) { ref in
            SealedDetailSheetView(sealedId: ref.id).environmentObject(store)
        }
        .onChange(of: model.session.isEmpty) { _, empty in
            if empty { dismiss() }
        }
    }

    private func row(_ card: ScannedCard) -> some View {
        HStack(spacing: 12) {
            Button {
                if card.isSealed {
                    openedSealed = CardRef(id: card.cardId)
                } else {
                    opened = CardRef(id: card.cardId)
                }
            } label: {
                HStack(spacing: 12) {
                    CardArtwork(url: card.imageUrl, cornerRadius: 4, product: card.isSealed)
                        .frame(width: 32)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(verbatim: card.quantity > 1 ? "\(card.name) ×\(card.quantity)" : card.name)
                            .font(.app(.subheadline, .semibold))
                            .foregroundStyle(Obsidian.textPrimary)
                        Text(verbatim: card.summary)
                            .font(.app(.footnote))
                            .foregroundStyle(Obsidian.textSecondary)
                    }
                    .lineLimit(1)
                    Spacer(minLength: 0)
                    Text(verbatim: card.valueCents.map(formatEuro) ?? "—")
                        .font(.app(.subheadline, .semibold))
                        .monospacedDigit()
                        .foregroundStyle(Obsidian.textPrimary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            Button {
                model.remove(card, store: store)
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(Obsidian.textSecondary)
                    .frame(width: 44, height: 44)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Retirer \(card.name)")
        }
    }
}
