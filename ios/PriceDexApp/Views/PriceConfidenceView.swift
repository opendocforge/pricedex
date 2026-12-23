import SwiftUI

// Le niveau de confiance d'une cote, à côté du prix. Même dessin que `PriceConfidence.kt` sur Android.

/// Trois barres qui montent, pleines selon le niveau. Sans couleur : lisible sur tous les fonds et par tous.
private struct ConfidenceBars: View {
    let level: Int
    let color: Color
    let size: CGFloat

    var body: some View {
        HStack(alignment: .bottom, spacing: size * 0.14) {
            ForEach(0..<3, id: \.self) { index in
                RoundedRectangle(cornerRadius: size * 0.07)
                    .fill(index < level ? color : color.opacity(0.28))
                    .frame(width: size * 0.24, height: size * (0.44 + 0.28 * CGFloat(index)))
            }
        }
        .frame(width: size, height: size, alignment: .bottom)
    }
}

/// À côté d'un prix, dans une liste : les barres seules, lues « Cote fiable ».
struct ConfidenceMark: View {
    let confidence: FfiPriceConfidence?
    var color: Color = Obsidian.textSecondary
    var size: CGFloat = 11

    var body: some View {
        if let confidence {
            ConfidenceBars(level: Int(confidence.level), color: color, size: size)
                .accessibilityElement()
                .accessibilityLabel(Text(verbatim: confidence.label))
        }
    }
}

/// Sous un prix en grand : les barres et le libellé ; un appui dit pourquoi.
struct ConfidenceLine: View {
    let confidence: FfiPriceConfidence?
    @State private var explained = false

    var body: some View {
        if let confidence {
            Button { explained = true } label: {
                HStack(spacing: 6) {
                    ConfidenceBars(level: Int(confidence.level), color: Obsidian.textPrimary, size: 13)
                    Text(verbatim: confidence.label)
                        .font(.app(.subheadline))
                        .foregroundStyle(Obsidian.textPrimary)
                        .lineLimit(1)
                }
                .frame(minHeight: 32)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityAddTraits(.isButton)
            .accessibilityLabel(Text(verbatim: confidence.label))
            .accessibilityHint("Savoir pourquoi")
            .alert(Text(verbatim: confidence.label), isPresented: $explained) {
                Button("Fermer", role: .cancel) {}
            } message: {
                Text(verbatim: confidence.explanation)
            }
        }
    }
}
