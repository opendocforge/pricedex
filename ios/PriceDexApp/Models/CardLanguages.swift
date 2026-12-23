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
