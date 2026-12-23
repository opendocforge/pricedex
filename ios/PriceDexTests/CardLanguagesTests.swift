import XCTest
@testable import PriceDex

/// Langues proposées pour une carte, drapeaux et images de secours.
final class CardLanguagesTests: XCTestCase {
    func testAnAsianCardHasOnlyItsOwnLanguage() {
        XCTAssertEqual(singleLanguage("pkmn-jp-SV2a-6"), "JP")
        XCTAssertEqual(singleLanguage("pkmn-kr-SV7"), "KR")
        XCTAssertEqual(singleLanguage("pkmn-tw-SV2aF-1"), "TW")
        XCTAssertEqual(singleLanguage("pkmn-cn-6595-812345"), "ZH")
        XCTAssertNil(singleLanguage("pkmn-sv03.5-199"))
        XCTAssertNil(singleLanguage("op-OP01"))
        XCTAssertEqual(copyLanguages("pkmn-jp-SV2a-6", chosen: "JP"), ["JP"])
        XCTAssertEqual(copyLanguages("pkmn-sv03.5-199", chosen: "PT"), cardLanguages)
    }

    func testALanguageAlreadyRecordedStaysAvailable() {
        XCTAssertEqual(copyLanguages("pkmn-jp-SV2a-6", chosen: "KR"), ["JP", "KR"])
        XCTAssertEqual(copyLanguages("pkmn-sv03.5-199", chosen: "KR"), cardLanguages + ["KR"])
    }

    func testAsianTwinsAreOfferedOncePerLanguage() {
        func card(_ id: String) -> FfiCard {
            FfiCard(
                id: id, game: "pokemon", setId: id, number: "6", name: "Dracaufeu", nameEn: "Charizard", nameJp: nil,
                rarity: "Rare", illustrator: nil, pokedexNumber: 6, imageUrl: nil, marketPriceEurCents: nil, sales30d: 0
            )
        }
        let versions = ["pkmn-jp-SV2a-201", "pkmn-jp-SV2a-6", "pkmn-kr-SV2a-201", "pkmn-tw-SV2a-201"].map(card)
        XCTAssertEqual(asianTwins("pkmn-sv03.5-199", versions: versions).map(\.id), ["pkmn-kr-SV2a-201", "pkmn-tw-SV2a-201"])
        XCTAssertEqual(asianTwins("pkmn-cn-6595-1", versions: versions).map(\.id), ["pkmn-jp-SV2a-201", "pkmn-kr-SV2a-201", "pkmn-tw-SV2a-201"])
        XCTAssertEqual(oneByLanguage(versions).map(\.id), ["pkmn-jp-SV2a-201", "pkmn-kr-SV2a-201", "pkmn-tw-SV2a-201"])
    }

    func testALanguageFilterAppearsOnceItsCardsAreAdded() {
        func codes(_ ids: String...) -> [String?] {
            catalogFilters(ids.map {
                FfiCardSet(id: $0, game: "pokemon", code: $0, name: $0, nameEn: $0, series: "", totalCards: 1, releaseDate: nil, logoUrl: nil)
            }).map(\.code)
        }
        XCTAssertEqual(codes("pkmn-sv01"), [nil, "pokemon", "pokemon_jp", "one_piece", "lorcana"])
        XCTAssertEqual(codes("pkmn-kr-SV1S", "pkmn-cn-6001"), [nil, "pokemon", "pokemon_jp", "pokemon_kr", "pokemon_cn", "one_piece", "lorcana"])
        XCTAssertEqual(["pkmn-cn-6001", "pkmn-kr-SV1S", "pkmn-sv01", "pkmn-jp-SV2a"].sorted { languageRank($0) < languageRank($1) },
                       ["pkmn-sv01", "pkmn-jp-SV2a", "pkmn-kr-SV1S", "pkmn-cn-6001"])
    }

    func testEveryLanguageHasAFlagAndAName() {
        let french = Locale(identifier: "fr_FR")
        for code in cardLanguages + ["KR", "TW", "ZH"] {
            XCTAssertNotEqual(languageFlag(code), code)
            XCTAssertNotEqual(languageName(code, in: french), code)
        }
        XCTAssertEqual(languageName("DE", in: french), "allemand")
        XCTAssertEqual(priceFlag("pkmn-sv03.5-199"), "🇫🇷")
        XCTAssertEqual(priceFlag("pkmn-jp-SV2a-6"), "🇯🇵")
    }

    func testAPictureMissingInOneLanguageIsLookedForInEnglishThenFrench() {
        func addresses(_ url: String?) -> [String] { cardImageCandidates(url).map(\.absoluteString) }
        XCTAssertEqual(addresses("https://assets.tcgdex.net/de/sv/sv03.5/199/high.webp"),
                       ["de", "en", "fr"].map { "https://assets.tcgdex.net/\($0)/sv/sv03.5/199/high.webp" })
        XCTAssertEqual(addresses("https://assets.tcgdex.net/fr/sv/sv03.5/199/high.webp"),
                       ["fr", "en"].map { "https://assets.tcgdex.net/\($0)/sv/sv03.5/199/high.webp" })
        let japanese = "https://tcgplayer-cdn.tcgplayer.com/product/575571_in_400x400.jpg"
        XCTAssertEqual(addresses(japanese), [japanese])
        XCTAssertTrue(addresses(nil).isEmpty)
    }
}
