package fr.pepite.app

import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.lifecycle.viewmodel.compose.viewModel
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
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
import fr.pepite.app.ui.defaultAddLanguage
import fr.pepite.app.ui.isOnboardingDone
import fr.pepite.app.ui.cardGoals
import fr.pepite.app.ui.LanguageOffer
import fr.pepite.app.ui.OnboardingExit
import fr.pepite.app.ui.OnboardingScreen
import fr.pepite.app.ui.AnalyticsCsvSheet
import fr.pepite.app.ui.CollectionImportSheet
import fr.pepite.app.ui.BinderGridScreen
import fr.pepite.app.ui.CardDetailSheet
import fr.pepite.app.ui.CloudSyncSheet
import fr.pepite.app.ui.CollectionQuickJump
import fr.pepite.app.ui.HomeActions
import fr.pepite.app.ui.HomeRange
import fr.pepite.app.ui.OwnedCollection
import fr.pepite.app.ui.OwnedItem
import fr.pepite.app.ui.PortfolioScreen
import fr.pepite.app.ui.loadHomeSort
import fr.pepite.app.ui.ownedItems
import fr.pepite.app.ui.saveHomeSort
import fr.pepite.app.ui.setBinders
import fr.pepite.app.ui.sortedForHome
import fr.pepite.app.ui.ObsidianSearchScreen
import fr.pepite.app.ui.PriceAlertsSheet
import fr.pepite.app.ui.QuickAddCardDialog
import fr.pepite.app.ui.ScannerScreen
import fr.pepite.app.ui.SealedDetailSheet
import fr.pepite.app.ui.SetRequest
import fr.pepite.app.ui.ShareCollectionSheet
import fr.pepite.app.ui.ToolsAndSettingsScreen
import fr.pepite.app.ui.TrendsScreen
import fr.pepite.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.PriceDexEngine

private data class NavDestination(@StringRes val label: Int, val icon: ImageVector)

@Composable
fun PriceDexRoot(
    engine: PriceDexEngine,
    cardToOpen: String? = null,
    onCardOpened: () -> Unit = {},
    setToOpen: String? = null,
    onSetOpened: () -> Unit = {}
) {
    val context = LocalContext.current
    val vm: PriceDexViewModel = viewModel(
        factory = PriceDexViewModel.factory(context.applicationContext as Application, engine)
    )
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showTradeRoom by rememberSaveable { mutableStateOf(false) }
    var showCloudSheet by remember { mutableStateOf(false) }
    var showAnalyticsSheet by remember { mutableStateOf(false) }
    var showImportSheet by remember { mutableStateOf(false) }
    var showAlertsSheet by remember { mutableStateOf(false) }
    var alertCardId by remember { mutableStateOf<String?>(null) }
    var showShareSheet by remember { mutableStateOf(false) }
    var collectionJump by remember { mutableStateOf<CollectionQuickJump?>(null) }
    var collectionBinderId by remember { mutableStateOf<String?>(null) }
    var collectionSet by remember { mutableStateOf<SetRequest?>(null) }
    // La loupe de l'accueil ouvre Collection avec le champ de recherche prêt à taper.
    var searchRequested by remember { mutableStateOf(false) }
    var selectedCardIdForDetail by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSealedIdForDetail by rememberSaveable { mutableStateOf<String?>(null) }
    // Notification d'alerte touchée : sa carte s'ouvre par-dessus l'écran en cours.
    LaunchedEffect(cardToOpen) {
        val id = cardToOpen ?: return@LaunchedEffect
        showAlertsSheet = false
        selectedSealedIdForDetail = null
        selectedCardIdForDetail = id
        onCardOpened()
    }
    // Ajout rapide depuis les résultats de recherche de Collection.
    var pendingAddCard by remember { mutableStateOf<FfiCard?>(null) }

    // Données : lues dans le ViewModel, qui interroge le moteur hors du thread principal.
    val portfolio = vm.portfolio
    val analytics = vm.analytics
    val selectedCurrency = vm.selectedCurrency
    val privacyMode = vm.privacyMode
    val cards = vm.cards
    val sealedProducts = vm.sealedProducts
    val allAlerts = vm.allAlerts
    val priceFeedUpdatedAt = vm.priceFeedUpdatedAt
    val historyRevision = vm.historyRevision
    val trade = vm.trade

    val ownedCards = vm.ownedCards
    val cardIndex = remember(cards, ownedCards) { ownedCards + cards.associateBy { it.id } }
    val sealedIndex = remember(sealedProducts) { sealedProducts.associateBy { it.id } }

    fun refreshAll() = vm.refreshAll()

    // Noms des cartes et libellés du moteur, dans la langue de l'app (elle peut changer en cours de route).
    val appLanguage = stringResource(R.string.app_language)
    LaunchedEffect(appLanguage) { vm.useLanguage(appLanguage) }

    // Erreurs du moteur : un message avec « Réessayer » plutôt qu'un échec silencieux.
    // Accueil guidé : seulement à la première installation (pas pour une mise à jour de l'app).
    var showOnboarding by remember { mutableStateOf(vm.isInstallingCatalog && !isOnboardingDone(context)) }
    val snackbarHostState = remember { SnackbarHostState() }
    val currentError = vm.error
    val retryLabel = stringResource(R.string.retry)
    LaunchedEffect(currentError) {
        val err = currentError ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = err.message,
            actionLabel = if (err.retry != null) retryLabel else null,
            withDismissAction = err.retry == null,
            duration = SnackbarDuration.Long
        )
        vm.clearError()
        if (result == SnackbarResult.ActionPerformed) err.retry?.invoke()
    }

    val destinations = remember {
        listOf(
            NavDestination(R.string.tab_home, Icons.AutoMirrored.Rounded.ShowChart),
            NavDestination(R.string.tab_collection, Icons.Rounded.GridView),
            NavDestination(R.string.tab_scanner, Icons.Rounded.QrCodeScanner),
            NavDestination(R.string.tab_trends, Icons.AutoMirrored.Rounded.TrendingUp),
            NavDestination(R.string.tab_more, Icons.Rounded.Tune)
        )
    }

    // Objets de la collection, dans l'ordre choisi : la même liste sert à l'accueil et à Collection.
    val priceChanges = vm.priceChanges
    val items = remember(portfolio, cardIndex, sealedIndex, vm.sets, priceChanges, appLanguage) {
        ownedItems(context, portfolio.entries, cardIndex, sealedIndex, vm.sets, priceChanges)
    }
    var homeSort by remember { mutableStateOf(loadHomeSort(context)) }
    var homeRange by rememberSaveable { mutableStateOf(HomeRange.MONTH) }
    val sortedItems = remember(items, homeSort) { sortedForHome(items, homeSort) }
    val startedBinders = remember(sortedItems, vm.sets, vm.ownedBySet) { setBinders(sortedItems, vm.sets, vm.ownedBySet) }
    fun openItem(item: OwnedItem) {
        if (item.isCard) selectedCardIdForDetail = item.entry.catalogId else selectedSealedIdForDetail = item.entry.catalogId
    }

    // Historique des onglets : « Retour » ramène à l'onglet précédent, sans recharger les données
    // (chaque modification appelle déjà refreshAll()).
    val tabHistory = remember { mutableStateListOf<Int>() }
    fun showTab(idx: Int) {
        if (idx != 1) {
            collectionJump = null
            collectionBinderId = null
            collectionSet = null
        }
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
    fun jumpInCollection(jump: CollectionQuickJump) {
        goToTab(1)
        collectionJump = jump
    }
    fun openSet(setId: String) {
        val set = vm.sets.firstOrNull { it.id == setId } ?: return
        goToTab(1)
        collectionSet = SetRequest(set)
    }
    // Widget « Extension suivie » touché : sa page s'ouvre dès que les extensions sont chargées.
    LaunchedEffect(setToOpen, vm.sets.isEmpty()) {
        val id = setToOpen ?: return@LaunchedEffect
        if (vm.sets.isEmpty()) return@LaunchedEffect
        showAlertsSheet = false
        selectedCardIdForDetail = null
        selectedSealedIdForDetail = null
        openSet(id)
        onSetOpened()
    }

    BackHandler(enabled = tabHistory.isNotEmpty() || selectedTab != 0) {
        showTab(if (tabHistory.isNotEmpty()) tabHistory.removeAt(tabHistory.lastIndex) else 0)
    }

    // Objectifs choisis à la prise en main : relus quand elle se termine (ou est rejouée).
    val homeGoals = remember(showOnboarding) { cardGoals(context) }
    if (showOnboarding) {
        OnboardingScreen { exit ->
            showOnboarding = false
            when (exit) {
                OnboardingExit.SCANNER -> goToTab(2)
                OnboardingExit.SEARCH -> goToTab(1)
                OnboardingExit.HOME -> Unit
            }
        }
        return
    }

    // Plantage lors de la session précédente : proposer d'envoyer le rapport (aucun service tiers).
    var crashReport by remember { mutableStateOf(CrashLog.pending(context)) }
    crashReport?.let { report ->
        AlertDialog(
            onDismissRequest = { },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text(stringResource(R.string.crash_title)) },
            text = { Text(stringResource(R.string.crash_body)) },
            confirmButton = {
                TextButton(onClick = {
                    crashReport = null
                    CrashLog.share(context, report)
                }) { Text(stringResource(R.string.crash_send), color = ObsidianPalette.Accent) }
            },
            dismissButton = {
                TextButton(onClick = {
                    crashReport = null
                    CrashLog.discard(context)
                }) { Text(stringResource(R.string.crash_discard), color = ObsidianPalette.TextSecondary) }
            }
        )
    }

    Scaffold(
        containerColor = ObsidianPalette.Background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (vm.isInstallingCatalog) CatalogInstallBanner()
        },
        bottomBar = {
            Column {
                HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)
                NavigationBar(
                    containerColor = ObsidianPalette.NavBackground,
                    tonalElevation = 0.dp
                ) {
                    destinations.forEachIndexed { idx, dest ->
                        val selected = selectedTab == idx
                        val label = stringResource(dest.label)
                        val isScanner = idx == 2
                        NavigationBarItem(
                            selected = selected,
                            onClick = { goToTab(idx) },
                            icon = {
                                if (isScanner) {
                                    // Le Scanner, seul accès à l'appareil photo : rond plein, toujours visible.
                                    // La boîte garde la taille d'une icône : le libellé reste aligné sur les autres
                                    // onglets, le rond déborde vers le haut.
                                    Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                                        Surface(
                                            shape = CircleShape,
                                            color = ObsidianPalette.Accent,
                                            modifier = Modifier
                                                .requiredSize(38.dp)
                                                .offset(y = (-6).dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = dest.icon,
                                                    contentDescription = label,
                                                    tint = ObsidianPalette.OnAccent,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = label,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            },
                            label = {
                                Text(
                                    text = label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = ObsidianPalette.Accent,
                                selectedTextColor = ObsidianPalette.Accent,
                                unselectedIconColor = ObsidianPalette.TextMuted,
                                unselectedTextColor = ObsidianPalette.TextMuted,
                                indicatorColor = Color.Transparent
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
                0 -> PortfolioScreen(
                    engine = engine,
                    items = sortedItems,
                    sets = vm.sets,
                    ownedBySet = vm.ownedBySet,
                    summary = portfolio,
                    analytics = analytics,
                    selectedCurrency = selectedCurrency,
                    privacyMode = privacyMode,
                    historyRevision = historyRevision,
                    triggeredAlerts = allAlerts.filter { it.triggered },
                    priceDate = PriceFeedClient.formatLongDate(priceFeedUpdatedAt),
                    isSyncingPrices = vm.isSyncingPrices,
                    syncErrorMsg = vm.syncErrorMsg,
                    sort = homeSort,
                    range = homeRange,
                    goals = homeGoals,
                    actions = HomeActions(
                        onSearch = {
                            searchRequested = true
                            goToTab(1)
                        },
                        onAlerts = {
                            alertCardId = null
                            showAlertsSheet = true
                        },
                        onTogglePrivacy = { vm.togglePrivacy() },
                        onRange = { homeRange = it },
                        onSort = {
                            homeSort = it
                            saveHomeSort(context, it)
                        },
                        onSyncPrices = { vm.syncPricesNow() },
                        onAnalytics = { showAnalyticsSheet = true },
                        onImport = { showImportSheet = true },
                        onPokedex = { jumpInCollection(CollectionQuickJump.POKEDEX) },
                        onOpenItem = ::openItem,
                        onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                        onRemoveItem = { item -> vm.removeEntry(item.entry.entryId) },
                        onOpenCollection = { goToTab(1) },
                        onOpenWishlist = { jumpInCollection(CollectionQuickJump.WISHLIST) },
                        onOpenDuplicates = { jumpInCollection(CollectionQuickJump.DUPLICATES) },
                        onOpenBinder = { binderId ->
                            goToTab(1)
                            collectionBinderId = binderId
                        },
                        onOpenSet = ::openSet,
                        onOpenTrade = {
                            goToTab(4)
                            showTradeRoom = true
                        },
                        onOpenScanner = { goToTab(2) },
                        onOpenSync = { showCloudSheet = true },
                        onCollectionChanged = { refreshAll() }
                    )
                )
                1 -> BinderGridScreen(
                    engine = engine,
                    owned = OwnedCollection(
                        engine = engine,
                        items = sortedItems,
                        binders = startedBinders,
                        currency = selectedCurrency,
                        privacy = privacyMode,
                        sort = homeSort,
                        revision = historyRevision,
                        onSort = {
                            homeSort = it
                            saveHomeSort(context, it)
                        },
                        onOpen = ::openItem,
                        onRemove = { item -> vm.removeEntry(item.entry.entryId) }
                    ),
                    focusSearch = searchRequested,
                    onSearchFocused = { searchRequested = false },
                    onImport = { showImportSheet = true },
                    languages = LanguageOffer(vm.languagePacks, vm.busyLanguage, vm::addLanguage, vm::removeLanguage),
                    sets = vm.sets,
                    ownedBySet = vm.ownedBySet,
                    refreshTrigger = historyRevision,
                    initialQuickJump = collectionJump,
                    initialCustomBinderId = collectionBinderId,
                    initialSet = collectionSet,
                    onPinnedSetChanged = vm::pushWidgetSnapshot,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onCollectionUpdated = { refreshAll() },
                    onQuickAddCard = vm::quickAddCard,
                    onOpenTrade = {
                        goToTab(4)
                        showTradeRoom = true
                    },
                    onOpenAlerts = {
                        alertCardId = null
                        showAlertsSheet = true
                    },
                    // Recherche fusionnée dans Collection : un seul champ pour les extensions,
                    // les cartes et les scellés du catalogue.
                    catalogQuery = vm.query,
                    onCatalogQueryChange = { vm.updateQuery(it) },
                    catalogResults = { resultsModifier ->
                        ObsidianSearchScreen(
                            query = vm.query,
                            selectedGame = vm.selectedCatalogGame,
                            catalogStats = vm.catalogStats,
                            cards = cards,
                            sealedProducts = sealedProducts,
                            sets = vm.sets,
                            onGameChange = { nextGame -> vm.selectCatalogGame(nextGame) },
                            onQueryChange = { vm.updateQuery(it) },
                            onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                            onOpenSealed = { sealedId -> selectedSealedIdForDetail = sealedId },
                            onQuickAddCard = { card -> pendingAddCard = card },
                            onAddSealed = { product, lang, qty, purchasePriceCents ->
                                vm.addSealed(
                                    FfiAddSealedRequest(
                                        catalogId = product.id,
                                        language = lang,
                                        quantity = qty,
                                        purchasePriceCents = purchasePriceCents,
                                        purchaseCurrency = "EUR",
                                        notes = null
                                    )
                                )
                            },
                            embedded = true,
                            modifier = resultsModifier
                        )
                    }
                )
                2 -> ScannerScreen(
                    engine = engine,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onOpenSealed = { sealedId -> selectedSealedIdForDetail = sealedId },
                    onCollectionUpdated = { refreshAll() },
                    onTradeQrScanned = { uri ->
                        vm.importTradeQr(uri) {
                            goToTab(4)
                            showTradeRoom = true
                        }
                    }
                )
                3 -> TrendsScreen(
                    engine = engine,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onOpenSealed = { sealedId -> selectedSealedIdForDetail = sealedId }
                )
                4 -> ToolsAndSettingsScreen(
                    engine = engine,
                    selectedCurrency = selectedCurrency,
                    privacyMode = privacyMode,
                    cloudConnected = vm.cloudSession.isLoggedIn,
                    cloudEmail = vm.cloudSession.email,
                    priceFeedDate = PriceFeedClient.formatShortDate(priceFeedUpdatedAt),
                    isSyncingPrices = vm.isSyncingPrices,
                    activeAlertCount = allAlerts.size,
                    catalogStats = vm.catalogStats,
                    showTradeRoom = showTradeRoom,
                    tradeBalance = trade,
                    tradeQrUri = vm.tradeQrUri,
                    tradeItems = vm.tradeItems,
                    tradeCards = cards,
                    myTradeCards = remember(ownedCards) { ownedCards.values.sortedByDescending { it.marketPriceEurCents ?: 0L } },
                    tradeHistory = vm.tradeHistory,
                    onToggleTradeRoom = { showTradeRoom = it },
                    onAddTradeItem = { side, card -> vm.addTradeItem(side, card) },
                    onRemoveTradeItem = { vm.removeTradeItem(it) },
                    onCompleteTrade = { vm.completeTrade() },
                    onResetTrade = { vm.resetTrade() },
                    onCurrencyChange = { nextCur -> vm.changeCurrency(nextCur) },
                    onTogglePrivacy = { vm.togglePrivacy() },
                    onSyncPrices = { vm.syncPricesNow() },
                    onOpenCloud = { showCloudSheet = true },
                    onOpenAnalytics = { showAnalyticsSheet = true },
                    onOpenImport = { showImportSheet = true },
                    onOpenAlerts = {
                        alertCardId = null
                        showAlertsSheet = true
                    },
                    onOpenShare = { showShareSheet = true },
                    onOpenWishlist = { jumpInCollection(CollectionQuickJump.WISHLIST) },
                    onOpenDuplicates = { jumpInCollection(CollectionQuickJump.DUPLICATES) },
                    onOpenPokedex = { jumpInCollection(CollectionQuickJump.POKEDEX) },
                    onReplayTutorial = { showOnboarding = true }
                )
            }

            pendingAddCard?.let { card ->
                QuickAddCardDialog(
                    cardId = card.id,
                    cardName = card.name,
                    cardNumber = card.number,
                    defaultLanguage = defaultAddLanguage(context, card.setId),
                    marketPriceEurCents = card.marketPriceEurCents,
                    onDismiss = { pendingAddCard = null },
                    onConfirm = { lang, cond, qty, paidCents ->
                        vm.quickAddCard(card.id, lang, cond, qty, paidCents, notes = null)
                        pendingAddCard = null
                    }
                )
            }

            if (showCloudSheet) {
                CloudSyncSheet(
                    engine = engine,
                    session = vm.cloudSession,
                    onSessionChange = { vm.cloudSession = it },
                    onCollectionSynced = { refreshAll() },
                    onDismiss = { showCloudSheet = false }
                )
            }

            if (showAnalyticsSheet) {
                AnalyticsCsvSheet(
                    engine = engine,
                    analytics = analytics,
                    onOpenCard = { cardId -> selectedCardIdForDetail = cardId },
                    onImport = {
                        showAnalyticsSheet = false
                        showImportSheet = true
                    },
                    onDismiss = { showAnalyticsSheet = false }
                )
            }

            if (showImportSheet) {
                CollectionImportSheet(
                    engine = engine,
                    onImported = { refreshAll() },
                    onDismiss = { showImportSheet = false }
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
                    sets = vm.sets,
                    binderColors = startedBinders.associate { it.set.id to it.color },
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

/** Shown on first launch while the full catalogue installs in the background. */
@Composable
private fun CatalogInstallBanner() {
    Surface(color = ObsidianPalette.AccentTint, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(
                color = ObsidianPalette.Accent,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = stringResource(R.string.catalog_installing),
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianPalette.TextPrimary
            )
        }
    }
}
