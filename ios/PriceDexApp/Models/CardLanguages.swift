import Foundation

// Les langues d'une carte : lesquelles proposer, leur drapeau, leur image.

/// Langues proposées pour une carte occidentale ou un scellé, dans l'ordre des choix.
let cardLanguages = ["FR", "EN", "DE", "IT", "ES", "PT", "JP"]

/// Extensions d'une seule langue, reconnues au début de leur identifiant.
private let singleLanguages = [("pkmn-jp-", "JP"), ("pkmn-kr-", "KR"), ("pkmn-tw-", "TW"), ("pkmn-cn-", "ZH")]

/// Langue d'une carte, d'une extension ou d'un scellé d'Asie ; `nil` ailleurs, où une fiche vaut pour plusieurs langues.
func singleLanguage(_ id: String) -> String? {
    singleLanguages.first { id.hasPrefix($0.0) }?.1
}

/// Langues à proposer pour un exemplaire de `id`, avec celle déjà choisie.
func copyLanguages(_ id: String, chosen: String) -> [String] {
    let codes = singleLanguage(id).map { [$0] } ?? cardLanguages
    return codes.contains(chosen) ? codes : codes + [chosen]
}

/// Rang d'une extension dans les listes : occidentales, japonaises, puis coréennes et chinoises.
func languageRank(_ setId: String) -> Int {
    singleLanguages.firstIndex { setId.hasPrefix($0.0) }.map { $0 + 1 } ?? 0
}

/// Parmi les autres versions d'une carte, une par langue d'Asie. Une carte occidentale garde « JP » dans ses
/// propres choix : seules les cartes d'une seule langue passent d'une fiche à l'autre pour le japonais.
func asianTwins(_ id: String, versions: [FfiCard]) -> [FfiCard] {
    oneByLanguage(versions.filter { version in
        guard let language = singleLanguage(version.id) else { return false }
        return language != "JP" || singleLanguage(id) != nil
    })
}

/// La première version de chaque langue.
func oneByLanguage(_ versions: [FfiCard]) -> [FfiCard] {
    var seen: Set<String> = []
    return versions.filter { seen.insert(singleLanguage($0.id) ?? "").inserted }
}

/// Filtres du catalogue, code et libellé. Les langues ajoutées à la demande n'ont le leur qu'une fois là.
func catalogFilters(_ sets: [FfiCardSet]) -> [(code: String?, label: String)] {
    let added = Set(sets.compactMap { singleLanguage($0.id) })
    let asia = [("KR", "pokemon_kr", "Pokémon KR"), ("TW", "pokemon_tw", "Pokémon TW"), ("ZH", "pokemon_cn", "Pokémon CN")]
    return [(nil, "Tous"), ("pokemon", "Pokémon"), ("pokemon_jp", "Pokémon JP")]
        + asia.filter { added.contains($0.0) }.map { ($0.1, $0.2) }
        + [("one_piece", "One Piece"), ("lorcana", "Lorcana")]
}

/// Drapeau d'une langue de carte ou de produit.
func languageFlag(_ code: String) -> String {
    switch code.uppercased() {
    case "FR": "🇫🇷"
    case "EN": "🇬🇧"
    case "DE": "🇩🇪"
    case "IT": "🇮🇹"
    case "ES": "🇪🇸"
    case "PT": "🇧🇷"
    case "JP", "JA": "🇯🇵"
    case "KR": "🇰🇷"
    case "TW": "🇹🇼"
    case "ZH": "🇨🇳"
    default: code.uppercased()
    }
}

/// Drapeau de la langue d'impression dont la cote est affichée.
func priceFlag(_ cardId: String) -> String { languageFlag(singleLanguage(cardId) ?? "FR") }

/// Nom d'une langue dans celle de l'app : « portugais (Brésil) ».
func languageName(_ code: String, in locale: Locale) -> String {
    let tag = switch code.uppercased() {
    case "PT": "pt_BR"
    case "JP": "ja"
    case "KR": "ko"
    case "TW": "zh-Hant"
    case "ZH": "zh-Hans"
    default: code.lowercased()
    }
    return locale.localizedString(forIdentifier: tag) ?? code
}

/// Adresses à essayer pour l'image d'une carte : la langue demandée, puis l'anglais et le français.
func cardImageCandidates(_ address: String?) -> [URL] {
    guard let address, let url = URL(string: address) else { return [] }
    // Seules les cartes occidentales existent dans plusieurs langues sous la même adresse.
    guard let language = address.range(of: "(?<=^https://assets\\.tcgdex\\.net/)[a-z]{2}(?=/)", options: .regularExpression),
          address[language] != "ja" else { return [url] }
    let others = ["en", "fr"].filter { $0 != address[language] }.compactMap { URL(string: address.replacingCharacters(in: language, with: $0)) }
    return [url] + others
}
