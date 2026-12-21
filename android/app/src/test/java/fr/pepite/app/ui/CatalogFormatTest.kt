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
}
