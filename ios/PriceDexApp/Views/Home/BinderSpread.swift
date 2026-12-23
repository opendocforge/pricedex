import SwiftUI

/// Une page de classeur : neuf cases, les anneaux à gauche, les intercalaires des autres classeurs
/// à droite. Toucher une case vide souhaite la carte (ou l'enlève des souhaits) ; un appui long
/// ouvre sa fiche.
struct BinderSpread: View {
    @EnvironmentObject var store: PriceDexStore
    let binders: [SetBinder]
    let selected: SetBinder
    let onSelect: (SetBinder) -> Void
    let onOpenCard: (String) -> Void

    /// Page à montrer pour chaque classeur déjà ouvert.
    @State private var pageBySet: [String: Int] = [:]
    @State private var book: (setId: String, pages: BinderPages)?
    @State private var wished: Set<String> = []

    private static let tabs = 5
    private static let pageShape = UnevenRoundedRectangle(bottomTrailingRadius: 14, topTrailingRadius: 14)

    private struct LoadKey: Equatable {
        let setId: String
        let revision: Int
    }

    private var pages: BinderPages? { book?.setId == selected.id ? book?.pages : nil }

    private var page: Int { min(pageBySet[selected.id] ?? 0, max((pages?.count ?? 1) - 1, 0)) }

    var body: some View {
        VStack(spacing: 0) {
            ZStack(alignment: .topTrailing) {
                VStack(alignment: .trailing, spacing: 4) {
                    ForEach(shownTabs) { binder in
                        DividerTab(binder: binder, active: binder.id == selected.id) { onSelect(binder) }
                    }
                }
                .padding(.top, 18)
                leaf.padding(.trailing, 40)
            }
            if let pages { missingText(pages.missing(page)) }
        }
        .task(id: LoadKey(setId: selected.id, revision: store.revision)) { await load() }
    }

    /// Cinq intercalaires au plus, le classeur ouvert toujours parmi eux ; l'étagère montre le reste.
    private var shownTabs: [SetBinder] {
        let first = Array(binders.prefix(Self.tabs))
        return first.isEmpty || first.contains { $0.id == selected.id } ? first : first.dropLast() + [selected]
    }

    /// La feuille : anneaux, neuf cases, nom de l'extension et flèches.
    private var leaf: some View {
        let slots = pages?.page(page) ?? []
        return VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 0) {
                // Trois anneaux, en face des trois rangées.
                VStack(spacing: 8) {
                    ForEach(0..<3, id: \.self) { _ in
                        Circle().fill(Obsidian.border).frame(width: 14, height: 14).frame(height: 136)
                    }
                }
                .frame(width: 30)
                .accessibilityHidden(true)
                VStack(spacing: 8) {
                    ForEach(0..<3, id: \.self) { row in
                        HStack(spacing: 8) {
                            ForEach(0..<3, id: \.self) { column in
                                let index = row * 3 + column
                                Pocket(
                                    slot: slots.indices.contains(index) ? slots[index] : nil,
                                    wished: slots.indices.contains(index) && wished.contains(slots[index].cardId),
                                    onOpen: onOpenCard, onToggleWish: toggleWish
                                )
                            }
                        }
                    }
                }
            }
            .padding(.top, 12)
            .padding(.trailing, 12)
            footer
        }
        .background(Obsidian.surface)
        .clipShape(Self.pageShape)
        .shadow(color: .black.opacity(0.16), radius: 8, y: 3)
        // Tourner la page d'un glissé, sans bloquer le défilement ; les flèches font la même chose.
        .simultaneousGesture(DragGesture(minimumDistance: 24).onEnded { drag in
            let (x, y) = (drag.translation.width, drag.translation.height)
            if abs(x) > 40 && abs(x) > abs(y) * 1.5 { turn(x < 0 ? 1 : -1) }
        })
    }

    private var footer: some View {
        let count = pages?.count ?? 0
        return HStack(spacing: 0) {
            turnButton("chevron.left", "Page précédente", enabled: page > 0) { turn(-1) }
            VStack(spacing: 1) {
                Text(verbatim: selected.set.name)
                    .font(.app(.headline, .bold))
                if count > 0 {
                    Text("Page \(page + 1) sur \(count), \(selected.owned)/\(selected.total) cartes")
                        .font(.app(.subheadline)).monospacedDigit()
                }
            }
            .foregroundStyle(Obsidian.textPrimary)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .frame(maxWidth: .infinity)
            .accessibilityElement(children: .combine)
            turnButton("chevron.right", "Page suivante", enabled: page < count - 1) { turn(1) }
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .frame(height: 66)
    }

    private func turnButton(_ symbol: String, _ label: LocalizedStringKey, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(Obsidian.textPrimary.opacity(enabled ? 1 : 0.3))
                .frame(width: 44, height: 44)
        }
        .disabled(!enabled)
        .accessibilityLabel(label)
    }

    @ViewBuilder
    private func missingText(_ missing: MissingCards) -> some View {
        VStack(spacing: 2) {
            Text(verbatim: Self.summary(missing)).font(.app(.body, .bold))
            if missing.cards > 0 {
                Text("Touche une case vide pour souhaiter la carte.").font(.app(.subheadline))
            }
        }
        .foregroundStyle(Obsidian.textPrimary)
        .multilineTextAlignment(.center)
        .padding(.horizontal, 20)
        .padding(.top, 14)
    }

    static func summary(_ missing: MissingCards) -> String {
        let n = missing.cards
        if n == 0 { return tr("Page complète") }
        let price = formatEuro(missing.cents)
        if missing.cents <= 0 {
            return n > 1 ? tr("Il manque \(n) cartes à cette page") : tr("Il manque \(n) carte à cette page")
        }
        if missing.unpriced > 0 {
            return n > 1 ? tr("Compléter la page : \(n) cartes, au moins \(price)") : tr("Compléter la page : \(n) carte, au moins \(price)")
        }
        return n > 1 ? tr("Compléter la page : \(n) cartes, \(price)") : tr("Compléter la page : \(n) carte, \(price)")
    }

    private func turn(_ by: Int) {
        guard let count = pages?.count, count > 0 else { return }
        withAnimation(.easeInOut(duration: 0.18)) { pageBySet[selected.id] = min(max(page + by, 0), count - 1) }
    }

    private func load() async {
        let ref = EngineRef(engine: store.engine)
        let setId = selected.id
        let loaded = await runInBackground { BinderPages(slots: (try? ref.engine.getBinderGrid(setId: setId)) ?? []) }
        let wishes = await runInBackground { Set(((try? ref.engine.listWishlist()) ?? []).map(\.card.id)) }
        guard !Task.isCancelled else { return }
        if pageBySet[setId] == nil { pageBySet[setId] = loaded.fullest() }
        book = (setId, loaded)
        wished = wishes
    }

    private func toggleWish(_ slot: FfiBinderSlot) {
        let price = (slot.marketPriceEurCents ?? 0) > 0 ? slot.marketPriceEurCents : nil
        let language = defaultAddLanguage(forCardId: selected.id)
        guard let added = try? store.engine.toggleWishlist(cardId: slot.cardId, language: language, targetPriceCents: price) else { return }
        if added { wished.insert(slot.cardId) } else { wished.remove(slot.cardId) }
        store.refreshPortfolio()
    }
}

private struct DividerTab: View {
    let binder: SetBinder
    let active: Bool
    let onSelect: () -> Void

    var body: some View {
        Button(action: onSelect) {
            Text(verbatim: shortSetName(binder.set.name))
                .font(.app(size: 14, .bold))
                .foregroundStyle(Color(hex: binder.color.onFill))
                .lineLimit(1)
                .frame(width: 78)
                .rotationEffect(.degrees(90))
                .frame(width: 20, height: 84)
                .padding(.trailing, 7)
                // La page recouvre la moitié gauche de l'intercalaire.
                .frame(width: active ? 48 : 40, alignment: .trailing)
                .background(Color(hex: binder.color.fill))
                .clipShape(UnevenRoundedRectangle(bottomTrailingRadius: 10, topTrailingRadius: 10))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("\(binder.set.name), complété à \(binder.percent.formatted(.percent.locale(AppLanguage.locale)))"))
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

private struct Pocket: View {
    let slot: FfiBinderSlot?
    let wished: Bool
    let onOpen: (String) -> Void
    let onToggleWish: (FfiBinderSlot) -> Void

    var body: some View {
        ZStack {
            Obsidian.surfaceElevated
            if let slot {
                if slot.ownedQuantity > 0 { owned(slot) } else { empty(slot) }
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: 136)
        .clipShape(RoundedRectangle(cornerRadius: 6))
        .accessibilityHidden(slot == nil)
    }

    private func owned(_ slot: FfiBinderSlot) -> some View {
        Button { onOpen(slot.cardId) } label: {
            CardArtwork(url: slot.imageUrl, name: slot.name, cornerRadius: 4)
                .padding(4)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .overlay(alignment: .topTrailing) {
                    if slot.ownedQuantity > 1 {
                        Text(verbatim: "×\(slot.ownedQuantity)")
                            .font(.app(size: 12, .bold))
                            .foregroundStyle(Obsidian.onAccent)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .background(Obsidian.accent, in: RoundedRectangle(cornerRadius: 5))
                            .padding(6)
                    }
                }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(verbatim: slot.ownedQuantity > 1 ? "\(slot.name) ×\(slot.ownedQuantity)" : slot.name))
    }

    private func empty(_ slot: FfiBinderSlot) -> some View {
        let number = slot.number.split(separator: "/").first.map(String.init) ?? slot.number
        let price = slot.marketPriceEurCents.flatMap { $0 > 0 ? formatEuro($0) : nil } ?? "—"
        return VStack(spacing: 3) {
            // Sans numéro (énergies, anciennes japonaises), le nom désigne la case.
            Text(verbatim: number.isEmpty ? slot.name : number)
                .font(.app(size: number.isEmpty ? 13 : number.count > 5 ? 15 : 21, .bold))
                .multilineTextAlignment(.center)
                .lineLimit(number.isEmpty ? 3 : 1)
            Text(verbatim: price).font(.app(size: 14)).monospacedDigit()
            Text(wished ? "Souhaitée" : " ").font(.app(size: 13, .bold)).foregroundStyle(Obsidian.danger)
        }
        .foregroundStyle(Obsidian.textPrimary)
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .overlay(
            RoundedRectangle(cornerRadius: 5)
                .strokeBorder(wished ? Obsidian.danger : Obsidian.textMuted.opacity(0.55), style: StrokeStyle(lineWidth: 2, dash: [5, 4]))
        )
        .padding(4)
        .contentShape(Rectangle())
        .onTapGesture { onToggleWish(slot) }
        .onLongPressGesture { onOpen(slot.cardId) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(number.isEmpty ? Text("Case vide : \(slot.name)") : Text("Case vide : \(slot.name), numéro \(number)"))
        .accessibilityValue(wished ? Text("Souhaitée") : Text(verbatim: price))
        .accessibilityHint(wished ? "Ne plus souhaiter la carte" : "Souhaiter la carte")
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { onToggleWish(slot) }
        .accessibilityAction(named: Text("Ouvrir la carte")) { onOpen(slot.cardId) }
    }
}
