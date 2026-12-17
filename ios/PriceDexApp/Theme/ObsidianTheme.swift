import SwiftUI

/// Palette « Obsidienne & Or Champagne » (style Finary / Linear / Trade Republic).
/// Miroir exact de `ObsidianPalette` côté Android.
enum Obsidian {
    static let background = Color(hex: 0x09090B)
    static let surface = Color(hex: 0x111115)
    static let surfaceElevated = Color(hex: 0x18181E)
    static let navBackground = Color(hex: 0x0D0D11)
    static let border = Color(hex: 0x23232C)
    static let borderSubtle = Color(hex: 0x1A1A21)
    static let textPrimary = Color(hex: 0xFAFAFA)
    static let textSecondary = Color(hex: 0xA1A1AA)
    static let textMuted = Color(hex: 0x85858F) // contraste ≥ 4,5:1 sur fond et cartes
    static let emerald = Color(hex: 0x10B981)
    static let emeraldBright = Color(hex: 0x34D399)
    static let emeraldTint = Color(hex: 0x10B981).opacity(0.12)
    static let gold = Color(hex: 0xD4AF6A) // or champagne
    static let goldTint = Color(hex: 0xD4AF6A).opacity(0.12)
    static let danger = Color(hex: 0xF43F5E)
    static let dangerTint = Color(hex: 0xF43F5E).opacity(0.12)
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
    var color: Color = Obsidian.emerald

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

/// Libellé de section en petites capitales.
struct SectionLabel: View {
    let text: String
    var body: some View {
        Text(text.uppercased())
            .font(.system(size: 11, weight: .semibold))
            .tracking(1.2)
            .foregroundStyle(Obsidian.textMuted)
    }
}

/// Courbe de portefeuille lissée avec dégradé émeraude.
struct PortfolioSparkline: View {
    let points: [Double]
    var color: Color = Obsidian.emerald

    var body: some View {
        GeometryReader { geo in
            let path = smoothPath(in: geo.size)
            ZStack {
                path.closedArea(in: geo.size)
                    .fill(LinearGradient(
                        colors: [color.opacity(0.28), color.opacity(0.0)],
                        startPoint: .top, endPoint: .bottom))
                path.stroke(color, style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
            }
        }
    }

    private func smoothPath(in size: CGSize) -> Path {
        guard points.count > 1, let lo = points.min(), let hi = points.max() else { return Path() }
        let range = max(hi - lo, 0.0001)
        let step = size.width / CGFloat(points.count - 1)
        let pts = points.enumerated().map { i, v in
            CGPoint(x: CGFloat(i) * step,
                    y: size.height - CGFloat((v - lo) / range) * size.height * 0.9 - size.height * 0.05)
        }
        var p = Path()
        p.move(to: pts[0])
        for i in 1..<pts.count {
            let prev = pts[i - 1], cur = pts[i]
            let midX = (prev.x + cur.x) / 2
            p.addCurve(to: cur, control1: CGPoint(x: midX, y: prev.y), control2: CGPoint(x: midX, y: cur.y))
        }
        return p
    }
}

private extension Path {
    func closedArea(in size: CGSize) -> Path {
        var p = self
        p.addLine(to: CGPoint(x: size.width, y: size.height))
        p.addLine(to: CGPoint(x: 0, y: size.height))
        p.closeSubpath()
        return p
    }
}

/// Bouton principal or champagne.
struct GoldButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(Obsidian.background)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Obsidian.gold.opacity(configuration.isPressed ? 0.8 : 1))
            .clipShape(RoundedRectangle(cornerRadius: 10))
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
            .background(Obsidian.surfaceElevated.opacity(configuration.isPressed ? 0.6 : 1))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
            .clipShape(RoundedRectangle(cornerRadius: 10))
    }
}

func formatEuro(_ cents: Int64) -> String {
    formatMoney(cents, currency: "EUR", hidden: false)
}

func formatMoney(_ minorUnits: Int64, currency: String, hidden: Bool = false) -> String {
    if hidden { return "••••••" }
    if currency == "JPY" {
        return "\(minorUnits) ¥"
    }
    let f = NumberFormatter()
    f.numberStyle = .currency
    f.currencyCode = currency
    f.locale = Locale(identifier: "fr_FR")
    return f.string(from: NSNumber(value: Double(minorUnits) / 100.0)) ?? "\(minorUnits / 100) \(currency)"
}

