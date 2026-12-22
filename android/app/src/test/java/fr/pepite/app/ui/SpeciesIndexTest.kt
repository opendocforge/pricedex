package fr.pepite.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.pricedex_ffi.FfiPokedexSlot

class SpeciesIndexTest {
    private fun slot(number: Int, name: String, nameEn: String, owned: Int) =
        FfiPokedexSlot(number.toUInt(), name, nameEn, "c$number", null, owned.toUInt(), 10u)

    private val slots = listOf(
        slot(1, "Bulbizarre", "Bulbasaur", 0),
        slot(25, "Pikachu", "Pikachu", 3),
        slot(133, "Évoli", "Eevee", 0),
        slot(250, "Ho-Oh", "Ho-Oh", 0),
        slot(677, "Psystigri", "Espurr", 1)
    )

    private fun found(filter: SpeciesFilter, query: String = "") = filterSpecies(slots, filter, query).map { it.pokedexNumber.toInt() }

    @Test
    fun ownedAndMissingShareTheWholeIndex() {
        assertEquals(listOf(1, 25, 133, 250, 677), found(SpeciesFilter.ALL))
        assertEquals(listOf(25, 677), found(SpeciesFilter.OWNED))
        assertEquals(listOf(1, 133, 250), found(SpeciesFilter.MISSING))
    }

    @Test
    fun aSpeciesIsFoundByNameInBothLanguagesOrByNumber() {
        assertEquals(listOf(133), found(SpeciesFilter.ALL, "evoli"))
        assertEquals(listOf(133), found(SpeciesFilter.ALL, " Eevee "))
        assertEquals(listOf(25), found(SpeciesFilter.ALL, "25"))
        assertEquals(listOf(25), found(SpeciesFilter.ALL, "#025"))
        assertEquals(emptyList<Int>(), found(SpeciesFilter.MISSING, "pikachu"))
    }
}
