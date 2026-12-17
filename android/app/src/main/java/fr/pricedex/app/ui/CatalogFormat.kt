package fr.pricedex.app.ui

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

internal fun sealedCategoryLabel(code: String): String = when (code) {
    "booster_box" -> "Display Boosters"
    "elite_trainer_box" -> "Coffret Dresseur d'Élite (ETB)"
    "booster_bundle" -> "Bundle 6 Boosters"
    "collection_box" -> "Coffret Collection"
    "tin" -> "Pokébox / Tin"
    "blister" -> "Booster / Blister / Deck"
    "case" -> "Case Scellée"
    else -> "Produit Scellé"
}

internal fun formatCents(cents: Long): String = String.format("%.2f €", cents / 100.0)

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
    return String.format("%.2f %s", minorUnits / 100.0, sym)
}
