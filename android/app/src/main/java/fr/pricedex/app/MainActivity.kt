package fr.pricedex.app

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.CatchingPokemon
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.pricedex.app.ui.AnalyticsCsvSheet
import fr.pricedex.app.ui.BinderGridScreen
import fr.pricedex.app.ui.CardArtworkImage
import fr.pricedex.app.ui.CardDetailSheet
import fr.pricedex.app.ui.CloudSyncSheet
import fr.pricedex.app.ui.CollectionQuickJump
import fr.pricedex.app.ui.PriceAlertsSheet
import fr.pricedex.app.ui.QuickAddCardDialog
import fr.pricedex.app.ui.ScannerScreen
import fr.pricedex.app.ui.SealedDetailSheet
import fr.pricedex.app.ui.ShareCollectionSheet
import fr.pricedex.app.ui.ToolsAndSettingsScreen
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.PortfolioSparkline
import fr.pricedex.app.ui.theme.PriceDexObsidianTheme
import fr.pricedex.app.ui.theme.StatusPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCatalogStats
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioPoint
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.FfiPriceAlert
import uniffi.pricedex_ffi.FfiSealedProduct
import androidx.compose.runtime.saveable.rememberSaveable
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.File

/**
 * Process-wide singleton keeping a single Rust/SQLite PriceDexEngine alive across
 * Activity resumes, multitasking switches, and background WorkManager ticks.
 */
object EngineHolder {
    @Volatile
    private var instance: PriceDexEngine? = null
    private val lock = Any()

    fun peek(): PriceDexEngine? = instance

    fun getOrInit(appContext: Context): PriceDexEngine {
        instance?.let { return it }
        synchronized(lock) {
            instance?.let { return it }
            val ctx = appContext.applicationContext
            val dbFile = File(ctx.filesDir, "pricedex.db")
            val eng = PriceDexEngine(dbFile.absolutePath)
            mergeBundledCatalogOnce(ctx, eng)
            applyBundledPricesIfNewer(ctx, eng)
            instance = eng
            return eng
        }
    }

    private fun mergeBundledCatalogOnce(ctx: Context, engine: PriceDexEngine) {
        val marker = File(ctx.filesDir, ".catalog_v0111_merged")
        if (marker.exists()) return
        try {
            val tmpSnapshot = File(ctx.cacheDir, "pricedex-catalog.db")
            ctx.assets.open("pricedex-catalog.db").use { input ->
                tmpSnapshot.outputStream().use { output -> input.copyTo(output) }
            }
            engine.mergeCatalogSnapshot(tmpSnapshot.absolutePath)
            tmpSnapshot.delete()
            marker.writeText("ok")
        } catch (_: Exception) {
            // Starter seed catalog remains active even if bundled asset is absent.
        }
    }

    private fun applyBundledPricesIfNewer(ctx: Context, engine: PriceDexEngine) {
        val marker = File(ctx.filesDir, ".prices_v0111_applied")
        if (marker.exists()) return
        try {
            val json = ctx.assets.open("prices.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            engine.applyPriceFeedJson(json)
            marker.writeText("ok")
        } catch (_: Exception) {
            // Live network sync will populate prices when online.
        }
    }
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.parseColor("#09090B")),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.parseColor("#0D0D11"))
        )

        val needsCatalogMerge = !File(filesDir, ".catalog_v0111_merged").exists()

        setContent {
            PriceDexObsidianTheme {
                var readyEngine by remember { mutableStateOf(EngineHolder.peek()) }
                var initError by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(Unit) {
                    if (readyEngine != null) return@LaunchedEffect
                    try {
                        val loaded = withContext(Dispatchers.IO) {
                            EngineHolder.getOrInit(applicationContext)
                        }
                        runCatching { PriceAlertWorker.schedulePeriodicCheck(applicationContext) }
                        readyEngine = loaded
                    } catch (t: Throwable) {
                        initError = t.message ?: t.javaClass.simpleName
                    }
                }

                when {
                    readyEngine != null -> PriceDexRoot(engine = readyEngine!!)
                    initError != null -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(ObsidianPalette.Background)
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("PriceDex", style = MaterialTheme.typography.headlineMedium, color = ObsidianPalette.ChampagneGold, fontWeight = FontWeight.Bold)
                            Text("Erreur au démarrage : $initError", style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.Danger)
                        }
                    }
                    else -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(ObsidianPalette.Background)
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.pricedex_logo),
                                contentDescription = "Logo PriceDex",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .border(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                            )
                            Text(
                                text = "PriceDex",
                                style = MaterialTheme.typography.headlineLarge,
                                color = ObsidianPalette.TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            CircularProgressIndicator(
                                color = ObsidianPalette.ChampagneGold,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(30.dp)
                            )
                            Text(
                                text = if (needsCatalogMerge) "Installation du catalogue Pokémon (57 757 cartes)…" else "Chargement de ta collection…",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextMuted
                            )
                        }
                    }
                }
            }
        }
    }
}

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ObsidianPortfolioScreen(
    engine: PriceDexEngine,
    summary: FfiPortfolioSummary,
    analytics: FfiPortfolioAnalytics,
    selectedCurrency: String,
    privacyMode: Boolean,
    historyRevision: Int,
    triggeredAlerts: List<FfiPriceAlert>,
    cardLookup: Map<String, FfiCard>,
    sealedLookup: Map<String, FfiSealedProduct>,
    priceFeedDate: String,
    isSyncingPrices: Boolean,
    syncErrorMsg: String?,
    onTogglePrivacy: () -> Unit,
    onSyncPrices: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenAnalytics: () -> Unit,
    onOpenPokedex: () -> Unit,
    onOpenCard: (String) -> Unit,
    onOpenSealed: (String) -> Unit,
    onRemoveEntry: (String) -> Unit,
    onGoToSearch: () -> Unit
) {
    var pendingDeleteEntry by remember { mutableStateOf<Pair<String, String>?>(null) }
    var gridMode by remember { mutableStateOf(true) } // Grande grille visuelle 3 colonnes par défaut
    var selectedRange by remember { mutableIntStateOf(1) }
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

    val sortedEntries = remember(summary.entries) {
        summary.entries.sortedByDescending { it.totalMarketValueCents }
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
        contentPadding = PaddingValues(top = 14.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Header sobre : PriceDex + date cotes à gauche, Discret & Alertes à droite
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.clickable(onClick = onSyncPrices),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.pricedex_logo),
                        contentDescription = "Logo PriceDex",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                    )
                    Column {
                        Text(
                            text = "PriceDex",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = ObsidianPalette.TextPrimary
                        )
                        Text(
                            text = when {
                                isSyncingPrices -> "Actualisation des cotes…"
                                syncErrorMsg != null -> "Hors-ligne · cotes du $priceFeedDate"
                                else -> "Dernière synchro · $priceFeedDate"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (syncErrorMsg != null && !isSyncingPrices) ObsidianPalette.ChampagneGold else ObsidianPalette.TextMuted
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        onClick = onTogglePrivacy,
                        shape = RoundedCornerShape(11.dp),
                        color = if (privacyMode) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (privacyMode) ObsidianPalette.ChampagneGold.copy(alpha = 0.6f) else ObsidianPalette.Border)
                    ) {
                        Icon(
                            imageVector = if (privacyMode) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = "Mode discret",
                            tint = if (privacyMode) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                            modifier = Modifier.padding(9.dp).size(19.dp)
                        )
                    }
                    Surface(
                        onClick = onOpenAlerts,
                        shape = RoundedCornerShape(11.dp),
                        color = if (triggeredAlerts.isNotEmpty()) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (triggeredAlerts.isNotEmpty()) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NotificationsNone,
                            contentDescription = "Alertes de prix",
                            tint = if (triggeredAlerts.isNotEmpty()) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                            modifier = Modifier.padding(9.dp).size(19.dp)
                        )
                    }
                }
            }
        }

        // 2. Barre de recherche rapide unifiée (cartes + coffrets/scellés)
        item {
            Surface(
                onClick = onGoToSearch,
                shape = RoundedCornerShape(12.dp),
                color = ObsidianPalette.Surface,
                border = BorderStroke(1.dp, ObsidianPalette.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(17.dp))
                    Text(
                        text = "Rechercher une carte ou un coffret (151, Pikachu, ETB…)",
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 3. Bandeau Patrimoine & courbe ultra-fin (met en avant la galerie de cartes en dessous)
        item {
            HairlineCard(cornerRadius = 15.dp, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = formatMoney(summary.totalMarketValueCents, selectedCurrency, privacyMode),
                                style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                                color = ObsidianPalette.TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            StatusPill(
                                text = if (privacyMode) "Discret" else "${if (isPositive) "+" else ""}${String.format("%.1f", summary.roiPercent)} %",
                                textColor = if (privacyMode) ObsidianPalette.TextSecondary else if (isPositive) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger,
                                backgroundColor = if (privacyMode) ObsidianPalette.SurfaceElevated else if (isPositive) ObsidianPalette.EmeraldTint else ObsidianPalette.DangerTint
                            )
                        }
                        Surface(
                            onClick = onOpenPokedex,
                            shape = RoundedCornerShape(50),
                            color = ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, ObsidianPalette.Border)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(Icons.Rounded.CatchingPokemon, contentDescription = null, tint = ObsidianPalette.EmeraldBright, modifier = Modifier.size(11.dp))
                                Text(
                                    text = "${analytics.pokedexOwned}/${analytics.pokedexTotal}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ObsidianPalette.TextPrimary
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PortfolioSparkline(
                            points = curveByRange,
                            lineColor = if (isPositive) ObsidianPalette.Emerald else ObsidianPalette.Danger,
                            compact = true,
                            modifier = Modifier.weight(1f).height(26.dp)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            ranges.forEachIndexed { idx, (label, _) ->
                                val active = selectedRange == idx
                                Surface(
                                    onClick = { selectedRange = idx },
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (active) ObsidianPalette.SurfaceElevated else Color.Transparent,
                                    border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.sp,
                                        color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)

                    Row(
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAnalytics),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AllocationColumn("Brutes", formatMoney(summary.singlesValueCents, selectedCurrency, privacyMode), ObsidianPalette.TextPrimary)
                        AllocationColumn("Gradées", formatMoney(summary.gradedValueCents, selectedCurrency, privacyMode), ObsidianPalette.ChampagneGold)
                        AllocationColumn("Scellé", formatMoney(summary.sealedValueCents, selectedCurrency, privacyMode), ObsidianPalette.TextPrimary)
                        val rpPos = realizedInCurrency >= 0L
                        AllocationColumn(
                            "P&L",
                            if (privacyMode) "••••" else "${if (rpPos) "+" else ""}${formatMoney(realizedInCurrency, selectedCurrency, false)}",
                            if (privacyMode) ObsidianPalette.TextSecondary else if (rpPos) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger
                        )
                    }
                }
            }
        }

        // Bannière alertes déclenchées
        if (triggeredAlerts.isNotEmpty()) {
            item {
                HairlineCard(
                    cornerRadius = 14.dp,
                    borderColor = ObsidianPalette.ChampagneGold.copy(alpha = 0.5f),
                    backgroundColor = ObsidianPalette.ChampagneTint,
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAlerts)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "${triggeredAlerts.size} alerte(s) de cote atteinte(s)",
                            style = MaterialTheme.typography.labelMedium,
                            color = ObsidianPalette.ChampagneGold,
                            fontWeight = FontWeight.SemiBold
                        )
                        triggeredAlerts.take(2).forEach { a ->
                            val curStr = a.currentPriceCents?.let { formatMoney(it, a.currency, privacyMode) } ?: "—"
                            Text(
                                text = "${a.cardName} · $curStr (seuil ${formatMoney(a.thresholdCents, a.currency, privacyMode)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 4. En-tête Galerie : "Aperçu de mes cartes" + Switch Grille / Liste
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Aperçu de ma collection",
                        style = MaterialTheme.typography.titleMedium,
                        color = ObsidianPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${summary.totalItems} objet(s) · trié par valeur",
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Surface(
                        onClick = { gridMode = true },
                        shape = RoundedCornerShape(9.dp),
                        color = if (gridMode) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (gridMode) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GridView,
                            contentDescription = "Vue galerie",
                            tint = if (gridMode) ObsidianPalette.ChampagneGold else ObsidianPalette.TextMuted,
                            modifier = Modifier.padding(7.dp).size(17.dp)
                        )
                    }
                    Surface(
                        onClick = { gridMode = false },
                        shape = RoundedCornerShape(9.dp),
                        color = if (!gridMode) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (!gridMode) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ViewList,
                            contentDescription = "Vue liste",
                            tint = if (!gridMode) ObsidianPalette.ChampagneGold else ObsidianPalette.TextMuted,
                            modifier = Modifier.padding(7.dp).size(17.dp)
                        )
                    }
                }
            }
        }

        if (sortedEntries.isEmpty()) {
            item {
                HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Ta collection est prête", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                        Text(
                            text = "Scanne ta première carte ou recherche-la parmi 57 000+ cartes (FR/EN/JP) et 4 200+ coffrets & scellés.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianPalette.TextSecondary
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = onGoToSearch,
                            colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.ChampagneGold, contentColor = ObsidianPalette.Background),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Ajouter ma première carte", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        } else if (gridMode) {
            // 5A. GRANDE GALERIE VISUELLE 3 COLONNES (plein cadre + pastille prix flottante)
            val rows = sortedEntries.chunked(3)
            items(rows, key = { row -> row.joinToString("_") { it.entryId } }) { rowEntries ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowEntries.forEach { entry ->
                        val cardMeta = remember(entry.catalogId, cardLookup) {
                            cardLookup[entry.catalogId]
                                ?: if (entry.itemKind == "card") runCatching { engine.getCardDetail(entry.catalogId).card }.getOrNull() else null
                        }
                        val sealedMeta = if (entry.itemKind != "card") sealedLookup[entry.catalogId] else null
                        val displayName = cardMeta?.nameFr ?: sealedMeta?.nameFr ?: entry.catalogId
                        val imageUrl = cardMeta?.imageUrl ?: sealedMeta?.let { sealedImageUrl(it.id) }
                        val fallbackLabel = cardMeta?.number ?: "BOX"
                        val isHighValue = entry.totalMarketValueCents >= 10_000L

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(63f / 88f)
                                .clip(RoundedCornerShape(12.dp))
                                .border(
                                    width = if (isHighValue) 1.2.dp else 1.dp,
                                    color = if (isHighValue) ObsidianPalette.ChampagneGold.copy(alpha = 0.55f) else ObsidianPalette.Border,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .background(ObsidianPalette.SurfaceElevated)
                                .combinedClickable(
                                    onClick = {
                                        if (entry.itemKind == "card") {
                                            onOpenCard(entry.catalogId)
                                        } else {
                                            onOpenSealed(entry.catalogId)
                                        }
                                    },
                                    onLongClick = {
                                        pendingDeleteEntry = entry.entryId to displayName
                                    }
                                )
                        ) {
                            CardArtworkImage(
                                imageUrl = imageUrl,
                                cardName = displayName,
                                cardNumber = fallbackLabel,
                                thumbnail = true,
                                modifier = Modifier.fillMaxSize()
                            )

                            // Badge quantité (×2+) ou SCELLÉ en haut à gauche
                            if (entry.quantity > 1u || entry.itemKind != "card") {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color(0xCC09090B),
                                    border = BorderStroke(0.5.dp, ObsidianPalette.Border),
                                    modifier = Modifier.align(Alignment.TopStart).padding(5.dp)
                                ) {
                                    Text(
                                        text = buildString {
                                            if (entry.itemKind != "card") append("BOX")
                                            if (entry.itemKind != "card" && entry.quantity > 1u) append(" ")
                                            if (entry.quantity > 1u) append("×${entry.quantity}")
                                        },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ObsidianPalette.ChampagneGold,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            // Pastille prix flottante en bas à droite (style galerie premium)
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = Color(0xD909090B),
                                border = BorderStroke(0.6.dp, ObsidianPalette.Border),
                                modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = if (privacyMode) "••••" else formatGalleryPrice(entry.totalMarketValueCents, selectedCurrency),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ObsidianPalette.TextPrimary,
                                        maxLines = 1
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if ((entry.unrealizedPnlCents ?: 0L) >= 0L) ObsidianPalette.Emerald
                                                else ObsidianPalette.Danger
                                            )
                                    )
                                }
                            }
                        }
                    }
                    // Compléter la dernière ligne pour garder des colonnes de largeur identique
                    repeat(3 - rowEntries.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            // 5B. VUE LISTE DÉTAILLÉE (accessible en 1 tap)
            items(sortedEntries, key = { it.entryId }) { entry ->
                val cardMeta = remember(entry.catalogId, cardLookup) {
                    cardLookup[entry.catalogId]
                        ?: if (entry.itemKind == "card") runCatching { engine.getCardDetail(entry.catalogId).card }.getOrNull() else null
                }
                val sealedMeta = if (entry.itemKind != "card") sealedLookup[entry.catalogId] else null
                val displayName = cardMeta?.nameFr ?: sealedMeta?.nameFr ?: entry.catalogId
                HairlineCard(
                    cornerRadius = 14.dp,
                    modifier = Modifier.fillMaxWidth().clickable {
                        if (entry.itemKind == "card") onOpenCard(entry.catalogId)
                        else onOpenSealed(entry.catalogId)
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (cardMeta != null) {
                            CardArtworkImage(
                                imageUrl = cardMeta.imageUrl,
                                cardName = cardMeta.nameFr,
                                cardNumber = cardMeta.number,
                                thumbnail = true,
                                compactPlaceholder = true,
                                modifier = Modifier.width(40.dp).height(56.dp).clip(RoundedCornerShape(6.dp))
                            )
                        } else if (sealedMeta != null) {
                            CardArtworkImage(
                                imageUrl = sealedImageUrl(sealedMeta.id),
                                cardName = sealedMeta.nameFr,
                                cardNumber = "BOX",
                                thumbnail = true,
                                compactPlaceholder = true,
                                modifier = Modifier.width(44.dp).height(56.dp).clip(RoundedCornerShape(6.dp))
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    when {
                                        cardMeta != null -> append("#${cardMeta.number} · ")
                                        sealedMeta != null -> append("${sealedCategoryLabel(sealedMeta.category)} · ")
                                    }
                                    append("×${entry.quantity}")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = ObsidianPalette.TextMuted
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = formatMoney(entry.totalMarketValueCents, selectedCurrency, privacyMode),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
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
                        IconButton(onClick = { pendingDeleteEntry = entry.entryId to displayName }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Retirer", tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }

    pendingDeleteEntry?.let { (entryId, name) ->
        AlertDialog(
            onDismissRequest = { pendingDeleteEntry = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text("Retirer de ta collection ?") },
            text = { Text("Supprimer « $name » de ton patrimoine ?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteEntry = null
                        onRemoveEntry(entryId)
                    }
                ) { Text("Supprimer", color = ObsidianPalette.Danger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteEntry = null }) {
                    Text("Annuler", color = ObsidianPalette.TextMuted)
                }
            }
        )
    }
}

private fun formatGalleryPrice(minorUnits: Long, currency: String): String {
    if (minorUnits <= 0L) return "—"
    if (currency == "JPY") return String.format("%,d ¥", minorUnits)
    val sym = when (currency) {
        "USD" -> "$"
        "GBP" -> "£"
        "CHF" -> "CHF"
        "CAD" -> "CA$"
        else -> "€"
    }
    return when {
        minorUnits < 1_000L -> String.format("%.2f%s", minorUnits / 100.0, sym)
        minorUnits < 10_000L -> String.format("%.0f%s", minorUnits / 100.0, sym)
        else -> String.format("%.0f%s", minorUnits / 100.0, sym)
    }
}

@Composable
private fun AllocationColumn(label: String, value: String, valueColor: Color) {
    Column {
        Text(text = label, fontSize = 11.sp, color = ObsidianPalette.TextMuted)
        Spacer(Modifier.height(1.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            color = valueColor,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun ObsidianSearchScreen(
    query: String,
    selectedGame: String?,
    catalogStats: FfiCatalogStats,
    cards: List<FfiCard>,
    sealedProducts: List<FfiSealedProduct>,
    onGameChange: (String?) -> Unit,
    onQueryChange: (String) -> Unit,
    onOpenCard: (String) -> Unit,
    onOpenSealed: (String) -> Unit,
    onQuickAddCard: (FfiCard) -> Unit,
    onAddSealed: (FfiSealedProduct, String, UInt, Long?) -> Unit
) {
    var searchScope by remember { mutableIntStateOf(0) } // 0 = Tout (Cartes + Scellés), 1 = Cartes, 2 = Scellés
    var selectedSealedCategory by remember { mutableStateOf<String?>(null) }
    var pendingAddSealed by remember { mutableStateOf<FfiSealedProduct?>(null) }
    var sealedLang by remember { mutableStateOf("FR") }
    var sealedQty by remember { mutableIntStateOf(1) }
    var sealedPriceText by remember { mutableStateOf("") }

    val filteredSealed = remember(sealedProducts, query, selectedGame, selectedSealedCategory, searchScope) {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val activeCategory = if (searchScope == 2) selectedSealedCategory else null
        val base = sealedProducts.asSequence()
            .filter { p -> selectedGame == null || sealedGameCode(p.id) == selectedGame }
            .filter { p -> activeCategory == null || p.category == activeCategory }
            .filter { p ->
                if (terms.isEmpty()) true
                else {
                    val hay = "${p.nameFr} ${p.nameEn} ${sealedCategoryLabel(p.category)} ${p.eanBarcode.orEmpty()}".lowercase()
                    terms.all { hay.contains(it) }
                }
            }
        val ordered = if (activeCategory == null && terms.isEmpty()) {
            base.sortedWith(
                compareBy<FfiSealedProduct> { if (it.id.startsWith("pkmn-jp-sealed-")) 1 else 0 }
                    .thenBy { if (it.category == "case") 1 else 0 }
            )
        } else {
            base
        }
        ordered.toList()
    }

    val sealedFirstInUnified = remember(query) {
        val q = query.trim().lowercase()
        q.isNotEmpty() && listOf(
            "etb", "display", "demi-display", "coffret", "bundle", "tin", "pokébox", "pokebox",
            "booster", "case", "tripack", "duopack", "box", "upc", "spc", "scellé", "scelle",
            "trove", "deck", "blister", "valisette", "calendrier"
        ).any { q.contains(it) }
    }

    fun openAddSealedDialog(product: FfiSealedProduct) {
        pendingAddSealed = product
        sealedLang = product.language.ifBlank { "FR" }
        sealedQty = 1
        sealedPriceText = product.marketPriceEurCents?.let { String.format("%.2f", it / 100.0) } ?: ""
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text("Recherche", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = {
                Text(
                    when (searchScope) {
                        1 -> "Dracaufeu, 199/165, Luffy, Elsa…"
                        2 -> "ETB 151, Display Évolution Céleste, Coffret…"
                        else -> "Carte ou coffret : 151, Dracaufeu, ETB, Pikachu…"
                    },
                    color = ObsidianPalette.TextMuted
                )
            },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Effacer", tint = ObsidianPalette.TextMuted)
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = ObsidianPalette.Surface,
                unfocusedContainerColor = ObsidianPalette.Surface,
                focusedBorderColor = ObsidianPalette.ChampagneGold,
                unfocusedBorderColor = ObsidianPalette.Border,
                focusedTextColor = ObsidianPalette.TextPrimary,
                unfocusedTextColor = ObsidianPalette.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))

        // Switch 3 modes : Tout (Cartes + Scellés en même temps) / Cartes / Scellés
        HairlineCard(cornerRadius = 11.dp, modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    0 to "Tout",
                    1 to "Cartes (${catalogStats.totalCards})",
                    2 to "Scellés (${sealedProducts.size})"
                ).forEach { (scopeIdx, label) ->
                    val active = searchScope == scopeIdx
                    Surface(
                        onClick = { searchScope = scopeIdx },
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

        Spacer(Modifier.height(10.dp))

        // Filtres par jeu (actifs pour Tout, Cartes ET Scellés)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(
                listOf<Pair<String?, String>>(
                    null to "Tous",
                    "pokemon" to "Pokémon",
                    "pokemon_jp" to "Pokémon JP",
                    "one_piece" to "One Piece",
                    "lorcana" to "Lorcana"
                )
            ) { (code, label) ->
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

        if (searchScope == 2) {
            // Filtres par catégorie de scellé (Display, ETB, Bundle, Coffret, Pokébox, Booster, Case)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(
                    listOf<Pair<String?, String>>(
                        null to "Tout",
                        "booster_box" to "Displays",
                        "elite_trainer_box" to "ETB",
                        "booster_bundle" to "Bundles",
                        "collection_box" to "Coffrets",
                        "tin" to "Pokébox / Tins",
                        "blister" to "Boosters / Decks",
                        "case" to "Cases"
                    )
                ) { (catCode, label) ->
                    val active = selectedSealedCategory == catCode
                    Surface(
                        onClick = { selectedSealedCategory = catCode },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        when (searchScope) {
            // ===== MODE UNIFIÉ : CARTES + SCELLÉS SIMULTANÉMENT =====
            0 -> {
                if (cards.isEmpty() && filteredSealed.isEmpty()) {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Aucun résultat", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = "Essaie un nom de carte (FR/EN/JP), un numéro (199/165) ou un coffret (ETB 151, Display…).",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                } else {
                    val sealedPreviewLimit = if (sealedFirstInUnified || cards.isEmpty()) 20 else if (query.isBlank()) 3 else 6
                    val sealedSlice = filteredSealed.take(sealedPreviewLimit)

                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (sealedFirstInUnified && sealedSlice.isNotEmpty()) {
                            item(key = "hdr_sealed_top") {
                                UnifiedSectionHeader(
                                    title = "COFFRETS & SCELLÉS (${filteredSealed.size})",
                                    actionLabel = if (filteredSealed.size > sealedSlice.size) "Voir tout →" else null,
                                    onAction = { searchScope = 2 }
                                )
                            }
                            items(sealedSlice, key = { "u_s_${it.id}" }) { product ->
                                SearchSealedRow(product = product, onOpen = { onOpenSealed(product.id) }, onAdd = { openAddSealedDialog(product) })
                            }
                        }

                        if (!sealedFirstInUnified && sealedSlice.isNotEmpty()) {
                            item(key = "hdr_sealed_mid") {
                                UnifiedSectionHeader(
                                    title = "COFFRETS & SCELLÉS (${filteredSealed.size})",
                                    actionLabel = if (filteredSealed.size > sealedSlice.size) "Voir tout →" else null,
                                    onAction = { searchScope = 2 }
                                )
                            }
                            items(sealedSlice, key = { "u_s2_${it.id}" }) { product ->
                                SearchSealedRow(product = product, onOpen = { onOpenSealed(product.id) }, onAdd = { openAddSealedDialog(product) })
                            }
                        }

                        if (cards.isNotEmpty()) {
                            item(key = "hdr_cards") {
                                UnifiedSectionHeader(
                                    title = "CARTES (${cards.size}${if (cards.size >= 300) "+" else ""})",
                                    actionLabel = if (cards.size >= 20) "Cartes seules →" else null,
                                    onAction = { searchScope = 1 }
                                )
                            }
                            items(cards, key = { "u_c_${it.id}" }) { card ->
                                SearchCardRow(
                                    card = card,
                                    onOpen = { onOpenCard(card.id) },
                                    onQuickAdd = { onQuickAddCard(card) }
                                )
                            }
                        }
                    }
                }
            }

            // ===== MODE CARTES UNIQUEMENT =====
            1 -> {
                if (cards.isEmpty()) {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Aucune carte trouvée", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = "Essaie un autre nom (FR/EN/JP), un numéro (ex. 199/165) ou change le filtre de jeu.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(cards, key = { it.id }) { card ->
                            SearchCardRow(
                                card = card,
                                onOpen = { onOpenCard(card.id) },
                                onQuickAdd = { onQuickAddCard(card) }
                            )
                        }
                    }
                }
            }

            // ===== MODE SCELLÉS UNIQUEMENT =====
            else -> {
                Text(
                    text = "${filteredSealed.size} produit(s) scellé(s)",
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                if (filteredSealed.isEmpty()) {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Aucun produit scellé trouvé", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = "Essaie « ETB », « Display », « Demi-Display », « 30e Anniversaire », « 151 », « Bundle » ou réinitialise les filtres.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(filteredSealed, key = { it.id }) { product ->
                            SearchSealedRow(product = product, onOpen = { onOpenSealed(product.id) }, onAdd = { openAddSealedDialog(product) })
                        }
                    }
                }
            }
        }
    }

    // Dialogue d'ajout d'un produit scellé (Langue FR/EN/JP, Quantité, Prix d'achat)
    pendingAddSealed?.let { prod ->
        AlertDialog(
            onDismissRequest = { pendingAddSealed = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(prod.nameFr, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Langue du scellé", fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("FR", "EN", "JP").forEach { code ->
                            val active = sealedLang == code
                            Surface(
                                onClick = { sealedLang = code },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text(code, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary)
                                }
                            }
                        }
                    }

                    Text("Quantité", fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 6).forEach { q ->
                            val active = sealedQty == q
                            Surface(
                                onClick = { sealedQty = q },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text("×$q", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = sealedPriceText,
                        onValueChange = { sealedPriceText = it },
                        label = { Text("Prix d'achat unitaire (€)") },
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cents = sealedPriceText.trim().takeIf { it.isNotEmpty() }
                            ?.replace(',', '.')
                            ?.toDoubleOrNull()
                            ?.let { kotlin.math.round(it * 100.0).toLong().coerceAtLeast(0L) }
                        onAddSealed(prod, sealedLang, sealedQty.toUInt(), cents)
                        pendingAddSealed = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.ChampagneGold, contentColor = ObsidianPalette.Background)
                ) { Text("Ajouter", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pendingAddSealed = null }) {
                    Text("Annuler", color = ObsidianPalette.TextMuted)
                }
            }
        )
    }
}

@Composable
private fun UnifiedSectionHeader(
    title: String,
    actionLabel: String?,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = ObsidianPalette.ChampagneGold,
            letterSpacing = 1.0.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!actionLabel.isNullOrBlank()) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.EmeraldBright,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onAction).padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun SearchCardRow(
    card: FfiCard,
    onOpen: () -> Unit,
    onQuickAdd: () -> Unit
) {
    HairlineCard(
        cornerRadius = 14.dp,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardArtworkImage(
                imageUrl = card.imageUrl,
                cardName = card.nameFr,
                cardNumber = card.number,
                thumbnail = true,
                compactPlaceholder = true,
                modifier = Modifier
                    .width(48.dp)
                    .height(67.dp)
                    .clip(RoundedCornerShape(7.dp))
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = card.nameFr,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("#${card.number}")
                        if (card.setId.startsWith("pkmn-jp-")) append(" · JP")
                        append(" · ${card.rarity}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                card.marketPriceEurCents?.let {
                    Text(
                        text = formatCents(it),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = ObsidianPalette.EmeraldBright,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Surface(
                onClick = onQuickAdd,
                shape = RoundedCornerShape(10.dp),
                color = ObsidianPalette.ChampagneTint,
                border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.6f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Ajouter",
                    tint = ObsidianPalette.ChampagneGold,
                    modifier = Modifier.padding(9.dp).size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SearchSealedRow(
    product: FfiSealedProduct,
    onOpen: () -> Unit,
    onAdd: () -> Unit
) {
    HairlineCard(
        cornerRadius = 14.dp,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardArtworkImage(
                imageUrl = sealedImageUrl(product.id),
                cardName = product.nameFr,
                cardNumber = "BOX",
                thumbnail = true,
                compactPlaceholder = true,
                modifier = Modifier
                    .width(56.dp)
                    .height(64.dp)
                    .clip(RoundedCornerShape(8.dp))
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = product.nameFr,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(sealedCategoryLabel(product.category))
                        if (product.id.startsWith("pkmn-jp-sealed-")) append(" · JP")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1
                )
                val priceCents = product.marketPriceEurCents
                if (priceCents != null) {
                    // Sans cote : valeur relevée à l'import du catalogue, signalée comme estimation.
                    Text(
                        text = if (product.marketPriceIsEstimate) "≈ ${formatCents(priceCents)} · estimé" else formatCents(priceCents),
                        color = if (product.marketPriceIsEstimate) ObsidianPalette.TextSecondary else ObsidianPalette.EmeraldBright,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Text(
                        text = "Cote non dispo",
                        color = ObsidianPalette.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Surface(
                onClick = onAdd,
                shape = RoundedCornerShape(10.dp),
                color = ObsidianPalette.ChampagneTint,
                border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.6f))
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Ajouter scellé", tint = ObsidianPalette.ChampagneGold, modifier = Modifier.padding(9.dp).size(18.dp))
            }
        }
    }
}

private fun sealedImageUrl(sealedId: String): String? {
    val tail = sealedId.substringAfterLast('-', "")
    return if (tail.length >= 4 && tail.all { it.isDigit() }) {
        "https://tcgplayer-cdn.tcgplayer.com/product/${tail}_in_400x400.jpg"
    } else null
}

private fun sealedGameCode(sealedId: String): String = when {
    sealedId.startsWith("pkmn-jp-sealed-") -> "pokemon_jp"
    sealedId.startsWith("op-sealed-") || sealedId.startsWith("sealed-op") -> "one_piece"
    sealedId.startsWith("lorcana-sealed-") || sealedId.startsWith("sealed-lorcana") -> "lorcana"
    else -> "pokemon"
}

private fun sealedCategoryLabel(code: String): String = when (code) {
    "booster_box" -> "Display Boosters"
    "elite_trainer_box" -> "Coffret Dresseur d'Élite (ETB)"
    "booster_bundle" -> "Bundle 6 Boosters"
    "collection_box" -> "Coffret Collection"
    "tin" -> "Pokébox / Tin"
    "blister" -> "Booster / Blister / Deck"
    "case" -> "Case Scellée"
    else -> "Produit Scellé"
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
