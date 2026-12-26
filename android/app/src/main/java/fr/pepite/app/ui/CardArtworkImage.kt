package fr.pepite.app.ui

import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import fr.pepite.app.ui.theme.ObsidianPalette

/**
 * Displays TCG card artwork with:
 * - Fast thumbnail resolution (`/low.webp` on TCGdex when `thumbnail = true`)
 * - Automatic runtime fallback chain (other languages, low -> high) if a CDN variant returns 404
 * - Clean Obsidian placeholder shown ONLY while loading or when unavailable (never bleeding through semi-transparent images)
 *
 * [product] : l'image est celle d'un produit scellé. Elle se montre entière et sans son fond blanc, au lieu de
 * remplir le cadre d'une carte.
 */
@Composable
fun CardArtworkImage(
    imageUrl: String?,
    cardName: String,
    cardNumber: String,
    modifier: Modifier = Modifier,
    imageAlpha: Float = 1f,
    thumbnail: Boolean = true,
    compactPlaceholder: Boolean = false,
    product: Boolean = false
) {
    val candidates = remember(imageUrl, thumbnail, product) {
        if (product) productPhotoCandidates(imageUrl, thumbnail) else cardImageCandidates(imageUrl, thumbnail)
    }
    var candidateIdx by remember(imageUrl, thumbnail) { mutableIntStateOf(0) }
    var imageLoaded by remember(imageUrl, thumbnail) { mutableStateOf(false) }
    var allFailed by remember(imageUrl, thumbnail) { mutableStateOf(candidates.isEmpty()) }

    val activeUrl = candidates.getOrNull(candidateIdx)
    val context = LocalContext.current

    Box(
        modifier = if (product && imageLoaded) modifier else modifier.background(ObsidianPalette.SurfaceElevated),
        contentAlignment = Alignment.Center
    ) {
        if (!imageLoaded) {
            if (compactPlaceholder) {
                Text(
                    text = cardNumber.substringBefore("/").take(6),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.Accent.copy(alpha = 0.7f),
                    maxLines = 1
                )
            } else {
                Column(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (cardNumber.isNotBlank()) {
                        Text(
                            text = cardNumber,
                            fontSize = if (thumbnail) 11.sp else 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = ObsidianPalette.Accent.copy(alpha = 0.72f),
                            maxLines = 1
                        )
                    }
                    Text(
                        text = cardName,
                        fontSize = if (thumbnail) 11.sp else 13.sp,
                        color = ObsidianPalette.TextSecondary,
                        maxLines = if (thumbnail) 2 else 3,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    if (!thumbnail && allFailed) {
                        Text(
                            text = stringResource(R.string.artwork_missing),
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianPalette.TextMuted
                        )
                    }
                }
            }
        }

        if (activeUrl != null && !allFailed) {
            val request = remember(activeUrl, product) {
                ImageRequest.Builder(context)
                    .data(activeUrl)
                    .crossfade(true)
                    .apply { if (product) transformations(ProductCutout) }
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = cardName,
                contentScale = if (product) ContentScale.Fit else ContentScale.Crop,
                onSuccess = { imageLoaded = true },
                onError = {
                    if (candidateIdx + 1 < candidates.size) {
                        candidateIdx += 1
                    } else {
                        allFailed = true
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (imageLoaded) imageAlpha else 0f)
            )
        }
    }
}

private val TCGDEX_IMAGE = Regex("^(https://assets\\.tcgdex\\.net/)([a-z]{2})(/.+)/high\\.webp$")

/** Adresses à essayer dans l'ordre : la langue demandée, puis l'anglais et le français ; petite puis grande. */
internal fun cardImageCandidates(rawUrl: String?, thumbnail: Boolean): List<String> {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return emptyList()
    val (host, language, card) = TCGDEX_IMAGE.find(trimmed)?.destructured ?: return listOf(trimmed)
    // Seules les cartes occidentales existent dans plusieurs langues sous la même adresse.
    val languages = if (language == "ja") listOf(language) else listOf(language, "en", "fr").distinct()
    val sizes = if (thumbnail) listOf("low.webp", "high.webp") else listOf("high.webp")
    return languages.flatMap { l -> sizes.map { "$host$l$card/$it" } } + languages.take(2).map { "$host$it$card/high.png" }
}

/**
 * Smart compact Euro formatter: avoids rounding 0.05 €–0.49 € cards to "0€".
 */
fun formatCompactEuroCents(cents: Long): String {
    if (cents <= 0L) return "—"
    val abs = kotlin.math.abs(cents)
    val sign = if (cents < 0L) "-" else ""
    return when {
        abs < 1_000L -> "$sign${String.format("%.2f €", abs / 100.0)}"
        abs < 10_000L -> "$sign${String.format("%.1f €", abs / 100.0)}"
        else -> "$sign${String.format("%,.0f €", abs / 100.0)}"
    }
}

