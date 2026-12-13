import SwiftUI

struct BinderGridView: View {
    @EnvironmentObject var store: PriceDexStore

    @State private var selectedSetId: String = "pkmn-sv03.5"
    @State private var slots: [FfiBinderSlot] = []
    @State private var onlyMissing: Bool = false

    private let columns = [
        GridItem(.flexible(), spacing: 10),
        GridItem(.flexible(), spacing: 10),
        GridItem(.flexible(), spacing: 10),
    ]

    var body: some View {
        let owned = slots.filter { $0.ownedQuantity > 0 }.count
        let total = max(slots.count, 1)
        let progress = Double(owned) / Double(total)
        let visible = onlyMissing ? slots.filter { $0.ownedQuantity == 0 } : slots

        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    // Sélecteur d'extension
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(store.sets, id: \.id) { s in
                                let selected = selectedSetId == s.id
                                Button {
                                    selectedSetId = s.id
                                    reload()
                                } label: {
                                    Text(s.code)
                                        .font(.system(size: 13, weight: .semibold))
                                        .foregroundStyle(selected ? Obsidian.background : Obsidian.textSecondary)
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 7)
                                        .background(selected ? Obsidian.gold : Obsidian.surface)
                                        .overlay(Capsule().stroke(selected ? Color.clear : Obsidian.border, lineWidth: 1))
                                        .clipShape(Capsule())
                                }
                            }
                        }
                    }

                    // Progression
                    HairlineCard {
                        HStack(alignment: .firstTextBaseline) {
                            Text("\(owned)")
                                .font(.system(size: 28, weight: .semibold, design: .rounded)).monospacedDigit()
                                .foregroundStyle(Obsidian.textPrimary)
                            Text("/ \(slots.count) cartes")
                                .font(.subheadline).foregroundStyle(Obsidian.textMuted)
                            Spacer()
                            StatusPill(text: "\(Int(progress * 100)) %", color: Obsidian.gold)
                        }
                        GeometryReader { geo in
                            ZStack(alignment: .leading) {
                                Capsule().fill(Obsidian.surfaceElevated)
                                Capsule()
                                    .fill(LinearGradient(colors: [Obsidian.gold, Obsidian.emerald],
                                                         startPoint: .leading, endPoint: .trailing))
                                    .frame(width: geo.size.width * progress)
                            }
                        }
                        .frame(height: 6)
                        Toggle(isOn: $onlyMissing) {
                            Text("Afficher uniquement les manquantes")
                                .font(.subheadline).foregroundStyle(Obsidian.textSecondary)
                        }
                        .tint(Obsidian.emerald)
                    }

                    LazyVGrid(columns: columns, spacing: 10) {
                        ForEach(visible, id: \.cardId) { slot in
                            BinderPocketCell(slot: slot) {
                                store.addBinderSlot(slot)
                                reload()
                            }
                        }
                    }
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .navigationTitle("Classeur")
            .onAppear {
                if let first = store.sets.first, slots.isEmpty {
                    selectedSetId = first.id
                }
                reload()
            }
        }
    }

    private func reload() {
        slots = (try? store.engine.getBinderGrid(setId: selectedSetId)) ?? []
    }
}

private struct BinderPocketCell: View {
    let slot: FfiBinderSlot
    let onTap: () -> Void

    var body: some View {
        let owned = slot.ownedQuantity > 0
        VStack(alignment: .leading, spacing: 6) {
            ZStack(alignment: .topTrailing) {
                Group {
                    if let urlStr = slot.imageUrl, let url = URL(string: urlStr) {
                        AsyncImage(url: url) { phase in
                            if case .success(let img) = phase {
                                img.resizable().scaledToFill()
                            } else {
                                Obsidian.surfaceElevated
                            }
                        }
                    } else {
                        Obsidian.surfaceElevated
                    }
                }
                .aspectRatio(63.0 / 88.0, contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: 6))
                .saturation(owned ? 1 : 0)
                .opacity(owned ? 1.0 : 0.3)

                if owned {
                    Text("×\(slot.ownedQuantity)")
                        .font(.system(size: 10, weight: .bold)).monospacedDigit()
                        .foregroundStyle(Obsidian.background)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Obsidian.gold)
                        .clipShape(Capsule())
                        .padding(4)
                }
            }

            Text(slot.nameFr)
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(owned ? Obsidian.textPrimary : Obsidian.textMuted)
                .lineLimit(1)
            HStack {
                Text(slot.number).font(.system(size: 10)).foregroundStyle(Obsidian.textMuted)
                Spacer()
                if let price = slot.marketPriceEurCents {
                    Text(String(format: "%.0f €", Double(price) / 100.0))
                        .font(.system(size: 10, weight: .semibold)).monospacedDigit()
                        .foregroundStyle(Obsidian.emerald)
                }
            }
        }
        .padding(6)
        .background(Obsidian.surface)
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(owned ? Obsidian.gold.opacity(0.6) : Obsidian.border, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .onTapGesture(perform: onTap)
    }
}
