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
