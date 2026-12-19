package fr.pepite.app.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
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
import androidx.compose.material.icons.rounded.CatchingPokemon
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.StatusPill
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
    onOpenShare: () -> Unit,
    onOpenWishlist: () -> Unit = {},
    onOpenDuplicates: () -> Unit = {},
    onOpenPokedex: () -> Unit = {},
    onReplayTutorial: () -> Unit = {}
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
    var toolQuery by rememberSaveable { mutableStateOf("") }
    val themeContext = LocalContext.current
    var revealStyle by remember { mutableStateOf(loadRevealStyle(themeContext)) }
    var showRevealPreview by remember { mutableStateOf(false) }

    // Le menu est une liste d'entrées : la recherche filtre sur le titre, le sous-titre et des mots-clés.
    val entries = listOf(
        ToolEntry(ToolSection.COLLECTION, stringResource(R.string.wishlist), stringResource(R.string.tools_wishlist_subtitle), "souhaits wishlist envies", Icons.Rounded.FavoriteBorder, onClick = onOpenWishlist),
        ToolEntry(ToolSection.COLLECTION, stringResource(R.string.duplicates), stringResource(R.string.duplicates_subtitle), "doublons duplicates double", Icons.Rounded.ContentCopy, onClick = onOpenDuplicates),
        ToolEntry(ToolSection.COLLECTION, stringResource(R.string.national_pokedex), stringResource(R.string.tools_pokedex_subtitle), "pokedex espèces species", Icons.Rounded.CatchingPokemon, onClick = onOpenPokedex),
        ToolEntry(ToolSection.COLLECTION, stringResource(R.string.trade_mode_title), stringResource(R.string.trade_mode_subtitle), "échange trade qr", Icons.Rounded.SwapHoriz, onClick = { onToggleTradeRoom(true) }),
        ToolEntry(ToolSection.COLLECTION, stringResource(R.string.analytics_tool_title), stringResource(R.string.analytics_tool_subtitle), "analyse csv export import plus-value pnl", Icons.Rounded.Analytics, onClick = onOpenAnalytics),
        ToolEntry(ToolSection.COLLECTION, stringResource(R.string.share_collection), stringResource(R.string.share_tool_subtitle), "partager share lien", Icons.Rounded.Share, ObsidianPalette.Sky, onClick = onOpenShare),
        ToolEntry(
            ToolSection.MARKET,
            stringResource(R.string.price_alerts),
            if (activeAlertCount > 0) pluralStringResource(R.plurals.tools_active_alerts, activeAlertCount, activeAlertCount) else stringResource(R.string.tools_alerts_hint),
            "alerte notification prix seuil",
            Icons.Rounded.NotificationsActive,
            onClick = onOpenAlerts
        ),
        ToolEntry(
            ToolSection.MARKET,
            stringResource(if (isSyncingPrices) R.string.prices_refreshing else R.string.tools_refresh_prices),
            stringResource(R.string.tools_prices_updated, priceFeedDate, catalogStats.totalCards.toInt(), catalogStats.totalSets.toInt()),
            "cotes prix actualiser mise à jour refresh",
            Icons.Rounded.Refresh,
            ObsidianPalette.TextPrimary,
            onClick = onSyncPrices
        ),
        ToolEntry(ToolSection.MARKET, stringResource(R.string.display_currency), selectedCurrency, "devise currency euro dollar yen", null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.display_currency), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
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
        },
        ToolEntry(
            ToolSection.ACCOUNT,
            stringResource(if (cloudConnected) R.string.tools_cloud_active else R.string.tools_cloud_free),
            cloudEmail ?: stringResource(R.string.tools_cloud_hint),
            "synchronisation sync cloud compte connexion sauvegarde",
            if (cloudConnected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
            if (cloudConnected) ObsidianPalette.Gain else ObsidianPalette.TextSecondary,
            onClick = onOpenCloud
        ),
        // Apparence : clair par défaut, sombre au choix ; le choix est mémorisé.
        ToolEntry(ToolSection.ACCOUNT, stringResource(R.string.appearance), "", "apparence thème sombre clair dark light mode", null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.appearance), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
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
        },
        // Animation quand le scanner trouve une carte : trois styles, avec un aperçu sans scanner.
        ToolEntry(ToolSection.ACCOUNT, stringResource(R.string.reveal_setting), "", "animation scanner carte trouvée effet holo éclat révélation", null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.reveal_setting),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianPalette.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        onClick = { showRevealPreview = true },
                        shape = RoundedCornerShape(50),
                        color = ObsidianPalette.AccentTint
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = ObsidianPalette.Accent, modifier = Modifier.size(16.dp))
                            Text(stringResource(R.string.reveal_try), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = ObsidianPalette.Accent)
                        }
                    }
                }
                RevealStylePicker(selected = revealStyle) {
                    revealStyle = it
                    saveRevealStyle(themeContext, it)
                }
            }
        },
        ToolEntry(ToolSection.ACCOUNT, stringResource(R.string.privacy_mode), stringResource(R.string.privacy_mode_help), "discret masquer valeur privacy", null) {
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
                        Text(stringResource(R.string.privacy_mode), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
                        Text(stringResource(R.string.privacy_mode_help), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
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
        },
        ToolEntry(ToolSection.ACCOUNT, stringResource(R.string.replay_tutorial), stringResource(R.string.replay_tutorial_subtitle), "tuto tutoriel aide prise en main onboarding", Icons.Rounded.School, ObsidianPalette.TextPrimary, onClick = onReplayTutorial)
    )
    val queryTerms = normalizeToolText(toolQuery).split(' ').filter { it.isNotBlank() }
    val visibleEntries = if (queryTerms.isEmpty()) entries else entries.filter { e ->
        val hay = normalizeToolText("${e.title} ${e.subtitle} ${e.keywords}")
        queryTerms.all { it in hay }
    }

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

        item {
            OutlinedTextField(
                value = toolQuery,
                onValueChange = { toolQuery = it },
                placeholder = { Text(stringResource(R.string.tools_search_hint), color = ObsidianPalette.TextMuted) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted) },
                trailingIcon = if (toolQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { toolQuery = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.clear), tint = ObsidianPalette.TextMuted)
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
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
        }

        if (visibleEntries.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.tools_no_match, toolQuery.trim()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianPalette.TextSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }

        ToolSection.entries.forEach { section ->
            val sectionEntries = visibleEntries.filter { it.section == section }
            if (sectionEntries.isNotEmpty()) {
                item(key = "section_${section.name}") {
                    SectionTitle(stringResource(section.titleRes))
                    Spacer(Modifier.height(8.dp))
                    HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                        Column {
                            sectionEntries.forEachIndexed { index, entry ->
                                if (index > 0) RowDivider()
                                val custom = entry.content
                                if (custom != null) {
                                    Box(Modifier.padding(14.dp)) { custom() }
                                } else {
                                    SettingsRow(
                                        icon = entry.icon ?: Icons.Rounded.ChevronRight,
                                        iconTint = entry.tint ?: ObsidianPalette.Accent,
                                        title = entry.title,
                                        subtitle = entry.subtitle,
                                        onClick = entry.onClick
                                    )
                                }
                            }
                        }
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

    if (showRevealPreview) {
        RevealPreviewDialog(
            initial = revealStyle,
            sampleCard = remember(tradeCards) { tradeCards.maxByOrNull { it.marketPriceEurCents ?: 0L } },
            onKeep = {
                revealStyle = it
                saveRevealStyle(themeContext, it)
            },
            onDismiss = { showRevealPreview = false }
        )
    }
}

private enum class ToolSection(val titleRes: Int) {
    COLLECTION(R.string.tools_section_my_collection),
    MARKET(R.string.tools_section_market),
    ACCOUNT(R.string.tools_section_profile)
}

/** Une entrée du menu Plus : une ligne cliquable, ou un réglage dessiné sur place (content). */
private class ToolEntry(
    val section: ToolSection,
    val title: String,
    val subtitle: String,
    val keywords: String,
    val icon: ImageVector?,
    val tint: Color? = null,
    val onClick: () -> Unit = {},
    val content: (@Composable () -> Unit)? = null
)

/** Minuscules sans accents, pour chercher « reglage » comme « Réglage ». */
private fun normalizeToolText(text: String): String =
    java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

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
