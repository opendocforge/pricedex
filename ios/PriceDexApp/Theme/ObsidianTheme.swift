import SwiftUI

/// Couleurs du style et de la luminosité choisis (réglage « Apparence » dans Plus). Lire une couleur
/// dans le corps d'une vue l'abonne au réglage. Miroir de `ObsidianPalette` côté Android.
enum Obsidian {
    private static var palette: StyleColors { Appearance.shared.colors }

    static var background: Color { Color(hex: palette.background) }
    static var surface: Color { Color(hex: palette.surface) }
    static var surfaceElevated: Color { Color(hex: palette.surfaceElevated) }
    static var navBackground: Color { Color(hex: palette.navBackground) }
    static var border: Color { Color(hex: palette.border) }
    static var borderSubtle: Color { Color(hex: palette.borderSubtle) }
    static var textPrimary: Color { Color(hex: palette.textPrimary) }
    static var textSecondary: Color { Color(hex: palette.textSecondary) }
    static var textMuted: Color { Color(hex: palette.textMuted) }
    /// Boutons, onglet actif, sélection.
    static var accent: Color { Color(hex: palette.accent) }
    static var accentTint: Color { Color(hex: palette.accent).opacity(palette.accentTint) }
    /// Texte posé sur `accent`.
    static var onAccent: Color { Color(hex: palette.onAccent) }
    /// Hausse et succès ; `danger` pour la baisse et les erreurs.
    static var gain: Color { Color(hex: palette.gain) }
    static var gainTint: Color { chip(gain) }
    static var danger: Color { Color(hex: palette.danger) }
    static var dangerTint: Color { chip(danger) }
    static var sky: Color { Color(hex: palette.sky) }
    /// Fond d'une pastille dont le texte est de cette couleur.
    static func chip(_ text: Color) -> Color { palette.chip.map { Color(hex: $0) } ?? text.opacity(0.12) }

    static var isDark: Bool { palette.isDark }
}

extension UIColor {
    convenience init(hex: UInt32) {
        self.init(
            red: CGFloat((hex >> 16) & 0xFF) / 255.0,
            green: CGFloat((hex >> 8) & 0xFF) / 255.0,
            blue: CGFloat(hex & 0xFF) / 255.0,
            alpha: 1.0
        )
    }
}

extension Color {
    init(hex: UInt32) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255.0,
            green: Double((hex >> 8) & 0xFF) / 255.0,
            blue: Double(hex & 0xFF) / 255.0,
            opacity: 1.0
        )
    }
}

/// Logo PriceDex en vecteur (hexagone, carte, flèche montante), à la couleur du texte.
/// Mêmes tracés que `ic_pricedex_mark.xml` sur Android (repère 120×120).
struct PriceDexMark: View {
    var color: Color = Obsidian.textPrimary

    var body: some View {
        Canvas { ctx, size in
            let k = min(size.width, size.height) / 120
            func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x * k, y: y * k) }
            let round = { (w: CGFloat) in StrokeStyle(lineWidth: w * k, lineCap: .round, lineJoin: .round) }

            var hex = Path()
            hex.move(to: pt(60, 10))
            [pt(103.3, 35), pt(103.3, 85), pt(60, 110), pt(16.7, 85), pt(16.7, 35)].forEach { hex.addLine(to: $0) }
            hex.closeSubpath()
            ctx.stroke(hex, with: .color(color), style: round(7))

            // Carte, interrompue là où passe la flèche.
            var card = Path()
            card.move(to: pt(41, 55))
            card.addArc(tangent1End: pt(41, 33), tangent2End: pt(79, 33), radius: 6 * k)
            card.addArc(tangent1End: pt(79, 33), tangent2End: pt(79, 87), radius: 6 * k)
            card.addLine(to: pt(79, 41))
            card.move(to: pt(79, 65))
            card.addArc(tangent1End: pt(79, 87), tangent2End: pt(41, 87), radius: 6 * k)
            card.addArc(tangent1End: pt(41, 87), tangent2End: pt(41, 33), radius: 6 * k)
            card.addLine(to: pt(41, 79))
            ctx.stroke(card, with: .color(color.opacity(0.75)), style: round(4.5))

            var arrow = Path()
            arrow.move(to: pt(26, 82))
            [pt(49, 59), pt(61, 71), pt(91, 41)].forEach { arrow.addLine(to: $0) }
            arrow.move(to: pt(76, 41))
            arrow.addLine(to: pt(91, 41))
            arrow.addLine(to: pt(91, 56))
            ctx.stroke(arrow, with: .color(color), style: round(7.5))
        }
    }
}

/// Icône de l'onglet Scanner : rond plein à la couleur de la marque, viseur en négatif.
/// Rendue en image, car la barre d'onglets colore sinon toutes les icônes en gris.
func scannerTabImage(_ colors: StyleColors) -> UIImage {
    let size = CGSize(width: 32, height: 32)
    let background = UIColor(hex: colors.accent)
    let foreground = UIColor(hex: colors.onAccent)
    let image = UIGraphicsImageRenderer(size: size).image { _ in
        background.setFill()
        UIBezierPath(ovalIn: CGRect(origin: .zero, size: size)).fill()
        let config = UIImage.SymbolConfiguration(pointSize: 15, weight: .semibold)
        if let symbol = UIImage(systemName: "viewfinder", withConfiguration: config)?
            .withTintColor(foreground, renderingMode: .alwaysOriginal) {
            let s = symbol.size
            symbol.draw(in: CGRect(x: (size.width - s.width) / 2, y: (size.height - s.height) / 2,
                                   width: s.width, height: s.height))
        }
    }
    return image.withRenderingMode(.alwaysOriginal)
}

/// Carte à bordure fine (hairline) — brique de base du design.
struct HairlineCard<Content: View>: View {
    var padding: CGFloat = 16
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 10, content: content)
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Obsidian.surface)
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(Obsidian.border, lineWidth: 1))
            .clipShape(RoundedRectangle(cornerRadius: 14))
    }
}

/// Pastille de statut (ex. « +12,4 % », « PSA 10 »).
struct StatusPill: View {
    let text: String
    var color: Color = Obsidian.gain

    var body: some View {
        Text(text)
            .font(.app(size: 11, .semibold))
            .monospacedDigit()
            .foregroundStyle(color)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Obsidian.chip(color))
            .clipShape(Capsule())
    }
}

/// Langue de l'interface, choisie par le système parmi celles de l'app (réglage du téléphone).
enum AppLanguage {
    static let code = Bundle.main.preferredLocalizations.first?.hasPrefix("en") == true ? "en" : "fr"
    static let locale = Locale(identifier: code == "en" ? "en_GB" : "fr_FR")
}

/// Phrase dans la langue de l'app, pour les textes construits en `String` (messages, valeurs
/// insérées). La clé est la phrase française, comme pour `Text` : voir en.lproj.
func tr(_ phrase: String.LocalizationValue) -> String {
    String(localized: phrase)
}

/// Libellé fixe passé en `String` (composants maison) : traduit quand `en.lproj` a une traduction,
/// sinon affiché tel quel. Un libellé avec « % » est affiché sans passer par la traduction, qui
/// le prendrait pour un format.
func uiText(_ s: String) -> Text {
    s.contains("%") ? Text(verbatim: s) : Text(LocalizedStringKey(s))
}

/// Titre d'une section.
struct SectionLabel: View {
    let text: String
    var body: some View {
        uiText(text)
            .font(.app(.subheadline, .semibold))
            .foregroundStyle(Obsidian.textPrimary)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Bouton principal : pilule pleine à la couleur de la marque.
struct PrimaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Face(configuration: configuration) }

    /// Vue à part : c'est elle qui se redessine quand les couleurs changent.
    private struct Face: View {
        let configuration: ButtonStyleConfiguration

        var body: some View {
            configuration.label
                .font(.app(size: 14, .semibold))
                .foregroundStyle(Obsidian.onAccent)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .background(Obsidian.accent.opacity(configuration.isPressed ? 0.8 : 1))
                .clipShape(Capsule())
        }
    }
}

/// Bouton secondaire à bordure fine.
struct GhostButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Face(configuration: configuration) }

    private struct Face: View {
        let configuration: ButtonStyleConfiguration

        var body: some View {
            configuration.label
                .font(.app(size: 14, .medium))
                .foregroundStyle(Obsidian.textPrimary)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .background(Obsidian.surface.opacity(configuration.isPressed ? 0.6 : 1))
                .overlay(Capsule().stroke(Obsidian.border, lineWidth: 1))
                .clipShape(Capsule())
        }
    }
}

func formatEuro(_ cents: Int64) -> String {
    formatMoney(cents, currency: "EUR", hidden: false)
}

func formatMoney(_ minorUnits: Int64, currency: String, hidden: Bool = false) -> String {
    if hidden { return "••••••" }
    if currency == "JPY" {
        return "\(formatCount(minorUnits)) ¥"
    }
    let f = NumberFormatter()
    f.numberStyle = .currency
    f.currencyCode = currency
    f.locale = AppLanguage.locale
    return f.string(from: NSNumber(value: Double(minorUnits) / 100.0)) ?? "\(minorUnits / 100) \(currency)"
}

