package fr.pricedex.app.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.StatusPill
import kotlinx.coroutines.delay
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCatalogStats
import uniffi.pricedex_ffi.FfiTradeBalance
import uniffi.pricedex_ffi.FfiTradeRecord
import uniffi.pricedex_ffi.PriceDexEngine

@Composable
fun ToolsAndSettingsScreen(
    engine: PriceDexEngine,
    selectedCurrency: String,
    privacyMode: Boolean,
    cloudConnected: Boolean,
    cloudEmail: String?,
    priceFeedDate: String,
    isSyncingPrices: Boolean,
    activeAlertCount: Int,
    catalogStats: FfiCatalogStats,
    showTradeRoom: Boolean,
    tradeBalance: FfiTradeBalance,
    tradeQrUri: String?,
    tradeCards: List<FfiCard>,
    tradeHistory: List<FfiTradeRecord>,
    onToggleTradeRoom: (Boolean) -> Unit,
    onAddTradeItem: (String, FfiCard) -> Unit,
    onCompleteTrade: () -> Unit,
    onResetTrade: () -> Unit,
    onCurrencyChange: (String) -> Unit,
    onTogglePrivacy: () -> Unit,
    onSyncPrices: () -> Unit,
    onOpenCloud: () -> Unit,
    onOpenAnalytics: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenShare: () -> Unit
) {
    BackHandler(enabled = showTradeRoom) {
        onToggleTradeRoom(false)
    }

    if (showTradeRoom) {
        TradeRoomDetailScreen(
            engine = engine,
            balance = tradeBalance,
            qrUri = tradeQrUri,
            defaultCards = tradeCards,
            history = tradeHistory,
            onBack = { onToggleTradeRoom(false) },
            onAddItem = onAddTradeItem,
            onCompleteTrade = onCompleteTrade,
            onReset = onResetTrade
        )
        return
    }

    val currencies = listOf("EUR", "USD", "CHF", "GBP", "JPY", "CAD")

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.tools_caps),
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.Accent,
                    letterSpacing = 1.2.sp
                )
                Text(
                    text = stringResource(R.string.tab_more),
                    style = MaterialTheme.typography.headlineMedium,
                    color = ObsidianPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Section Outils Collectionneur
        item {
            SectionTitle(stringResource(R.string.tools_section_collector))
            Spacer(Modifier.height(8.dp))
            HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                Column {
                    SettingsRow(
                        icon = Icons.Rounded.SwapHoriz,
                        iconTint = ObsidianPalette.Accent,
                        title = stringResource(R.string.trade_mode_title),
                        subtitle = stringResource(R.string.trade_mode_subtitle),
                        onClick = { onToggleTradeRoom(true) }
                    )
                    RowDivider()
                    SettingsRow(
                        icon = Icons.Rounded.Analytics,
                        iconTint = ObsidianPalette.Accent,
                        title = stringResource(R.string.analytics_tool_title),
                        subtitle = stringResource(R.string.analytics_tool_subtitle),
                        onClick = onOpenAnalytics
                    )
                    RowDivider()
                    SettingsRow(
                        icon = Icons.Rounded.Share,
                        iconTint = ObsidianPalette.Sky,
                        title = stringResource(R.string.share_collection),
                        subtitle = stringResource(R.string.share_tool_subtitle),
                        onClick = onOpenShare
                    )
                    RowDivider()
                    SettingsRow(
                        icon = Icons.Rounded.NotificationsActive,
                        iconTint = ObsidianPalette.Accent,
                        title = stringResource(R.string.price_alerts),
                        subtitle = if (activeAlertCount > 0) pluralStringResource(R.plurals.tools_active_alerts, activeAlertCount, activeAlertCount) else stringResource(R.string.tools_alerts_hint),
                        onClick = onOpenAlerts
                    )
                }
            }
        }

        // Section Compte & Données
        item {
            SectionTitle(stringResource(R.string.tools_section_account))
            Spacer(Modifier.height(8.dp))
            HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                Column {
                    SettingsRow(
                        icon = if (cloudConnected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                        iconTint = if (cloudConnected) ObsidianPalette.Gain else ObsidianPalette.TextSecondary,
                        title = stringResource(if (cloudConnected) R.string.tools_cloud_active else R.string.tools_cloud_free),
                        subtitle = cloudEmail ?: stringResource(R.string.tools_cloud_hint),
                        onClick = onOpenCloud
                    )
                    RowDivider()
                    SettingsRow(
                        icon = Icons.Rounded.Refresh,
                        iconTint = ObsidianPalette.TextPrimary,
                        title = stringResource(if (isSyncingPrices) R.string.prices_refreshing else R.string.tools_refresh_prices),
                        subtitle = stringResource(R.string.tools_prices_updated, priceFeedDate, catalogStats.totalCards.toInt(), catalogStats.totalSets.toInt()),
                        onClick = onSyncPrices
                    )
                }
            }
        }

        // Section Affichage
        item {
            SectionTitle("Affichage")
            Spacer(Modifier.height(8.dp))
            HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.display_currency),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianPalette.TextPrimary
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(currencies) { cur ->
                                val active = cur == selectedCurrency
                                Surface(
                                    onClick = { onCurrencyChange(cur) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated,
                                    border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                                ) {
                                    Text(
                                        text = cur,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)

                    // Apparence : clair par défaut, sombre au choix ; le choix est mémorisé.
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.appearance),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianPalette.TextPrimary
                        )
                        val themeContext = LocalContext.current
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(false to R.string.appearance_light, true to R.string.appearance_dark).forEach { (dark, label) ->
                                val active = ObsidianPalette.isDark == dark
                                Surface(
                                    onClick = { ObsidianPalette.setDark(themeContext, dark) },
                                    shape = RoundedCornerShape(50),
                                    color = if (active) ObsidianPalette.Accent else ObsidianPalette.SurfaceElevated,
                                    modifier = Modifier.semantics { selected = active }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (dark) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                                            contentDescription = null,
                                            tint = if (active) ObsidianPalette.OnAccent else ObsidianPalette.TextSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = stringResource(label),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (active) ObsidianPalette.OnAccent else ObsidianPalette.TextSecondary,
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (privacyMode) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = null,
                                tint = if (privacyMode) ObsidianPalette.Accent else ObsidianPalette.TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.privacy_mode),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ObsidianPalette.TextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.privacy_mode_help),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianPalette.TextMuted
                                )
                            }
                        }
                        Switch(
                            checked = privacyMode,
                            onCheckedChange = { onTogglePrivacy() },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = ObsidianPalette.Background,
                                checkedTrackColor = ObsidianPalette.Accent
                            )
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = stringResource(R.string.tools_footer, appVersion(), catalogStats.hashedCards.toInt()),
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.TextMuted,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = ObsidianPalette.TextMuted,
        letterSpacing = 1.1.sp,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = ObsidianPalette.BorderSubtle,
        modifier = Modifier.padding(horizontal = 14.dp)
    )
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = iconTint.copy(alpha = 0.12f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.padding(8.dp).size(19.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = ObsidianPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = ObsidianPalette.TextMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun TradeRoomDetailScreen(
    engine: PriceDexEngine,
    balance: FfiTradeBalance,
    qrUri: String?,
    defaultCards: List<FfiCard>,
    history: List<FfiTradeRecord>,
    onBack: () -> Unit,
    onAddItem: (String, FfiCard) -> Unit,
    onCompleteTrade: () -> Unit,
    onReset: () -> Unit
) {
    val isBalanced = balance.imbalancePercent <= 5f
    val hasItems = balance.myTotalCents > 0L || balance.partnerTotalCents > 0L
    var confirmArmed by remember(balance.sessionId) { mutableStateOf(false) }
    var tradeQuery by remember { mutableStateOf("") }
    var visibleCards by remember(defaultCards) { mutableStateOf(defaultCards.take(30)) }
    LaunchedEffect(tradeQuery, defaultCards) {
        val q = tradeQuery.trim()
        visibleCards = if (q.isEmpty()) {
            defaultCards.take(30)
        } else {
            delay(150)
            onEngine { runCatching { engine.searchCards(q, 25u) }.getOrDefault(emptyList()) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    onClick = onBack,
                    shape = RoundedCornerShape(10.dp),
                    color = ObsidianPalette.Surface,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = ObsidianPalette.TextPrimary,
                        modifier = Modifier.padding(8.dp).size(18.dp)
                    )
                }
                Column {
                    Text(stringResource(R.string.trade_mode_caps), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
                    Text(stringResource(R.string.trade_room, balance.roomCode), style = MaterialTheme.typography.titleLarge, color = ObsidianPalette.TextPrimary)
                }
            }
            Surface(
                onClick = onReset,
                shape = RoundedCornerShape(10.dp),
                color = ObsidianPalette.Surface,
                border = BorderStroke(1.dp, ObsidianPalette.Border)
            ) {
                Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = ObsidianPalette.TextSecondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.reset), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextSecondary)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        HairlineCard(
            cornerRadius = 18.dp,
            borderColor = if (isBalanced) ObsidianPalette.Gain.copy(alpha = 0.6f) else ObsidianPalette.Accent.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.trade_my_side, fmtEur(balance.myTotalCents)), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
                        Text(stringResource(R.string.trade_partner_side, fmtEur(balance.partnerTotalCents)), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
                        Text(
                            stringResource(R.string.trade_gap, fmtEur(balance.deltaForMeCents), String.format("%.1f", balance.imbalancePercent)),
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianPalette.TextMuted
                        )
                        Spacer(Modifier.height(4.dp))
                        StatusPill(
                            text = balance.verdict,
                            textColor = if (isBalanced) ObsidianPalette.Gain else ObsidianPalette.Accent,
                            backgroundColor = if (isBalanced) ObsidianPalette.GainTint else ObsidianPalette.AccentTint
                        )
                    }
                    qrUri?.let { uri ->
                        Spacer(Modifier.width(12.dp))
                        QrCodeView(content = uri, size = 100.dp)
                    }
                }

                if (hasItems) {
                    Button(
                        onClick = {
                            if (confirmArmed) {
                                confirmArmed = false
                                onCompleteTrade()
                            } else {
                                confirmArmed = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (confirmArmed) ObsidianPalette.Gain else ObsidianPalette.Accent,
                            contentColor = ObsidianPalette.Background
                        )
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(if (confirmArmed) R.string.trade_confirm_transfer else R.string.trade_finalize),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = tradeQuery,
            onValueChange = { tradeQuery = it },
            placeholder = { Text(stringResource(R.string.search_trade_card_hint), color = ObsidianPalette.TextMuted, fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(19.dp)) },
            trailingIcon = if (tradeQuery.isNotEmpty()) {
                {
                    IconButton(onClick = { tradeQuery = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.clear), tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = ObsidianPalette.Surface,
                unfocusedContainerColor = ObsidianPalette.Surface,
                focusedBorderColor = ObsidianPalette.Accent,
                unfocusedBorderColor = ObsidianPalette.Border,
                focusedTextColor = ObsidianPalette.TextPrimary,
                unfocusedTextColor = ObsidianPalette.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            if (history.isNotEmpty() && tradeQuery.isBlank()) {
                item {
                    SectionTitle(stringResource(R.string.trade_history_title, history.size))
                }
                items(history.take(3), key = { it.id }) { rec ->
                    HairlineCard(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(stringResource(R.string.trade_room, rec.roomCode), style = MaterialTheme.typography.labelMedium, color = ObsidianPalette.Accent)
                                Text("${fmtEur(rec.myTotalCents)} ⇄ ${fmtEur(rec.partnerTotalCents)}", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.Gain)
                            }
                            Text(stringResource(R.string.trade_received, rec.partnerSummary), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.add_card_to_table), style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
            }

            items(visibleCards, key = { it.id }) { card ->
                HairlineCard(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${card.nameFr} · #${card.number}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(formatCompactEuroCents(card.marketPriceEurCents ?: 0L), style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = ObsidianPalette.Gain)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Surface(
                                onClick = { onAddItem("mine", card) },
                                shape = RoundedCornerShape(8.dp),
                                color = ObsidianPalette.Accent
                            ) {
                                Text(stringResource(R.string.me), modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = ObsidianPalette.OnAccent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            }
                            Surface(
                                onClick = { onAddItem("partner", card) },
                                shape = RoundedCornerShape(8.dp),
                                color = ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, ObsidianPalette.Border)
                            ) {
                                Text(stringResource(R.string.them), modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = ObsidianPalette.TextPrimary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun fmtEur(cents: Long): String = String.format("%.2f €", cents / 100.0)

@Composable
private fun appVersion(): String {
    val context = LocalContext.current
    return remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }
}
