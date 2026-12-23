package fr.pepite.app

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import fr.pepite.app.ui.formatMoney
import fr.pepite.app.ui.priceChangeKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiCatalogStats
import uniffi.pricedex_ffi.FfiLanguagePack
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.FfiPriceAlert
import uniffi.pricedex_ffi.FfiPriceChange
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.FfiTradeBalance
import uniffi.pricedex_ffi.FfiTradeItem
import uniffi.pricedex_ffi.FfiTradeRecord
import uniffi.pricedex_ffi.PriceDexEngine

/** An error shown to the user, with the action that failed so it can be retried. */
data class UserError(val message: String, val retry: (() -> Unit)? = null)

/**
 * State of the main screens and every engine call they make. The Rust engine is blocking
 * (SQLite), so each call runs on [Dispatchers.IO]; results are published on the main thread.
 */
class PriceDexViewModel(
    application: Application,
    private val engine: PriceDexEngine
) : AndroidViewModel(application) {

    private val context: Context get() = getApplication()
    private val prefs = application.getSharedPreferences("pricedex_prefs", Context.MODE_PRIVATE)

    var selectedCurrency by mutableStateOf(prefs.getString("currency", "EUR") ?: "EUR")
        private set
    var privacyMode by mutableStateOf(prefs.getBoolean("privacy_mode", false))
        private set
    var selectedCatalogGame by mutableStateOf<String?>(null)
        private set
    var query by mutableStateOf("")
        private set

    var portfolio by mutableStateOf(emptyPortfolio(selectedCurrency))
        private set
    var analytics by mutableStateOf(FfiPortfolioAnalytics(0L, 0u, 1025u, 0u, 0u, emptyList(), emptyList()))
        private set
    var sets by mutableStateOf<List<FfiCardSet>>(emptyList())
        private set
    var ownedBySet by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    /** Catalogue data of every owned card, keyed by card id. */
    var ownedCards by mutableStateOf<Map<String, FfiCard>>(emptyMap())
        private set
    /** Variation sur 7 jours des objets de la collection, par `priceChangeKey`. */
    var priceChanges by mutableStateOf<Map<String, FfiPriceChange>>(emptyMap())
        private set
    var allAlerts by mutableStateOf<List<FfiPriceAlert>>(emptyList())
        private set
    var cards by mutableStateOf<List<FfiCard>>(emptyList())
        private set
    var sealedProducts by mutableStateOf<List<FfiSealedProduct>>(emptyList())
        private set
    var catalogStats by mutableStateOf(FfiCatalogStats(0u, 0u, 0u, 0u))
        private set
    // In-memory session (no SQLite access): cheap enough to create on the main thread.
    var trade by mutableStateOf<FfiTradeBalance>(engine.createTradeSession(selectedCurrency))
        private set
    var tradeQrUri by mutableStateOf<String?>(null)
        private set
    /** Cartes posées sur la table d'échange, des deux côtés. */
    var tradeItems by mutableStateOf<List<FfiTradeItem>>(emptyList())
        private set
    var tradeHistory by mutableStateOf<List<FfiTradeRecord>>(emptyList())
        private set
    var priceFeedUpdatedAt by mutableStateOf<String?>(null)
        private set
    var isSyncingPrices by mutableStateOf(false)
        private set
    var syncErrorMsg by mutableStateOf<String?>(null)
        private set
    var cloudSession by mutableStateOf(CloudSyncClient.loadSession(application))
    /** Incremented after each reload so that screens holding their own queries reload too. */
    var historyRevision by mutableIntStateOf(0)
        private set
    /** True while the bundled catalogue is being installed on first launch. */
    var isInstallingCatalog by mutableStateOf(EngineHolder.needsBundledData(application))
        private set
    var error by mutableStateOf<UserError?>(null)
        private set
    /** Langues dont les cartes s'ajoutent à la demande ; vide hors ligne. */
    var languagePacks by mutableStateOf<List<FfiLanguagePack>>(emptyList())
        private set
    /** Langue en cours d'ajout ou de retrait. */
    var busyLanguage by mutableStateOf<String?>(null)
        private set

    private var searchJob: Job? = null

    /**
     * Une lecture à la fois : deux lectures croisées pouvaient finir dans le désordre, et l'ancienne
     * remettre à l'écran la valeur d'avant les cotes du jour.
     * Déclaré avant `init`, qui lance la première lecture.
     */
    private val reloadLock = Mutex()

    init {
        viewModelScope.launch {
            // Lue en entier avant les cotes du jour : sinon, l'ancienne valeur s'affichait à côté
            // des variations déjà à jour.
            reload()
            if (isInstallingCatalog) installBundledCatalog()
            syncPricesNow()
            if (cloudSession.isLoggedIn) {
                val out = CloudSyncClient.syncCollection(context, engine, cloudSession)
                cloudSession = out.session
                if (out.ok && out.mergedLocal > 0) refreshAll()
            }
        }
    }

    private var language = application.getString(R.string.app_language)

    /** Langue changée dans les réglages du téléphone : les noms des cartes suivent. */
    fun useLanguage(code: String) {
        if (code == language) return
        language = code
        engine.setLanguage(code)
        refreshAll()
    }

    fun clearError() {
        error = null
    }

    /** Installe le catalogue embarqué ; en cas d'échec, le bandeau propose de réessayer. */
    private suspend fun installBundledCatalog() {
        isInstallingCatalog = true
        val installed = runCatching { io { EngineHolder.installBundledData(context, engine) } }
        isInstallingCatalog = false
        installed.onFailure {
            error = UserError(text(R.string.err_catalog_install, it.describe()), retry = ::retryCatalogInstall)
        }
        reload()
    }

    private fun retryCatalogInstall() {
        if (isInstallingCatalog) return
        viewModelScope.launch {
            installBundledCatalog()
            syncPricesNow()
        }
    }

    /** Reloads every list shown by the main screens. */
    fun refreshAll() {
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() = reloadLock.withLock { readAndShow() }

    private suspend fun readAndShow() {
        val cur = selectedCurrency
        val game = selectedCatalogGame
        val q = query
        val snapshot = runCatching {
            io {
                Snapshot(
                    portfolio = engine.getPortfolioSummary(cur, null),
                    analytics = engine.getPortfolioAnalytics(),
                    updatedAt = engine.priceFeedUpdatedAt(),
                    catalogStats = engine.getCatalogStats(),
                    sets = engine.listSets(),
                    ownedBySet = engine.ownedCardCountBySet().mapValues { it.value.toInt() },
                    ownedCards = engine.listOwnedCards().associateBy { it.id },
                    // Facultatif : sans elle, les cartes s'affichent sans variation.
                    priceChanges = runCatching { engine.ownedPriceChanges(7u) }.getOrDefault(emptyList())
                        .associateBy { priceChangeKey(it.itemKind, it.catalogId) },
                    alerts = engine.listPriceAlerts(),
                    cards = engine.searchCardsByGame(q, game, 300u),
                    sealed = engine.listSealedProducts(),
                    tradeHistory = engine.listTradeHistory()
                )
            }
        }.getOrElse {
            error = UserError(text(R.string.err_load_collection, it.describe()), retry = ::refreshAll)
            return
        }
        portfolio = snapshot.portfolio
        analytics = snapshot.analytics
        priceFeedUpdatedAt = snapshot.updatedAt
        catalogStats = snapshot.catalogStats
        sets = snapshot.sets
        ownedBySet = snapshot.ownedBySet
        ownedCards = snapshot.ownedCards
        priceChanges = snapshot.priceChanges
        allAlerts = snapshot.alerts
        cards = snapshot.cards
        sealedProducts = snapshot.sealed
        tradeHistory = snapshot.tradeHistory
        historyRevision++
        pushWidgetSnapshot()
    }

    fun syncPricesNow() {
        if (isSyncingPrices || isInstallingCatalog) return
        viewModelScope.launch {
            isSyncingPrices = true
            syncErrorMsg = null
            try {
                val newCatalog = PriceFeedClient.syncCatalog(engine)
                val newLanguages = PriceFeedClient.syncLanguages(engine)
                languagePacks = PriceFeedClient.languagePacks(engine)
                val res = PriceFeedClient.syncFromNetwork(engine)
                priceFeedUpdatedAt = res.updatedAt
                syncErrorMsg = res.error
                if (newCatalog || newLanguages || res.updatedCards > 0) reload()
            } finally {
                isSyncingPrices = false
            }
        }
    }

    /** Ajoute les cartes d'une langue au catalogue. */
    fun addLanguage(pack: FfiLanguagePack) = changeLanguages(pack, R.string.err_language_add) {
        PriceFeedClient.installLanguage(engine, pack)
    }

    /** Retire les cartes d'une langue ; celles de la collection restent. */
    fun removeLanguage(pack: FfiLanguagePack) = changeLanguages(pack, R.string.err_language_remove) {
        io { engine.removeLanguagePack(pack.language) }
        // Son filtre disparaît avec elle.
        if (selectedCatalogGame?.startsWith("pokemon_") == true) selectCatalogGame(null)
    }

    private fun changeLanguages(pack: FfiLanguagePack, @StringRes failure: Int, change: suspend () -> Unit) {
        if (busyLanguage != null) return
        busyLanguage = pack.language
        viewModelScope.launch {
            try {
                change()
                languagePacks = PriceFeedClient.languagePacks(engine)
                reload()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = UserError(text(failure), retry = { changeLanguages(pack, failure, change) })
            } finally {
                busyLanguage = null
            }
        }
    }

    fun updateQuery(value: String) {
        query = value
        searchCards()
    }

    fun selectCatalogGame(game: String?) {
        selectedCatalogGame = game
        searchCards()
    }

    /** Full-text search, debounced so that typing does not queue one query per keystroke. */
    private fun searchCards() {
        searchJob?.cancel()
        val q = query
        val game = selectedCatalogGame
        searchJob = viewModelScope.launch {
            delay(150)
            runCatching { io { engine.searchCardsByGame(q, game, 300u) } }
                .onSuccess { cards = it }
                .onFailure {
                    // Une frappe de plus annule la recherche en cours : ce n'est pas une erreur.
                    if (it is CancellationException) throw it
                    error = UserError(text(R.string.err_search, it.describe()), retry = ::searchCards)
                }
        }
    }

    fun changeCurrency(currency: String) {
        selectedCurrency = currency
        prefs.edit().putString("currency", currency).apply()
        // Une table d'échange vide suit la devise choisie ; une table déjà garnie la garde
        // jusqu'à la fin de l'échange, pour que les deux côtés restent comparables.
        if (tradeItems.isEmpty() && trade.currency != currency) {
            viewModelScope.launch { newTradeSession() }
        }
        refreshAll()
    }

    fun togglePrivacy() {
        privacyMode = !privacyMode
        prefs.edit().putBoolean("privacy_mode", privacyMode).apply()
        pushWidgetSnapshot()
    }

    fun removeEntry(entryId: String) = mutate(R.string.err_remove) {
        engine.removeCollectionEntry(entryId)
    }

    /**
     * One-tap add (search results, binders): the card is recorded under its catalogue finish
     * (`holo`, `alt_art`…), as the card sheet proposes, so that it is valued at its own price
     * rather than as a `normal` copy. Quick adds go in no binder.
     */
    fun quickAddCard(
        cardId: String,
        language: String,
        condition: String,
        quantity: UInt,
        purchasePriceCents: Long?,
        notes: String?
    ) = mutate(R.string.err_add) {
        engine.addCardToCollection(
            FfiAddCardRequest(
                catalogId = cardId,
                binderId = null,
                language = language,
                finish = engine.getCardDetail(cardId).defaultFinish,
                condition = condition,
                gradedCompany = null,
                gradedScore = null,
                gradedCert = null,
                quantity = quantity,
                purchasePriceCents = purchasePriceCents,
                purchaseCurrency = "EUR",
                notes = notes
            )
        )
    }

    fun addSealed(request: FfiAddSealedRequest) = mutate(R.string.err_add) {
        engine.addSealedToCollection(request)
    }

    fun importTradeQr(uri: String, onImported: () -> Unit) {
        viewModelScope.launch {
            runCatching { io { engine.importTradeQrUri(uri) } }
                .onSuccess {
                    trade = it
                    tradeItems = io { engine.listTradeItems(it.sessionId) }
                    tradeQrUri = io { engine.getTradeQrUri(it.sessionId) }
                    onImported()
                }
                .onFailure { error = UserError(text(R.string.err_trade_qr, it.describe())) }
        }
    }

    fun addTradeItem(side: String, card: FfiCard) {
        val session = trade
        viewModelScope.launch {
            runCatching {
                io {
                    // Cote du marché convertie dans la devise de la table ; une carte sans cote
                    // vaut 0 et s'affiche « sans cote » plutôt qu'avec un prix inventé.
                    val value = card.marketPriceEurCents?.let { engine.convertEurCents(it, session.currency) } ?: 0L
                    val next = engine.addTradeItem(
                        sessionId = session.sessionId,
                        side = side,
                        catalogId = card.id,
                        displayName = fr.pepite.app.ui.nameWithNumber(card.name, card.number),
                        unitValueCents = value,
                        quantity = 1u
                    )
                    Triple(next, engine.getTradeQrUri(next.sessionId), engine.listTradeItems(next.sessionId))
                }
            }.onSuccess { (next, uri, items) ->
                trade = next
                tradeQrUri = uri
                tradeItems = items
            }.onFailure { error = UserError(text(R.string.err_trade_add, it.describe())) }
        }
    }

    fun removeTradeItem(itemId: String) {
        val session = trade
        viewModelScope.launch {
            runCatching {
                io {
                    val next = engine.removeTradeItem(session.sessionId, itemId)
                    Triple(next, engine.getTradeQrUri(next.sessionId), engine.listTradeItems(next.sessionId))
                }
            }.onSuccess { (next, uri, items) ->
                trade = next
                tradeQrUri = uri.takeIf { items.isNotEmpty() }
                tradeItems = items
            }.onFailure { error = UserError(text(R.string.err_trade_add, it.describe())) }
        }
    }

    fun completeTrade() {
        val session = trade
        viewModelScope.launch {
            runCatching { io { engine.completeTradeSession(session.sessionId) } }
                .onSuccess {
                    newTradeSession()
                    reload()
                }
                .onFailure { error = UserError(text(R.string.err_trade_complete, it.describe()), retry = ::completeTrade) }
        }
    }

    fun resetTrade() {
        viewModelScope.launch { newTradeSession() }
    }

    private suspend fun newTradeSession() {
        runCatching { io { engine.createTradeSession(selectedCurrency) } }
            .onSuccess {
                trade = it
                tradeQrUri = null
                tradeItems = emptyList()
            }
            .onFailure { error = UserError(text(R.string.err_trade_unavailable, it.describe())) }
    }

    /** Runs a collection change off the main thread, then reloads; reports a failure with a retry. */
    private fun mutate(@StringRes failure: Int, block: () -> Unit) {
        viewModelScope.launch {
            runCatching { io(block) }
                .onSuccess { reload() }
                .onFailure { error = UserError(text(failure, it.describe()), retry = { mutate(failure, block) }) }
        }
    }

    /** Widgets de l'écran d'accueil : à rappeler quand ce qu'ils montrent change. */
    fun pushWidgetSnapshot() {
        WidgetSnapshot.update(
            context, engine, portfolio, analytics, sets, ownedBySet, priceFeedUpdatedAt, selectedCurrency, privacyMode
        )
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun text(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    private class Snapshot(
        val portfolio: FfiPortfolioSummary,
        val analytics: FfiPortfolioAnalytics,
        val updatedAt: String?,
        val catalogStats: FfiCatalogStats,
        val sets: List<FfiCardSet>,
        val ownedBySet: Map<String, Int>,
        val ownedCards: Map<String, FfiCard>,
        val priceChanges: Map<String, FfiPriceChange>,
        val alerts: List<FfiPriceAlert>,
        val cards: List<FfiCard>,
        val sealed: List<FfiSealedProduct>,
        val tradeHistory: List<FfiTradeRecord>
    )

    companion object {
        private fun emptyPortfolio(currency: String) =
            FfiPortfolioSummary(currency, 0u, 0u, 0L, 0L, 0L, 0f, 0L, 0L, 0L, 0u, emptyList())

        private fun Throwable.describe(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName

        fun factory(application: Application, engine: PriceDexEngine) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PriceDexViewModel(application, engine) as T
        }
    }
}
