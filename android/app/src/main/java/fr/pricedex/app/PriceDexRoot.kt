package fr.pricedex.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pricedex.app.ui.AnalyticsCsvSheet
import fr.pricedex.app.ui.BinderGridScreen
import fr.pricedex.app.ui.CardDetailSheet
import fr.pricedex.app.ui.CloudSyncSheet
import fr.pricedex.app.ui.CollectionQuickJump
import fr.pricedex.app.ui.ObsidianPortfolioScreen
import fr.pricedex.app.ui.ObsidianSearchScreen
import fr.pricedex.app.ui.PriceAlertsSheet
import fr.pricedex.app.ui.QuickAddCardDialog
import fr.pricedex.app.ui.ScannerScreen
import fr.pricedex.app.ui.SealedDetailSheet
import fr.pricedex.app.ui.ShareCollectionSheet
import fr.pricedex.app.ui.ToolsAndSettingsScreen
import fr.pricedex.app.ui.formatMoney
import fr.pricedex.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCatalogStats
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.PriceDexEngine

private data class NavDestination(val label: String, val icon: ImageVector)

@Composable
fun PriceDexRoot(engine: PriceDexEngine) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("pricedex_prefs", Context.MODE_PRIVATE) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var selectedCurrency by remember { mutableStateOf(prefs.getString("currency", "EUR") ?: "EUR") }
    var privacyMode by remember { mutableStateOf(prefs.getBoolean("privacy_mode", false)) }
    var selectedCatalogGame by rememberSaveable { mutableStateOf<String?>(null) }

    var portfolio by remember {
        mutableStateOf(
            runCatching { engine.getPortfolioSummary(selectedCurrency, null) }.getOrElse {
                FfiPortfolioSummary(selectedCurrency, 0u, 0u, 0L, 0L, 0L, 0f, 0L, 0L, 0L, 0u, emptyList())
            }
        )
    }
    var analytics by remember {
        mutableStateOf(
            runCatching { engine.getPortfolioAnalytics() }.getOrElse {
                FfiPortfolioAnalytics(0L, 0u, 1025u, 0u, 0u, emptyList(), emptyList())
            }
        )
    }
    var sets by remember { mutableStateOf(runCatching { engine.listSets() }.getOrDefault(emptyList())) }
    var allAlerts by remember { mutableStateOf(runCatching { engine.listPriceAlerts() }.getOrDefault(emptyList())) }
    var query by rememberSaveable { mutableStateOf("") }
    var cards by remember { mutableStateOf(runCatching { engine.searchCardsByGame(query, selectedCatalogGame, 300u) }.getOrDefault(emptyList())) }
    var sealedProducts by remember { mutableStateOf(runCatching { engine.listSealedProducts() }.getOrDefault(emptyList())) }
    var trade by remember { mutableStateOf(engine.createTradeSession("EUR")) }
    var tradeQrUri by remember { mutableStateOf<String?>(null) }
    var tradeHistory by remember { mutableStateOf(runCatching { engine.listTradeHistory() }.getOrDefault(emptyList())) }
    var showTradeRoom by rememberSaveable { mutableStateOf(false) }
    var priceFeedUpdatedAt by remember { mutableStateOf(runCatching { engine.priceFeedUpdatedAt() }.getOrNull()) }
    var isSyncingPrices by remember { mutableStateOf(false) }
    var syncErrorMsg by remember { mutableStateOf<String?>(null) }
    var cloudSession by remember { mutableStateOf(CloudSyncClient.loadSession(context)) }
    var catalogStats by remember {
        mutableStateOf(
            runCatching { engine.getCatalogStats() }.getOrElse { FfiCatalogStats(0u, 0u, 0u, 0u) }
        )
    }

    var showCloudSheet by remember { mutableStateOf(false) }
    var showAnalyticsSheet by remember { mutableStateOf(false) }
    var showAlertsSheet by remember { mutableStateOf(false) }
    var alertCardId by remember { mutableStateOf<String?>(null) }
    var showShareSheet by remember { mutableStateOf(false) }
    var collectionJump by remember { mutableStateOf<CollectionQuickJump?>(null) }
    var selectedCardIdForDetail by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSealedIdForDetail by rememberSaveable { mutableStateOf<String?>(null) }
    var historyRevision by remember { mutableIntStateOf(0) }

    val cardIndex = remember(cards) { cards.associateBy { it.id } }
    val sealedIndex = remember(sealedProducts) { sealedProducts.associateBy { it.id } }
    val ownedBySet = remember(portfolio.entries, historyRevision) {
        val uniquePerSet = HashMap<String, MutableSet<String>>()
        portfolio.entries.forEach { e ->
            if (e.itemKind == "card") {
                val sid = runCatching { engine.getCardDetail(e.catalogId).card.setId }.getOrNull()
                if (sid != null) {
                    uniquePerSet.getOrPut(sid) { HashSet() }.add(e.catalogId)
                }
            }
        }
        uniquePerSet.mapValues { it.value.size }
    }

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
        runCatching {
            val nextPortfolio = engine.getPortfolioSummary(cur, null)
            val nextAnalytics = engine.getPortfolioAnalytics()
            val nextUpdated = engine.priceFeedUpdatedAt()
            portfolio = nextPortfolio
            analytics = nextAnalytics
            catalogStats = engine.getCatalogStats()
            sets = engine.listSets()
            allAlerts = runCatching { engine.listPriceAlerts() }.getOrDefault(emptyList())
            cards = engine.searchCardsByGame(query, game, 300u)
            sealedProducts = engine.listSealedProducts()
            tradeHistory = engine.listTradeHistory()
            priceFeedUpdatedAt = nextUpdated
            historyRevision++
            pushWidgetSnapshot(nextPortfolio, nextAnalytics, cur, priv, nextUpdated)
        }
    }

    fun syncPricesNow() {
        if (isSyncingPrices) return
        scope.launch {
            isSyncingPrices = true
            syncErrorMsg = null
            try {
                val res = PriceFeedClient.syncFromNetwork(engine)
                priceFeedUpdatedAt = res.updatedAt
                syncErrorMsg = res.error
                if (res.updatedCards > 0) refreshAll()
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
            if (out.ok && out.mergedLocal > 0) refreshAll()
        }
    }

    val destinations = remember {
        listOf(
            NavDestination("Accueil", Icons.AutoMirrored.Rounded.ShowChart),
            NavDestination("Collection", Icons.Rounded.GridView),
            NavDestination("Scanner", Icons.Rounded.QrCodeScanner),
            NavDestination("Recherche", Icons.Rounded.Search),
            NavDestination("Plus", Icons.Rounded.Tune)
        )
    }

    // Historique des onglets : « Retour » ramène à l'onglet précédent, sans recharger les données
    // (chaque modification appelle déjà refreshAll()).
    val tabHistory = remember { mutableStateListOf<Int>() }
    fun showTab(idx: Int) {
        if (idx != 1) collectionJump = null
        if (idx != 4) showTradeRoom = false
        selectedTab = idx
    }
    fun goToTab(idx: Int) {
        if (idx == selectedTab) return
        tabHistory.remove(selectedTab)
        tabHistory.add(selectedTab)
        tabHistory.remove(idx)
        showTab(idx)
    }

    BackHandler(enabled = tabHistory.isNotEmpty() || selectedTab != 0) {
        showTab(if (tabHistory.isNotEmpty()) tabHistory.removeAt(tabHistory.lastIndex) else 0)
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
                        val isScanner = idx == 2
                        NavigationBarItem(
                            selected = selected,
                            onClick = { goToTab(idx) },
                            icon = {
                                if (isScanner) {
                                    Surface(
                                        shape = CircleShape,
                                        color = if (selected) ObsidianPalette.Emerald else ObsidianPalette.ChampagneTint,
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) ObsidianPalette.Emerald else ObsidianPalette.ChampagneGold.copy(alpha = 0.7f)
                                        )
                                    ) {
                                        Icon(
                                            imageVector = dest.icon,
                                            contentDescription = dest.label,
                                            tint = if (selected) Color(0xFF042F1E) else ObsidianPalette.ChampagneGold,
                                            modifier = Modifier.padding(8.dp).size(20.dp)
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = dest.label,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            },
                            label = {
                                Text(
                                    text = dest.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected || isScanner) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = ObsidianPalette.Emerald,
                                selectedTextColor = ObsidianPalette.EmeraldBright,
                                unselectedIconColor = ObsidianPalette.TextMuted,
                                unselectedTextColor = if (isScanner) ObsidianPalette.ChampagneGold else ObsidianPalette.TextMuted,
                                indicatorColor = if (isScanner) Color.Transparent else ObsidianPalette.EmeraldTint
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
                    triggeredAlerts = allAlerts.filter { it.triggered },
                    cardLookup = cardIndex,
                    sealedLookup = sealedIndex,
                    priceFeedDate = PriceFeedClient.formatShortDate(priceFeedUpdatedAt),
                    isSyncingPrices = isSyncingPrices,
                    syncErrorMsg = syncErrorMsg,
                    onTogglePrivacy = {
                        val nextPriv = !privacyMode
                        privacyMode = nextPriv
                        prefs.edit().putBoolean("privacy_mode", nextPriv).apply()
                        pushWidgetSnapshot(portfolio, analytics, selectedCurrency, nextPriv, priceFeedUpdatedAt)
                    },
                    onSyncPrices = { syncPricesNow() },
                    onOpenAlerts = {
                        alertCardId = null
                        showAlertsSheet = true
                    },
                    onOpenAnalytics = { showAnalyticsSheet = true },
                    onOpenPokedex = {
                        goToTab(1)
                        collectionJump = CollectionQuickJump.POKEDEX
                    },
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onOpenSealed = { sealedId -> selectedSealedIdForDetail = sealedId },
                    onRemoveEntry = { entryId ->
                        engine.removeCollectionEntry(entryId)
                        refreshAll()
                    },
                    onGoToSearch = { goToTab(3) }
                )
                1 -> BinderGridScreen(
                    engine = engine,
                    sets = sets,
                    ownedBySet = ownedBySet,
                    refreshTrigger = historyRevision,
                    initialQuickJump = collectionJump,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onCollectionUpdated = { refreshAll() }
                )
                2 -> ScannerScreen(
                    engine = engine,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onOpenSealed = { sealedId -> selectedSealedIdForDetail = sealedId },
                    onCollectionUpdated = { refreshAll() },
                    onTradeQrScanned = { uri ->
                        trade = engine.importTradeQrUri(uri)
                        tradeQrUri = uri
                        goToTab(4)
                        showTradeRoom = true
                    }
                )
                3 -> {
                    var pendingAddCard by remember { mutableStateOf<FfiCard?>(null) }
                    ObsidianSearchScreen(
                        query = query,
                        selectedGame = selectedCatalogGame,
                        catalogStats = catalogStats,
                        cards = cards,
                        sealedProducts = sealedProducts,
                        onGameChange = { nextGame ->
                            selectedCatalogGame = nextGame
                            cards = runCatching { engine.searchCardsByGame(query, nextGame, 300u) }.getOrDefault(emptyList())
                        },
                        onQueryChange = {
                            query = it
                            cards = runCatching { engine.searchCardsByGame(it, selectedCatalogGame, 300u) }.getOrDefault(emptyList())
                        },
                        onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                        onOpenSealed = { sealedId -> selectedSealedIdForDetail = sealedId },
                        onQuickAddCard = { card -> pendingAddCard = card },
                        onAddSealed = { product, lang, qty, purchasePriceCents ->
                            engine.addSealedToCollection(
                                FfiAddSealedRequest(
                                    catalogId = product.id,
                                    language = lang,
                                    quantity = qty,
                                    purchasePriceCents = purchasePriceCents,
                                    purchaseCurrency = "EUR",
                                    notes = null
                                )
                            )
                            refreshAll()
                        }
                    )
                    pendingAddCard?.let { card ->
                        QuickAddCardDialog(
                            cardName = card.nameFr,
                            cardNumber = card.number,
                            defaultLanguage = if (card.setId.startsWith("pkmn-jp-")) "JP" else "FR",
                            marketPriceEurCents = card.marketPriceEurCents,
                            onDismiss = { pendingAddCard = null },
                            onConfirm = { lang, cond, qty, paidCents ->
                                engine.addCardToCollection(
                                    FfiAddCardRequest(
                                        catalogId = card.id,
                                        binderId = null,
                                        language = lang,
                                        finish = "normal",
                                        condition = cond,
                                        gradedCompany = null,
                                        gradedScore = null,
                                        gradedCert = null,
                                        quantity = qty,
                                        purchasePriceCents = paidCents,
                                        purchaseCurrency = "EUR",
                                        notes = null
                                    )
                                )
                                pendingAddCard = null
                                refreshAll()
                            }
                        )
                    }
                }
                4 -> ToolsAndSettingsScreen(
                    engine = engine,
                    selectedCurrency = selectedCurrency,
                    privacyMode = privacyMode,
                    cloudConnected = cloudSession.isLoggedIn,
                    cloudEmail = cloudSession.email,
                    priceFeedDate = PriceFeedClient.formatShortDate(priceFeedUpdatedAt),
                    isSyncingPrices = isSyncingPrices,
                    activeAlertCount = allAlerts.size,
                    catalogStats = catalogStats,
                    showTradeRoom = showTradeRoom,
                    tradeBalance = trade,
                    tradeQrUri = tradeQrUri,
                    tradeCards = cards,
                    tradeHistory = tradeHistory,
                    onToggleTradeRoom = { showTradeRoom = it },
                    onAddTradeItem = { side, card ->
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
                    onResetTrade = {
                        trade = engine.createTradeSession("EUR")
                        tradeQrUri = null
                    },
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
                    onOpenAnalytics = { showAnalyticsSheet = true },
                    onOpenAlerts = {
                        alertCardId = null
                        showAlertsSheet = true
                    },
                    onOpenShare = { showShareSheet = true }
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

            selectedSealedIdForDetail?.let { sealedId ->
                val product = sealedIndex[sealedId]
                if (product != null) {
                    val ownedForProduct = portfolio.entries.filter {
                        it.catalogId == sealedId && it.itemKind != "card"
                    }
                    SealedDetailSheet(
                        engine = engine,
                        product = product,
                        ownedEntries = ownedForProduct,
                        currency = selectedCurrency,
                        onCreateAlert = { sid ->
                            selectedSealedIdForDetail = null
                            alertCardId = sid
                            showAlertsSheet = true
                        },
                        onCollectionChanged = { refreshAll() },
                        onDismiss = { selectedSealedIdForDetail = null }
                    )
                } else {
                    selectedSealedIdForDetail = null
                }
            }
        }
    }
}
