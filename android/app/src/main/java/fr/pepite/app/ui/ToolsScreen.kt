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
import androidx.compose.material.icons.rounded.Pets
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
import uniffi.pricedex_ffi.FfiTradeItem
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
    tradeItems: List<FfiTradeItem>,
    tradeCards: List<FfiCard>,
    myTradeCards: List<FfiCard>,
    tradeHistory: List<FfiTradeRecord>,
    onToggleTradeRoom: (Boolean) -> Unit,
    onAddTradeItem: (String, FfiCard) -> Unit,
    onRemoveTradeItem: (String) -> Unit,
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
        TradeRoomScreen(
            engine = engine,
            balance = tradeBalance,
            items = tradeItems,
            qrUri = tradeQrUri,
            defaultCards = tradeCards,
            myCards = myTradeCards,
            history = tradeHistory,
            onBack = { onToggleTradeRoom(false) },
            onAddItem = onAddTradeItem,
            onRemoveItem = onRemoveTradeItem,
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
        ToolEntry(ToolSection.COLLECTION, stringResource(R.string.national_pokedex), stringResource(R.string.tools_pokedex_subtitle), "pokedex espèces species", Icons.Rounded.Pets, onClick = onOpenPokedex),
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
        item {
            Text(
                text = stringResource(R.string.trademark_notice),
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.TextMuted,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }

    if (showRevealPreview) {
        RevealPreviewDialog(
            initial = revealStyle,
            sampleCard = remember(myTradeCards, tradeCards) { (myTradeCards.firstOrNull() ?: tradeCards.maxByOrNull { it.marketPriceEurCents ?: 0L }) },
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
private fun appVersion(): String {
    val context = LocalContext.current
    return remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }
}
