package fr.pepite.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import uniffi.pricedex_ffi.FfiImportItem
import uniffi.pricedex_ffi.FfiImportMatch
import uniffi.pricedex_ffi.FfiImportRow

/** Import : rien d'incertain n'entre dans la collection sans que l'utilisateur ait désigné la carte. */
@RunWith(RobolectricTestRunner::class)
class CollectionImportTest {
    @get:Rule
    val compose = createComposeRule()

    private fun item(id: String, origin: String, owned: Boolean = false) =
        FfiImportItem(id, "card", "Salamèche", origin, null, "normal", "FR, NM", owned)

    private fun row(line: UInt, quality: FfiImportMatch, item: FfiImportItem?, others: List<FfiImportItem> = emptyList(), quantity: UInt = 1u) =
        FfiImportRow(line, "Salamèche, 4", quality, item, others, "FR", "NM", null, null, null, quantity, null, "EUR", null, null)

    private val rows = listOf(
        row(2u, FfiImportMatch.SURE, item("a", "151, 004/165"), quantity = 3u),
        row(3u, FfiImportMatch.SURE, item("b", "Set de Base, 46/102", owned = true)),
        row(4u, FfiImportMatch.CHECK, item("c", "Forces Temporelles, 4/162"), listOf(item("d", "Évolution Céleste, 4/203"))),
        row(5u, FfiImportMatch.CHECK, item("e", "151, 168/165")),
        row(6u, FfiImportMatch.NOT_FOUND, null)
    )

    @Test
    fun onlySureCardsNotAlreadyOwnedAreKeptAtFirst() {
        val review = ImportReview(rows)
        assertEquals(setOf(0), review.kept)
        assertEquals(3, review.cardCount)
        assertEquals(listOf(0, 1), review.lines(ImportStage.READY))
        assertEquals(listOf(2, 3), review.lines(ImportStage.CHECK))
        assertEquals(listOf(4), review.lines(ImportStage.MISSING))
        assertEquals(setOf(0, 1), review.toggle(1).kept)
    }

    @Test
    fun choosingACardSettlesItsLine() {
        val review = ImportReview(rows).let { it.choose(2, it.rows[2].candidates()[1]) }
        assertEquals(listOf(0, 1, 2), review.lines(ImportStage.READY))
        assertEquals(listOf("a", "d"), review.keptRows().map { it.item?.catalogId })
        val all = review.acceptAll()
        assertEquals(emptyList<Int>(), all.lines(ImportStage.CHECK))
        assertEquals(listOf("a", "d", "e"), all.keptRows().map { it.item?.catalogId })
    }

    @Test
    fun theScreenAddsWhatWasChosen() {
        var review by mutableStateOf(ImportReview(rows.drop(2)))
        var imported = 0
        compose.setContent {
            ImportReviewContent(review, busy = false, error = null, onChange = { review = it }, onRestart = {}, onImport = { imported = review.cardCount })
        }
        // Aucune ligne sûre : l'écran s'ouvre sur les lignes à vérifier, et rien n'est encore à ajouter.
        compose.onNodeWithText("Ajouter 0 carte").assertIsNotEnabled()
        compose.onNodeWithText("Ligne 4 : Salamèche, 4").assertIsDisplayed()
        compose.onNodeWithContentDescription("Choisir Salamèche, Évolution Céleste, 4/203").performClick()
        compose.onNodeWithText("Ajouter 1 carte").performClick()
        assertEquals(1, imported)
        assertEquals("d", review.keptRows().single().item?.catalogId)
        compose.onNodeWithText("Introuvables").performClick()
        compose.onNodeWithText("Ligne 6 : Salamèche, 4").assertIsDisplayed()
    }
}
