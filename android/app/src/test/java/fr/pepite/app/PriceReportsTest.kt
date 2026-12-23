package fr.pepite.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

/** Un signalement ne contient que la carte, le prix et ce que la personne a écrit. */
@RunWith(RobolectricTestRunner::class)
class PriceReportsTest {
    private val price = ReportedPrice("card", "pkmn-sv02-203", "Magicarpe", 40_623L, "cardmarket", "2026-12-23T13:44:00Z")

    @Test
    fun itSaysWhatIsWrongAndNothingElse() {
        val id = UUID.randomUUID()
        val sent = JSONObject(PriceReports.body(price, PriceReportReason.TOO_HIGH, 24_000L, "  vendue 240 € hier ", id))
        assertEquals(
            setOf("id", "item_kind", "catalog_id", "name", "reason", "shown_cents", "expected_cents", "source", "recorded_at", "comment", "app"),
            sent.keys().asSequence().toSet()
        )
        assertEquals(id.toString(), sent.getString("id"))
        assertEquals("too_high", sent.getString("reason"))
        assertEquals(24_000L, sent.getLong("expected_cents"))
        assertEquals("vendue 240 € hier", sent.getString("comment"))
    }

    @Test
    fun emptyFieldsAreLeftOut() {
        val sent = JSONObject(PriceReports.body(price.copy(shownCents = 0L, source = null, recordedAtIso = null), PriceReportReason.OTHER, null, "  "))
        listOf("shown_cents", "expected_cents", "source", "recorded_at", "comment").forEach { assertFalse(it, sent.has(it)) }
    }

    @Test
    fun aSleepingServerIsTriedAgain() {
        listOf(400, 413, 422).forEach { assertTrue("$it", PriceReports.isRefused(it)) }
        listOf(404, 408, 429, 500, 503).forEach { assertFalse("$it", PriceReports.isRefused(it)) }
    }
}
