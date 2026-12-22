package fr.pepite.app.ui

import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddAlert
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import androidx.core.content.ContextCompat
import fr.pepite.app.BuildConfig
import fr.pepite.app.PriceAlertWorker
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.PortfolioSparkline
import fr.pepite.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiPriceAlert
import uniffi.pricedex_ffi.FfiCardDetail
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiOwnedCopy
import uniffi.pricedex_ffi.PriceDexEngine

// Éléments de la fiche carte : liens marché, carte holo inclinable, provenance de la cote, rareté.

@Composable
internal fun MarketLinkChip(
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = ObsidianPalette.SurfaceElevated,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent, maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = accent, modifier = Modifier.size(12.dp))
        }
    }
}

@Composable
internal fun HoloTiltCardImage(
    imageUrl: String?,
    contentDescription: String,
    cardNumber: String = "",
    gilded: Boolean = false,
    onClick: () -> Unit = {}
) {
    val context = LocalContext.current
    var tiltX by remember { mutableFloatStateOf(0f) }
    var tiltY by remember { mutableFloatStateOf(0f) }

    DisposableEffect(context) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                tiltX = (tiltX * 0.8f) + ((-event.values[0] / 6f).coerceIn(-1f, 1f) * 0.2f)
                tiltY = (tiltY * 0.8f) + (((event.values[1] - 4f) / 6f).coerceIn(-1f, 1f) * 0.2f)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sm != null && accel != null) {
            sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { sm?.unregisterListener(listener) }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth(0.78f)
            .widthIn(max = 296.dp)
            .aspectRatio(63f / 88f)
            .clickable(onClick = onClick)
            .pointerInput(Unit) {
                detectDragGestures { _, drag ->
                    tiltX = (tiltX + drag.x / 180f).coerceIn(-1f, 1f)
                    tiltY = (tiltY + drag.y / 180f).coerceIn(-1f, 1f)
                }
            }
            .graphicsLayer {
                rotationY = tiltX * 14f
                rotationX = -tiltY * 10f
                cameraDistance = 14f * density
            }
            .clip(RoundedCornerShape(18.dp))
            .border(
                width = if (gilded) 3.dp else 1.dp,
                brush = if (gilded) Brush.linearGradient(GoldGradient) else Brush.linearGradient(listOf(ObsidianPalette.Accent.copy(alpha = 0.28f), ObsidianPalette.Accent.copy(alpha = 0.28f))),
                shape = RoundedCornerShape(18.dp)
            )
            .background(ObsidianPalette.SurfaceElevated)
            .drawWithContent {
                drawContent()
                val shiftX = (0.5f + tiltX * 0.55f) * size.width
                val shiftY = (0.5f + tiltY * 0.55f) * size.height
                val holoBrush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color(0x38D4AF6A), Color(0x4510B981), Color(0x3038BDF8), Color.Transparent),
                    start = Offset(shiftX - size.width * 0.5f, shiftY - size.height * 0.5f),
                    end = Offset(shiftX + size.width * 0.5f, shiftY + size.height * 0.5f)
                )
                drawRect(brush = holoBrush, blendMode = BlendMode.Screen)
            },
        contentAlignment = Alignment.Center
    ) {
        CardArtworkImage(
            imageUrl = imageUrl,
            cardName = contentDescription,
            cardNumber = cardNumber.ifBlank { "" },
            thumbnail = false,
            modifier = Modifier.fillMaxSize()
        )
    }
}

internal fun formatEuroCents(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    val abs = kotlin.math.abs(cents)
    return "$sign${String.format("%.2f €", abs / 100.0)}"
}

internal data class PriceProvenance(val text: String, val stale: Boolean)

/** « Cardmarket · tendance · relevé le 12/12/2026 » ; signale un prix de plus de 7 jours. */
internal fun priceProvenance(context: android.content.Context, source: String?, recordedAtIso: String?): PriceProvenance {
    val sourceLabel = when (source) {
        "cardmarket_trend" -> context.getString(R.string.source_cardmarket_trend)
        "cardmarket_floor_nm" -> context.getString(R.string.source_cardmarket_floor)
        "ebay_sold_avg" -> context.getString(R.string.source_ebay_sold)
        "tcgplayer_market" -> "TCGplayer · market"
        "mercari_jp" -> "Mercari JP"
        null -> return PriceProvenance(context.getString(R.string.no_price_recorded), stale = false)
        else -> source
    }
    val recordedAt = recordedAtIso?.let { runCatching { java.time.OffsetDateTime.parse(it) }.getOrNull() }
        ?: return PriceProvenance(sourceLabel, stale = false)
    val ageDays = java.time.Duration.between(recordedAt.toInstant(), java.time.Instant.now()).toDays()
    val date = recordedAt.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
    return if (ageDays > 7) {
        PriceProvenance(context.getString(R.string.price_recorded_on_stale, sourceLabel, date, ageDays), stale = true)
    } else {
        PriceProvenance(context.getString(R.string.price_recorded_on, sourceLabel, date), stale = false)
    }
}

/** Rang de rareté, d'après les libellés FR/EN/JP du catalogue. */
internal enum class RarityTier { UNKNOWN, COMMON, RARE, ULTRA, TOP }

internal fun rarityTier(rarity: String?): RarityTier {
    val r = rarity?.trim()?.lowercase().orEmpty()
    if (r.isEmpty() || r in setOf("inconnue", "japonaise", "none", "unconfirmed")) return RarityTier.UNKNOWN
    val top = listOf("spéciale", "special art", "hyper", "magnifique", "secret", "mega ultra", "gold")
    val ultra = listOf(
        "ultra", "double rare", "triple", "illustration rare", "art rare", "super rare", "shiny", "chromatique",
        "radiant", "radieux", "ace", "amazing", "prism", "high-tech", "legend", "lv.x", "vmax", "vstar",
        "holo rare v", "break", "shining", "kagayaku", "classic collection", "collection classique"
    )
    return when {
        top.any { it in r } -> RarityTier.TOP
        ultra.any { it in r } -> RarityTier.ULTRA
        "rare" in r || "holo" in r || "promo" in r -> RarityTier.RARE
        else -> RarityTier.COMMON
    }
}

private val GoldGradient = listOf(Color(0xFFF6E27A), Color(0xFFC9A227), Color(0xFF9C7A12), Color(0xFFF2D46B))

@Composable
internal fun RarityBadge(label: String, tier: RarityTier, modifier: Modifier = Modifier) {
    val gold = if (ObsidianPalette.isDark) Color(0xFFE6C25A) else Color(0xFF8A6A00)
    val (fg, bg, edge) = when (tier) {
        RarityTier.TOP -> Triple(gold, Color(0x26C9A227), Color(0xFFC9A227))
        RarityTier.ULTRA -> Triple(ObsidianPalette.Accent, ObsidianPalette.AccentTint, ObsidianPalette.Accent.copy(alpha = 0.4f))
        RarityTier.RARE -> Triple(ObsidianPalette.TextSecondary, ObsidianPalette.SurfaceElevated, ObsidianPalette.Border)
        else -> Triple(ObsidianPalette.TextMuted, ObsidianPalette.SurfaceElevated, ObsidianPalette.BorderSubtle)
    }
    Surface(shape = RoundedCornerShape(50), color = bg, border = BorderStroke(1.dp, edge), modifier = modifier) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (tier == RarityTier.TOP) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = fg, modifier = Modifier.size(13.dp))
            }
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** « Voir la version japonaise » : même illustration, autre impression. */
@Composable
internal fun OtherVersionRow(other: FfiCard, onClick: () -> Unit) {
    val japanese = other.setId.startsWith("pkmn-jp-")
    val setCode = if (japanese) other.setId.removePrefix("pkmn-jp-") else other.setId.removePrefix("pkmn-").uppercase()
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = ObsidianPalette.SurfaceElevated,
        border = BorderStroke(1.dp, ObsidianPalette.Border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardArtworkImage(
                imageUrl = other.imageUrl,
                cardName = other.nameFr,
                cardNumber = other.number,
                compactPlaceholder = true,
                modifier = Modifier.width(34.dp).aspectRatio(63f / 88f).clip(RoundedCornerShape(4.dp))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(if (japanese) R.string.see_japanese_version else R.string.see_french_version),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary
                )
                val sub = listOfNotNull(setCode, "#${other.number}", other.marketPriceEurCents?.let { formatEuroCents(it) }).joinToString(" · ")
                Text(sub, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, maxLines = 1)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = ObsidianPalette.TextMuted)
        }
    }
}

/** Pas du sélecteur d'alerte, adapté au niveau de prix. */
internal fun alertStepCents(cents: Long): Long = when {
    cents < 1_000 -> 50
    cents < 5_000 -> 100
    cents < 20_000 -> 500
    cents < 100_000 -> 1_000
    else -> 5_000
}

/** Seuil proposé : environ 10 % sous la cote, arrondi au pas. */
internal fun suggestedAlertThreshold(priceCents: Long): Long {
    val step = alertStepCents(priceCents)
    return ((priceCents * 9 / 10) / step * step).coerceAtLeast(step)
}

@Composable
internal fun QuickAlertCard(
    thresholdCents: Long,
    activeAlerts: List<FfiPriceAlert>,
    onThresholdChange: (Long) -> Unit,
    onCreate: () -> Unit,
    onDelete: (FfiPriceAlert) -> Unit
) {
    HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.quick_alert_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val step = alertStepCents(thresholdCents)
                StepperButton(Icons.Rounded.Remove, stringResource(R.string.quick_alert_lower)) {
                    onThresholdChange((thresholdCents - alertStepCents(thresholdCents - 1)).coerceAtLeast(step))
                }
                Text(
                    formatEuroCents(thresholdCents),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.TextPrimary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                StepperButton(Icons.Rounded.Add, stringResource(R.string.quick_alert_raise)) {
                    onThresholdChange(thresholdCents + step)
                }
                Button(
                    onClick = onCreate,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent)
                ) {
                    Text(stringResource(R.string.quick_alert_create), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            activeAlerts.forEach { alert ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(
                            if (alert.direction == "below") R.string.quick_alert_active_below else R.string.quick_alert_active_above,
                            formatEuroCents(alert.thresholdCents)
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = ObsidianPalette.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { onDelete(alert) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.remove), tint = ObsidianPalette.TextMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StepperButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = ObsidianPalette.Surface,
        border = BorderStroke(1.dp, ObsidianPalette.Border)
    ) {
        Icon(icon, contentDescription = description, tint = ObsidianPalette.TextPrimary, modifier = Modifier.padding(8.dp).size(18.dp))
    }
}

@Composable
internal fun CollapsibleSection(title: String, initiallyExpanded: Boolean, content: @Composable ColumnScope.() -> Unit) {
    var expanded by remember(title) { mutableStateOf(initiallyExpanded) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
            Icon(
                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = stringResource(if (expanded) R.string.section_collapse else R.string.section_expand),
                tint = ObsidianPalette.TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
        if (expanded) content()
    }
}

/** Ticket GitHub prérempli pour signaler une cote erronée. */
internal fun priceIssueUrl(context: Context, detail: FfiCardDetail, shownCents: Long): String {
    val card = detail.card
    val title = context.getString(R.string.price_issue_title, card.nameFr, card.number)
    val body = context.getString(
        R.string.price_issue_body,
        card.nameFr,
        card.id,
        formatEuroCents(shownCents),
        detail.priceSource ?: "-",
        detail.priceRecordedAtIso ?: "-",
        BuildConfig.VERSION_NAME
    )
    return "https://github.com/opendocforge/pricedex/issues/new?title=${Uri.encode(title)}&body=${Uri.encode(body)}"
}
