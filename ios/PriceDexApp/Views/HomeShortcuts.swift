import SwiftUI

struct HomeCounts: Equatable {
    var wishlist = 0
    var duplicates = 0
    var alerts = 0
}

/// Raccourcis sous la valeur, dans l'ordre des objectifs choisis à la prise en main.
struct HomeShortcuts: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation
    @AppStorage(PrefKeys.pinnedSet) private var pinnedSetId = ""
    let goals: Set<CardGoal>
    let counts: HomeCounts
    let pinnedSetName: String?

    private enum Shortcut: Hashable { case species, wishlist, duplicates, pinned, trades, alerts }

    private var order: [Shortcut] {
        var list: [Shortcut] = []
        if goals.contains(.collect) { list += [.wishlist, .pinned, .duplicates] }
        if goals.contains(.play) { list += [.duplicates, .trades] }
        if goals.contains(.invest) { list += [.alerts] }
        if goals.contains(.sell) { list += [.alerts, .duplicates] }
        list += [.species, .duplicates, .wishlist, .pinned, .alerts]
        var seen = Set<Shortcut>()
        return list.filter { seen.insert($0).inserted && ($0 != .pinned || pinnedSetName != nil) }
    }

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(order, id: \.self) { shortcut in
                    switch shortcut {
                    case .species:
                        chip("pawprint", "\(tr("Espèces")) \(speciesCount)") { nav.openInCollection(.species) }
                    case .wishlist:
                        chip("heart", "\(tr("Wishlist")) \(counts.wishlist)") { nav.openInCollection(.wishlist) }
                    case .duplicates:
                        chip("square.on.square", "\(tr("Doublons")) \(counts.duplicates)") { nav.openInCollection(.duplicates) }
                    case .pinned:
                        chip("pin", tr("Épinglé : \(pinnedSetName ?? "")")) { nav.openInCollection(.set(pinnedSetId)) }
                    case .trades:
                        chip("arrow.left.arrow.right", tr("Échanges")) { nav.openInPlus(.trade) }
                    case .alerts:
                        chip("bell", "\(tr("Alertes")) \(counts.alerts)") { nav.openInPlus(.alerts) }
                    }
                }
            }
        }
    }

    private var speciesCount: String {
        store.analytics.map { "\($0.pokedexOwned)/\($0.pokedexTotal)" } ?? ""
    }

    private func chip(_ symbol: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Image(systemName: symbol).font(.system(size: 13, weight: .semibold))
                Text(verbatim: label).font(.app(.subheadline, .medium)).lineLimit(1)
            }
            .foregroundStyle(Obsidian.textPrimary)
            .padding(.horizontal, 14)
            .frame(minHeight: 44)
            .background(Obsidian.surface)
            .overlay(Capsule().stroke(Obsidian.borderSubtle, lineWidth: 1))
            .clipShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

struct FirstStep: Identifiable {
    var id: String { label }
    let label: String
    let done: Bool
    let action: () -> Void
}

/// Liste « Premiers pas » : facultative et masquable.
struct FirstStepsCard: View {
    let steps: [FirstStep]
    let onHide: () -> Void

    private var doneCount: Int { steps.filter(\.done).count }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack {
                VStack(alignment: .leading, spacing: 1) {
                    Text("Premiers pas")
                        .font(.app(.subheadline, .semibold))
                        .foregroundStyle(Obsidian.textPrimary)
                    Text("\(doneCount) sur \(steps.count)")
                        .font(.app(.caption))
                        .foregroundStyle(Obsidian.textMuted)
                }
                Spacer()
                Button("Masquer", action: onHide)
                    .font(.app(.subheadline))
                    .foregroundStyle(Obsidian.textSecondary)
            }
            ForEach(steps) { step in
                Button(action: step.action) {
                    HStack(spacing: 10) {
                        Image(systemName: step.done ? "checkmark.circle.fill" : "circle")
                            .foregroundStyle(step.done ? Obsidian.gain : Obsidian.textMuted)
                        uiText(step.label)
                            .font(.app(.subheadline))
                            .strikethrough(step.done)
                            .foregroundStyle(step.done ? Obsidian.textMuted : Obsidian.textPrimary)
                        Spacer()
                    }
                    .padding(.vertical, 7)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(step.done)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(Obsidian.surface)
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(Obsidian.border, lineWidth: 1))
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }
}
