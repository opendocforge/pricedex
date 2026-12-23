package fr.pepite.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.pricedex_ffi.FfiCardSet

/** Rangement des extensions par famille dans l'onglet Collection (logique pure, sans moteur). */
class SeriesFamiliesTest {
    private fun set(id: String, series: String, date: String?) =
        FfiCardSet(id, "pokemon", id.substringAfter('-'), id, id, series, 100u, date, null)

    @Test
    fun smallWizardsSeriesAreGroupedTogether() {
        listOf("Base", "Gym (Wizards)", "Neo", "Legendary Collection").forEach {
            assertEquals(SeriesFamily("Wizards of the Coast", FamilySection.MAIN), seriesFamily(it, "pkmn-base1", "Autres"))
        }
    }

    @Test
    fun specialProductsGoToTheSpecialSection() {
        assertEquals(FamilySection.SPECIAL, seriesFamily("Collection McDonald's", "pkmn-mcd19", "Autres").section)
        assertEquals("POP Series", seriesFamily("POP", "pkmn-pop1", "Autres").name)
        assertEquals(SeriesFamily("Autres", FamilySection.SPECIAL), seriesFamily("", "pkmn-x", "Autres"))
    }

    @Test
    fun japaneseSeriesKeepTheirNameWithoutThePrefix() {
        assertEquals(SeriesFamily("Scarlet & Violet", FamilySection.JAPAN), seriesFamily("Japon · Scarlet & Violet", "pkmn-jp-sv1", "Autres"))
    }

    @Test
    fun koreanAndChineseSetsHaveTheirOwnSectionsBeforeTheOtherGames() {
        val groups = groupSetsByFamily(
            listOf(
                set("op-op01", "One Piece", "2022-12-02"),
                set("pkmn-cn-6001", "Chine · Écarlate & Violet (CSV)", "2025-01-16"),
                set("pkmn-tw-SV1S", "Taïwan · Écarlate & Violet (SV)", null),
                set("pkmn-kr-SV1S", "Corée · Écarlate & Violet (SV)", "2023-01-01"),
            ),
            "Autres"
        )
        assertEquals(
            listOf(FamilySection.KOREA, FamilySection.TAIWAN, FamilySection.CHINA, FamilySection.OTHER),
            groups.map { it.family.section }
        )
        assertEquals("Écarlate & Violet (SV)", groups.first().family.name)
    }

    @Test
    fun onlyKnownReleaseDatesAreShown() {
        // L'année seule pour la Corée ; pour la Chine, la date n'est que celle de la liste Cardmarket.
        assertEquals("2023", releaseLabel(set("pkmn-kr-SV1S", "Corée · SV", "2023-01-01")))
        assertNull(releaseLabel(set("pkmn-cn-6001", "Chine · CSV", "2025-01-16")))
        assertNull(familyYears(listOf(set("pkmn-cn-6001", "Chine · CSV", "2025-01-16"))))
    }

    @Test
    fun otherGamesGoToTheOtherSection() {
        assertEquals(SeriesFamily("One Piece", FamilySection.OTHER), seriesFamily("One Piece", "op-op01", "Autres"))
        assertEquals(SeriesFamily("Autres", FamilySection.OTHER), seriesFamily(" ", "lorcana-1", "Autres"))
    }

    @Test
    fun familiesAreOrderedBySectionThenMedianDate() {
        val groups = groupSetsByFamily(
            listOf(
                set("pkmn-base1", "Base", "1999-01-09"),
                set("pkmn-sv01", "Écarlate et Violet", "2023-03-31"),
                set("pkmn-sv02", "Écarlate et Violet", "2023-06-09"),
                set("pkmn-mcd19", "Collection McDonald's", "2019-10-15"),
                set("pkmn-swsh1", "Épée et Bouclier", "2020-02-07"),
            ),
            "Autres"
        )
        assertEquals(
            listOf("Écarlate et Violet", "Épée et Bouclier", "Wizards of the Coast", "McDonald's"),
            groups.map { it.family.name }
        )
        // Dans une famille : de la plus récente à la plus ancienne.
        assertEquals(listOf("pkmn-sv02", "pkmn-sv01"), groups.first().sets.map { it.id })
    }

    @Test
    fun familyYearsSpanTheReleaseDates() {
        assertEquals("2013–2016", familyYears(listOf(set("a", "XY", "2016-11-02"), set("b", "XY", "2013-11-08"))))
        assertEquals("2024", familyYears(listOf(set("a", "SV", "2024-01-26"))))
        assertNull(familyYears(listOf(set("a", "SV", null))))
    }
}
