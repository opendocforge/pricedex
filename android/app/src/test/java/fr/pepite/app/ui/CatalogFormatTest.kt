package fr.pepite.app.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** Formatage des montants et visuels des scellés (logique pure). */
class CatalogFormatTest {
    private lateinit var previous: Locale

    @Before
    fun frenchLocale() {
        previous = Locale.getDefault()
        Locale.setDefault(Locale.FRANCE)
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(previous)
    }

    @Test
    fun moneyUsesTheCurrencySymbolAfterTheAmount() {
        assertEquals("12,34 €", formatMoney(1234, "EUR"))
        assertEquals("0,99 $", formatMoney(99, "USD"))
        assertEquals("5,00 CA$", formatMoney(500, "CAD"))
    }

    @Test
    fun thousandsAreSeparated() {
        fun plain(s: String) = s.replace('\u00a0', ' ').replace('\u202f', ' ')
        assertEquals("12 345,60 €", plain(formatCents(1_234_560)))
        assertEquals("-1 234,56 €", plain(formatCents(-123_456)))
        assertEquals("1 235 €", plain(formatCompactEuroCents(123_456)))
        assertEquals("1 235 €", plain(formatGalleryPrice(123_456, "EUR")))
    }

    @Test
    fun yenHasNoDecimals() {
        assertEquals("12\u202f345 ¥", formatMoney(12345, "JPY").replace('\u00a0', '\u202f'))
    }

    @Test
    fun discreetModeHidesTheAmount() {
        assertEquals("••••••", formatMoney(1234, "EUR", hidden = true))
    }

    @Test
    fun sealedImageNeedsANumericTcgplayerId() {
        assertEquals(
            "https://tcgplayer-cdn.tcgplayer.com/product/543210_in_400x400.jpg",
            sealedImageUrl("pkmn-sealed-sv03-etb-543210")
        )
        assertNull(sealedImageUrl("pkmn-sealed-sv03-etb"))
        assertNull(sealedImageUrl("pkmn-sealed-123"))
    }

    @Test
    fun `la grande photo d'un produit passe d'abord, la petite reste en secours`() {
        val small = "https://tcgplayer-cdn.tcgplayer.com/product/543210_in_400x400.jpg"
        val large = "https://tcgplayer-cdn.tcgplayer.com/product/543210_in_1000x1000.jpg"
        assertEquals(listOf(large, small), productPhotoCandidates(small, thumbnail = false))
        assertEquals(listOf(small), productPhotoCandidates(small, thumbnail = true))
        assertEquals(listOf("https://exemple.fr/coffret.png"), productPhotoCandidates("https://exemple.fr/coffret.png", thumbnail = false))
        assertEquals(emptyList<String>(), productPhotoCandidates(null, thumbnail = false))
    }
}
