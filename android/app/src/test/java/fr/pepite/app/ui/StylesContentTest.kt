package fr.pepite.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.pricedex_ffi.FfiBinderSlot
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiChartPoint
import uniffi.pricedex_ffi.FfiOwnedCopy
import uniffi.pricedex_ffi.FfiPortfolioEntry
import uniffi.pricedex_ffi.FfiPortfolioPoint
import uniffi.pricedex_ffi.FfiPriceChange
import uniffi.pricedex_ffi.FfiPriceChart

/** Ce que les trois styles calculent avant d'afficher : pages, courbe, tri, variation. */
class StylesContentTest {
    private val day = 86_400L

    private fun item(id: String, value: Long, setId: String? = "s1", added: Long = 0L, gain: Long? = null, name: String = id, graded: String? = null) = OwnedItem(
        entry = FfiPortfolioEntry(id, id, if (setId == null) "sealed" else "card", 1u, value, value, gain, "", 0u, added, graded),
        name = name, number = "1", setId = setId, subtitle = "", imageUrl = "https://exemple.test/$id.webp", change = null
    )

    private fun set(id: String, total: Int) = FfiCardSet(id, "pokemon", id, "Extension $id", id, "Série", total.toUInt(), null, null)

    private fun slot(i: Int, owned: Int, price: Long?) = FfiBinderSlot("c$i", "$i", "Carte $i", "", null, owned.toUInt(), price, 0u)

    private fun chart(vararg points: Triple<Long, Long?, Boolean>) =
        FfiPriceChart(points.map { (d, cents, estimated) -> FfiChartPoint("2026-01-01", d, cents, null, estimated) }, null, null, null, "cardmarket", null)

    // --- Classeur

    @Test
    fun binderPagesHoldNinePockets() {
        val pages = BinderPages((1..20).map { slot(it, if (it in 10..12) 1 else 0, if (it == 19) null else 100L) })
        assertEquals(3, pages.count)
        assertEquals(9, pages.page(0).size)
        assertEquals(2, pages.page(2).size)
        assertEquals(1, pages.fullest())
        assertEquals(1 to 1, pages.locate("c11"))
        assertNull(pages.locate("absente"))
        assertEquals(MissingCards(cards = 6, cents = 600L, unpriced = 0), pages.missing(1))
        assertEquals(MissingCards(cards = 2, cents = 100L, unpriced = 1), pages.missing(2))
        assertEquals(0, BinderPages(emptyList()).fullest())
    }

    @Test
    fun startedBindersComeMostCompleteFirstWithTheirOwnColor() {
        val sets = (1..9).map { set("s$it", 10 * it) }
        val items = (1..9).map { item("c$it", 100L * it, "s$it", added = it * day) } + item("boite", 5_000L, setId = null)
        val binders = setBinders(items, sets, sets.associate { it.id to 1 })
        assertEquals("s1", binders.first().set.id)
        assertEquals(9, binders.size)
        assertEquals(8, binders.take(8).map { it.color }.toSet().size)
        assertEquals(10, binders.first().percent)
        // Un classeur commencé n'affiche jamais 0 %, ni 100 % avant la dernière carte.
        assertEquals(1, setBinders(listOf(item("c", 1L)), listOf(set("s1", 900)), mapOf("s1" to 1)).first().percent)
        assertEquals(99, setBinders(listOf(item("c", 1L)), listOf(set("s1", 900)), mapOf("s1" to 899)).first().percent)
    }

    @Test
    fun gradedCardsStayOutOfTheBinderValue() {
        val binder = setBinders(listOf(item("brute", 300L), item("psa", 90_000L, graded = "PSA 10")), listOf(set("s1", 10)), mapOf("s1" to 2)).single()
        assertEquals(300L, binder.valueCents)
        assertEquals(listOf("brute"), binder.topItems.map { it.name })
    }

    /** Une 1re édition ou une carte gradée ne varie pas comme la carte ordinaire. */
    @Test
    fun onlyThePlainCardShowsItsVariation() {
        val change = FfiPriceChange("card", "c", 12.5f, 6u, listOf(100L, 112L))
        val plain = item("c", 112L).copy(change = change)
        assertEquals(12.5f, plain.deltaPercent!!, 0f)
        assertEquals(2, plain.trend.size)
        for (other in listOf(plain.copy(entry = plain.entry.copy(otherVersion = true)), plain.copy(entry = plain.entry.copy(gradedLabel = "PSA 10")))) {
            assertNull(other.deltaPercent)
            assertEquals(0, other.trend.size)
        }
    }

    /** Une semaine de prix américains n'a qu'un relevé : celui d'avant sert de départ. */
    @Test
    fun aShortWindowKeepsAStartingPoint() {
        val weekly = chart(Triple(0L, 100L, false), Triple(7L, 120L, false), Triple(14L, 130L, false)).points
        assertEquals(listOf(7L, 14L), chartWindow(weekly, 8L).map { it.epochDay })
        assertEquals(listOf(7L, 14L), chartWindow(weekly, 7L).map { it.epochDay })
        assertEquals(3, chartWindow(weekly, 0L).size)
        assertEquals(1, chartWindow(weekly.take(1), 0L).size)
    }

    @Test
    fun spineNamesAreShort() {
        assertEquals("Évolutions", shortSetName("Évolutions à Paldea"))
        assertEquals("Destinées", shortSetName("Destinées de Paldea"))
        assertEquals("151", shortSetName("151"))
        assertEquals("McDonald's 2021", shortSetName("Collection McDonald's 2021", max = 16))
        assertEquals("Chaos Ascendant", shortSetName("Chaos Ascendant", max = 16))
        assertEquals("Tempête", shortSetName("Tempête Argentée"))
    }

    @Test
    fun cardsWithoutNumber() {
        assertEquals("#4/102", numberTag("4/102"))
        assertNull(numberTag(""))
        assertEquals("Énergie Feu", nameWithNumber("Énergie Feu", ""))
    }

    // --- Courbe de l'accueil

    private fun points(vararg p: Pair<Long, Long>) = p.map { (d, cents) -> FfiPortfolioPoint("", d, cents, 0L) }

    @Test
    fun curveFollowsRealDates() {
        val shape = CurveShape(points(0L to 100L, 10L to 200L, 100L to 300L), 100f, 0f, 50f)
        assertEquals(listOf(0f, 10f, 100f), shape.coords.map { it.x })
        assertEquals(50f, shape.yAt(0f), 0.01f)
        assertEquals(0f, shape.yAt(100f), 0.01f)
        assertEquals(37.5f, shape.yAt(5f), 0.2f)
        // Valeur constante : à mi-hauteur, pas collée en bas.
        assertEquals(25f, CurveShape(points(0L to 100L, 5L to 100L), 100f, 0f, 50f).coords.first().y, 0.01f)
    }

    @Test
    fun pinsKeepTheMostValuableCardsApart() {
        val shape = CurveShape(points(0L to 100L, 100L to 300L), 100f, 0f, 50f)
        val items = listOf(
            item("chère", 900L, added = 50 * day), item("voisine", 800L, added = 52 * day),
            item("loin", 100L, added = 90 * day), item("avant", 999L, added = -3 * day), item("sans cote", 0L, added = 10 * day)
        )
        assertEquals(listOf("chère", "loin"), pinnedItems(items, shape, spacing = 20f).map { it.first.name })
    }

    // --- Tri

    @Test
    fun unknownValuesNeverComeFirst() {
        val items = listOf(item("rien", 0L), item("Été", 500L, gain = 20L), item("abri", 100L, gain = -5L))
        assertEquals(listOf("Été", "abri", "rien"), sortedForHome(items, HomeSort.VALUE_DESC).map { it.name })
        assertEquals(listOf("abri", "Été", "rien"), sortedForHome(items, HomeSort.VALUE_ASC).map { it.name })
        assertEquals(listOf("Été", "abri", "rien"), sortedForHome(items, HomeSort.GAIN).map { it.name })
        assertEquals(listOf("abri", "Été", "rien"), sortedForHome(items, HomeSort.NAME).map { it.name })
    }

    // --- Fiche carte

    @Test
    fun recentChangeUsesRecordedDaysOnly() {
        assertNull(recentChange(null))
        assertNull(recentChange(chart(Triple(10L, 100L, false))))
        assertNull(recentChange(chart(Triple(1L, 50L, true), Triple(10L, 100L, false))))
        val week = recentChange(chart(Triple(1L, 40L, false), Triple(3L, 80L, false), Triple(9L, 90L, false), Triple(10L, 100L, false)))!!
        assertEquals(RecentChange(20L, 25.0, 7), week)
        // Moins d'une semaine de relevés : la durée affichée est la vraie.
        assertEquals(2, recentChange(chart(Triple(8L, 80L, false), Triple(10L, 100L, false)))!!.days)
    }

    @Test
    fun priceRangeStaysSilentWhenItWouldMislead() {
        val history = chart(Triple(1L, 300L, false), Triple(2L, 250L, false))
        val range = priceRange(history, 200L, 100L)!!
        assertEquals(300L, range.highCents)
        assertEquals(0.5f, range.fraction, 0.001f)
        assertNull(priceRange(history, 200L, null))
        assertNull(priceRange(history, 90L, 100L))
        assertNull(priceRange(chart(Triple(2L, 200L, false)), 200L, 100L))
        assertNull(priceRange(null, 200L, 100L))
    }

    @Test
    fun averagePurchaseWeighsQuantitiesAndSkipsGradedCopies() {
        fun copy(quantity: Int, paid: Long?, graded: String? = null) =
            FfiOwnedCopy("e", null, "FR", "normal", "Normal", "NM", graded, quantity.toUInt(), paid, null, null)
        assertNull(averagePurchaseCents(emptyList()))
        assertNull(averagePurchaseCents(listOf(copy(1, null), copy(1, 0L))))
        assertEquals(200L, averagePurchaseCents(listOf(copy(3, 100L), copy(1, 500L), copy(1, 90_000L, "PSA 10"))))
    }

    @Test
    fun typedPricesAcceptACommaAndRefuseNonsense() {
        assertEquals(1250L, parseEuroCents("12,50"))
        assertEquals(1999L, parseEuroCents(" 19.99 "))
        assertEquals(0L, parseEuroCents("-3"))
        assertNull(parseEuroCents(""))
        assertNull(parseEuroCents("abc"))
    }

    @Test
    fun setsAlwaysGetDistinctNeighbours() {
        val sets = (1..12).map { set("s$it", 100) }
        val items = (1..12).map { item("c$it", 1L, "s$it", added = (13 - it) * day) }
        val binders = setBinders(items, sets, sets.associate { it.id to it.id.drop(1).toInt() })
        assertTrue(binders.zipWithNext().take(7).all { (a, b) -> a.color != b.color })
        assertNotEquals(binders[0].color, binders[1].color)
    }
}
