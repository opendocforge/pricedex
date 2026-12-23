import XCTest
@testable import PriceDex

/// Les couleurs de chaque style se lisent, en clair et en sombre (WCAG AA : 4,5:1).
final class AppStyleTests: XCTestCase {
    /// Le défaut, puis des teintes calculées par le moteur (`cardTone`), à la limite de lisibilité.
    private let tones = [
        VitrineTone.initial,
        VitrineTone(lightGround: 0xAC211C, lightGlow: 0xDC625D, darkGround: 0x611310, darkGlow: 0xB02A26),
        VitrineTone(lightGround: 0x695711, lightGlow: 0xA08622, darkGround: 0x3A3009, darkGlow: 0x6E5C17),
        VitrineTone(lightGround: 0x1A6633, lightGlow: 0x2E9B53, darkGround: 0x0E381C, darkGlow: 0x206A39),
        VitrineTone(lightGround: 0x8220C8, lightGlow: 0xAF6ADF, darkGround: 0x491271, darkGlow: 0x872BC8),
        VitrineTone(lightGround: 0x4E5A6B, lightGlow: 0x7D8A9D, darkGround: 0x2B313B, darkGlow: 0x535E6F),
    ]

    private func luminance(_ hex: UInt32) -> Double {
        func channel(_ shift: UInt32) -> Double {
            let c = Double((hex >> shift) & 0xFF) / 255
            return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private func check(_ place: String, _ ink: UInt32, on ground: UInt32, least: Double = 4.5) {
        let (a, b) = (luminance(ink), luminance(ground))
        let ratio = (max(a, b) + 0.05) / (min(a, b) + 0.05)
        XCTAssertGreaterThanOrEqual(ratio, least, place)
    }

    func testEveryTextIsReadableOnEveryGround() {
        for style in AppStyle.allCases {
            for dark in [false, true] {
                for tone in style == .vitrine ? tones : [tones[0]] {
                    let c = StyleColors.palette(style, dark: dark, tone: tone)
                    let name = "\(style.rawValue) \(dark ? "sombre" : "clair")"
                    for ground in [c.background, c.surface, c.surfaceElevated, c.navBackground] {
                        let place = "\(name) sur \(String(ground, radix: 16))"
                        check("texte \(place)", c.textPrimary, on: ground, least: 7)
                        check("texte secondaire \(place)", c.textSecondary, on: ground)
                        check("texte discret \(place)", c.textMuted, on: ground)
                        check("gain \(place)", c.gain, on: ground)
                        check("perte \(place)", c.danger, on: ground)
                        check("lien \(place)", c.sky, on: ground)
                    }
                    check("bouton plein \(name)", c.onAccent, on: c.accent)
                }
            }
        }
    }

    func testDividerLabelsAreReadableOnTheirColor() {
        for divider in DividerColor.all { check("intercalaire", divider.onFill, on: divider.fill) }
        XCTAssertEqual(Set(DividerColor.all.map(\.fill)).count, DividerColor.all.count)
    }

    func testUnknownOrMissingChoiceFallsBackToBourse() {
        XCTAssertEqual(AppStyle(key: nil), .vitrine)
        XCTAssertEqual(AppStyle(key: "autre"), .vitrine)
        for style in AppStyle.allCases { XCTAssertEqual(AppStyle(key: style.rawValue), style) }
    }
}

/// Ce que les trois styles calculent avant d'afficher : pages, courbe, tri, variation. Mêmes cas
/// que `StylesContentTest` sur Android.
final class StylesContentTests: XCTestCase {
    private let day: Int64 = 86_400

    private func item(_ id: String, _ value: Int64, setId: String? = "s1", added: Int64 = 0, gain: Int64? = nil, graded: String? = nil) -> OwnedItem {
        OwnedItem(
            entry: FfiPortfolioEntry(
                entryId: id, catalogId: id, itemKind: setId == nil ? "sealed" : "card", quantity: 1,
                unitMarketValueCents: value, totalMarketValueCents: value, unrealizedPnlCents: gain,
                liquidityLabel: "", liquidityScore: 0, addedAtUnix: added, gradedLabel: graded
            ),
            name: id, number: "1", setId: setId, subtitle: "", imageUrl: "https://exemple.test/\(id).webp", change: nil
        )
    }

    private func set(_ id: String, _ total: UInt32) -> FfiCardSet {
        FfiCardSet(id: id, game: "pokemon", code: id, name: "Extension \(id)", nameEn: id, series: "Série", totalCards: total, releaseDate: nil, logoUrl: nil)
    }

    private func slot(_ i: Int, owned: UInt32, price: Int64?) -> FfiBinderSlot {
        FfiBinderSlot(cardId: "c\(i)", number: "\(i)", name: "Carte \(i)", rarity: "", imageUrl: nil, ownedQuantity: owned, marketPriceEurCents: price, rarityTier: 0)
    }

    private func chart(_ points: (day: Int64, cents: Int64?, estimated: Bool)...) -> FfiPriceChart {
        FfiPriceChart(
            points: points.map { FfiChartPoint(day: "2026-01-01", epochDay: $0.day, priceCents: $0.cents, salesCents: nil, estimated: $0.estimated) },
            currentCents: nil, lowCents: nil, usdMarketEurCents: nil, source: "cardmarket", recordedAtIso: nil
        )
    }

    // MARK: - Variation

    /// Une 1re édition ou une carte gradée ne varie pas comme la carte ordinaire.
    func testOnlyThePlainCardShowsItsVariation() {
        let change = FfiPriceChange(itemKind: "card", catalogId: "c", deltaPercent: 12.5, spanDays: 6, points: [100, 112])
        func shown(_ entry: FfiPortfolioEntry) -> OwnedItem {
            OwnedItem(entry: entry, name: "c", number: "1", setId: "s1", subtitle: "", imageUrl: nil, change: change)
        }
        var entry = item("c", 112).entry
        XCTAssertEqual(shown(entry).deltaPercent, 12.5)
        XCTAssertEqual(shown(entry).trend.count, 2)
        entry.otherVersion = true
        XCTAssertNil(shown(entry).deltaPercent)
        XCTAssertTrue(shown(entry).trend.isEmpty)
        entry = item("c", 112, graded: "PSA 10").entry
        XCTAssertNil(shown(entry).deltaPercent)
    }

    /// Une semaine de prix américains n'a qu'un relevé : celui d'avant sert de départ.
    func testAShortWindowKeepsAStartingPoint() {
        let weekly = chart((day: 0, cents: 100, estimated: false), (day: 7, cents: 120, estimated: false), (day: 14, cents: 130, estimated: false)).points
        XCTAssertEqual(weekly.window(from: 8).map(\.epochDay), [7, 14])
        XCTAssertEqual(weekly.window(from: 7).map(\.epochDay), [7, 14])
        XCTAssertEqual(weekly.window(from: 0).count, 3)
    }

    /// Une carte sans cote garde le choix de la note.
    func testUsualGradesAreAlwaysOffered() {
        XCTAssertEqual(SlabChoice.options(read: nil).map(\.title), ["PSA 9", "PSA 10", "PCA 9.5", "BGS 9.5", "CGC 10"])
        let read = SlabChoice(company: "PSA", grade: 10, cert: "123")
        XCTAssertEqual(SlabChoice.options(read: read).first, read)
        XCTAssertEqual(SlabChoice.options(read: read).count, 5)
    }

    // MARK: - Classeur

    func testBinderPagesHoldNinePockets() {
        let pages = BinderPages(slots: (1...20).map { slot($0, owned: (10...12).contains($0) ? 1 : 0, price: $0 == 19 ? nil : 100) })
        XCTAssertEqual(pages.count, 3)
        XCTAssertEqual(pages.page(0).count, 9)
        XCTAssertEqual(pages.page(2).count, 2)
        XCTAssertEqual(pages.fullest(), 1)
        XCTAssertEqual(pages.locate("c11")?.page, 1)
        XCTAssertEqual(pages.locate("c11")?.pocket, 1)
        XCTAssertNil(pages.locate("absente"))
        XCTAssertEqual(pages.missing(1), MissingCards(cards: 6, cents: 600, unpriced: 0))
        XCTAssertEqual(pages.missing(2), MissingCards(cards: 2, cents: 100, unpriced: 1))
        XCTAssertEqual(BinderPages(slots: []).fullest(), 0)
    }

    func testStartedBindersComeMostCompleteFirstWithTheirOwnColor() {
        let sets = (1...9).map { set("s\($0)", UInt32(10 * $0)) }
        let items = (1...9).map { item("c\($0)", Int64(100 * $0), setId: "s\($0)", added: Int64($0) * day) } + [item("boite", 5_000, setId: nil)]
        let binders = setBinders(items: items, sets: sets, ownedBySet: Dictionary(uniqueKeysWithValues: sets.map { ($0.id, 1) }))
        XCTAssertEqual(binders.first?.id, "s1")
        XCTAssertEqual(binders.count, 9)
        XCTAssertEqual(Set(binders.prefix(8).map(\.color)).count, 8)
        XCTAssertEqual(binders.first?.percent, 10)
        // Un classeur commencé n'affiche jamais 0 %, ni 100 % avant la dernière carte.
        XCTAssertEqual(setBinders(items: [item("c", 1)], sets: [set("s1", 900)], ownedBySet: ["s1": 1]).first?.percent, 1)
        XCTAssertEqual(setBinders(items: [item("c", 1)], sets: [set("s1", 900)], ownedBySet: ["s1": 899]).first?.percent, 99)
    }

    func testThePinnedSetComesFirstThenTheMostAdvancedUnfinishedOne() {
        let sets = [set("a", 100), set("b", 50), set("c", 10), set("d", 200)]
        let owned: [String: UInt32] = ["a": 60, "b": 40, "c": 10]
        XCTAssertEqual(followedSet(pinnedId: "", sets: sets, ownedBySet: owned)?.id, "b")
        let pinned = followedSet(pinnedId: "d", sets: sets, ownedBySet: owned)
        XCTAssertEqual([pinned?.owned, pinned?.total, pinned?.percent], [0, 200, 0])
        XCTAssertEqual(followedSet(pinnedId: "retirée", sets: sets, ownedBySet: owned)?.id, "b")
        XCTAssertEqual(followedSet(pinnedId: "", sets: sets, ownedBySet: ["c": 10])?.percent, 100)
        XCTAssertNil(followedSet(pinnedId: "", sets: sets, ownedBySet: [:]))
        XCTAssertEqual(completionPercent(owned: 206, total: 207), 99)
    }

    func testAWidgetLinkComesBackAsItWas() throws {
        for link in [WidgetLink.card("pkmn-sv03.5-199"), .set("pkmn-jp-SV2a"), .set("op-é 1")] {
            XCTAssertEqual(WidgetLink(try XCTUnwrap(link.url)), link)
        }
        XCTAssertNil(WidgetLink(try XCTUnwrap(URL(string: "https://example.com/carte/x"))))
        XCTAssertNil(WidgetLink(try XCTUnwrap(URL(string: "pepite://carte"))))
    }

    func testGradedCardsStayOutOfTheBinderValue() {
        let binders = setBinders(items: [item("brute", 300), item("psa", 90_000, graded: "PSA 10")], sets: [set("s1", 10)], ownedBySet: ["s1": 2])
        XCTAssertEqual(binders.first?.valueCents, 300)
        XCTAssertEqual(binders.first?.topItems.map(\.name), ["brute"])
    }

    func testNeighbouringBindersNeverShareAColor() {
        let sets = (1...12).map { set("s\($0)", 100) }
        let items = (1...12).map { item("c\($0)", 1, setId: "s\($0)", added: Int64(13 - $0) * day) }
        let owned = Dictionary(uniqueKeysWithValues: (1...12).map { ("s\($0)", UInt32($0)) })
        let colors = setBinders(items: items, sets: sets, ownedBySet: owned).map(\.color)
        for (a, b) in zip(colors, colors.dropFirst()).prefix(7) { XCTAssertNotEqual(a, b) }
    }

    func testSpineNamesAreShort() {
        XCTAssertEqual(shortSetName("Évolutions à Paldea"), "Évolutions")
        XCTAssertEqual(shortSetName("Destinées de Paldea"), "Destinées")
        XCTAssertEqual(shortSetName("151"), "151")
        XCTAssertEqual(shortSetName("Collection McDonald's 2021", max: 16), "McDonald's 2021")
        XCTAssertEqual(shortSetName("Chaos Ascendant", max: 16), "Chaos Ascendant")
        XCTAssertEqual(shortSetName("Tempête Argentée"), "Tempête")
    }

    func testCardsWithoutNumber() {
        XCTAssertEqual(numberTag("4/102"), "#4/102")
        XCTAssertNil(numberTag(""))
        XCTAssertEqual(nameWithNumber("Énergie Feu", ""), "Énergie Feu")
    }

    // MARK: - Courbe de l'accueil

    private func shape(_ points: (Int64, Int64)...) -> CurveShape {
        CurveShape(
            points: points.map { FfiPortfolioPoint(dateLabel: "", epochDay: $0.0, marketValueCents: $0.1, investedCents: 0) },
            width: 100, top: 0, bottom: 50
        )
    }

    func testCurveFollowsRealDates() {
        let curve = shape((0, 100), (10, 200), (100, 300))
        XCTAssertEqual(curve.coords.map(\.x), [0, 10, 100])
        XCTAssertEqual(curve.y(at: 0), 50, accuracy: 0.01)
        XCTAssertEqual(curve.y(at: 100), 0, accuracy: 0.01)
        XCTAssertEqual(curve.y(at: 5), 37.5, accuracy: 0.2)
        // Valeur constante : à mi-hauteur, pas collée en bas.
        XCTAssertEqual(shape((0, 100), (5, 100)).coords[0].y, 25, accuracy: 0.01)
    }

    func testPinsKeepTheMostValuableCardsApart() {
        let items = [
            item("chère", 900, added: 50 * day), item("voisine", 800, added: 52 * day),
            item("loin", 100, added: 90 * day), item("avant", 999, added: -3 * day), item("sans cote", 0, added: 10 * day),
        ]
        XCTAssertEqual(pinnedItems(items, on: shape((0, 100), (100, 300)), spacing: 20).map(\.item.name), ["chère", "loin"])
    }

    // MARK: - Tri

    func testUnknownValuesNeverComeFirst() {
        let items = [item("rien", 0), item("Été", 500, gain: 20), item("abri", 100, gain: -5)]
        XCTAssertEqual(sortedForHome(items, .valueDesc).map(\.name), ["Été", "abri", "rien"])
        XCTAssertEqual(sortedForHome(items, .valueAsc).map(\.name), ["abri", "Été", "rien"])
        XCTAssertEqual(sortedForHome(items, .gain).map(\.name), ["Été", "abri", "rien"])
        XCTAssertEqual(sortedForHome(items, .name).map(\.name), ["abri", "Été", "rien"])
    }

    // MARK: - Fiche carte

    func testRecentChangeUsesRecordedDaysOnly() {
        XCTAssertNil(recentChange(nil))
        XCTAssertNil(recentChange(chart((10, 100, false))))
        XCTAssertNil(recentChange(chart((1, 50, true), (10, 100, false))))
        let week = recentChange(chart((1, 40, false), (3, 80, false), (9, 90, false), (10, 100, false)))
        XCTAssertEqual(week, RecentChange(cents: 20, percent: 25, days: 7))
        // Moins d'une semaine de relevés : la durée affichée est la vraie.
        XCTAssertEqual(recentChange(chart((8, 80, false), (10, 100, false)))?.days, 2)
    }

    func testPriceRangeStaysSilentWhenItWouldMislead() throws {
        let history = chart((1, 300, false), (2, 250, false))
        let range = try XCTUnwrap(priceRange(history, priceCents: 200, floorCents: 100))
        XCTAssertEqual(range.highCents, 300)
        XCTAssertEqual(range.fraction, 0.5, accuracy: 0.001)
        XCTAssertNil(priceRange(history, priceCents: 200, floorCents: nil))
        XCTAssertNil(priceRange(history, priceCents: 90, floorCents: 100))
        XCTAssertNil(priceRange(chart((2, 200, false)), priceCents: 200, floorCents: 100))
        XCTAssertNil(priceRange(nil, priceCents: 200, floorCents: 100))
    }

    func testAveragePurchaseWeighsQuantitiesAndSkipsGradedCopies() {
        func copy(_ quantity: UInt32, _ paid: Int64?, graded: String? = nil) -> FfiOwnedCopy {
            FfiOwnedCopy(entryId: "e", binderId: nil, language: "FR", finish: "normal", finishLabel: "Normal", condition: "NM",
                         gradedLabel: graded, quantity: quantity, purchasePriceCents: paid, valueCents: nil, gainCents: nil)
        }
        XCTAssertNil(averagePurchaseCents([]))
        XCTAssertNil(averagePurchaseCents([copy(1, nil), copy(1, 0)]))
        XCTAssertEqual(averagePurchaseCents([copy(3, 100), copy(1, 500), copy(1, 90_000, graded: "PSA 10")]), 200)
    }

    func testTypedPricesAcceptACommaAndRefuseNonsense() {
        XCTAssertEqual(parseEuroCents("12,50"), 1_250)
        XCTAssertEqual(parseEuroCents(" 19.99 "), 1_999)
        XCTAssertEqual(parseEuroCents("-3"), 0)
        XCTAssertNil(parseEuroCents(""))
        XCTAssertNil(parseEuroCents("abc"))
    }
}
