package fr.pepite.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.VitrineTone
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiPortfolioEntry
import uniffi.pricedex_ffi.FfiPriceChange
import uniffi.pricedex_ffi.FfiPriceConfidence
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.cardTone

// Ce que les trois styles montrent : les objets de la collection, leur variation, leur teinte.

/** Un objet de la collection, prêt à afficher. */
@Immutable
internal data class OwnedItem(
    val entry: FfiPortfolioEntry,
    val name: String,
    /** Numéro de la carte ; vide pour un scellé. */
    val number: String,
    val setId: String?,
    /** Extension d'une carte (avec sa note), ou type de scellé. */
    val subtitle: String,
    val imageUrl: String?,
    val change: FfiPriceChange?,
    private val quoteConfidence: FfiPriceConfidence? = null
) {
    val isCard: Boolean get() = entry.itemKind == "card"
    val isGraded: Boolean get() = entry.gradedLabel != null
    val title: String get() = if (entry.quantity > 1u) "$name ×${entry.quantity}" else name

    /** Celle de la carte brute ne dit rien d'une carte gradée, ni d'une reverse ou d'une 1re édition. */
    private val ownChange: FfiPriceChange? get() = change?.takeIf { !isGraded && !entry.otherVersion }

    /** Fiabilité de la cote ; inconnue pour une carte gradée ou une autre version. */
    val confidence: FfiPriceConfidence? get() = quoteConfidence?.takeIf { !isGraded && !entry.otherVersion }

    /** Variation relevée. */
    val deltaPercent: Float? get() = ownChange?.deltaPercent

    /** Mini-courbe, seulement avec au moins deux jours relevés. */
    val trend: List<Float> get() = ownChange?.points.orEmpty().map { it.toFloat() }.takeIf { it.size >= 2 }.orEmpty()
}

internal fun ownedItems(
    context: Context,
    entries: List<FfiPortfolioEntry>,
    cards: Map<String, FfiCard>,
    sealed: Map<String, FfiSealedProduct>,
    sets: List<FfiCardSet>,
    changes: Map<String, FfiPriceChange>
): List<OwnedItem> {
    val setNames = sets.associate { it.id to it.name }
    return entries.map { entry ->
        val card = if (entry.itemKind == "card") cards[entry.catalogId] else null
        val box = if (entry.itemKind != "card") sealed[entry.catalogId] else null
        OwnedItem(
            entry = entry,
            name = card?.name ?: box?.name ?: entry.catalogId,
            number = card?.number.orEmpty(),
            setId = card?.setId,
            subtitle = listOfNotNull(
                entry.gradedLabel,
                card?.let { setNames[it.setId] },
                box?.let { sealedCategoryLabel(context, it.category) }
            ).joinToString(", "),
            imageUrl = entry.imageUrl ?: card?.imageUrl ?: box?.let { sealedImageUrl(it.id) },
            change = changes[priceChangeKey(entry.itemKind, entry.catalogId)],
            quoteConfidence = card?.priceConfidence ?: box?.priceConfidence
        )
    }
}

internal fun priceChangeKey(itemKind: String, catalogId: String): String = "$itemKind:$catalogId"

/** « +12,4 % », « −2,1 % ». */
internal fun formatPercent(percent: Number): String {
    val value = percent.toDouble()
    val sign = if (abs(value) < 0.05) "" else if (value < 0) "−" else "+"
    return "$sign${String.format("%.1f", abs(value))} %"
}

/** « +86,23 € », « −4,10 € », « 0,00 € ». */
internal fun formatGain(cents: Long, currency: String): String {
    val sign = if (cents < 0) "−" else if (cents > 0) "+" else ""
    return sign + formatMoney(abs(cents), currency)
}

internal fun gainColor(value: Number): Color = when {
    value.toDouble() < 0 -> ObsidianPalette.Danger
    value.toDouble() > 0 -> ObsidianPalette.Gain
    else -> ObsidianPalette.TextMuted
}

/** Teintes des cartes déjà calculées, par adresse d'image ; lues par le style Vitrine. */
internal object CardTones {
    private val known = mutableStateMapOf<String, VitrineTone>()

    operator fun get(imageUrl: String?): VitrineTone? = imageUrl?.let { known[it] }

    /** Lit une petite version de l'image (souvent déjà en cache) et en tire la teinte. */
    suspend fun load(context: Context, imageUrl: String?): VitrineTone? {
        val key = imageUrl ?: return null
        known[key]?.let { return it }
        for (candidate in cardImageCandidates(key, thumbnail = true)) {
            val request = ImageRequest.Builder(context).data(candidate).size(72, 100).allowHardware(false).build()
            val drawable = (context.imageLoader.execute(request) as? SuccessResult)?.drawable ?: continue
            val tone = withContext(Dispatchers.Default) { toneOf(drawable.toBitmap(72, 100, Bitmap.Config.ARGB_8888)) }
            known[key] = tone
            return tone
        }
        return null
    }

    private fun toneOf(bitmap: Bitmap): VitrineTone {
        // Rouge, vert, bleu, opacité : l'ordre en mémoire du bitmap, lui, dépend de l'appareil.
        val argb = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val pixels = ByteArray(argb.size * 4)
        argb.forEachIndexed { i, p ->
            pixels[i * 4] = (p shr 16).toByte()
            pixels[i * 4 + 1] = (p shr 8).toByte()
            pixels[i * 4 + 2] = p.toByte()
            pixels[i * 4 + 3] = (p ushr 24).toByte()
        }
        val width = bitmap.width.toUInt()
        val light = cardTone(pixels, width, false)
        val dark = cardTone(pixels, width, true)
        return VitrineTone(opaque(light.ground), opaque(light.glow), opaque(dark.ground), opaque(dark.glow))
    }

    private fun opaque(rgb: UInt) = Color(0xFF000000L or rgb.toLong())
}
