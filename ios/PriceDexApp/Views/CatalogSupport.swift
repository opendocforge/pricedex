import SwiftUI

// MARK: - Préférences (mêmes clés que `pricedex_prefs` sur Android)

enum PrefKeys {
    static let onboardingDone = "onboarding_done"
    static let cardLanguage = "card_language"
    static let cardGoals = "card_goals"
    static let firstScanDone = "first_step_scan"
    static let firstStepsHidden = "first_steps_hidden"
    static let gridCols = "grid_cols"
    static let gridList = "grid_list"
    /// Extension épinglée à l'accueil (sur Android, c'est un classeur personnalisé).
    static let pinnedSet = "pinned_set_id"
}

/// Ce que l'utilisateur fait de ses cartes (plusieurs choix possibles) : l'accueil s'y adapte.
enum CardGoal: String, CaseIterable, Identifiable {
    case collect = "COLLECT", play = "PLAY", invest = "INVEST", sell = "SELL"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .collect: tr("Collectionner")
        case .play: tr("Jouer")
        case .invest: tr("Investir")
        case .sell: tr("Vendre")
        }
    }

    var hint: String {
        switch self {
        case .collect: tr("Compléter mes séries et toutes les espèces")
        case .play: tr("Gérer mes doublons et mes échanges")
        case .invest: tr("Suivre la valeur et les cotes")
        case .sell: tr("Être alerté au bon prix")
        }
    }

    var symbol: String {
        switch self {
        case .collect: "books.vertical"
        case .play: "gamecontroller"
        case .invest: "chart.line.uptrend.xyaxis"
        case .sell: "tag"
        }
    }
}

func loadCardGoals() -> Set<CardGoal> {
    let raw = UserDefaults.standard.string(forKey: PrefKeys.cardGoals) ?? ""
    return Set(raw.split(separator: ",").compactMap { CardGoal(rawValue: String($0)) })
}

func saveCardGoals(_ goals: Set<CardGoal>) {
    let raw = CardGoal.allCases.filter { goals.contains($0) }.map(\.rawValue).joined(separator: ",")
    UserDefaults.standard.set(raw, forKey: PrefKeys.cardGoals)
}

/// Langue proposée à l'ajout d'une carte : JP pour une extension japonaise, sinon celle
/// choisie à la prise en main (FR par défaut).
func defaultAddLanguage(forCardId cardId: String) -> String {
    if cardId.hasPrefix("pkmn-jp-") { return "JP" }
    return UserDefaults.standard.string(forKey: PrefKeys.cardLanguage) ?? "FR"
}

/// Exécute un calcul lourd (analyse d'image, regroupement) hors du fil principal.
/// `@Sendable` : la fonction n'hérite pas de l'acteur principal de l'appelant.
func runInBackground<T>(_ work: @escaping @Sendable () -> T) async -> T {
    await withCheckedContinuation { continuation in
        DispatchQueue.global(qos: .userInitiated).async {
            continuation.resume(returning: work())
        }
    }
}

// MARK: - Rareté

/// Rang de rareté, d'après les libellés FR/EN/JP du catalogue (même règle que sur Android).
enum RarityTier { case unknown, common, rare, ultra, top }

func rarityTier(_ rarity: String?) -> RarityTier {
    let r = (rarity ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    if r.isEmpty || ["inconnue", "japonaise", "none", "unconfirmed"].contains(r) { return .unknown }
    let top = ["spéciale", "special art", "hyper", "magnifique", "secret", "mega ultra", "gold"]
    let ultra = [
        "ultra", "double rare", "triple", "illustration rare", "art rare", "super rare", "shiny", "chromatique",
        "radiant", "radieux", "ace", "amazing", "prism", "high-tech", "legend", "lv.x", "vmax", "vstar",
        "holo rare v", "break", "shining", "kagayaku", "classic collection", "collection classique",
    ]
    if top.contains(where: { r.contains($0) }) { return .top }
    if ultra.contains(where: { r.contains($0) }) { return .ultra }
    if r.contains("rare") || r.contains("holo") || r.contains("promo") { return .rare }
    return .common
}

/// Dégradé doré du cadre des cartes les plus rares.
let goldGradientColors = [Color(hex: 0xF6E27A), Color(hex: 0xC9A227), Color(hex: 0x9C7A12), Color(hex: 0xF2D46B)]

struct RarityBadge: View {
    let label: String
    let tier: RarityTier
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let gold = scheme == .dark ? Color(hex: 0xE6C25A) : Color(hex: 0x8A6A00)
        let style: (fg: Color, bg: Color, edge: Color) = {
            switch tier {
            case .top: return (gold, Color(hex: 0xC9A227).opacity(0.15), Color(hex: 0xC9A227))
            case .ultra: return (Obsidian.accent, Obsidian.accentTint, Obsidian.accent.opacity(0.4))
            case .rare: return (Obsidian.textSecondary, Obsidian.surfaceElevated, Obsidian.border)
            case .common, .unknown: return (Obsidian.textMuted, Obsidian.surfaceElevated, Obsidian.borderSubtle)
            }
        }()
        HStack(spacing: 5) {
            if tier == .top {
                Image(systemName: "sparkles").font(.system(size: 11, weight: .semibold))
            }
            uiText(label).font(.system(size: 11, weight: .semibold)).lineLimit(1)
        }
        .foregroundStyle(style.fg)
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
        .background(style.bg)
        .overlay(Capsule().stroke(style.edge, lineWidth: 1))
        .clipShape(Capsule())
    }
}

// MARK: - Formats

private let isoDayParser: DateFormatter = {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.dateFormat = "yyyy-MM-dd"
    return f
}()

private let monthYearFormatter: DateFormatter = {
    let f = DateFormatter()
    f.locale = AppLanguage.locale
    f.dateFormat = "MMM yyyy"
    return f
}()

/// « 2023-09-22 » → « sept. 2023 ».
func formatReleaseMonth(_ isoDate: String?) -> String? {
    guard let iso = isoDate, iso.count >= 10, let date = isoDayParser.date(from: String(iso.prefix(10))) else { return nil }
    return monthYearFormatter.string(from: date)
}

/// Drapeau de la langue d'impression dont la cote est affichée.
func priceFlag(_ cardId: String) -> String { cardId.hasPrefix("pkmn-jp-") ? "🇯🇵" : "🇫🇷" }

/// Drapeau d'une langue de produit (FR, EN, JP).
func languageFlag(_ code: String) -> String {
    switch code.uppercased() {
    case "JP", "JA": "🇯🇵"
    case "EN": "🇬🇧"
    case "FR": "🇫🇷"
    default: code.uppercased()
    }
}

/// Nombre avec séparateur de milliers (« 57 742 »), dans la langue de l'app.
func formatCount<N: BinaryInteger>(_ value: N) -> String {
    Int(value).formatted(.number.locale(AppLanguage.locale))
}

/// Prix court pour les grilles : « 4,50 € », « 12,5 € », « 199 € », « 1 235 € ».
func formatCompactEuro(_ cents: Int64) -> String {
    if cents <= 0 { return "—" }
    let euros = Double(cents) / 100.0
    let digits = cents < 1_000 ? 2 : (cents < 10_000 ? 1 : 0)
    return euros.formatted(.number.precision(.fractionLength(digits)).locale(AppLanguage.locale)) + " €"
}

func cardsCountLabel(_ n: Int) -> String { n > 1 ? tr("\(n) cartes") : tr("\(n) carte") }

// MARK: - Alertes

/// Pas du sélecteur d'alerte, adapté au niveau de prix.
func alertStepCents(_ cents: Int64) -> Int64 {
    switch cents {
    case ..<1_000: 50
    case ..<5_000: 100
    case ..<20_000: 500
    case ..<100_000: 1_000
    default: 5_000
    }
}

/// Seuil proposé : environ 10 % sous la cote, arrondi au pas.
func suggestedAlertThreshold(_ priceCents: Int64) -> Int64 {
    let step = alertStepCents(priceCents)
    return max((priceCents * 9 / 10) / step * step, step)
}

// MARK: - Briques d'interface

/// Section à en-tête cliquable qui se replie.
struct CollapsibleSection<Content: View>: View {
    let title: String
    @State private var expanded: Bool
    private let content: () -> Content

    init(_ title: String, initiallyExpanded: Bool, @ViewBuilder content: @escaping () -> Content) {
        self.title = title
        self._expanded = State(initialValue: initiallyExpanded)
        self.content = content
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button {
                withAnimation(.easeInOut(duration: 0.18)) { expanded.toggle() }
            } label: {
                HStack {
                    SectionLabel(text: title)
                    Spacer()
                    Image(systemName: expanded ? "chevron.up" : "chevron.down")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(Obsidian.textMuted)
                }
                .padding(.vertical, 4)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint(expanded ? "Masquer" : "Afficher")
            if expanded { content() }
        }
    }
}

/// Puce de filtre (jeu, catégorie, époque).
struct FilterChip: View {
    let label: String
    let active: Bool
    var filled: Bool = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            uiText(label)
                .font(.caption.weight(active ? .semibold : .regular))
                .lineLimit(1)
                .foregroundStyle(active ? (filled ? Obsidian.onAccent : Obsidian.accent) : Obsidian.textSecondary)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(active ? (filled ? Obsidian.accent : Obsidian.accentTint) : Obsidian.surface)
                .overlay(Capsule().stroke(active ? Obsidian.accent : Obsidian.border, lineWidth: 1))
                .clipShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

/// Logo de l'extension (version française puis anglaise), sinon une pastille neutre.
struct SetLogoView: View {
    let set: FfiCardSet
    @State private var url: String?

    init(set: FfiCardSet) {
        self.set = set
        self._url = State(initialValue: set.logoUrl)
    }

    var body: some View {
        ZStack {
            if let s = url, let u = URL(string: s) {
                AsyncImage(url: u) { phase in
                    switch phase {
                    case .success(let image):
                        image.resizable().scaledToFit()
                    case .failure:
                        placeholder.onAppear {
                            url = s.contains("/fr/") ? s.replacingOccurrences(of: "/fr/", with: "/en/") : nil
                        }
                    default:
                        Color.clear
                    }
                }
            } else {
                placeholder
            }
        }
        .frame(width: 64, height: 34)
        .accessibilityHidden(true)
    }

    /// Sans logo : pastille neutre (le code de l'extension est déjà écrit à côté).
    private var placeholder: some View {
        RoundedRectangle(cornerRadius: 9)
            .fill(Obsidian.surfaceElevated)
            .overlay(RoundedRectangle(cornerRadius: 9).stroke(Obsidian.borderSubtle, lineWidth: 1))
            .overlay(
                Image(systemName: "rectangle.stack")
                    .font(.system(size: 15))
                    .foregroundStyle(Obsidian.textMuted)
            )
    }
}

/// Vignette de carte au format 63×88 qui remplit la largeur disponible.
struct CardArtwork: View {
    let url: String?
    var name: String = ""
    var dimmed: Bool = false
    var cornerRadius: CGFloat = 6

    var body: some View {
        Obsidian.surfaceElevated
            .aspectRatio(63.0 / 88.0, contentMode: .fit)
            .overlay {
                if let s = url, let u = URL(string: s) {
                    AsyncImage(url: u) { phase in
                        if case .success(let img) = phase {
                            img.resizable().scaledToFill()
                        } else {
                            Text(name)
                                .font(.caption2)
                                .foregroundStyle(Obsidian.textMuted)
                                .multilineTextAlignment(.center)
                                .padding(4)
                        }
                    }
                } else {
                    Text(name)
                        .font(.caption2)
                        .foregroundStyle(Obsidian.textMuted)
                        .multilineTextAlignment(.center)
                        .padding(4)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
            .opacity(dimmed ? 0.42 : 1)
    }
}

// MARK: - Scellés

func sealedCategoryLabel(_ code: String) -> String {
    switch code {
    case "booster_box": tr("Display Boosters")
    case "elite_trainer_box": tr("Coffret Dresseur d'Élite (ETB)")
    case "booster_bundle": tr("Bundle 6 Boosters")
    case "collection_box": tr("Coffret Collection")
    case "tin": tr("Pokébox / Tin")
    case "blister": "Booster / Blister / Deck"
    case "case": tr("Case scellée")
    default: tr("Produit scellé")
    }
}

func sealedGameCode(_ sealedId: String) -> String {
    if sealedId.hasPrefix("pkmn-jp-sealed-") { return "pokemon_jp" }
    if sealedId.hasPrefix("op-sealed-") || sealedId.hasPrefix("sealed-op") { return "one_piece" }
    if sealedId.hasPrefix("lorcana-sealed-") || sealedId.hasPrefix("sealed-lorcana") { return "lorcana" }
    return "pokemon"
}

struct SealedGroup: Identifiable {
    let id: String
    let title: String
    let subtitle: String?
    let products: [FfiSealedProduct]
}

private func normalizeForMatch(_ text: String) -> String {
    var out = ""
    var pendingSpace = false
    for ch in text.lowercased() {
        if ch.isLetter || ch.isNumber || ch == "&" {
            if pendingSpace && !out.isEmpty { out.append(" ") }
            pendingSpace = false
            out.append(ch)
        } else {
            pendingSpace = true
        }
    }
    return " \(out) "
}

/// Range les produits scellés sous l'extension dont le nom (FR ou EN) apparaît dans leur nom,
/// de la plus récente à la plus ancienne ; le reste va dans « Autres produits ».
func groupSealedBySet(_ products: [FfiSealedProduct], sets: [FfiCardSet], otherLabel: String) -> [SealedGroup] {
    // Noms d'extension découpés en mots et indexés par leur premier mot : on ne compare un nom
    // qu'aux endroits du nom du produit où ce mot apparaît (4 000 produits × 1 300 noms sinon).
    struct SetName {
        let words: [Substring]
        let length: Int
        let set: FfiCardSet
    }
    var names: [SetName] = []
    for set in sets {
        for raw in Set([set.name, set.nameEn]) where raw.count >= 4 || (raw.count >= 3 && raw.contains(where: \.isNumber)) {
            let normalized = normalizeForMatch(raw)
            let words = normalized.split(separator: " ")
            if !words.isEmpty {
                names.append(SetName(words: words, length: normalized.count, set: set))
            }
        }
    }
    // Le nom le plus long l'emporte (« Écarlate et Violet 151 » avant « Écarlate et Violet »).
    names.sort { $0.length > $1.length }
    var byFirstWord: [Substring: [Int]] = [:]
    for (index, name) in names.enumerated() {
        byFirstWord[name.words[0], default: []].append(index)
    }

    func bestMatch(_ text: String) -> Int? {
        let words = normalizeForMatch(text).split(separator: " ")
        var best: Int?
        for start in words.indices {
            for index in byFirstWord[words[start]] ?? [] {
                if let current = best, current <= index { break }
                let candidate = names[index].words
                guard start + candidate.count <= words.count else { continue }
                if words[start..<(start + candidate.count)].elementsEqual(candidate) {
                    best = index
                    break
                }
            }
        }
        return best
    }

    var bySet: [String: [FfiSealedProduct]] = [:]
    var order: [String] = []
    var others: [FfiSealedProduct] = []
    let setById = Dictionary(sets.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
    for product in products {
        let matches = [bestMatch(product.name), bestMatch(product.nameEn)].compactMap { $0 }
        if let index = matches.min() {
            let match = names[index].set
            if bySet[match.id] == nil { order.append(match.id) }
            bySet[match.id, default: []].append(product)
        } else {
            others.append(product)
        }
    }
    var groups = order
        .sorted { (setById[$0]?.releaseDate ?? "") > (setById[$1]?.releaseDate ?? "") }
        .compactMap { id -> SealedGroup? in
            guard let set = setById[id], let list = bySet[id] else { return nil }
            return SealedGroup(id: id, title: set.name, subtitle: formatReleaseMonth(set.releaseDate), products: list)
        }
    if !others.isEmpty {
        groups.append(SealedGroup(id: "other", title: otherLabel, subtitle: nil, products: others))
    }
    return groups
}
