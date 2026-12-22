package fr.pepite.app

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import fr.pepite.app.ui.FollowedSet
import fr.pepite.app.ui.followedSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import uniffi.pricedex_ffi.FfiCardSet

/** Les widgets de l'écran d'accueil montrent ce que l'app leur a laissé. */
@RunWith(RobolectricTestRunner::class)
class WidgetsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun set(id: String, total: Int) =
        FfiCardSet(id, "pokemon", id, "Extension $id", id, "Série", total.toUInt(), null, null)

    private fun write(set: FollowedSet?, movers: List<WidgetMover>, privacy: Boolean = false) =
        WidgetSnapshot.write(context, "1 420,00 €", "+14,2 %", true, "Espèces 12 / 1025", "Cotes 22 déc.", privacy, set, movers)

    private fun shown(views: RemoteViews): View = views.apply(context, FrameLayout(context))
    private fun View.text(id: Int) = findViewById<TextView>(id).text.toString()
    private fun View.visible(id: Int) = findViewById<View>(id).visibility == View.VISIBLE

    @Test
    fun thePinnedSetComesFirstThenTheMostAdvancedUnfinishedOne() {
        val sets = listOf(set("a", 100), set("b", 50), set("c", 10), set("d", 200))
        val owned = mapOf("a" to 60, "b" to 40, "c" to 10)
        assertEquals("b", followedSet(null, sets, owned)?.id)
        assertEquals(FollowedSet("d", "Extension d", 0, 200), followedSet("d", sets, owned))
        assertEquals("b", followedSet("retirée", sets, owned)?.id)
        assertEquals("c", followedSet(null, sets, mapOf("c" to 10))?.id)
        assertNull(followedSet(null, sets, emptyMap()))
    }

    @Test
    fun theSetWidgetShowsProgress() {
        write(null, emptyList())
        val empty = shown(followedSetWidget(context))
        assertEquals(listOf(true, false), listOf(empty.visible(R.id.widget_set_empty), empty.visible(R.id.widget_set_content)))

        write(FollowedSet("sv3pt5", "151", 206, 207), emptyList())
        val view = shown(followedSetWidget(context))
        assertEquals("151", view.text(R.id.widget_set_name))
        assertEquals("99 %", view.text(R.id.widget_set_percent))
        assertEquals("206 / 207 cartes", view.text(R.id.widget_set_count))
        assertEquals(99, view.findViewById<ProgressBar>(R.id.widget_set_progress).progress)
    }

    @Test
    fun theMoversWidgetHidesAmountsInDiscreetMode() {
        val movers = listOf(WidgetMover("x", "Dracaufeu", "142,00 €", 12.4f), WidgetMover("y", "Pikachu", "9,20 €", -6.3f))
        write(null, movers)
        val view = shown(priceMoversWidget(context))
        assertEquals("142,00 €", view.text(R.id.widget_mover_1_price))
        assertEquals("−6,3 %", view.text(R.id.widget_mover_2_change).replace('\u00a0', ' '))
        assertEquals(listOf(false, false), listOf(view.visible(R.id.widget_mover_3), view.visible(R.id.widget_movers_empty)))

        write(null, movers, privacy = true)
        assertEquals("", shown(priceMoversWidget(context)).text(R.id.widget_mover_1_price))
        assertEquals("••••••", shown(portfolioWidget(context)).text(R.id.widget_value))

        write(null, emptyList())
        assertEquals(true, shown(priceMoversWidget(context)).visible(R.id.widget_movers_empty))
    }
}
