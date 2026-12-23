import Foundation

/// Les trois présentations de l'app, au choix en haut de « Plus ». Chacune a ses
/// couleurs (claires et sombres), sa police et ses écrans d'accueil, de collection et de carte.
/// Mêmes clés et mêmes couleurs que `AppStyle.kt` sur Android.
enum AppStyle: String, CaseIterable, Identifiable {
    /// Noir et blanc : la valeur et la courbe d'abord.
    case bourse
    /// Une carte en grand ; l'app prend ses couleurs.
    case vitrine
    /// Les pages et les cases vides d'un vrai classeur.
    case classeur

    var id: String { rawValue }

    /// Vitrine tant que rien n'est choisi.
    init(key: String?) { self = key.flatMap(AppStyle.init(rawValue:)) ?? .vitrine }

    var name: String {
        switch self {
        case .bourse: tr("Bourse")
        case .vitrine: tr("Vitrine")
        case .classeur: tr("Classeur")
        }
    }

    var pitch: String {
        switch self {
        case .bourse: tr("Sobre et précis. La valeur et la courbe d'abord.")
        case .vitrine: tr("Une carte en grand, qui donne ses couleurs à l'app. Tes classeurs sur l'étagère.")
        case .classeur: tr("Tes pages et tes cases vides, comme en vrai.")
        }
    }
}

/// Couleurs d'un style dans un mode, en 0xRRGGBB.
struct StyleColors: Equatable {
    /// Fond foncé : textes du système en clair. Vrai aussi pour la Vitrine en mode clair.
    var isDark: Bool
    var background: UInt32
    var surface: UInt32
    var surfaceElevated: UInt32
    var navBackground: UInt32
    var border: UInt32
    var borderSubtle: UInt32
    var textPrimary: UInt32
    var textSecondary: UInt32
    var textMuted: UInt32
    /// Couleur des boutons, de l'onglet actif et de la sélection.
    var accent: UInt32
    /// Opacité de l'accent posé en fond d'une sélection.
    var accentTint: Double
    /// Texte posé sur `accent`.
    var onAccent: UInt32
    /// Hausses et gains ; `danger` pour les baisses et les erreurs.
    var gain: UInt32
    var danger: UInt32
    var sky: UInt32
    /// Fond des pastilles colorées ; sans valeur, la couleur du texte à 12 %.
    var chip: UInt32?
}

/// Teinte tirée d'une carte pour le style Vitrine, en clair et en sombre (voir `cardTone` du moteur).
struct VitrineTone: Equatable, Codable {
    var lightGround: UInt32
    var lightGlow: UInt32
    var darkGround: UInt32
    var darkGlow: UInt32

    /// Avant la première carte.
    static let initial = VitrineTone(lightGround: 0x0F4F5C, lightGlow: 0x2B7F8D, darkGround: 0x062A32, darkGlow: 0x185563)

    func ground(dark: Bool) -> UInt32 { dark ? darkGround : lightGround }
    func glow(dark: Bool) -> UInt32 { dark ? darkGlow : lightGlow }
}

/// Mélange de deux couleurs : 0 donne `a`, 1 donne `b`.
func mixColors(_ a: UInt32, _ b: UInt32, _ amount: Double) -> UInt32 {
    var out: UInt32 = 0
    for shift in [16, 8, 0] as [UInt32] {
        let from = Double((a >> shift) & 0xFF)
        let to = Double((b >> shift) & 0xFF)
        out |= UInt32((from + (to - from) * amount).rounded()) << shift
    }
    return out
}

/// Palette Vitrine : du blanc sur la couleur de la carte, des surfaces plus foncées que le fond.
func vitrineColors(_ tone: VitrineTone, dark: Bool) -> StyleColors {
    let ground = tone.ground(dark: dark)
    func light(_ amount: Double) -> UInt32 { mixColors(ground, 0xFFFFFF, amount) }
    func deep(_ amount: Double) -> UInt32 { mixColors(ground, 0x000000, amount) }
    return StyleColors(
        isDark: true,
        background: ground, surface: deep(0.20), surfaceElevated: deep(0.36), navBackground: deep(0.20),
        border: light(0.30), borderSubtle: light(0.14),
        textPrimary: 0xFFFFFF, textSecondary: light(0.88), textMuted: light(0.80),
        accent: 0xFFFFFF, accentTint: 0.16, onAccent: ground,
        gain: 0xA6F5CF, danger: 0xFFD0CA, sky: 0xCBE8FF, chip: deep(0.30)
    )
}

extension StyleColors {
    // Contrastes (WCAG AA, 4,5:1 pour le petit texte) vérifiés sur le fond et les surfaces de chaque mode.
    static let bourseLight = StyleColors(
        isDark: false,
        background: 0xFFFFFF, surface: 0xF6F6F7, surfaceElevated: 0xEEEEF0, navBackground: 0xFFFFFF,
        border: 0xE4E4E7, borderSubtle: 0xEEEEF0,
        textPrimary: 0x0A0A0A, textSecondary: 0x52525B, textMuted: 0x63636B,
        accent: 0x0A0A0A, accentTint: 0.08, onAccent: 0xFFFFFF,
        gain: 0x067A46, danger: 0xC62828, sky: 0x0369A1
    )
    static let bourseDark = StyleColors(
        isDark: true,
        background: 0x000000, surface: 0x111113, surfaceElevated: 0x1C1C1E, navBackground: 0x000000,
        border: 0x2C2C2E, borderSubtle: 0x1C1C1E,
        textPrimary: 0xFFFFFF, textSecondary: 0xA1A1AA, textMuted: 0x8E8E93,
        accent: 0xFFFFFF, accentTint: 0.12, onAccent: 0x000000,
        gain: 0x34D399, danger: 0xF87171, sky: 0x38BDF8
    )
    static let classeurLight = StyleColors(
        isDark: false,
        background: 0xD9E3EA, surface: 0xFBFCFD, surfaceElevated: 0xE9EFF4, navBackground: 0xFBFCFD,
        border: 0xB4C3CF, borderSubtle: 0xCBD8E1,
        textPrimary: 0x1D2A44, textSecondary: 0x3A4964, textMuted: 0x4A5973,
        accent: 0x1D2A44, accentTint: 0.10, onAccent: 0xFFFFFF,
        gain: 0x0B6B3F, danger: 0xB3261E, sky: 0x1C5A8C
    )
    static let classeurDark = StyleColors(
        isDark: true,
        background: 0x141D29, surface: 0x212D3C, surfaceElevated: 0x2C3A4B, navBackground: 0x1A2533,
        border: 0x465769, borderSubtle: 0x324153,
        textPrimary: 0xEFF4F8, textSecondary: 0xC4D0DB, textMuted: 0xA9B8C6,
        accent: 0xEFF4F8, accentTint: 0.14, onAccent: 0x141D29,
        gain: 0x6BDBA3, danger: 0xFFA79F, sky: 0x8CC8F2
    )

    static func palette(_ style: AppStyle, dark: Bool, tone: VitrineTone) -> StyleColors {
        switch style {
        case .bourse: dark ? bourseDark : bourseLight
        case .vitrine: vitrineColors(tone, dark: dark)
        case .classeur: dark ? classeurDark : classeurLight
        }
    }
}

/// Intercalaires du classeur : une couleur par extension, avec un texte lisible dessus.
struct DividerColor: Hashable {
    let fill: UInt32
    let onFill: UInt32
    let pale: UInt32

    static let all: [DividerColor] = [
        DividerColor(fill: 0xC8401B, onFill: 0xFFFFFF, pale: 0xEAA48F),
        DividerColor(fill: 0xF2B705, onFill: 0x1D2A44, pale: 0xF9DC83),
        DividerColor(fill: 0x2670BD, onFill: 0xFFFFFF, pale: 0x9CC2E6),
        DividerColor(fill: 0x7A57BB, onFill: 0xFFFFFF, pale: 0xC4B2E4),
        DividerColor(fill: 0x23835A, onFill: 0xFFFFFF, pale: 0x9BD0B7),
        DividerColor(fill: 0xC03A76, onFill: 0xFFFFFF, pale: 0xEBA9C6),
        DividerColor(fill: 0x13767F, onFill: 0xFFFFFF, pale: 0x93CDD2),
        DividerColor(fill: 0x8A5A2B, onFill: 0xFFFFFF, pale: 0xD9BC9B),
    ]
}
