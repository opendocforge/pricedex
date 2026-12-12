import SwiftUI

struct BinderGridView: View {
    @EnvironmentObject var store: PriceDexStore

    @State private var selectedSetId: String = "pkmn-sv03.5"
    @State private var slots: [FfiBinderSlot] = []
    @State private var onlyMissing: Bool = false

    private let columns = [
        GridItem(.flexible(), spacing: 8),
        GridItem(.flexible(), spacing: 8),
        GridItem(.flexible(), spacing: 8),
    ]

    var body: some View {
        let owned = slots.filter { $0.ownedQuantity > 0 }.count
        let total = max(slots.count, 1)
        let progress = Double(owned) / Double(total)
        let visible = onlyMissing ? slots.filter { $0.ownedQuantity == 0 } : slots

        NavigationStack {
            VStack(spacing: 8) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(store.sets, id: \.id) { s in
                            Button(s.code) {
                                selectedSetId = s.id
                                reload()
                            }
                            .buttonStyle(.bordered)
                            .tint(selectedSetId == s.id ? .cyan : .gray)
                        }
                    }
                    .padding(.horizontal, 12)
                }

                HStack {
                    Text("\(owned) / \(slots.count) cartes (\(Int(progress * 100))%)")
                        .font(.subheadline.bold())
                    Spacer()
                    Toggle("Manquantes", isOn: $onlyMissing)
                        .labelsHidden()
                    Text("Manquantes").font(.caption)
                }
                .padding(.horizontal, 12)

                ProgressView(value: progress)
                    .padding(.horizontal, 12)

                ScrollView {
                    LazyVGrid(columns: columns, spacing: 8) {
                        ForEach(visible, id: \.cardId) { slot in
                            BinderPocketCell(slot: slot) {
                                store.addBinderSlot(slot)
                                reload()
                            }
                        }
                    }
                    .padding(12)
                }
            }
            .navigationTitle("Classeur 3×3")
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
        VStack(alignment: .leading, spacing: 4) {
            ZStack(alignment: .topTrailing) {
                if let urlStr = slot.imageUrl, let url = URL(string: urlStr) {
                    AsyncImage(url: url) { phase in
                        switch phase {
                        case .success(let img):
                            img.resizable().scaledToFill()
                        default:
                            Color.secondary.opacity(0.2)
                        }
                    }
                    .aspectRatio(63.0 / 88.0, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
                    .opacity(owned ? 1.0 : 0.35)
                } else {
                    RoundedRectangle(cornerRadius: 6)
                        .fill(Color.secondary.opacity(0.2))
                        .aspectRatio(63.0 / 88.0, contentMode: .fit)
                }

                if owned {
                    Text("×\(slot.ownedQuantity)")
                        .font(.caption2.bold())
                        .foregroundStyle(.white)
                        .padding(.horizontal, 5)
                        .padding(.vertical, 2)
                        .background(Color.blue.opacity(0.85))
                        .clipShape(RoundedRectangle(cornerRadius: 5))
                        .padding(3)
                }
            }

            Text(slot.nameFr)
                .font(.caption2.bold())
                .lineLimit(1)
            HStack {
                Text(slot.number).font(.system(size: 9)).foregroundStyle(.secondary)
                Spacer()
                if let price = slot.marketPriceEurCents {
                    Text(String(format: "%.0f€", Double(price) / 100.0))
                        .font(.system(size: 9))
                        .foregroundStyle(.green)
                }
            }
        }
        .padding(4)
        .background(Color(.secondarySystemBackground))
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(owned ? Color.cyan : Color.gray.opacity(0.3), lineWidth: owned ? 1.5 : 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .onTapGesture(perform: onTap)
    }
}
