package fr.pricedex.app.ui

import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddAlert
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pricedex.app.PriceAlertWorker
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiPriceAlert
import uniffi.pricedex_ffi.PriceDexEngine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PriceAlertsSheet(
    engine: PriceDexEngine,
    initialCardId: String? = null,
    onAlertsChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var alerts by remember { mutableStateOf<List<FfiPriceAlert>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<FfiCard>>(emptyList()) }
    var selectedCard by remember(initialCardId) { mutableStateOf<FfiCard?>(null) }
    LaunchedEffect(Unit) {
        alerts = onEngine { runCatching { engine.listPriceAlerts() }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(initialCardId) {
        val id = initialCardId ?: return@LaunchedEffect
        selectedCard = onEngine { runCatching { engine.getCardDetail(id).card }.getOrNull() }
    }
    LaunchedEffect(searchQuery) {
        val q = searchQuery
        if (q.length < 2) {
            searchResults = emptyList()
            return@LaunchedEffect
        }
        delay(150)
        searchResults = onEngine { runCatching { engine.searchCards(q, 6u) }.getOrDefault(emptyList()) }
    }
    var direction by remember { mutableStateOf("below") }
    var thresholdEurText by remember(selectedCard?.id) {
        val defaultEur = selectedCard?.marketPriceEurCents?.let { String.format("%.2f", it / 100.0) } ?: "100.00"
        mutableStateOf(defaultEur)
    }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        statusMsg = if (granted) {
            context.getString(R.string.alerts_notif_granted)
        } else {
            context.getString(R.string.alerts_notif_denied)
        }
    }

    suspend fun reload() {
        alerts = onEngine { runCatching { engine.listPriceAlerts() }.getOrDefault(emptyList()) }
        onAlertsChanged()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianPalette.Surface,
        contentColor = ObsidianPalette.TextPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = ObsidianPalette.Border) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.price_alerts_caps),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.ChampagneGold,
                        letterSpacing = 1.2.sp
                    )
                    Text(
                        text = stringResource(R.string.auto_monitoring),
                        style = MaterialTheme.typography.titleLarge,
                        color = ObsidianPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Surface(
                        onClick = { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        shape = RoundedCornerShape(10.dp),
                        color = ObsidianPalette.ChampagneTint,
                        border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.6f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = ObsidianPalette.ChampagneGold, modifier = Modifier.size(15.dp))
                            Text(stringResource(R.string.enable_push), fontSize = 11.sp, color = ObsidianPalette.ChampagneGold, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Création d'une alerte personnalisée
            HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.create_alert_caps), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)

                    if (selectedCard == null) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { q -> searchQuery = q },
                            placeholder = { Text(stringResource(R.string.search_card_alert_hint), color = ObsidianPalette.TextMuted) },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        searchResults.forEach { card ->
                            Surface(
                                onClick = {
                                    selectedCard = card
                                    searchResults = emptyList()
                                    searchQuery = ""
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = ObsidianPalette.Surface,
                                border = BorderStroke(1.dp, ObsidianPalette.Border),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("${card.nameFr} (${card.number})", fontSize = 13.sp, color = ObsidianPalette.TextPrimary)
                                    card.marketPriceEurCents?.let {
                                        Text(String.format("%.2f €", it / 100.0), fontSize = 12.sp, color = ObsidianPalette.EmeraldBright)
                                    }
                                }
                            }
                        }
                    } else {
                        val c = selectedCard!!
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${c.nameFr} · #${c.number}", fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
                                c.marketPriceEurCents?.let {
                                    Text(stringResource(R.string.current_price, String.format("%.2f €", it / 100.0)), fontSize = 12.sp, color = ObsidianPalette.EmeraldBright)
                                }
                            }
                            TextButton(onClick = { selectedCard = null }) {
                                Text(stringResource(R.string.change), fontSize = 12.sp, color = ObsidianPalette.ChampagneGold)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf("below" to stringResource(R.string.alert_dir_below), "above" to stringResource(R.string.alert_dir_above)).forEach { (code, label) ->
                            val active = direction == code
                            Surface(
                                onClick = { direction = code },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(9.dp),
                                color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.Surface,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                            ) {
                                Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                    Text(label, fontSize = 11.sp, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = thresholdEurText,
                            onValueChange = { thresholdEurText = it },
                            label = { Text(stringResource(R.string.target_threshold_eur)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            enabled = selectedCard != null,
                            onClick = {
                                val card = selectedCard ?: return@Button
                                val cents = thresholdEurText.replace(',', '.').toDoubleOrNull()?.let { (it * 100.0).toLong() } ?: return@Button
                                val dir = direction
                                scope.launch {
                                    val triggeredNow = runCatching {
                                        onEngine {
                                            engine.createPriceAlert(card.id, "FR", dir, cents, "EUR")
                                            engine.checkTriggeredAlerts()
                                        }
                                    }.getOrElse {
                                        statusMsg = context.getString(R.string.alert_not_created, it.message ?: it.javaClass.simpleName)
                                        return@launch
                                    }
                                    PriceAlertWorker.schedulePeriodicCheck(context)
                                    reload()
                                    val amount = String.format("%.2f €", cents / 100.0)
                                    statusMsg = context.getString(
                                        if (dir == "below") R.string.alert_active_below else R.string.alert_active_above,
                                        card.nameFr,
                                        amount
                                    )
                                    if (triggeredNow.any { it.catalogId == card.id }) {
                                        PriceAlertWorker.sendAlertNotification(
                                            context,
                                            context.getString(R.string.alert_reached_title, card.nameFr),
                                            context.getString(R.string.alert_reached_body, amount)
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.height(52.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ObsidianPalette.Emerald,
                                contentColor = ObsidianPalette.OnEmerald
                            )
                        ) {
                            Icon(Icons.Rounded.AddAlert, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.create), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (!statusMsg.isNullOrBlank()) {
                Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.EmeraldBright)
            }

            Text(
                text = "ALERTES ACTIVES (${alerts.size})",
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.TextMuted,
                letterSpacing = 1.sp
            )

            if (alerts.isEmpty()) {
                Text(
                    text = stringResource(R.string.no_alerts),
                    style = MaterialTheme.typography.bodySmall,
                    color = ObsidianPalette.TextSecondary
                )
            } else {
                alerts.forEach { a: FfiPriceAlert ->
                    HairlineCard(
                        backgroundColor = ObsidianPalette.SurfaceElevated,
                        borderColor = if (a.triggered) ObsidianPalette.ChampagneGold else ObsidianPalette.Border,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(a.cardName, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary, fontSize = 13.sp)
                                val op = if (a.direction == "above") "≥" else "≤"
                                val cur = a.currentPriceCents?.let { String.format("%.2f €", it / 100.0) } ?: "—"
                                Text(
                                    text = stringResource(R.string.alert_threshold_current, op, String.format("%.2f €", a.thresholdCents / 100.0), cur),
                                    fontSize = 11.sp,
                                    color = ObsidianPalette.TextSecondary
                                )
                                if (a.triggered) {
                                    StatusPill(
                                        text = stringResource(R.string.alert_threshold_reached),
                                        textColor = ObsidianPalette.ChampagneGold,
                                        backgroundColor = ObsidianPalette.ChampagneTint
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        runCatching { onEngine { engine.deletePriceAlert(a.alertId) } }
                                            .onFailure { statusMsg = context.getString(R.string.alert_delete_failed, it.message ?: it.javaClass.simpleName) }
                                        reload()
                                    }
                                }
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.delete), tint = ObsidianPalette.TextMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}
