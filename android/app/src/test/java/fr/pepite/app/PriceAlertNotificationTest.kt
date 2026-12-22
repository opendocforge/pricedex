package fr.pepite.app

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import uniffi.pricedex_ffi.FfiTriggeredAlert

/** Une notification d'alerte dit le prix, le seuil, et ouvre la fiche de sa carte. */
@RunWith(RobolectricTestRunner::class)
class PriceAlertNotificationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun alert(id: String, card: String) = FfiTriggeredAlert(
        alertId = id,
        catalogId = card,
        direction = "below",
        thresholdCents = 130_000L,
        currentPriceCents = 123_456L,
        currency = "EUR",
        cardName = "Dracaufeu (4/102)"
    )

    @Test
    fun itNamesTheCardAndOpensIt() {
        val first = PriceAlertWorker.alertNotification(context, alert("a1", "pkmn-base1-4"))
        assertEquals("Dracaufeu (4/102)", first.extras.getString(Notification.EXTRA_TITLE))
        val text = first.extras.getCharSequence(Notification.EXTRA_TEXT).toString().replace('\u00a0', ' ').replace('\u202f', ' ')
        assertEquals("1 234,56 € : passée sous ton seuil de 1 300,00 €.", text)

        val second = PriceAlertWorker.alertNotification(context, alert("a2", "pkmn-base1-2"))
        fun target(n: Notification) = shadowOf(n.contentIntent).savedIntent.getStringExtra(MainActivity.EXTRA_OPEN_CARD)
        assertEquals("pkmn-base1-4", target(first))
        assertEquals("pkmn-base1-2", target(second))
        assertNotEquals(first.contentIntent, second.contentIntent)
    }
}
