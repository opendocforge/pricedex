import Observation
import SwiftUI
import UIKit

/// Clés du réglage « Apparence » (mêmes noms que sur Android) : luminosité, faux = clair, le
/// défaut ; style ; dernière couleur de la Vitrine.
let themeDarkKey = "theme_dark"
let appStyleKey = "app_style"
private let vitrineToneKey = "vitrine_tone"

/// Style, luminosité et couleur du moment. Lire `Obsidian.…` dans le corps d'une vue l'abonne à
/// `colors` : changer de réglage redessine toute l'app.
@Observable
final class Appearance {
    static let shared = Appearance()

    private(set) var style: AppStyle
    /// Le choix « Clair » ou « Sombre » de la personne.
    private(set) var darkMode: Bool
    /// Couleurs affichées ; ne change que si l'une d'elles change vraiment.
    private(set) var colors: StyleColors
    /// Vitrine : la carte en vue sur l'accueil, puis celle de la fiche ouverte par-dessus.
    private(set) var tone: VitrineTone

    @ObservationIgnored private var homeTone: VitrineTone
    @ObservationIgnored private var openCardTone: VitrineTone?
    @ObservationIgnored private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        let style = AppStyle(key: defaults.string(forKey: appStyleKey))
        let dark = defaults.bool(forKey: themeDarkKey)
        let tone = defaults.data(forKey: vitrineToneKey).flatMap { try? JSONDecoder().decode(VitrineTone.self, from: $0) } ?? .initial
        self.style = style
        self.darkMode = dark
        self.homeTone = tone
        self.tone = tone
        self.colors = StyleColors.palette(style, dark: dark, tone: tone)
    }

    var colorScheme: ColorScheme { colors.isDark ? .dark : .light }

    func setStyle(_ next: AppStyle) {
        defaults.set(next.rawValue, forKey: appStyleKey)
        style = next
        update()
    }

    func setDark(_ dark: Bool) {
        defaults.set(dark, forKey: themeDarkKey)
        darkMode = dark
        update()
    }

    /// La carte en vue sur l'accueil Vitrine ; mémorisée pour rouvrir l'app dans la même couleur.
    func showHomeTone(_ next: VitrineTone) {
        guard next != homeTone else { return }
        homeTone = next
        defaults.set(try? JSONEncoder().encode(next), forKey: vitrineToneKey)
        update()
    }

    /// Fiche ouverte : l'app prend sa couleur, puis revient à celle de l'accueil avec `nil`.
    func showOpenCardTone(_ next: VitrineTone?) {
        openCardTone = next
        update()
    }

    private func update() {
        let current = openCardTone ?? homeTone
        if current != tone { tone = current }
        let next = StyleColors.palette(style, dark: darkMode, tone: current)
        if next != colors { colors = next }
    }
}

/// Barres du système (onglets, titres) aux couleurs et dans la police du style.
@MainActor
enum BarAppearance {
    /// Avant le premier affichage : réglages par défaut des barres à venir.
    static func install() {
        let (tab, nav, top) = make()
        UITabBar.appearance().standardAppearance = tab
        UITabBar.appearance().scrollEdgeAppearance = tab
        UINavigationBar.appearance().standardAppearance = nav
        UINavigationBar.appearance().scrollEdgeAppearance = top
        UINavigationBar.appearance().compactAppearance = nav
    }

    /// Après un changement de style ou de couleur : les barres déjà à l'écran ne relisent pas
    /// les réglages par défaut, il faut les mettre à jour une à une.
    static func refresh() {
        install()
        let bars = make()
        for scene in UIApplication.shared.connectedScenes {
            for window in (scene as? UIWindowScene)?.windows ?? [] { apply(bars, to: window) }
        }
    }

    /// `top` : la barre des titres quand la page est en haut, avec son grand titre.
    private typealias Bars = (tab: UITabBarAppearance, nav: UINavigationBarAppearance, top: UINavigationBarAppearance)

    private static func apply(_ bars: Bars, to view: UIView) {
        if let bar = view as? UITabBar {
            bar.standardAppearance = bars.tab
            bar.scrollEdgeAppearance = bars.tab
        } else if let bar = view as? UINavigationBar {
            bar.standardAppearance = bars.nav
            bar.scrollEdgeAppearance = bars.top
            bar.compactAppearance = bars.nav
        } else {
            view.subviews.forEach { apply(bars, to: $0) }
        }
    }

    private static func make() -> Bars {
        let c = Appearance.shared.colors
        let style = Appearance.shared.style
        func font(_ size: CGFloat, _ weight: Font.Weight) -> UIFont {
            UIFont(name: AppFont.name(style, weight), size: size) ?? .systemFont(ofSize: size, weight: .semibold)
        }
        let tab = UITabBarAppearance()
        tab.configureWithOpaqueBackground()
        tab.backgroundColor = UIColor(hex: c.navBackground)
        tab.shadowColor = UIColor(hex: c.border)
        for item in [tab.stackedLayoutAppearance, tab.inlineLayoutAppearance, tab.compactInlineLayoutAppearance] {
            item.normal.iconColor = UIColor(hex: c.textMuted)
            item.normal.titleTextAttributes = [.foregroundColor: UIColor(hex: c.textMuted), .font: font(10, .medium)]
            item.selected.iconColor = UIColor(hex: c.accent)
            item.selected.titleTextAttributes = [.foregroundColor: UIColor(hex: c.accent), .font: font(10, .semibold)]
        }
        let nav = UINavigationBarAppearance()
        nav.configureWithOpaqueBackground()
        nav.backgroundColor = UIColor(hex: c.background)
        nav.shadowColor = .clear
        nav.titleTextAttributes = [.foregroundColor: UIColor(hex: c.textPrimary), .font: font(17, .semibold)]
        nav.largeTitleTextAttributes = [.foregroundColor: UIColor(hex: c.textPrimary), .font: font(32, .bold)]
        // Depuis iOS 26, un fond coloré passe devant le grand titre et le cache : en haut de page, la barre est
        // transparente, sur le fond de l'écran qui a la même couleur.
        let top = UINavigationBarAppearance()
        top.configureWithTransparentBackground()
        top.titleTextAttributes = nav.titleTextAttributes
        top.largeTitleTextAttributes = nav.largeTitleTextAttributes
        return (tab, nav, top)
    }
}
