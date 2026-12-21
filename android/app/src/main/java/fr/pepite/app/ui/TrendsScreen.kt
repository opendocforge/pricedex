package fr.pepite.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.PriceFeedClient
import fr.pepite.app.R
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiTrendGroup
import uniffi.pricedex_ffi.FfiTrendItem
import uniffi.pricedex_ffi.PriceDexEngine
import kotlin.math.abs

private val TREND_FAMILIES = listOf(
    "cards" to R.string.trend_family_cards,
    "etb" to R.string.trend_family_etb,
    "displays" to R.string.trend_family_displays,
    "sealed" to R.string.trend_family_sealed
)

/**
 * Onglet « Tendances » : les plus fortes hausses et baisses de prix des 7 ou 30 derniers jours,
 * par famille (cartes, ETB, displays, autres scellés). Le fichier `trends.json` est calculé
 * chaque jour par le flux de prix à partir de l'historique des cotes Cardmarket.
 */
@Composable
internal fun TrendsScreen(
    engine: PriceDexEngine,
    onOpenCard: (String) -> Unit,
    onOpenSealed: (String) -> Unit
) {
    var groups by remember { mutableStateOf<List<FfiTrendGroup>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var family by rememberSaveable { mutableStateOf("cards") }
    var windowDays by rememberSaveable { mutableIntStateOf(7) }
    var showRisers by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(reloadKey) {
        loading = true
        val json = PriceFeedClient.fetchFeedFile("trends.json", maxAgeMs = if (reloadKey > 0) 0L else 30 * 60_000L)
        val parsed = json?.let { runCatching { onEngine { engine.parseTrends(it) } }.getOrNull() }
        if (parsed != null) groups = parsed
        loading = false
    }

    val group = groups?.firstOrNull { it.family == family && it.windowDays.toInt() == windowDays }
    val items = if (showRisers) group?.risers.orEmpty() else group?.fallers.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(
            stringResource(R.string.tab_trends),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            color = ObsidianPalette.TextPrimary
        )
        Text(
            stringResource(R.string.trends_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = ObsidianPalette.TextMuted
        )
        Spacer(Modifier.height(12.dp))

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(TREND_FAMILIES) { (code, label) ->
                val active = family == code
                Surface(
                    onClick = { family = code },
                    shape = RoundedCornerShape(9.dp),
                    color = if (active) ObsidianPalette.Accent else ObsidianPalette.Surface,
                    border = if (active) null else BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Text(
                        text = stringResource(label),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) ObsidianPalette.OnAccent else ObsidianPalette.TextSecondary,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Segmented(
                options = listOf(true to stringResource(R.string.trends_risers), false to stringResource(R.string.trends_fallers)),
                selected = showRisers,
                onSelect = { showRisers = it },
                modifier = Modifier.weight(1.4f)
            )
            Segmented(
                options = listOf(7 to stringResource(R.string.trends_window_7), 30 to stringResource(R.string.trends_window_30)),
                selected = windowDays,
                onSelect = { windowDays = it },
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(10.dp))

        when {
            groups == null && loading -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.trends_loading), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
            }
            groups == null -> EmptyTrends(stringResource(R.string.trends_unavailable), onRetry = { reloadKey++ }, modifier = Modifier.weight(1f))
            items.isEmpty() -> EmptyTrends(stringResource(R.string.trends_empty), onRetry = null, modifier = Modifier.weight(1f))
            else -> LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(items, key = { it.catalogId }) { item ->
                    TrendRow(item) {
                        if (item.itemKind == "sealed") onOpenSealed(item.catalogId) else onOpenCard(item.catalogId)
                    }
                }
                item(key = "footer") {
                    Text(
                        text = stringResource(R.string.trends_footer),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> Segmented(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    HairlineCard(cornerRadius = 11.dp, modifier = modifier) {
        Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            options.forEach { (value, label) ->
                val active = value == selected
                Surface(
                    onClick = { onSelect(value) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    color = if (active) ObsidianPalette.SurfaceElevated else Color.Transparent,
                    border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null
                ) {
                    Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrendRow(item: FfiTrendItem, onClick: () -> Unit) {
    val context = LocalContext.current
    val up = item.deltaPercent >= 0f
    val color = if (up) ObsidianPalette.Gain else ObsidianPalette.Danger
    val sealed = item.itemKind == "sealed"
    val subtitle = if (sealed) item.sealedCategory?.let { sealedCategoryLabel(context, it) }.orEmpty() else item.subtitle
    HairlineCard(cornerRadius = 14.dp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick)) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CardArtworkImage(
                imageUrl = item.imageUrl ?: if (sealed) buildSealedArtworkUrl(item.catalogId) else null,
                cardName = item.name,
                cardNumber = if (sealed) "BOX" else "",
                thumbnail = true,
                compactPlaceholder = true,
                modifier = (if (sealed) Modifier.size(52.dp) else Modifier.width(44.dp).height(61.dp)).clip(RoundedCornerShape(6.dp))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    text = stringResource(R.string.trends_from_to, formatMoney(item.fromCents, "EUR"), formatMoney(item.toCents, "EUR")),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = ObsidianPalette.TextSecondary
                )
                if (!item.fromHistory) {
                    Text(stringResource(R.string.trends_momentum_basis), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, fontSize = 10.sp)
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    formatMoney(item.toCents, "EUR"),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.TextPrimary
                )
                Surface(shape = RoundedCornerShape(6.dp), color = if (up) ObsidianPalette.GainTint else ObsidianPalette.DangerTint) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            if (up) Icons.AutoMirrored.Rounded.TrendingUp else Icons.AutoMirrored.Rounded.TrendingDown,
                            contentDescription = null,
                            tint = color,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "${if (up) "+" else "−"}${String.format("%.1f", abs(item.deltaPercent))} %",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold,
                            color = color
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyTrends(message: String, onRetry: (() -> Unit)?, modifier: Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.AutoMirrored.Rounded.TrendingUp, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(32.dp))
        Spacer(Modifier.height(10.dp))
        Text(message, style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextSecondary)
        if (onRetry != null) {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.retry), color = ObsidianPalette.Accent) }
        }
    }
}
