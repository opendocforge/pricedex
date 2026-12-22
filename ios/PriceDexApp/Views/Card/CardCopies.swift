import SwiftUI

// Fiche carte : les exemplaires possédés et les lignes « libellé … montant ».

/// Une ligne « libellé … montant », séparée de la suivante par un filet.
struct LedgerRow: View {
    let label: String
    let value: String
    var last = false
    var valueColor: Color = Obsidian.textPrimary

    var body: some View {
        let binder = Appearance.shared.style == .classeur
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(verbatim: label)
                .font(.app(binder ? .body : .subheadline))
                .foregroundStyle(binder ? Obsidian.textPrimary : Obsidian.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
            Text(verbatim: value)
                .font(.app(binder ? .body : .subheadline, binder ? .bold : .semibold)).monospacedDigit()
                .foregroundStyle(valueColor)
                .lineLimit(1)
        }
        .padding(.vertical, 11)
        .overlay(alignment: .bottom) {
            if !last { Rectangle().fill(Obsidian.borderSubtle).frame(height: binder ? 2 : 1) }
        }
        .accessibilityElement(children: .combine)
    }
}

func copyTitle(_ copy: FfiOwnedCopy) -> String {
    let state = copy.gradedLabel ?? conditionName(copy.condition)
    let count = Int(copy.quantity)
    return count > 1 ? tr("Tes \(count) exemplaires, \(state)") : tr("Ton exemplaire, \(state)")
}

/// Les exemplaires de la collection, avec le gain de chacun et ses actions.
struct OwnedCopies: View {
    let copies: [FfiOwnedCopy]
    let onSold: (FfiOwnedCopy) -> Void
    let onRemove: (FfiOwnedCopy) -> Void

    var body: some View {
        let style = Appearance.shared.style
        VStack(alignment: .leading, spacing: style == .bourse ? 8 : (style == .classeur ? 10 : 0)) {
            ForEach(copies, id: \.entryId) { copy in
                switch style {
                case .bourse:
                    line(copy)
                        .padding(.leading, 16)
                        .padding(.trailing, 4)
                        .padding(.vertical, 14)
                        .background(Obsidian.surface, in: RoundedRectangle(cornerRadius: 16))
                case .vitrine:
                    line(copy)
                        .padding(.vertical, 12)
                        .overlay(alignment: .top) { Rectangle().fill(Obsidian.border).frame(height: 1) }
                case .classeur:
                    ledger(copy)
                }
            }
        }
    }

    private func boughtLine(_ copy: FfiOwnedCopy) -> String {
        guard let cents = copy.purchasePriceCents else { return tr("Prix d'achat non renseigné") }
        return copy.quantity > 1 ? tr("Achetés \(formatEuro(cents)) l'unité") : tr("Acheté \(formatEuro(cents))")
    }

    private func line(_ copy: FfiOwnedCopy) -> some View {
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 1) {
                Text(verbatim: copyTitle(copy)).font(.app(.subheadline)).foregroundStyle(Obsidian.textSecondary)
                Text(verbatim: boughtLine(copy)).font(.app(.body, .semibold)).monospacedDigit().foregroundStyle(Obsidian.textPrimary)
                Text(verbatim: "\(copy.language), \(copy.finishLabel)").font(.app(.footnote)).foregroundStyle(Obsidian.textMuted)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            VStack(alignment: .trailing, spacing: 1) {
                if let gain = copy.gainCents {
                    Text(verbatim: formatGain(gain)).font(.app(size: 18, .semibold)).foregroundStyle(gainColor(gain))
                }
                // Valeur de la ligne : utile quand elle diffère de la cote affichée en haut.
                if let value = copy.valueCents,
                   copy.gainCents == nil || copy.quantity > 1 || copy.gradedLabel != nil || copy.condition != "NM" {
                    Text("vaut \(formatEuro(value))").font(.app(.footnote)).foregroundStyle(Obsidian.textSecondary)
                }
            }
            .monospacedDigit()
            .lineLimit(1)
            menu(copy)
        }
    }

    private func ledger(_ copy: FfiOwnedCopy) -> some View {
        VStack(spacing: 0) {
            HStack {
                Text(verbatim: [copyTitle(copy), copy.language, copy.finishLabel].joined(separator: ", "))
                    .font(.app(.body, .bold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                menu(copy).offset(x: 12)
            }
            LedgerRow(
                label: copy.quantity > 1 ? tr("Achetées, l'unité") : tr("Achetée"),
                value: copy.purchasePriceCents.map { formatEuro($0) } ?? "—"
            )
            if let value = copy.valueCents { LedgerRow(label: tr("Valeur"), value: formatEuro(value)) }
            if let gain = copy.gainCents { LedgerRow(label: tr("Gain"), value: formatGain(gain), valueColor: gainColor(gain)) }
        }
    }

    private func menu(_ copy: FfiOwnedCopy) -> some View {
        Menu {
            Button("Marquer comme vendue", systemImage: "tag") { onSold(copy) }
            Button("Retirer de ma collection", systemImage: "trash", role: .destructive) { onRemove(copy) }
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(Obsidian.textSecondary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .accessibilityLabel("Options de l'exemplaire")
    }
}

/// Barre du bas : « Ajouter » partout ; le Classeur y met aussi « Je l'ai vendue ».
struct CardActionBar: View {
    let copies: [FfiOwnedCopy]
    let onAdd: () -> Void
    let onSold: (FfiOwnedCopy) -> Void

    private var addLabel: String {
        if copies.isEmpty { return tr("Ajouter à ma collection") }
        return Appearance.shared.style == .classeur ? tr("Ajouter un double") : tr("Ajouter un autre exemplaire")
    }

    var body: some View {
        let style = Appearance.shared.style
        let binder = style == .classeur
        let shape = RoundedRectangle(cornerRadius: binder ? 12 : 27)
        HStack(spacing: 10) {
            if binder && !copies.isEmpty {
                soldButton.frame(maxWidth: .infinity, minHeight: 54)
                    .foregroundStyle(Obsidian.textPrimary)
                    .overlay(shape.strokeBorder(Obsidian.accent, lineWidth: 2))
                    .contentShape(shape)
            }
            Button(action: onAdd) {
                Text(verbatim: addLabel)
                    .frame(maxWidth: .infinity, minHeight: 54)
                    .foregroundStyle(Obsidian.onAccent)
                    .background(Obsidian.accent, in: shape)
            }
            .buttonStyle(.plain)
        }
        .font(.app(.body, .bold))
        .lineLimit(1)
        .minimumScaleFactor(0.8)
        .padding(.horizontal, 20)
        .padding(.vertical, 10)
        .background(binder ? Obsidian.surface : Obsidian.background)
        .overlay(alignment: .top) {
            if style == .bourse { Rectangle().fill(Obsidian.borderSubtle).frame(height: 1) }
        }
    }

    @ViewBuilder
    private var soldButton: some View {
        if copies.count == 1, let copy = copies.first {
            Button { onSold(copy) } label: { Text("Je l'ai vendue").frame(maxWidth: .infinity, minHeight: 54) }.buttonStyle(.plain)
        } else {
            // Plusieurs lignes d'exemplaires : demander laquelle est partie.
            Menu {
                ForEach(copies, id: \.entryId) { copy in
                    Button { onSold(copy) } label: { Text(verbatim: "\(copyTitle(copy)), \(copy.language)") }
                }
            } label: {
                Text("Je l'ai vendue").frame(maxWidth: .infinity, minHeight: 54)
            }
        }
    }
}
