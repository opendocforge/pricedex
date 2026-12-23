package fr.pepite.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCardSet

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

    private fun card(id: String) =
        FfiCard(id, "pokemon", id.substringBeforeLast('-'), "6", "Dracaufeu", "Charizard", null, "Rare", null, 6u, null, null, 0u)

    @Test
    fun `une carte propose ses jumelles d'Asie, une par langue`() {
        val versions = listOf("pkmn-jp-SV2a-201", "pkmn-jp-SV2a-6", "pkmn-kr-SV2a-201", "pkmn-tw-SV2a-201").map(::card)
        fun twins(id: String) = asianTwins(id, versions).map { it.id }
        // La carte occidentale garde le japonais dans ses propres choix.
        assertEquals(listOf("pkmn-kr-SV2a-201", "pkmn-tw-SV2a-201"), twins("pkmn-sv03.5-199"))
        assertEquals(listOf("pkmn-jp-SV2a-201", "pkmn-kr-SV2a-201", "pkmn-tw-SV2a-201"), twins("pkmn-cn-6595-1"))
    }

    @Test
    fun `le filtre d'une langue apparaît quand ses cartes sont ajoutées`() {
        fun codes(vararg ids: String) =
            catalogFilters(ids.map { FfiCardSet(it, "pokemon", it, it, it, "", 1u, null, null) }).map { it.first }
        assertEquals(listOf("pokemon", "pokemon_jp", "one_piece", "lorcana"), codes("pkmn-sv01"))
        assertEquals(listOf("pokemon", "pokemon_jp", "pokemon_kr", "pokemon_cn", "one_piece", "lorcana"), codes("pkmn-kr-SV1S", "pkmn-cn-6001"))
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
