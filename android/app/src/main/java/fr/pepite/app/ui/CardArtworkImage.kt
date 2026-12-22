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
 * - Automatic runtime fallback chain (FR -> EN, low -> high) if a CDN variant returns 404
 * - Clean Obsidian placeholder shown ONLY while loading or when unavailable (never bleeding through semi-transparent images)
 */
@Composable
fun CardArtworkImage(
    imageUrl: String?,
    cardName: String,
    cardNumber: String,
    modifier: Modifier = Modifier,
    imageAlpha: Float = 1f,
    thumbnail: Boolean = true,
    compactPlaceholder: Boolean = false
) {
    val candidates = remember(imageUrl, thumbnail) {
        cardImageCandidates(imageUrl, thumbnail)
    }
    var candidateIdx by remember(imageUrl, thumbnail) { mutableIntStateOf(0) }
    var imageLoaded by remember(imageUrl, thumbnail) { mutableStateOf(false) }
    var allFailed by remember(imageUrl, thumbnail) { mutableStateOf(candidates.isEmpty()) }

    val activeUrl = candidates.getOrNull(candidateIdx)
    val context = LocalContext.current

    Box(
        modifier = modifier.background(ObsidianPalette.SurfaceElevated),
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
            val request = remember(activeUrl) {
                ImageRequest.Builder(context)
                    .data(activeUrl)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = cardName,
                contentScale = ContentScale.Crop,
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

/** Adresses à essayer dans l'ordre : petite puis grande, français puis anglais. */
internal fun cardImageCandidates(rawUrl: String?, thumbnail: Boolean): List<String> {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return emptyList()

    val urls = LinkedHashSet<String>()
    val isTcgdex = trimmed.contains("assets.tcgdex.net/")
    if (isTcgdex && thumbnail && trimmed.endsWith("/high.webp")) {
        urls.add(trimmed.removeSuffix("/high.webp") + "/low.webp")
    }
    urls.add(trimmed)

    if (isTcgdex && trimmed.contains("/fr/")) {
        val enUrl = trimmed.replace("/fr/", "/en/")
        if (thumbnail && enUrl.endsWith("/high.webp")) {
            urls.add(enUrl.removeSuffix("/high.webp") + "/low.webp")
        }
        urls.add(enUrl)
    }

    if (isTcgdex && trimmed.endsWith("/high.webp")) {
        urls.add(trimmed.removeSuffix("/high.webp") + "/high.png")
        if (trimmed.contains("/fr/")) {
            urls.add(trimmed.replace("/fr/", "/en/").removeSuffix("/high.webp") + "/high.png")
        }
    }

    return urls.toList()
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

