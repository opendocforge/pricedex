package fr.pepite.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import uniffi.pricedex_ffi.FfiTrendGroup
import uniffi.pricedex_ffi.FfiTrendItem

/** Onglet Tendances : ni liste vide, ni 30 jours qui répète le 7 jours. */
@RunWith(RobolectricTestRunner::class)
class TrendsContentTest {
    @get:Rule
    val compose = createComposeRule()

    private fun item(id: String, name: String, delta: Float) = FfiTrendItem(
        itemKind = "card",
        catalogId = id,
        name = name,
        subtitle = "",
        imageUrl = null,
        sealedCategory = null,
        fromCents = 1_000L,
        toCents = 123_456L,
        deltaPercent = delta,
        fromHistory = true
    )

    private fun group(window: Int, risers: List<FfiTrendItem>, fallers: List<FfiTrendItem> = emptyList(), family: String = "cards") =
        FfiTrendGroup(family = family, windowDays = window.toUInt(), risers = risers, fallers = fallers)

    private fun show(groups: List<FfiTrendGroup>, onOpenCard: (String) -> Unit = {}) = compose.setContent {
        TrendsContent(groups = groups, loading = false, onRetry = {}, onOpenCard = onOpenCard, onOpenSealed = {})
    }

    @Test
    fun aMonthIdenticalToTheWeekIsNotOffered() {
        val up = listOf(item("a", "Arcanin", 12f))
        assertEquals(listOf(7), TrendChoices(listOf(group(7, up), group(30, up)), "cards").windows)
        val month = listOf(item("b", "Ronflex", 20f))
        assertEquals(listOf(7, 30), TrendChoices(listOf(group(7, up), group(30, month)), "cards").windows)
        assertEquals(listOf(30), TrendChoices(listOf(group(7, emptyList()), group(30, month)), "cards").windows)
        assertEquals(emptyList<Int>(), TrendChoices(emptyList(), "cards").windows)
    }

    @Test
    fun emptyListsAreHiddenAndTheRestIsShown() {
        var opened: String? = null
        show(listOf(group(7, risers = emptyList(), fallers = listOf(item("a", "Arcanin", -12f))))) { opened = it }
        compose.onNodeWithText("Arcanin").assertIsDisplayed()
        compose.onNodeWithText("Hausses").assertDoesNotExist()
        compose.onNodeWithText("30 j").assertDoesNotExist()
        compose.onNodeWithText("ETB").assertDoesNotExist()
        compose.onNodeWithText("Arcanin").performClick()
        assertEquals("a", opened)
    }

    @Test
    fun switchingToFallers() {
        show(listOf(group(7, listOf(item("a", "Arcanin", 12f)), listOf(item("b", "Ronflex", -8f)))))
        compose.onNodeWithText("Ronflex").assertDoesNotExist()
        compose.onNodeWithText("Baisses").performClick()
        compose.onNodeWithText("Ronflex").assertIsDisplayed()
    }

    @Test
    fun nothingAtAllSaysSo() {
        show(emptyList())
        compose.onNodeWithText("Pas encore assez", substring = true).assertIsDisplayed()
    }
}
