import SwiftUI

/// Index des espèces : une case par espèce, en couleur dès qu'une de ses cartes est dans la collection.
struct SpeciesIndexView: View {
    @EnvironmentObject var store: PriceDexStore
    @State private var summary: FfiPokedexSummary?
    @State private var filter = SpeciesFilter.all
    @State private var query = ""
    @State private var selected: CardRef?
    @AppStorage(PrefKeys.gridCols) private var gridCols = 3

    var body: some View {
        let cols = min(max(gridCols, 2), 4)
        let visible = filterSpecies(summary?.slots ?? [], filter, query: query)
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let summary {
                    header(summary)
                    HStack(spacing: 6) {
                        FilterChip(label: "Toutes", active: filter == .all) { filter = .all }
                        FilterChip(label: "Possédées", active: filter == .owned) { filter = .owned }
                        FilterChip(label: "Manquantes", active: filter == .missing) { filter = .missing }
                    }
                    if visible.isEmpty {
                        Text(filter == .owned && query.isEmpty ? "Ajoute une carte Pokémon : son espèce s'allumera ici." : "Aucune espèce trouvée.")
                            .font(.app(.subheadline))
                            .foregroundStyle(Obsidian.textSecondary)
                            .padding(.top, 8)
                    }
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: cols), spacing: 8) {
                        ForEach(visible, id: \.pokedexNumber) { slot in
                            SpeciesTile(slot: slot) { selected = CardRef(id: slot.representativeCardId) }
                        }
                    }
                } else {
                    ProgressView().frame(maxWidth: .infinity).padding(.top, 60)
                }
            }
            .padding(16)
        }
        .background(Obsidian.background)
        .navigationTitle("Index des espèces")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Nom ou numéro")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    gridCols = cols >= 4 ? 2 : cols + 1
                } label: {
                    Text("\(cols) col.").font(.app(.caption, .semibold))
                }
                .accessibilityLabel("\(cols) colonnes")
            }
        }
        .sheet(item: $selected, onDismiss: { Task { await reload() } }) { ref in
            CardDetailSheetView(cardId: ref.id).environmentObject(store)
        }
        .task { await reload() }
    }

    private func header(_ summary: FfiPokedexSummary) -> some View {
        let progress = Double(summary.ownedSpecies) / Double(max(summary.nationalTotal, 1))
        return HairlineCard {
            HStack(alignment: .firstTextBaseline) {
                Text(verbatim: "\(summary.ownedSpecies)")
                    .font(.app(size: 28, .semibold)).monospacedDigit()
                    .foregroundStyle(Obsidian.textPrimary)
                Text("sur \(Int(summary.nationalTotal)) espèces")
                    .font(.app(.subheadline)).foregroundStyle(Obsidian.textMuted)
                Spacer()
            }
            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule().fill(Obsidian.surfaceElevated)
                    Capsule().fill(Obsidian.accent).frame(width: geo.size.width * progress)
                }
            }
            .frame(height: 6)
            .accessibilityHidden(true)
        }
    }

    private func reload() async {
        let ref = EngineRef(engine: store.engine)
        if let next = await runInBackground({ try? ref.engine.getPokedexSummary() }) { summary = next }
    }
}

private struct SpeciesTile: View {
    let slot: FfiPokedexSlot
    let onOpen: () -> Void

    var body: some View {
        let owned = slot.ownedQuantity > 0
        Button(action: onOpen) {
            VStack(alignment: .leading, spacing: 4) {
                CardArtwork(url: slot.imageUrl, name: slot.name, dimmed: !owned)
                    .overlay(alignment: .topTrailing) {
                        if owned {
                            Text(verbatim: "×\(slot.ownedQuantity)")
                                .font(.app(size: 11, .bold)).monospacedDigit()
                                .foregroundStyle(Obsidian.onAccent)
                                .padding(.horizontal, 4)
                                .padding(.vertical, 1)
                                .background(Obsidian.accent)
                                .clipShape(RoundedRectangle(cornerRadius: 4))
                                .padding(3)
                        }
                    }
                Text(verbatim: slot.name)
                    .font(.app(size: 11, .semibold))
                    .foregroundStyle(owned ? Obsidian.textPrimary : Obsidian.textMuted)
                    .lineLimit(1)
                Text(verbatim: "#\(slot.pokedexNumber)")
                    .font(.app(size: 11)).monospacedDigit()
                    .foregroundStyle(Obsidian.textMuted)
            }
            .padding(5)
            .background(Obsidian.surface)
            .overlay(
                RoundedRectangle(cornerRadius: 10)
                    .stroke(owned ? Obsidian.accent.opacity(0.55) : Obsidian.border, lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(owned ? "\(slot.name), possédée" : "\(slot.name), manquante")
        .accessibilityAddTraits(.isButton)
    }
}
