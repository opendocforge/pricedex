package fr.pepite.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import uniffi.pricedex_ffi.FfiScanCandidate
import uniffi.pricedex_ffi.FfiSlabLabel

/** Scans enchaînés : jamais deux fois la même carte sans le vouloir, et tout peut être annulé. */
@RunWith(RobolectricTestRunner::class)
class ScanSessionTest {
    @get:Rule
    val compose = createComposeRule()

    private fun quad(x: Float) = listOf(Offset(x, 0f), Offset(x + 100f, 0f), Offset(x + 100f, 140f), Offset(x, 140f))

    @Test
    fun theLanguagePrintedOnTheCardWinsOverTheUsualOne() {
        fun found(id: String, language: String?) = FfiScanCandidate(id, "", "", 0.9f, true, null, "", language)
        val read = listOf(found("pkmn-base1-4", "DE"), found("pkmn-base1-5", null), found("pkmn-jp-SV2a-6", "JP"))
        assertEquals("DE", scannedLanguage("pkmn-base1-4", read, "FR"))
        // Une autre carte choisie à la main : la photo, elle, est toujours celle d'une carte allemande.
        assertEquals("DE", scannedLanguage("pkmn-xy1-1", read, "FR"))
        assertEquals("JP", scannedLanguage("pkmn-jp-SV2a-6", read, "FR"))
        assertEquals("EN", scannedLanguage("pkmn-base1-4", listOf(found("pkmn-base1-4", null)), "EN"))
        assertEquals("EN", scannedLanguage("pkmn-base1-4", listOf(found("pkmn-jp-SV2a-6", "JP")), "EN"))
    }

    @Test
    fun theCardJustAddedIsNotPhotographedAgain() {
        val gate = NextCardGate()
        assertFalse(gate.blocks(quad(50f), 400f, 0L))
        gate.arm()
        // La même carte, posée au même endroit, à quelques tremblements près.
        assertTrue(gate.blocks(quad(50f), 400f, 1_000L))
        assertTrue(gate.blocks(quad(58f), 400f, 5_000L))
        // Une image où le contour manque ne suffit pas.
        assertTrue(gate.blocks(null, 400f, 5_100L))
        assertTrue(gate.blocks(quad(52f), 400f, 5_200L))
        // Retirée pour de bon : la suivante peut être prise, même au même endroit.
        assertTrue(gate.blocks(null, 400f, 6_000L))
        assertFalse(gate.blocks(null, 400f, 6_400L))
        assertFalse(gate.blocks(quad(50f), 400f, 6_500L))
    }

    @Test
    fun aCardFarFromTheLastOneIsANewCard() {
        val gate = NextCardGate().apply { arm() }
        assertTrue(gate.blocks(quad(50f), 400f, 0L))
        assertFalse(gate.blocks(quad(200f), 400f, 100L))
    }

    private val cards = listOf(
        ScannedCard("e1", "c1", "Arcanin", "Reverse, FR, NM", null, 1, 1_250L),
        ScannedCard("e2", "c2", "Ronflex", "FR, NM", null, 2, 300L),
        ScannedCard("e3", "c3", "Mew", "JP, NM", null, 1, null)
    )

    @Test
    fun theStripCountsEveryCopyAndOffersToUndoTheLast() {
        assertEquals(4, cards.cardCount())
        assertEquals(1_850L, cards.totalCents())
        var undone = 0
        compose.setContent { Column { ScanSessionStrip(cards, onOpen = {}, onUndo = { undone++ }) } }
        compose.onNodeWithText("Mew").assertIsDisplayed()
        compose.onNodeWithText("Annuler").performClick()
        assertEquals(1, undone)
    }

    @Test
    fun anyScannedCardCanBeRemoved() {
        var removed: ScannedCard? = null
        compose.setContent { ScanSessionList(cards, onRemove = { removed = it }, onOpen = {}) }
        compose.onNodeWithText("Ronflex ×2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Retirer Arcanin").performClick()
        assertEquals("e1", removed?.entryId)
    }

    @Test
    fun theGradeReadOnTheLabelComesFirstAndCanBeCorrected() {
        val label = FfiSlabLabel("PSA", 9f, "91234567")
        assertEquals("PSA 9", label.toChoice().title)
        var chosen: SlabChoice? = label.toChoice()
        compose.setContent { SlabPicker(label, chosen, onChange = { chosen = it }) }
        compose.onNodeWithText("Carte gradée PSA, certificat 91234567").assertIsDisplayed()
        compose.onNodeWithText("9.5").performClick()
        assertEquals(SlabChoice("PSA", 9.5f, "91234567"), chosen)
        assertEquals("PSA 9.5", chosen?.title)
    }

    @Test
    fun anUnreadableGradeIsAskedFor() {
        val label = FfiSlabLabel("PCA", null, null)
        compose.setContent { SlabPicker(label, label.toChoice(), onChange = {}) }
        compose.onNodeWithText("Carte gradée PCA").assertIsDisplayed()
        compose.onNodeWithText("Note illisible sur la photo : choisis-la.").assertIsDisplayed()
    }
}
