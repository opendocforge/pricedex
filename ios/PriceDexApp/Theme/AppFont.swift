import SwiftUI

/// Police de chaque style : Geist (Bourse), Sofia Sans (Vitrine), Gabarito (Classeur). Polices
/// libres (licence OFL, textes à côté des fichiers), réduites aux caractères latins.
enum AppFont {
    /// Chiffres géants de la Vitrine.
    static let display = "SofiaSansExtraCondensed-ExtraBold"

    /// Nom PostScript de la police d'un style, dans la graisse demandée.
    static func name(_ style: AppStyle, _ weight: Font.Weight) -> String {
        let family = switch style {
        case .bourse: "Geist"
        case .vitrine: "SofiaSans"
        case .classeur: "Gabarito"
        }
        let cut = switch weight {
        case .bold, .heavy, .black: "Bold"
        case .semibold: "SemiBold"
        case .medium: "Medium"
        default: "Regular"
        }
        return "\(family)-\(cut)"
    }

    /// Taille de chaque style de texte d'iOS au réglage par défaut.
    fileprivate static func size(_ style: Font.TextStyle) -> CGFloat {
        switch style {
        case .largeTitle: 34
        case .title: 28
        case .title2: 22
        case .title3: 20
        case .headline, .body: 17
        case .callout: 16
        case .subheadline: 15
        case .footnote: 13
        case .caption: 12
        case .caption2: 11
        default: 17
        }
    }
}

extension Font {
    /// Police du style choisi, à la taille d'un style de texte d'iOS : elle suit la taille de texte
    /// réglée sur l'iPhone.
    static func app(_ style: TextStyle, _ weight: Weight? = nil) -> Font {
        let cut = weight ?? (style == .headline ? .semibold : .regular)
        return .custom(AppFont.name(Appearance.shared.style, cut), size: AppFont.size(style), relativeTo: style)
    }

    /// Même police, à une taille fixe (chiffres et étiquettes ajustés à leur cadre).
    static func app(size: CGFloat, _ weight: Weight = .regular) -> Font {
        .custom(AppFont.name(Appearance.shared.style, weight), fixedSize: size)
    }

    /// Chiffres d'affiche de la Vitrine.
    static func display(size: CGFloat) -> Font { .custom(AppFont.display, fixedSize: size) }
}
