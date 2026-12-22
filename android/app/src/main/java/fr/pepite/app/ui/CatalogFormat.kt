package fr.pepite.app.ui

import fr.pepite.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs a call to the Rust engine (blocking SQLite) on the IO dispatcher, so that screens
 * never query the database from the main thread.
 */
internal suspend fun <T> onEngine(block: () -> T): T = withContext(Dispatchers.IO) { block() }

/** Formatage des prix et des produits scellés, partagé par les écrans. */
internal fun sealedImageUrl(sealedId: String): String? {
    val tail = sealedId.substringAfterLast('-', "")
    return if (tail.length >= 4 && tail.all { it.isDigit() }) {
        "https://tcgplayer-cdn.tcgplayer.com/product/${tail}_in_400x400.jpg"
    } else null
}

internal fun sealedCategoryLabel(context: android.content.Context, code: String): String =
    context.getString(
        when (code) {
            "booster_box" -> R.string.sealed_booster_box
            "elite_trainer_box" -> R.string.sealed_etb
            "booster_bundle" -> R.string.sealed_bundle
            "collection_box" -> R.string.sealed_collection_box
            "tin" -> R.string.sealed_tin
            "blister" -> R.string.sealed_blister
            "case" -> R.string.sealed_case
            else -> R.string.sealed_other
        }
    )

/** « 1 234,56 € » : tous les montants en euros affichés passent par ici. */
internal fun formatCents(cents: Long): String = formatMoney(cents, "EUR")

internal fun formatMoney(minorUnits: Long, currency: String, hidden: Boolean = false): String {
    if (hidden) return "••••••"
    if (currency == "JPY") return String.format("%,d ¥", minorUnits)
    val sym = when (currency) {
        "USD" -> "$"
        "GBP" -> "£"
        "CHF" -> "CHF"
        "CAD" -> "CA$"
        else -> "€"
    }
    return String.format("%,.2f %s", minorUnits / 100.0, sym)
}
