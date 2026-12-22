import SwiftUI

/// Réglage « Apparence » : le style de l'app, chacun avec un aperçu dans ses couleurs, puis la luminosité.
struct AppearancePicker: View {
    var body: some View {
        let appearance = Appearance.shared
        VStack(alignment: .leading, spacing: 10) {
            Text("Style de l'app")
                .font(.app(.subheadline, .semibold))
                .foregroundStyle(Obsidian.textPrimary)
                .accessibilityAddTraits(.isHeader)
            ForEach(AppStyle.allCases) { style in
                StyleRow(style: style, active: style == appearance.style) {
                    withAnimation(.easeInOut(duration: 0.2)) { appearance.setStyle(style) }
                }
            }
            Text("Tes cartes et tes prix ne changent pas, seulement leur présentation.")
                .font(.app(.footnote))
                .foregroundStyle(Obsidian.textSecondary)
            Text("Luminosité")
                .font(.app(.subheadline, .semibold))
                .foregroundStyle(Obsidian.textPrimary)
                .padding(.top, 6)
                .accessibilityAddTraits(.isHeader)
            HStack(spacing: 8) {
                brightness("Clair", dark: false)
                brightness("Sombre", dark: true)
            }
        }
    }

    private func brightness(_ label: LocalizedStringKey, dark: Bool) -> some View {
        let active = Appearance.shared.darkMode == dark
        return Button {
            withAnimation(.easeInOut(duration: 0.2)) { Appearance.shared.setDark(dark) }
        } label: {
            Text(label)
                .font(.app(.subheadline, .semibold))
                .foregroundStyle(active ? Obsidian.onAccent : Obsidian.textPrimary)
                .frame(maxWidth: .infinity, minHeight: 48)
                .background(active ? Obsidian.accent : Obsidian.surfaceElevated, in: RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

/// Une ligne dans les couleurs et la police du style qu'elle propose.
private struct StyleRow: View {
    let style: AppStyle
    let active: Bool
    let onSelect: () -> Void

    var body: some View {
        let appearance = Appearance.shared
        let colors = StyleColors.palette(style, dark: appearance.darkMode, tone: appearance.tone)
        Button(action: onSelect) {
            HStack(spacing: 0) {
                StylePreview(style: style, colors: colors).frame(width: 112, height: 104).clipped()
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: style.name)
                        .font(.custom(AppFont.name(style, .bold), size: 17, relativeTo: .headline))
                        .foregroundStyle(Color(hex: colors.textPrimary))
                    Text(verbatim: style.pitch)
                        .font(.custom(AppFont.name(style, .regular), size: 15, relativeTo: .subheadline))
                        .foregroundStyle(Color(hex: colors.textSecondary))
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 8)
                .padding(.trailing, 8)
                if active {
                    Image(systemName: "checkmark.circle.fill")
                        .font(.system(size: 20))
                        .foregroundStyle(Color(hex: colors.textPrimary))
                        .padding(.trailing, 14)
                }
            }
            .frame(minHeight: 104)
            .background(Color(hex: colors.background))
            .clipShape(RoundedRectangle(cornerRadius: 14))
            .overlay(
                RoundedRectangle(cornerRadius: 14)
                    .strokeBorder(active ? Obsidian.accent : Obsidian.border, lineWidth: active ? 3 : 1)
            )
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(active ? [.isButton, .isSelected] : .isButton)
    }
}

/// Aperçu dessiné : la courbe, la carte devant son prix, ou la page à intercalaires.
private struct StylePreview: View {
    let style: AppStyle
    let colors: StyleColors

    var body: some View {
        Canvas { context, _ in
            switch style {
            case .bourse: bourse(context)
            case .vitrine: vitrine(context)
            case .classeur: classeur(context)
            }
        }
        .accessibilityHidden(true)
    }

    private func rounded(_ x: CGFloat, _ y: CGFloat, _ width: CGFloat, _ height: CGFloat, _ radius: CGFloat) -> Path {
        Path(roundedRect: CGRect(x: x, y: y, width: width, height: height), cornerRadius: radius)
    }

    private func bourse(_ context: GraphicsContext) {
        context.fill(rounded(16, 22, 58, 11, 3), with: .color(Color(hex: colors.textPrimary)))
        context.fill(rounded(16, 38, 34, 5, 2), with: .color(Color(hex: colors.gain)))
        var curve = Path()
        curve.move(to: CGPoint(x: 0, y: 84))
        curve.addCurve(to: CGPoint(x: 50, y: 73), control1: CGPoint(x: 26, y: 82), control2: CGPoint(x: 30, y: 70))
        curve.addCurve(to: CGPoint(x: 98, y: 56), control1: CGPoint(x: 70, y: 76), control2: CGPoint(x: 74, y: 58))
        context.stroke(curve, with: .color(Color(hex: colors.accent)), style: StrokeStyle(lineWidth: 2, lineCap: .round))
    }

    private func vitrine(_ context: GraphicsContext) {
        // Les gros chiffres derrière la carte, en silhouette.
        for x in [8, 38, 68] as [CGFloat] {
            context.fill(rounded(x, 12, 24, 48, 5), with: .color(Color(hex: colors.border)))
        }
        var tilted = context
        tilted.translateBy(x: 51, y: 54)
        tilted.rotate(by: .degrees(-4))
        let card = rounded(-23, -32, 46, 64, 5)
        tilted.fill(card, with: .color(Color(hex: colors.surfaceElevated)))
        tilted.stroke(card, with: .color(Color(hex: colors.textPrimary)), lineWidth: 2)
    }

    private func classeur(_ context: GraphicsContext) {
        for (i, tab) in DividerColor.all.prefix(3).enumerated() {
            context.fill(rounded(80, 20 + CGFloat(i) * 23, 16, 20, 4), with: .color(Color(hex: tab.fill)))
        }
        context.fill(rounded(14, 13, 74, 82, 5), with: .color(Color(hex: colors.surface)))
        let owned: Set = [0, 1, 4, 5, 6]
        for i in 0..<9 {
            let pocket = rounded(22 + CGFloat(i % 3) * 21, 19 + CGFloat(i / 3) * 24, 18, 22, 3)
            if owned.contains(i) {
                context.fill(pocket, with: .color(Color(hex: DividerColor.all[i % DividerColor.all.count].pale)))
            } else {
                context.stroke(pocket, with: .color(Color(hex: colors.textMuted)), lineWidth: 1)
            }
        }
    }
}
