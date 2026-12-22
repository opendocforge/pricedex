import XCTest
@testable import PriceDex

final class SpeciesIndexTests: XCTestCase {
    private let slots = [
        FfiPokedexSlot(pokedexNumber: 1, name: "Bulbizarre", nameEn: "Bulbasaur", representativeCardId: "a", imageUrl: nil, ownedQuantity: 0, totalPrints: 40),
        FfiPokedexSlot(pokedexNumber: 25, name: "Pikachu", nameEn: "Pikachu", representativeCardId: "b", imageUrl: nil, ownedQuantity: 3, totalPrints: 200),
        FfiPokedexSlot(pokedexNumber: 250, name: "Ho-Oh", nameEn: "Ho-Oh", representativeCardId: "c", imageUrl: nil, ownedQuantity: 0, totalPrints: 20),
        FfiPokedexSlot(pokedexNumber: 677, name: "Psystigri", nameEn: "Espurr", representativeCardId: "d", imageUrl: nil, ownedQuantity: 1, totalPrints: 12),
        FfiPokedexSlot(pokedexNumber: 133, name: "Évoli", nameEn: "Eevee", representativeCardId: "e", imageUrl: nil, ownedQuantity: 0, totalPrints: 90),
    ]

    private func found(_ filter: SpeciesFilter, _ query: String = "") -> [UInt32] {
        filterSpecies(slots, filter, query: query).map(\.pokedexNumber)
    }

    func testOwnedAndMissingShareTheWholeIndex() {
        XCTAssertEqual(found(.all), [1, 25, 250, 677, 133])
        XCTAssertEqual(found(.owned), [25, 677])
        XCTAssertEqual(found(.missing), [1, 250, 133])
    }

    func testASpeciesIsFoundByNameInBothLanguagesOrByNumber() {
        XCTAssertEqual(found(.all, "evoli"), [133])
        XCTAssertEqual(found(.all, " Eevee "), [133])
        XCTAssertEqual(found(.all, "25"), [25])
        XCTAssertEqual(found(.all, "#025"), [25])
        XCTAssertEqual(found(.missing, "pikachu"), [])
    }
}
