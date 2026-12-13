package fr.pricedex.app

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ShowChart
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.pricedex.app.ui.AnalyticsCsvSheet
import fr.pricedex.app.ui.BinderGridScreen
import fr.pricedex.app.ui.CardDetailSheet
import fr.pricedex.app.ui.CloudSyncSheet
import fr.pricedex.app.ui.PriceAlertsSheet
import fr.pricedex.app.ui.QrCodeView
import fr.pricedex.app.ui.ScannerScreen
import fr.pricedex.app.ui.ShareCollectionSheet
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.PortfolioSparkline
import fr.pricedex.app.ui.theme.PriceDexObsidianTheme
import fr.pricedex.app.ui.theme.StatusPill
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCatalogStats
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioPoint
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.FfiTradeBalance
import uniffi.pricedex_ffi.FfiTradeRecord
import uniffi.pricedex_ffi.FfiTriggeredAlert
import uniffi.pricedex_ffi.PriceDexEngine
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var engine: PriceDexEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.parseColor("#09090B")),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.parseColor("#0D0D11"))
        )

        val dbFile = File(filesDir, "pricedex.db")
        engine = PriceDexEngine(dbFile.absolutePath)
        mergeBundledCatalogOnce()
        applyBundledPricesIfNewer()
        PriceAlertWorker.schedulePeriodicCheck(this)

        setContent {
            PriceDexObsidianTheme {
                PriceDexRoot(engine = engine)
            }
        }
    }

    private fun mergeBundledCatalogOnce() {
        val marker = File(filesDir, ".catalog_v060_merged")
        if (marker.exists()) return
        try {
            val tmpSnapshot = File(cacheDir, "pricedex-catalog.db")
            assets.open("pricedex-catalog.db").use { input ->
                tmpSnapshot.outputStream().use { output -> input.copyTo(output) }
            }
            engine.mergeCatalogSnapshot(tmpSnapshot.absolutePath)
            tmpSnapshot.delete()
            marker.writeText("ok")
        } catch (_: Exception) {
            // Starter seed catalog remains active even if bundled asset is absent.
        }
    }

    private fun applyBundledPricesIfNewer() {
        try {
            val json = assets.open("prices.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            // Idempotent côté Rust : ignoré si un flux réseau plus récent est déjà appliqué.
            engine.applyPriceFeedJson(json)
        } catch (_: Exception) {
            // Live network sync will populate prices when online.
        }
    }
}

private data class NavDestination(val label: String, val icon: ImageVector)

@Composable
fun PriceDexRoot(engine: PriceDexEngine) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("pricedex_prefs", Context.MODE_PRIVATE) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedCurrency by remember { mutableStateOf(prefs.getString("currency", "EUR") ?: "EUR") }
    var privacyMode by remember { mutableStateOf(prefs.getBoolean("privacy_mode", false)) }
    var selectedCatalogGame by remember { mutableStateOf<String?>(null) }

    var portfolio by remember { mutableStateOf(engine.getPortfolioSummary(selectedCurrency, null)) }
    var analytics by remember { mutableStateOf(engine.getPortfolioAnalytics()) }
    var binders by remember { mutableStateOf(engine.listBinders()) }
    var sets by remember { mutableStateOf(engine.listSets()) }
    var alerts by remember { mutableStateOf(engine.checkTriggeredAlerts()) }
    var query by remember { mutableStateOf("") }
    var cards by remember { mutableStateOf(engine.searchCardsByGame("", null, 80u)) }
    var sealedProducts by remember { mutableStateOf(engine.listSealedProducts()) }
    var trade by remember { mutableStateOf(engine.createTradeSession("EUR")) }
    var tradeQrUri by remember { mutableStateOf<String?>(null) }
    var tradeHistory by remember { mutableStateOf(engine.listTradeHistory()) }
    var priceFeedUpdatedAt by remember { mutableStateOf(engine.priceFeedUpdatedAt()) }
    var isSyncingPrices by remember { mutableStateOf(false) }
    var cloudSession by remember { mutableStateOf(CloudSyncClient.loadSession(context)) }
    var catalogStats by remember { mutableStateOf(engine.getCatalogStats()) }
    var showCloudSheet by remember { mutableStateOf(false) }
    var showAnalyticsSheet by remember { mutableStateOf(false) }
    var showAlertsSheet by remember { mutableStateOf(false) }
    var alertCardId by remember { mutableStateOf<String?>(null) }
    var showShareSheet by remember { mutableStateOf(false) }
    var jumpBinderId by remember { mutableStateOf<String?>(null) }
    var selectedCardIdForDetail by remember { mutableStateOf<String?>(null) }
    var historyRevision by remember { mutableIntStateOf(0) }

    val cardIndex = remember(cards) { cards.associateBy { it.id } }

    fun pushWidgetSnapshot(
        summary: FfiPortfolioSummary,
        ana: FfiPortfolioAnalytics,
        cur: String,
        priv: Boolean,
        updatedIso: String?
    ) {
        val pos = summary.unrealizedPnlCents >= 0L
        PriceDexWidgetProvider.updateSnapshot(
            context = context,
            valueText = formatMoney(summary.totalMarketValueCents, cur, false),
            roiText = "${if (pos) "+" else ""}${String.format("%.1f", summary.roiPercent)} %",
            roiPositive = pos,
            pokedexText = "Pokédex ${ana.pokedexOwned} / ${ana.pokedexTotal}",
            updatedText = "Cotes ${PriceFeedClient.formatShortDate(updatedIso)}",
            privacyMode = priv
        )
    }

    fun refreshAll(
        cur: String = selectedCurrency,
        priv: Boolean = privacyMode,
        game: String? = selectedCatalogGame
    ) {
        val nextPortfolio = engine.getPortfolioSummary(cur, null)
        val nextAnalytics = engine.getPortfolioAnalytics()
        val nextUpdated = engine.priceFeedUpdatedAt()
        portfolio = nextPortfolio
        analytics = nextAnalytics
        catalogStats = engine.getCatalogStats()
        binders = engine.listBinders()
        sets = engine.listSets()
        alerts = engine.checkTriggeredAlerts()
        cards = engine.searchCardsByGame(query, game, 80u)
        sealedProducts = engine.listSealedProducts()
        tradeHistory = engine.listTradeHistory()
        priceFeedUpdatedAt = nextUpdated
        historyRevision++
        pushWidgetSnapshot(nextPortfolio, nextAnalytics, cur, priv, nextUpdated)
    }

    fun syncPricesNow() {
        if (isSyncingPrices) return
        scope.launch {
            isSyncingPrices = true
            try {
                val res = PriceFeedClient.syncFromNetwork(engine)
                priceFeedUpdatedAt = res.updatedAt
                if (res.updatedCards > 0) {
                    refreshAll()
                }
            } finally {
                isSyncingPrices = false
            }
        }
    }

    LaunchedEffect(Unit) {
        pushWidgetSnapshot(portfolio, analytics, selectedCurrency, privacyMode, priceFeedUpdatedAt)
        syncPricesNow()
        if (cloudSession.isLoggedIn) {
            val out = CloudSyncClient.syncCollection(context, engine, cloudSession)
            cloudSession = out.session
            if (out.ok && out.mergedLocal > 0) {
                refreshAll()
            }
        }
    }

    val destinations = remember {
        listOf(
            NavDestination("Portfolio", Icons.Rounded.ShowChart),
            NavDestination("Classeur", Icons.Rounded.GridView),
            NavDestination("Scanner", Icons.Rounded.QrCodeScanner),
            NavDestination("Catalogue", Icons.Rounded.Search),
            NavDestination("Échange", Icons.Rounded.SwapHoriz)
        )
    }

    Scaffold(
        containerColor = ObsidianPalette.Background,
        bottomBar = {
            Column {
                HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)
                NavigationBar(
                    containerColor = ObsidianPalette.NavBackground,
                    tonalElevation = 0.dp
                ) {
                    destinations.forEachIndexed { idx, dest ->
                        val selected = selectedTab == idx
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                if (idx == 0) refreshAll()
                                if (idx != 1) jumpBinderId = null
                                selectedTab = idx
                            },
                            icon = {
                                Icon(
                                    imageVector = dest.icon,
                                    contentDescription = dest.label,
                                    modifier = Modifier.size(22.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = dest.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = ObsidianPalette.Emerald,
                                selectedTextColor = ObsidianPalette.EmeraldBright,
                                unselectedIconColor = ObsidianPalette.TextMuted,
                                unselectedTextColor = ObsidianPalette.TextMuted,
                                indicatorColor = ObsidianPalette.EmeraldTint
                            )
                        )
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .background(ObsidianPalette.Background)
        ) {
            when (selectedTab) {
                0 -> ObsidianPortfolioScreen(
                    engine = engine,
                    summary = portfolio,
                    analytics = analytics,
                    selectedCurrency = selectedCurrency,
                    privacyMode = privacyMode,
                    historyRevision = historyRevision,
                    binders = binders,
                    alerts = alerts,
                    cardLookup = cardIndex,
                    priceFeedDate = PriceFeedClient.formatShortDate(priceFeedUpdatedAt),
                    isSyncingPrices = isSyncingPrices,
                    cloudConnected = cloudSession.isLoggedIn,
                    onCurrencyChange = { nextCur ->
                        selectedCurrency = nextCur
                        prefs.edit().putString("currency", nextCur).apply()
                        refreshAll(cur = nextCur)
                    },
                    onTogglePrivacy = {
                        val nextPriv = !privacyMode
                        privacyMode = nextPriv
                        prefs.edit().putBoolean("privacy_mode", nextPriv).apply()
                        pushWidgetSnapshot(portfolio, analytics, selectedCurrency, nextPriv, priceFeedUpdatedAt)
                    },
                    onSyncPrices = { syncPricesNow() },
                    onOpenCloud = { showCloudSheet = true },
                    onOpenShare = { showShareSheet = true },
                    onOpenAnalytics = { showAnalyticsSheet = true },
                    onOpenAlerts = {
                        alertCardId = null
                        showAlertsSheet = true
                    },
                    onOpenBinder = { bid ->
                        jumpBinderId = bid
                        selectedTab = 1
                    },
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onRemoveEntry = { entryId ->
                        engine.removeCollectionEntry(entryId)
                        refreshAll()
                    },
                    onGoToCatalog = { selectedTab = 3 }
                )
                1 -> BinderGridScreen(
                    engine = engine,
                    sets = sets,
                    initialCustomBinderId = jumpBinderId,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onCollectionUpdated = { refreshAll() }
                )
                2 -> ScannerScreen(
                    engine = engine,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onCollectionUpdated = { refreshAll() },
                    onTradeQrScanned = { uri ->
                        trade = engine.importTradeQrUri(uri)
                        tradeQrUri = uri
                        selectedTab = 4
                    }
                )
                3 -> ObsidianCatalogScreen(
                    query = query,
                    selectedGame = selectedCatalogGame,
                    catalogStats = catalogStats,
                    cards = cards,
                    sealedProducts = sealedProducts,
                    onGameChange = { nextGame ->
                        selectedCatalogGame = nextGame
                        cards = engine.searchCardsByGame(query, nextGame, 80u)
                    },
                    onQueryChange = {
                        query = it
                        cards = engine.searchCardsByGame(it, selectedCatalogGame, 80u)
                    },
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onAddCard = { card, asPsa10 ->
                        engine.addCardToCollection(
                            FfiAddCardRequest(
                                catalogId = card.id,
                                binderId = "binder-default-151-fr",
                                language = "FR",
                                finish = "normal",
                                condition = if (asPsa10) "MT" else "NM",
                                gradedCompany = if (asPsa10) "PSA" else null,
                                gradedScore = if (asPsa10) 10.0f else null,
                                gradedCert = null,
                                quantity = 1u,
                                purchasePriceCents = card.marketPriceEurCents?.let { (it * 85L) / 100L },
                                purchaseCurrency = "EUR",
                                notes = null
                            )
                        )
                        refreshAll()
                    },
                    onAddSealed = { product ->
                        engine.addSealedToCollection(
                            FfiAddSealedRequest(
                                catalogId = product.id,
                                language = product.language,
                                quantity = 1u,
                                purchasePriceCents = product.marketPriceEurCents?.let { (it * 80L) / 100L },
                                purchaseCurrency = "EUR",
                                notes = null
                            )
                        )
                        refreshAll()
                    }
                )
                4 -> ObsidianTradeScreen(
                    balance = trade,
                    qrUri = tradeQrUri,
                    cards = cards,
                    history = tradeHistory,
                    onAddItem = { side, card ->
                        trade = engine.addTradeItem(
                            sessionId = trade.sessionId,
                            side = side,
                            catalogId = card.id,
                            displayName = "${card.nameFr} (${card.number})",
                            unitValueCents = card.marketPriceEurCents ?: 1000L,
                            quantity = 1u
                        )
                        tradeQrUri = engine.getTradeQrUri(trade.sessionId)
                    },
                    onCompleteTrade = {
                        engine.completeTradeSession(trade.sessionId)
                        trade = engine.createTradeSession("EUR")
                        tradeQrUri = null
                        refreshAll()
                    },
                    onReset = {
                        trade = engine.createTradeSession("EUR")
                        tradeQrUri = null
                    }
                )
            }

            if (showCloudSheet) {
                CloudSyncSheet(
                    engine = engine,
                    session = cloudSession,
                    onSessionChange = { cloudSession = it },
                    onCollectionSynced = { refreshAll() },
                    onDismiss = { showCloudSheet = false }
                )
            }

            if (showAnalyticsSheet) {
                AnalyticsCsvSheet(
                    engine = engine,
                    analytics = analytics,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onCollectionImported = { refreshAll() },
                    onDismiss = { showAnalyticsSheet = false }
                )
            }

            if (showAlertsSheet) {
                PriceAlertsSheet(
                    engine = engine,
                    initialCardId = alertCardId,
                    onAlertsChanged = { refreshAll() },
                    onDismiss = { showAlertsSheet = false }
                )
            }

            if (showShareSheet) {
                ShareCollectionSheet(
                    engine = engine,
                    summary = portfolio,
                    analytics = analytics,
                    currency = selectedCurrency,
                    cardLookup = cardIndex,
                    onDismiss = { showShareSheet = false }
                )
            }

            selectedCardIdForDetail?.let { detailId ->
                CardDetailSheet(
                    engine = engine,
                    cardId = detailId,
                    onCreateAlert = { cid ->
                        selectedCardIdForDetail = null
                        alertCardId = cid
                        showAlertsSheet = true
                    },
                    onCollectionChanged = { refreshAll() },
                    onDismiss = { selectedCardIdForDetail = null }
                )
            }
        }
    }
}

@Composable
private fun ObsidianPortfolioScreen(
    engine: PriceDexEngine,
    summary: FfiPortfolioSummary,
    analytics: FfiPortfolioAnalytics,
    selectedCurrency: String,
    privacyMode: Boolean,
    historyRevision: Int,
    binders: List<FfiBinder>,
    alerts: List<FfiTriggeredAlert>,
    cardLookup: Map<String, FfiCard>,
    priceFeedDate: String,
    isSyncingPrices: Boolean,
    cloudConnected: Boolean,
    onCurrencyChange: (String) -> Unit,
    onTogglePrivacy: () -> Unit,
    onSyncPrices: () -> Unit,
    onOpenCloud: () -> Unit,
    onOpenShare: () -> Unit,
    onOpenAnalytics: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenBinder: (String) -> Unit,
    onOpenCard: (String) -> Unit,
    onRemoveEntry: (String) -> Unit,
    onGoToCatalog: () -> Unit
) {
    var selectedRange by remember { mutableIntStateOf(1) }
    var showCurrencyMenu by remember { mutableStateOf(false) }
    val currencies = listOf("EUR", "USD", "CHF", "GBP", "JPY", "CAD")
    val ranges = listOf("7J" to 7u, "30J" to 30u, "90J" to 90u, "1A" to 365u)
    val historyPoints: List<FfiPortfolioPoint> = remember(selectedRange, selectedCurrency, historyRevision, summary.totalMarketValueCents) {
        runCatching { engine.getPortfolioHistoryInCurrency(ranges[selectedRange].second, selectedCurrency) }
            .getOrDefault(emptyList())
    }
    val curveByRange = remember(historyPoints, summary.totalMarketValueCents, selectedCurrency) {
        val divisor = if (selectedCurrency == "JPY") 1f else 100f
        val pts = historyPoints.map { it.marketValueCents / divisor }
        if (pts.size >= 2 && pts.any { it > 0f }) pts
        else listOf(0f, (summary.totalMarketValueCents / divisor).coerceAtLeast(1f))
    }

    val isPositive = summary.unrealizedPnlCents >= 0L
    val realizedInCurrency = remember(analytics.realizedProfitCents, selectedCurrency) {
        engine.convertEurCents(analytics.realizedProfitCents, selectedCurrency)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header patrimonial + sélecteur devise + Mode Discret + Partage + Alertes
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PATRIMOINE · COTES $priceFeedDate",
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted,
                        letterSpacing = 1.0.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box {
                            Surface(
                                onClick = { showCurrencyMenu = true },
                                shape = RoundedCornerShape(10.dp),
                                color = ObsidianPalette.Surface,
                                border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.5f))
                            ) {
                                Text(
                                    text = selectedCurrency,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ObsidianPalette.ChampagneGold,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            DropdownMenu(
                                expanded = showCurrencyMenu,
                                onDismissRequest = { showCurrencyMenu = false },
                                containerColor = ObsidianPalette.Surface
                            ) {
                                currencies.forEach { cur ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = cur,
                                                color = if (cur == selectedCurrency) ObsidianPalette.ChampagneGold else ObsidianPalette.TextPrimary,
                                                fontWeight = if (cur == selectedCurrency) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            showCurrencyMenu = false
                                            onCurrencyChange(cur)
                                        }
                                    )
                                }
                            }
                        }
                        Surface(
                            onClick = onTogglePrivacy,
                            shape = RoundedCornerShape(10.dp),
                            color = if (privacyMode) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                            border = BorderStroke(
                                1.dp,
                                if (privacyMode) ObsidianPalette.ChampagneGold.copy(alpha = 0.6f) else ObsidianPalette.Border
                            )
                        ) {
                            Icon(
                                imageVector = if (privacyMode) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Mode discret",
                                tint = if (privacyMode) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                                modifier = Modifier.padding(6.dp).size(16.dp)
                            )
                        }
                        Surface(
                            onClick = onOpenShare,
                            shape = RoundedCornerShape(10.dp),
                            color = ObsidianPalette.Surface,
                            border = BorderStroke(1.dp, ObsidianPalette.Border)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "Partager ma collection",
                                tint = ObsidianPalette.ChampagneGold,
                                modifier = Modifier.padding(6.dp).size(16.dp)
                            )
                        }
                        Surface(
                            onClick = onOpenCloud,
                            shape = RoundedCornerShape(10.dp),
                            color = ObsidianPalette.Surface,
                            border = BorderStroke(
                                1.dp,
                                if (cloudConnected) ObsidianPalette.Emerald.copy(alpha = 0.5f) else ObsidianPalette.Border
                            )
                        ) {
                            Icon(
                                imageVector = if (cloudConnected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                                contentDescription = "Compte & Synchro Cloud",
                                tint = if (cloudConnected) ObsidianPalette.Emerald else ObsidianPalette.TextSecondary,
                                modifier = Modifier.padding(6.dp).size(16.dp)
                            )
                        }
                        Surface(
                            onClick = onSyncPrices,
                            shape = RoundedCornerShape(10.dp),
                            color = ObsidianPalette.Surface,
                            border = BorderStroke(1.dp, ObsidianPalette.Border)
                        ) {
                            if (isSyncingPrices) {
                                CircularProgressIndicator(
                                    modifier = Modifier.padding(7.dp).size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = ObsidianPalette.ChampagneGold
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Actualiser les prix du marché",
                                    tint = ObsidianPalette.TextSecondary,
                                    modifier = Modifier.padding(6.dp).size(16.dp)
                                )
                            }
                        }
                        Surface(
                            onClick = onOpenAlerts,
                            shape = RoundedCornerShape(10.dp),
                            color = ObsidianPalette.Surface,
                            border = BorderStroke(1.dp, ObsidianPalette.Border)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NotificationsNone,
                                contentDescription = "Alertes de prix",
                                tint = if (alerts.isNotEmpty()) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                                modifier = Modifier.padding(6.dp).size(16.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatMoney(summary.totalMarketValueCents, selectedCurrency, privacyMode),
                        style = MaterialTheme.typography.displaySmall,
                        color = ObsidianPalette.TextPrimary
                    )
                    StatusPill(
                        text = if (privacyMode) "Discret" else "${if (isPositive) "+" else ""}${String.format("%.1f", summary.roiPercent)} %",
                        textColor = if (privacyMode) ObsidianPalette.TextSecondary else if (isPositive) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger,
                        backgroundColor = if (privacyMode) ObsidianPalette.SurfaceElevated else if (isPositive) ObsidianPalette.EmeraldTint else ObsidianPalette.DangerTint
                    )
                }
            }
        }

        // Bannière alertes déclenchées (Or Champagne)
        if (alerts.isNotEmpty()) {
            item {
                HairlineCard(
                    cornerRadius = 14.dp,
                    borderColor = ObsidianPalette.ChampagneGold.copy(alpha = 0.5f),
                    backgroundColor = ObsidianPalette.ChampagneTint,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "${alerts.size} alerte(s) de cote déclenchée(s)",
                            style = MaterialTheme.typography.labelMedium,
                            color = ObsidianPalette.ChampagneGold,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        alerts.forEach { a ->
                            Text(
                                text = "${a.catalogId} · ${formatMoney(a.currentPriceCents, a.currency, privacyMode)} (seuil ${formatMoney(a.thresholdCents, a.currency, privacyMode)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextPrimary
                            )
                        }
                    }
                }
            }
        }

        // Carte Courbe Boursière + Répartition 3 colonnes
        item {
            HairlineCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Plus-value latente",
                                style = MaterialTheme.typography.labelSmall,
                                color = ObsidianPalette.TextMuted
                            )
                            Text(
                                text = if (privacyMode) "••••••" else "${if (isPositive) "+" else ""}${formatMoney(summary.unrealizedPnlCents, selectedCurrency, false)}",
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                color = if (privacyMode) ObsidianPalette.TextSecondary else if (isPositive) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ranges.forEachIndexed { idx, (label, _) ->
                                val active = selectedRange == idx
                                Surface(
                                    onClick = { selectedRange = idx },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (active) ObsidianPalette.SurfaceElevated else Color.Transparent,
                                    border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null
                                ) {
                                    Text(
                                        text = label,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    PortfolioSparkline(
                        points = curveByRange,
                        lineColor = if (isPositive) ObsidianPalette.Emerald else ObsidianPalette.Danger,
                        modifier = Modifier.fillMaxWidth().height(78.dp)
                    )

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)
                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        AllocationColumn("Brutes", formatMoney(summary.singlesValueCents, selectedCurrency, privacyMode), ObsidianPalette.TextPrimary)
                        AllocationColumn("Gradées", formatMoney(summary.gradedValueCents, selectedCurrency, privacyMode), ObsidianPalette.ChampagneGold)
                        AllocationColumn("Scellé", formatMoney(summary.sealedValueCents, selectedCurrency, privacyMode), ObsidianPalette.TextPrimary)
                    }
                }
            }
        }

        // Barre KPI Collectionneur : Pokédex, Profit réalisé, Analyse P&L & CSV
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HairlineCard(
                    cornerRadius = 14.dp,
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("POKÉDEX", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${analytics.pokedexOwned} / ${analytics.pokedexTotal}",
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            color = ObsidianPalette.ChampagneGold,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                HairlineCard(
                    cornerRadius = 14.dp,
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("PROFIT RÉALISÉ", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                        Spacer(Modifier.height(2.dp))
                        val rpPos = realizedInCurrency >= 0L
                        Text(
                            text = if (privacyMode) "••••••" else "${if (rpPos) "+" else ""}${formatMoney(realizedInCurrency, selectedCurrency, false)}",
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            color = if (privacyMode) ObsidianPalette.TextSecondary else if (rpPos) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Surface(
                    onClick = onOpenAnalytics,
                    shape = RoundedCornerShape(14.dp),
                    color = ObsidianPalette.ChampagneTint,
                    border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.55f)),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Rounded.Analytics, contentDescription = null, tint = ObsidianPalette.ChampagneGold, modifier = Modifier.size(14.dp))
                            Text("P&L · CSV", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.ChampagneGold, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Analyser →",
                            style = MaterialTheme.typography.titleSmall,
                            color = ObsidianPalette.TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Indice de liquidité & Classeurs guidés
        if (binders.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Classeurs & Liquidité", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                    Text(
                        "Liquidité ${summary.averageLiquidityScore}/100",
                        style = MaterialTheme.typography.labelMedium,
                        color = ObsidianPalette.TextSecondary
                    )
                }
            }
            items(binders) { b ->
                HairlineCard(
                    cornerRadius = 14.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenBinder(b.id) }
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(b.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${b.ownedUnique} / ${b.totalTarget}",
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                color = ObsidianPalette.EmeraldBright
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(50))
                                .background(ObsidianPalette.SurfaceElevated)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth((b.completionPercent / 100f).coerceIn(0f, 1f))
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(50))
                                    .background(ObsidianPalette.Emerald)
                            )
                        }
                    }
                }
            }
        }

        // Section Positions
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Positions (${summary.entries.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = ObsidianPalette.TextPrimary
                )
                Text(
                    text = "${summary.totalItems} objets",
                    style = MaterialTheme.typography.labelMedium,
                    color = ObsidianPalette.TextMuted
                )
            }
        }

        if (summary.entries.isEmpty()) {
            item {
                HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Aucune position enregistrée",
                            style = MaterialTheme.typography.titleMedium,
                            color = ObsidianPalette.TextPrimary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Ajoute tes premières cartes depuis le Catalogue Multi-TCG ou le Scanner.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianPalette.TextSecondary
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = onGoToCatalog,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ObsidianPalette.Emerald,
                                contentColor = Color(0xFF042F1E)
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Explorer le Catalogue", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        } else {
            items(summary.entries, key = { it.entryId }) { entry ->
                val cardMeta = cardLookup[entry.catalogId]
                HairlineCard(
                    cornerRadius = 14.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (entry.itemKind == "card") onOpenCard(entry.catalogId)
                        }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!cardMeta?.imageUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = cardMeta?.imageUrl,
                                contentDescription = cardMeta?.nameFr,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .width(38.dp)
                                    .height(53.dp)
                                    .clip(RoundedCornerShape(6.dp))
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cardMeta?.let { "${it.nameFr} · ${it.number}" } ?: entry.catalogId,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "×${entry.quantity} · ${entry.liquidityLabel} (${entry.liquidityScore}/100)",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextMuted
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = formatMoney(entry.totalMarketValueCents, selectedCurrency, privacyMode),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = ObsidianPalette.TextPrimary
                            )
                            entry.unrealizedPnlCents?.let { pnl ->
                                Text(
                                    text = if (privacyMode) "•••" else "${if (pnl >= 0) "+" else ""}${formatMoney(pnl, selectedCurrency, false)}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = if (privacyMode) ObsidianPalette.TextMuted else if (pnl >= 0) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger
                                )
                            }
                        }
                        IconButton(
                            onClick = { onRemoveEntry(entry.entryId) },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Retirer",
                                tint = ObsidianPalette.TextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AllocationColumn(label: String, value: String, valueColor: Color) {
    Column {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = valueColor
        )
    }
}

@Composable
private fun ObsidianCatalogScreen(
    query: String,
    selectedGame: String?,
    catalogStats: FfiCatalogStats,
    cards: List<FfiCard>,
    sealedProducts: List<FfiSealedProduct>,
    onGameChange: (String?) -> Unit,
    onQueryChange: (String) -> Unit,
    onOpenCard: (String) -> Unit,
    onAddCard: (FfiCard, Boolean) -> Unit,
    onAddSealed: (FfiSealedProduct) -> Unit
) {
    var showSealed by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(
            text = "Catalogue · ${catalogStats.totalCards} cartes · ${catalogStats.totalSets} sets",
            style = MaterialTheme.typography.titleLarge,
            color = ObsidianPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(10.dp))

        // Segmented switch Cartes / Scellé
        HairlineCard(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(false to "Cartes (${cards.size})", true to "Produits scellés (${sealedProducts.size})").forEach { (sealedTab, title) ->
                    val active = showSealed == sealedTab
                    Surface(
                        onClick = { showSealed = sealedTab },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) ObsidianPalette.SurfaceElevated else Color.Transparent,
                        border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 8.dp)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (!showSealed) {
            val games = listOf<Pair<String?, String>>(
                null to "Tous",
                "pokemon" to "Pokémon",
                "one_piece" to "One Piece",
                "lorcana" to "Lorcana"
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(games) { (code, label) ->
                    val active = selectedGame == code
                    Surface(
                        onClick = { onGameChange(code) },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Dracaufeu, Luffy, Elsa, 199/165…", color = ObsidianPalette.TextMuted) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = ObsidianPalette.Surface,
                    unfocusedContainerColor = ObsidianPalette.Surface,
                    focusedBorderColor = ObsidianPalette.Emerald,
                    unfocusedBorderColor = ObsidianPalette.Border,
                    focusedTextColor = ObsidianPalette.TextPrimary,
                    unfocusedTextColor = ObsidianPalette.TextPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))

            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(cards, key = { it.id }) { card ->
                    HairlineCard(
                        cornerRadius = 14.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenCard(card.id) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (!card.imageUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = card.imageUrl,
                                    contentDescription = card.nameFr,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .width(54.dp)
                                        .height(75.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${card.nameFr} · ${card.number}",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${card.rarity} · ${card.illustrator ?: card.setId}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianPalette.TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                card.marketPriceEurCents?.let {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "${formatCents(it)} · ${card.sales30d} ventes/30j",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                        color = ObsidianPalette.EmeraldBright
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Surface(
                                        onClick = { onAddCard(card, false) },
                                        shape = RoundedCornerShape(9.dp),
                                        color = ObsidianPalette.Emerald
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Rounded.Add, contentDescription = null, tint = Color(0xFF042F1E), modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text("NM", color = Color(0xFF042F1E), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Surface(
                                        onClick = { onAddCard(card, true) },
                                        shape = RoundedCornerShape(9.dp),
                                        color = ObsidianPalette.ChampagneTint,
                                        border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.6f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Rounded.WorkspacePremium, contentDescription = null, tint = ObsidianPalette.ChampagneGold, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text("PSA 10", color = ObsidianPalette.ChampagneGold, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(sealedProducts) { product ->
                    HairlineCard(cornerRadius = 14.dp, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(product.nameFr, style = MaterialTheme.typography.titleMedium)
                                Text("EAN : ${product.eanBarcode ?: "—"}", style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
                                product.marketPriceEurCents?.let {
                                    Text(formatCents(it), color = ObsidianPalette.EmeraldBright, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            Button(
                                onClick = { onAddSealed(product) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ObsidianPalette.Emerald,
                                    contentColor = Color(0xFF042F1E)
                                ),
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("+1", fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ObsidianTradeScreen(
    balance: FfiTradeBalance,
    qrUri: String?,
    cards: List<FfiCard>,
    history: List<FfiTradeRecord>,
    onAddItem: (String, FfiCard) -> Unit,
    onCompleteTrade: () -> Unit,
    onReset: () -> Unit
) {
    val isBalanced = balance.imbalancePercent <= 5f
    val hasItems = balance.myTotalCents > 0L || balance.partnerTotalCents > 0L
    var confirmArmed by remember(balance.sessionId) { mutableStateOf(false) }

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
            Column {
                Text("MODE ÉCHANGE · P2P", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.2.sp)
                Text("Salon ${balance.roomCode}", style = MaterialTheme.typography.headlineSmall, color = ObsidianPalette.TextPrimary)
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
                    Text("Reset", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextSecondary)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        HairlineCard(
            cornerRadius = 18.dp,
            borderColor = if (isBalanced) ObsidianPalette.Emerald.copy(alpha = 0.6f) else ObsidianPalette.ChampagneGold.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Mon côté : ${formatCents(balance.myTotalCents)}", style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
                        Text("Partenaire : ${formatCents(balance.partnerTotalCents)}", style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
                        Text(
                            "Écart : ${formatCents(balance.deltaForMeCents)} (${String.format("%.1f", balance.imbalancePercent)} %)",
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianPalette.TextMuted
                        )
                        Spacer(Modifier.height(4.dp))
                        StatusPill(
                            text = balance.verdict,
                            textColor = if (isBalanced) ObsidianPalette.EmeraldBright else ObsidianPalette.ChampagneGold,
                            backgroundColor = if (isBalanced) ObsidianPalette.EmeraldTint else ObsidianPalette.ChampagneTint
                        )
                    }
                    qrUri?.let { uri ->
                        Spacer(Modifier.width(12.dp))
                        QrCodeView(content = uri, size = 102.dp)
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
                            containerColor = if (confirmArmed) ObsidianPalette.Emerald else ObsidianPalette.ChampagneGold,
                            contentColor = ObsidianPalette.Background
                        )
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (confirmArmed) "Confirmer & transférer les cartes" else "Finaliser l'échange",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            if (history.isNotEmpty()) {
                item {
                    Text(
                        text = "JOURNAL DES ÉCHANGES (${history.size})",
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted,
                        letterSpacing = 1.sp
                    )
                }
                items(history.take(3), key = { it.id }) { rec ->
                    HairlineCard(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Salon ${rec.roomCode}", style = MaterialTheme.typography.labelMedium, color = ObsidianPalette.ChampagneGold)
                                Text(
                                    "${formatCents(rec.myTotalCents)} ⇄ ${formatCents(rec.partnerTotalCents)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ObsidianPalette.EmeraldBright
                                )
                            }
                            Text(
                                "Reçu : ${rec.partnerSummary}",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text("Ajouter une carte à la table", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
            }

            items(cards.take(30), key = { it.id }) { card ->
                HairlineCard(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(card.nameFr, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                formatCents(card.marketPriceEurCents ?: 0L),
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = ObsidianPalette.EmeraldBright
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Surface(
                                onClick = { onAddItem("mine", card) },
                                shape = RoundedCornerShape(8.dp),
                                color = ObsidianPalette.Emerald
                            ) {
                                Text(
                                    "Moi",
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    color = Color(0xFF042F1E),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Surface(
                                onClick = { onAddItem("partner", card) },
                                shape = RoundedCornerShape(8.dp),
                                color = ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, ObsidianPalette.Border)
                            ) {
                                Text(
                                    "Lui",
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    color = ObsidianPalette.TextPrimary,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatCents(cents: Long): String = String.format("%.2f €", cents / 100.0)

private fun formatMoney(minorUnits: Long, currency: String, hidden: Boolean = false): String {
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

