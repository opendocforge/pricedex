import SwiftUI

/// Palette « Monochrome » : blanc par défaut, noir au choix (réglage « Apparence » dans Plus).
/// Chaque couleur suit le mode de l'interface ; l'app impose ce mode avec `.preferredColorScheme`.
/// Miroir de `LightPriceDexColors` / `DarkPriceDexColors` côté Android.
enum ObsidianUI {
    static let background = dynamic(0xFFFFFF, 0x000000)
    static let surface = dynamic(0xF6F6F7, 0x111113)
    static let surfaceElevated = dynamic(0xEEEEF0, 0x1C1C1E)
    static let navBackground = dynamic(0xFFFFFF, 0x000000)
    static let border = dynamic(0xE4E4E7, 0x2C2C2E)
    static let borderSubtle = dynamic(0xEFEFF1, 0x1C1C1E)
    static let textPrimary = dynamic(0x0A0A0A, 0xFFFFFF)
    static let textSecondary = dynamic(0x52525B, 0xA1A1AA)
    static let textMuted = dynamic(0x63636B, 0x8E8E93) // contraste ≥ 5:1 sur fond et cartes
    static let accent = dynamic(0x0A0A0A, 0xFFFFFF)
    static let onAccent = dynamic(0xFFFFFF, 0x000000)
    static let gain = dynamic(0x067A46, 0x34D399)
    static let danger = dynamic(0xC62828, 0xF87171)
    static let sky = dynamic(0x0369A1, 0x38BDF8)

    private static func dynamic(_ light: UInt32, _ dark: UInt32) -> UIColor {
        UIColor { $0.userInterfaceStyle == .dark ? UIColor(hex: dark) : UIColor(hex: light) }
    }
}

enum Obsidian {
    static let background = Color(uiColor: ObsidianUI.background)
    static let surface = Color(uiColor: ObsidianUI.surface)
    static let surfaceElevated = Color(uiColor: ObsidianUI.surfaceElevated)
    static let navBackground = Color(uiColor: ObsidianUI.navBackground)
    static let border = Color(uiColor: ObsidianUI.border)
    static let borderSubtle = Color(uiColor: ObsidianUI.borderSubtle)
    static let textPrimary = Color(uiColor: ObsidianUI.textPrimary)
    static let textSecondary = Color(uiColor: ObsidianUI.textSecondary)
    static let textMuted = Color(uiColor: ObsidianUI.textMuted)
    /// Couleur de la marque : noir en clair, blanc en sombre (boutons, onglet actif, liens).
    static let accent = Color(uiColor: ObsidianUI.accent)
    static let accentTint = Color(uiColor: ObsidianUI.accent).opacity(0.08)
    /// Texte posé sur `accent`.
    static let onAccent = Color(uiColor: ObsidianUI.onAccent)
    /// Hausse et succès ; `danger` pour la baisse et les erreurs.
    static let gain = Color(uiColor: ObsidianUI.gain)
    static let gainTint = Color(uiColor: ObsidianUI.gain).opacity(0.12)
    static let danger = Color(uiColor: ObsidianUI.danger)
    static let dangerTint = Color(uiColor: ObsidianUI.danger).opacity(0.12)
    static let sky = Color(uiColor: ObsidianUI.sky)
}

/// Clé du réglage « Apparence » (faux = clair, le défaut).
let themeDarkKey = "theme_dark"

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
func scannerTabImage(dark: Bool) -> UIImage {
    let size = CGSize(width: 32, height: 32)
    let background = dark ? UIColor.white : UIColor(hex: 0x0A0A0A)
    let foreground = dark ? UIColor.black : UIColor.white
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
            .font(.system(size: 11, weight: .semibold, design: .rounded))
            .monospacedDigit()
            .foregroundStyle(color)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(color.opacity(0.12))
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

/// Libellé de section en petites capitales.
struct SectionLabel: View {
    let text: String
    var body: some View {
        uiText(text)
            .textCase(.uppercase)
            .font(.system(size: 11, weight: .semibold))
            .tracking(1.2)
            .foregroundStyle(Obsidian.textMuted)
    }
}

/// Courbe de portefeuille lissée, sans aplat, terminée par un point ;
/// ligne pointillée à la valeur de départ de la période.
struct PortfolioSparkline: View {
    let points: [Double]
    var color: Color = Obsidian.accent
    var baseline: Color? = nil

    var body: some View {
        GeometryReader { geo in
            let pts = coordinates(in: geo.size)
            ZStack {
                if let baseline, let first = pts.first {
                    Path { p in
                        p.move(to: CGPoint(x: 0, y: first.y))
                        p.addLine(to: CGPoint(x: geo.size.width, y: first.y))
                    }
                    .stroke(baseline, style: StrokeStyle(lineWidth: 1, dash: [2, 4]))
                }
                smoothPath(pts).stroke(color, style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                if let last = pts.last {
                    Circle().fill(color.opacity(0.25)).frame(width: 14, height: 14).position(last)
                    Circle().fill(color).frame(width: 7, height: 7).position(last)
                }
            }
        }
    }

    private func coordinates(in size: CGSize) -> [CGPoint] {
        guard points.count > 1, let lo = points.min(), let hi = points.max() else { return [] }
        let range = max(hi - lo, 0.0001)
        let step = size.width / CGFloat(points.count - 1)
        return points.enumerated().map { i, v in
            CGPoint(x: CGFloat(i) * step,
                    y: size.height - CGFloat((v - lo) / range) * size.height * 0.84 - size.height * 0.08)
        }
    }

    private func smoothPath(_ pts: [CGPoint]) -> Path {
        var p = Path()
        guard let first = pts.first else { return p }
        p.move(to: first)
        for i in 1..<pts.count {
            let prev = pts[i - 1], cur = pts[i]
            let midX = (prev.x + cur.x) / 2
            p.addCurve(to: cur, control1: CGPoint(x: midX, y: prev.y), control2: CGPoint(x: midX, y: cur.y))
        }
        return p
    }
}

/// Bouton principal : pilule pleine à la couleur de la marque.
struct PrimaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(Obsidian.onAccent)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Obsidian.accent.opacity(configuration.isPressed ? 0.8 : 1))
            .clipShape(Capsule())
    }
}

/// Bouton secondaire à bordure fine.
struct GhostButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 14, weight: .medium))
            .foregroundStyle(Obsidian.textPrimary)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Obsidian.surface.opacity(configuration.isPressed ? 0.6 : 1))
            .overlay(Capsule().stroke(Obsidian.border, lineWidth: 1))
            .clipShape(Capsule())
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

