package fr.pepite.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardLanguagesTest {
    @Test
    fun `une fiche d'Asie n'a que sa langue`() {
        assertEquals("JP", singleLanguage("pkmn-jp-SV2a-6"))
        assertEquals("KR", singleLanguage("pkmn-kr-SV7"))
        assertEquals("TW", singleLanguage("pkmn-tw-SV2aF-1"))
        assertEquals("ZH", singleLanguage("pkmn-cn-6595-812345"))
        assertNull(singleLanguage("pkmn-sv03.5-199"))
        assertNull(singleLanguage("op-OP01"))

        assertEquals(listOf("JP"), copyLanguages("pkmn-jp-SV2a-6", "JP"))
        assertEquals(CARD_LANGUAGES, copyLanguages("pkmn-sv03.5-199", "PT"))
    }

    @Test
    fun `la langue déjà enregistrée reste au choix`() {
        assertEquals(listOf("JP", "KR"), copyLanguages("pkmn-jp-SV2a-6", "KR"))
        assertEquals(CARD_LANGUAGES + "KR", copyLanguages("pkmn-sv03.5-199", "KR"))
    }

    @Test
    fun `chaque langue proposée a son drapeau`() {
        (CARD_LANGUAGES + listOf("KR", "TW", "ZH")).forEach { assert(languageFlag(it) != it) { it } }
        assertEquals("🇫🇷", priceFlag("pkmn-sv03.5-199"))
        assertEquals("🇯🇵", priceFlag("pkmn-jp-SV2a-6"))
    }

    @Test
    fun `une image absente dans une langue est cherchée en anglais puis en français`() {
        val german = "https://assets.tcgdex.net/de/sv/sv03.5/199/high.webp"
        assertEquals(
            listOf("de/sv/sv03.5/199/low", "de/sv/sv03.5/199/high", "en/sv/sv03.5/199/low", "en/sv/sv03.5/199/high", "fr/sv/sv03.5/199/low", "fr/sv/sv03.5/199/high")
                .map { "https://assets.tcgdex.net/$it.webp" } +
                listOf("de", "en").map { "https://assets.tcgdex.net/$it/sv/sv03.5/199/high.png" },
            cardImageCandidates(german, thumbnail = true)
        )
        val other = "https://tcgplayer-cdn.tcgplayer.com/product/575571_in_400x400.jpg"
        assertEquals(listOf(other), cardImageCandidates(other, thumbnail = true))
        assertEquals(emptyList<String>(), cardImageCandidates(null, thumbnail = false))
    }
}
