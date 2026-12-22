package fr.pepite.app.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiBinderSlot
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiPokedexSummary
import uniffi.pricedex_ffi.FfiWishlistItem
import uniffi.pricedex_ffi.PriceDexEngine

enum class CollectionQuickJump { POKEDEX, WISHLIST, DUPLICATES, MASTER }

private sealed interface CollectionDest {
    data object Hub : CollectionDest
    /** Style Classeur : une extension commencée, page par page. */
    data class OpenBinder(val setId: String) : CollectionDest
    /** Style Classeur : les objets sans classeur. */
    data class Loose(val sealed: Boolean) : CollectionDest
    data class SetDetail(val set: FfiCardSet) : CollectionDest
    data class Family(val family: SeriesFamily) : CollectionDest
    data class CustomBinderDetail(val binderId: String) : CollectionDest
    data object MasterSet : CollectionDest
    data object Pokedex : CollectionDest
    data object Wishlist : CollectionDest
    data object Duplicates : CollectionDest
}

@Composable
internal fun BinderGridScreen(
    engine: PriceDexEngine,
    owned: OwnedCollection,
    sets: List<FfiCardSet>,
    ownedBySet: Map<String, Int> = emptyMap(),
    refreshTrigger: Int = 0,
    initialCustomBinderId: String? = null,
    initialQuickJump: CollectionQuickJump? = null,
    onOpenCard: (String) -> Unit,
    onCollectionUpdated: () -> Unit,
    /** One-tap add of a card (catalogue finish, no binder); the caller reloads and reports failures. */
    onQuickAddCard: (
        cardId: String,
        language: String,
        condition: String,
        quantity: UInt,
        purchasePriceCents: Long?,
        notes: String?
    ) -> Unit,
    onOpenTrade: () -> Unit = {},
    onOpenAlerts: () -> Unit = {},
    /** Vrai quand la loupe de l'accueil vient d'être touchée : le champ de recherche prend la main. */
    focusSearch: Boolean = false,
    onSearchFocused: () -> Unit = {},
    onImport: () -> Unit = {},
    /** Recherche du catalogue (cartes et scellés), fusionnée dans Collection. */
    catalogQuery: String = "",
    onCatalogQueryChange: (String) -> Unit = {},
    catalogResults: (@Composable (Modifier) -> Unit)? = null
) {
    // Onglet choisi ; sans choix, tes objets, ou les extensions tant que la collection est vide.
    var chosenView by rememberSaveable { mutableStateOf(if (catalogQuery.isNotBlank()) HubView.SETS else null) }
    val hubView = (chosenView ?: if (owned.items.isEmpty()) HubView.SETS else HubView.CARDS)
        .let { view -> if (hubTabs(ObsidianPalette.style).any { it.first == view }) view else HubView.CARDS }
    val searchField = remember { FocusRequester() }
    var searchAsked by remember { mutableStateOf(false) }
    fun askSearch() {
        chosenView = HubView.SETS
        searchAsked = true
    }
    var dest by remember(initialCustomBinderId, initialQuickJump) {
        val start: CollectionDest = when {
            initialCustomBinderId != null -> CollectionDest.CustomBinderDetail(initialCustomBinderId)
            initialQuickJump == CollectionQuickJump.POKEDEX -> CollectionDest.Pokedex
            initialQuickJump == CollectionQuickJump.WISHLIST -> CollectionDest.Wishlist
            initialQuickJump == CollectionQuickJump.DUPLICATES -> CollectionDest.Duplicates
            initialQuickJump == CollectionQuickJump.MASTER -> CollectionDest.MasterSet
            else -> CollectionDest.Hub
        }
        mutableStateOf(start)
    }

    // Taille de grille (2, 3 ou 4 colonnes) et affichage en liste, mémorisés entre deux ouvertures.
    val context = LocalContext.current
    val viewPrefs = remember { context.getSharedPreferences("pricedex_prefs", android.content.Context.MODE_PRIVATE) }
    var gridCols by remember { mutableIntStateOf(viewPrefs.getInt("grid_cols", 3).coerceIn(2, 4)) }
    var listMode by remember { mutableStateOf(viewPrefs.getBoolean("grid_list", false)) }
    fun cycleGridCols() {
        gridCols = if (gridCols >= 4) 2 else gridCols + 1
        viewPrefs.edit().putInt("grid_cols", gridCols).apply()
    }
    fun toggleListMode() {
        listMode = !listMode
        viewPrefs.edit().putBoolean("grid_list", listMode).apply()
    }
    // Famille d'où l'on a ouvert une extension : le retour y ramène.
    var familyOrigin by remember { mutableStateOf<SeriesFamily?>(null) }
    var pinnedBinderId by remember { mutableStateOf(viewPrefs.getString(PINNED_BINDER_KEY, null)) }
    val setListState = rememberLazyListState()
    var selectedGame by remember { mutableStateOf<String?>(null) }
    var setSearch by remember { mutableStateOf(catalogQuery) }
    fun updateSearch(value: String) {
        setSearch = value
        onCatalogQueryChange(value)
    }
    val searchingCatalog = catalogResults != null && setSearch.isNotBlank()
    var onlyMissing by remember { mutableStateOf(false) }
    // Ordre des cartes d'une extension : les plus rares et les plus chères d'abord (par défaut),
    // ou l'ordre des numéros. Mémorisé entre deux ouvertures.
    var sortByRarity by remember { mutableStateOf(viewPrefs.getBoolean("set_sort_rarity", true)) }

    var customBinders by remember { mutableStateOf<List<FfiBinder>>(emptyList()) }
    var setSlots by remember { mutableStateOf<List<FfiBinderSlot>>(emptyList()) }
    var customSlots by remember { mutableStateOf<List<FfiBinderSlot>>(emptyList()) }
    var masterQuery by remember { mutableStateOf("Dracaufeu") }
    var masterSlots by remember { mutableStateOf<List<FfiBinderSlot>>(emptyList()) }
    var pokedex by remember { mutableStateOf(FfiPokedexSummary(0u, 0u, 1025u, emptyList())) }
    var wishlist by remember { mutableStateOf<List<FfiWishlistItem>>(emptyList()) }
    var duplicates by remember { mutableStateOf<List<FfiBinderSlot>>(emptyList()) }
    val scope = rememberCoroutineScope()

    var showCreateBinder by remember { mutableStateOf(false) }
    var newBinderName by remember { mutableStateOf("") }
    var newBinderGame by remember { mutableStateOf("pokemon") }
    var newBinderLang by remember { mutableStateOf("FR") }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }

    // Lectures du moteur sur le dispatcher IO : la grille s'affiche sans bloquer le thread principal.
    suspend fun loadDestination(current: CollectionDest) {
        customBinders = onEngine { runCatching { engine.listBinders() }.getOrDefault(emptyList()) }
        when (current) {
            is CollectionDest.Hub -> {
                pokedex = onEngine { engine.getPokedexSummary() }
                wishlist = onEngine { engine.listWishlist() }
                duplicates = onEngine { engine.listDuplicates() }
            }
            is CollectionDest.SetDetail -> {
                setSlots = onEngine { engine.getBinderGrid(current.set.id) }
            }
            is CollectionDest.Family, is CollectionDest.OpenBinder, is CollectionDest.Loose -> Unit
            is CollectionDest.CustomBinderDetail -> {
                customSlots = onEngine { runCatching { engine.getCustomBinderGrid(current.binderId) }.getOrDefault(emptyList()) }
            }
            is CollectionDest.MasterSet -> {
                val q = masterQuery.trim()
                masterSlots = if (q.isEmpty()) emptyList() else onEngine { engine.getPokemonMasterSet(q) }
            }
            is CollectionDest.Pokedex -> pokedex = onEngine { engine.getPokedexSummary() }
            is CollectionDest.Wishlist -> wishlist = onEngine { engine.listWishlist() }
            is CollectionDest.Duplicates -> duplicates = onEngine { engine.listDuplicates() }
        }
    }

    LaunchedEffect(dest, masterQuery, refreshTrigger) {
        runCatching { loadDestination(dest) }
    }

    var setsForGame by remember(sets) { mutableStateOf(sets) }
    LaunchedEffect(sets, selectedGame) {
        val game = selectedGame
        setsForGame = if (game == null) sets else onEngine { runCatching { engine.listSetsByGame(game) }.getOrDefault(sets) }
    }
    val filteredSets = remember(setsForGame, setSearch) {
        val byGame = setsForGame
        val q = setSearch.trim()
        if (q.isEmpty()) byGame
        else byGame.filter {
            it.name.contains(q, ignoreCase = true) ||
                it.nameEn.contains(q, ignoreCase = true) ||
                it.code.contains(q, ignoreCase = true) ||
                it.series.contains(q, ignoreCase = true)
        }
    }
    val otherSetsLabel = stringResource(R.string.other_sets)
    val allGamesLabel = stringResource(R.string.filter_all_games)
    // Extensions rangées par famille (XY, McDonald's, Wizards…) : un tap ouvre la famille.
    val familyGroups = remember(filteredSets, otherSetsLabel) { groupSetsByFamily(filteredSets, otherSetsLabel) }

    // Extensions entamées, mises en avant en grand en tête de liste (les plus avancées d'abord).
    val inProgressSets = remember(filteredSets, ownedBySet) {
        filteredSets.filter { (ownedBySet[it.id] ?: 0) > 0 }
            .sortedWith(
                compareByDescending<FfiCardSet> { (ownedBySet[it.id] ?: 0).toFloat() / it.totalCards.toInt().coerceAtLeast(1) }
                    .thenByDescending { ownedBySet[it.id] ?: 0 }
            )
    }
    var showAllInProgress by remember { mutableStateOf(false) }
    val showInProgress = setSearch.isBlank() && inProgressSets.isNotEmpty()

    fun backFromDetail() {
        val origin = familyOrigin
        dest = if (dest is CollectionDest.SetDetail && origin != null) CollectionDest.Family(origin) else CollectionDest.Hub
        if (dest == CollectionDest.Hub) familyOrigin = null
    }

    BackHandler(enabled = dest != CollectionDest.Hub) {
        backFromDetail()
    }

    LaunchedEffect(focusSearch) {
        if (!focusSearch) return@LaunchedEffect
        dest = CollectionDest.Hub
        familyOrigin = null
        askSearch()
        onSearchFocused()
    }

    // Vues pleine largeur : elles gèrent leurs propres marges.
    val current = dest
    if (current is CollectionDest.OpenBinder) {
        OpenBinder(
            owned = owned,
            setId = current.setId,
            onSelect = { dest = CollectionDest.OpenBinder(it.set.id) },
            onOpenCard = onOpenCard,
            onAllCards = {
                onlyMissing = false
                dest = CollectionDest.SetDetail(it.set)
            },
            onChanged = onCollectionUpdated,
            onBack = { backFromDetail() },
            modifier = Modifier.fillMaxSize()
        )
        return
    }
    if (current is CollectionDest.Loose) {
        LooseItems(owned, current.sealed, onBack = { backFromDetail() }, modifier = Modifier.fillMaxSize())
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .then(if (current == CollectionDest.Hub) Modifier else Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    ) {
        when (current) {
            is CollectionDest.OpenBinder, is CollectionDest.Loose -> Unit

            // ================= NIVEAU 1 : HUB COLLECTION =================
            is CollectionDest.Hub -> {
                HubHeader(owned.items.sumOf { it.entry.quantity.toInt() }, onSearch = ::askSearch)
                HubTabBar(hubView) { chosenView = it }
                if (hubView == HubView.CARDS || hubView == HubView.SEALED) {
                    OwnedView(
                        owned = owned,
                        view = hubView,
                        onSearch = ::askSearch,
                        onImport = onImport,
                        onOpenBinder = { dest = CollectionDest.OpenBinder(it.set.id) },
                        onOpenLoose = { dest = CollectionDest.Loose(it) },
                        modifier = Modifier.weight(1f)
                    )
                } else Column(Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                if (hubView == HubView.SETS) {
                    // Demandé par la loupe : une fois le champ affiché, le clavier s'ouvre.
                    LaunchedEffect(searchAsked) {
                        if (searchAsked) {
                            searchField.requestFocus()
                            searchAsked = false
                        }
                    }
                    // Recherche d'extension + filtre jeu propre
                    OutlinedTextField(
                        value = setSearch,
                        onValueChange = { updateSearch(it) },
                        placeholder = {
                            Text(
                                stringResource(if (catalogResults != null) R.string.collection_search_hint else R.string.filter_set_hint),
                                color = ObsidianPalette.TextMuted,
                                fontSize = 13.sp
                            )
                        },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(19.dp)) },
                        trailingIcon = if (setSearch.isNotEmpty()) {
                            {
                                IconButton(onClick = { updateSearch("") }) {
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
                        modifier = Modifier.fillMaxWidth().focusRequester(searchField)
                    )
                    Spacer(Modifier.height(8.dp))

                    if (searchingCatalog) {
                        // Recherche fusionnée : les extensions trouvées en tête, puis les cartes et
                        // les scellés du catalogue (avec leurs filtres Tout / Cartes / Scellés et jeu).
                        if (filteredSets.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                                items(filteredSets.sortedByDescending { it.releaseDate.orEmpty() }.take(20), key = { "found_${it.id}" }) { set ->
                                    Surface(
                                        onClick = {
                                            onlyMissing = false
                                            familyOrigin = null
                                            dest = CollectionDest.SetDetail(set)
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        color = ObsidianPalette.Surface,
                                        border = BorderStroke(1.dp, ObsidianPalette.Border)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            SetLogo(set, Modifier.width(44.dp).height(24.dp))
                                            Text(
                                                text = set.name,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = ObsidianPalette.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 160.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        catalogResults?.invoke(Modifier.weight(1f))
                    } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(
                            listOf<Pair<String?, String>>(
                                null to allGamesLabel,
                                "pokemon" to "Pokémon",
                                "pokemon_jp" to "Pokémon JP",
                                "one_piece" to "One Piece",
                                "lorcana" to "Lorcana"
                            )
                        ) { (code, label) ->
                            val active = selectedGame == code
                            Surface(
                                onClick = { selectedGame = code },
                                shape = RoundedCornerShape(9.dp),
                                color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.Surface,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                            ) {
                                Text(
                                    text = label,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Liste verticale d'extensions groupées par Bloc / Série, repliables
                    LazyColumn(
                        state = setListState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (showInProgress) {
                            item(key = "in_progress") {
                                InProgressSets(
                                    sets = inProgressSets,
                                    ownedBySet = ownedBySet,
                                    showAll = showAllInProgress,
                                    onToggleShowAll = { showAllInProgress = !showAllInProgress },
                                    onOpenSet = { set ->
                                        onlyMissing = false
                                        familyOrigin = null
                                        dest = CollectionDest.SetDetail(set)
                                    }
                                )
                            }
                        }
                        if (setSearch.isNotBlank()) {
                            // Recherche : les extensions trouvées, à plat, de la plus récente à la plus ancienne.
                            items(filteredSets.sortedByDescending { it.releaseDate.orEmpty() }, key = { it.id }) { set ->
                                SetListRow(set, ownedBySet[set.id] ?: 0) {
                                    onlyMissing = false
                                    familyOrigin = null
                                    dest = CollectionDest.SetDetail(set)
                                }
                            }
                        } else {
                            familyGroups.groupBy { it.family.section }.forEach { (section, groups) ->
                                item(key = "section_${section.name}") {
                                    Text(
                                        text = stringResource(section.titleRes),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = ObsidianPalette.TextPrimary,
                                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                                    )
                                }
                                items(groups, key = { "family_${it.family.section.name}_${it.family.name}" }) { group ->
                                    FamilyRow(group, ownedBySet) { dest = CollectionDest.Family(group.family) }
                                }
                            }
                        }
                    }
                    }
                } else {
                    // Onglet "Mes Listes" : 4 grandes tuiles 2×2 + Mes Classeurs personnalisés
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    ListTileCard(
                                        icon = Icons.Rounded.Pets,
                                        accent = ObsidianPalette.Accent,
                                        title = stringResource(R.string.national_pokedex),
                                        subtitle = stringResource(R.string.pokedex_species_count, pokedex.ownedSpecies.toInt(), pokedex.nationalTotal.toInt()),
                                        modifier = Modifier.weight(1f),
                                        onClick = { dest = CollectionDest.Pokedex }
                                    )
                                    ListTileCard(
                                        icon = Icons.Rounded.AutoAwesome,
                                        accent = ObsidianPalette.Accent,
                                        title = stringResource(R.string.master_set),
                                        subtitle = stringResource(R.string.master_set_subtitle),
                                        modifier = Modifier.weight(1f),
                                        onClick = { dest = CollectionDest.MasterSet }
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    ListTileCard(
                                        icon = Icons.Rounded.Favorite,
                                        accent = ObsidianPalette.Danger,
                                        title = stringResource(R.string.wishlist),
                                        subtitle = pluralStringResource(R.plurals.wishlist_count, wishlist.size, wishlist.size),
                                        modifier = Modifier.weight(1f),
                                        onClick = { dest = CollectionDest.Wishlist }
                                    )
                                    ListTileCard(
                                        icon = Icons.Rounded.ContentCopy,
                                        accent = ObsidianPalette.Sky,
                                        title = stringResource(R.string.duplicates),
                                        subtitle = pluralStringResource(R.plurals.duplicates_count, duplicates.size, duplicates.size),
                                        modifier = Modifier.weight(1f),
                                        onClick = { dest = CollectionDest.Duplicates }
                                    )
                                }
                                // Échanges et alertes accessibles depuis la collection, pas seulement depuis « Plus ».
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    ListTileCard(
                                        icon = Icons.Rounded.SwapHoriz,
                                        accent = ObsidianPalette.Accent,
                                        title = stringResource(R.string.trade_tile_title),
                                        subtitle = stringResource(R.string.trade_tile_subtitle),
                                        modifier = Modifier.weight(1f),
                                        onClick = onOpenTrade
                                    )
                                    ListTileCard(
                                        icon = Icons.Rounded.NotificationsActive,
                                        accent = ObsidianPalette.Accent,
                                        title = stringResource(R.string.price_alerts),
                                        subtitle = stringResource(R.string.alerts_tile_subtitle),
                                        modifier = Modifier.weight(1f),
                                        onClick = onOpenAlerts
                                    )
                                }
                            }
                        }

                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.my_binders, customBinders.size),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ObsidianPalette.TextPrimary
                                )
                                Surface(
                                    onClick = {
                                        newBinderName = ""
                                        newBinderGame = "pokemon"
                                        newBinderLang = "FR"
                                        showCreateBinder = true
                                    },
                                    shape = RoundedCornerShape(9.dp),
                                    color = ObsidianPalette.AccentTint,
                                    border = BorderStroke(1.dp, ObsidianPalette.Accent.copy(alpha = 0.65f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, tint = ObsidianPalette.Accent, modifier = Modifier.size(14.dp))
                                        Text(stringResource(R.string.new_label), fontSize = 11.sp, color = ObsidianPalette.Accent, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }

                        if (customBinders.isEmpty()) {
                            item {
                                EmptyBinderState(stringResource(R.string.binder_empty_custom))
                            }
                        } else {
                            items(customBinders, key = { it.id }) { b ->
                                HairlineCard(
                                    cornerRadius = 14.dp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { dest = CollectionDest.CustomBinderDetail(b.id) }
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = ObsidianPalette.AccentTint
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Folder,
                                                contentDescription = null,
                                                tint = ObsidianPalette.Accent,
                                                modifier = Modifier.padding(8.dp).size(19.dp)
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(b.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
                                            Text("${gameLabel(b.game)} · ${b.language} · ${b.ownedUnique} / ${b.totalTarget}", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                                        }
                                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }

            // ================= NIVEAU 2 : GRILLE D'UNE EXTENSION =================
            is CollectionDest.Family -> {
                val group = familyGroups.firstOrNull { it.family == current.family }
                val familySets = group?.sets.orEmpty()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        onClick = { backFromDetail() },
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = listOfNotNull(
                                pluralStringResource(R.plurals.series_set_count, familySets.size, familySets.size),
                                familyYears(familySets),
                                if (current.family.section == FamilySection.JAPAN) stringResource(R.string.family_section_japan) else null
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianPalette.TextMuted
                        )
                        Text(
                            text = current.family.name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = ObsidianPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(familySets, key = { it.id }) { set ->
                        SetListRow(set, ownedBySet[set.id] ?: 0) {
                            onlyMissing = false
                            familyOrigin = current.family
                            dest = CollectionDest.SetDetail(set)
                        }
                    }
                }
            }

            is CollectionDest.SetDetail -> {
                val ownedCount = setSlots.count { it.ownedQuantity > 0u }
                val progress = ownedCount.toFloat() / setSlots.size.coerceAtLeast(1).toFloat()
                val missingValueCents = setSlots.filter { it.ownedQuantity == 0u }.sumOf { it.marketPriceEurCents ?: 0L }

                DetailTopBar(
                    title = current.set.name,
                    subtitle = "${current.set.series} · ${current.set.code}",
                    badge = "$ownedCount/${setSlots.size}",
                    listMode = listMode,
                    onToggleList = { toggleListMode() },
                    gridCols = gridCols,
                    onToggleCols = { cycleGridCols() },
                    onBack = { backFromDetail() }
                )

                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(ObsidianPalette.SurfaceElevated)
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(ObsidianPalette.Accent)
                    )
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.binder_missing_value, formatCents(missingValueCents)),
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextMuted
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        onClick = {
                            sortByRarity = !sortByRarity
                            viewPrefs.edit().putBoolean("set_sort_rarity", sortByRarity).apply()
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, ObsidianPalette.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Sort,
                                contentDescription = null,
                                tint = ObsidianPalette.TextMuted,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                stringResource(if (sortByRarity) R.string.sort_rarity else R.string.sort_number),
                                fontSize = 11.sp,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                    Surface(
                        onClick = { onlyMissing = !onlyMissing },
                        shape = RoundedCornerShape(8.dp),
                        color = if (onlyMissing) ObsidianPalette.AccentTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (onlyMissing) ObsidianPalette.Accent else ObsidianPalette.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (onlyMissing) Icons.Rounded.Check else Icons.Rounded.FilterList,
                                contentDescription = null,
                                tint = if (onlyMissing) ObsidianPalette.Accent else ObsidianPalette.TextMuted,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(stringResource(R.string.missing_label), fontSize = 11.sp, color = if (onlyMissing) ObsidianPalette.Accent else ObsidianPalette.TextSecondary)
                        }
                    }
                    }
                }

                Spacer(Modifier.height(10.dp))
                var pendingQuickAddSlot by remember { mutableStateOf<FfiBinderSlot?>(null) }
                val orderedSlots = remember(setSlots, sortByRarity) {
                    if (sortByRarity) {
                        setSlots.sortedWith(
                            compareByDescending<FfiBinderSlot> { it.rarityTier.toInt() }
                                .thenByDescending { it.marketPriceEurCents ?: -1L }
                        )
                    } else {
                        setSlots
                    }
                }
                val visibleSlots = if (onlyMissing) orderedSlots.filter { it.ownedQuantity == 0u } else orderedSlots
                SlotCollection(
                    slots = visibleSlots,
                    gridCols = gridCols,
                    listMode = listMode,
                    onOpen = { slot -> onOpenCard(slot.cardId) },
                    onQuickAdd = { slot -> pendingQuickAddSlot = slot },
                    modifier = Modifier.weight(1f)
                )

                pendingQuickAddSlot?.let { slot ->
                    QuickAddCardDialog(
                        cardName = slot.name,
                        cardNumber = slot.number,
                        defaultLanguage = if (current.set.id.startsWith("pkmn-jp-")) "JP" else preferredCardLanguage(),
                        marketPriceEurCents = slot.marketPriceEurCents,
                        onDismiss = { pendingQuickAddSlot = null },
                        onConfirm = { lang, cond, qty, paidCents ->
                            pendingQuickAddSlot = null
                            onQuickAddCard(slot.cardId, lang, cond, qty, paidCents, null)
                        }
                    )
                }
            }

            // ================= NIVEAU 2 : CLASSEUR PERSONNALISÉ =================
            is CollectionDest.CustomBinderDetail -> {
                val binderObj = customBinders.firstOrNull { it.id == current.binderId }
                DetailTopBar(
                    title = binderObj?.name ?: stringResource(R.string.binder_default_title),
                    subtitle = binderObj?.let { "${gameLabel(it.game)} · ${it.language}" } ?: stringResource(R.string.binder_custom),
                    badge = "${customSlots.size}",
                    listMode = listMode,
                    onToggleList = { toggleListMode() },
                    gridCols = gridCols,
                    onToggleCols = { cycleGridCols() },
                    onBack = { dest = CollectionDest.Hub }
                )

                if (binderObj != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                renameText = binderObj.name
                                showRenameDialog = true
                            },
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, ObsidianPalette.Accent.copy(alpha = 0.6f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(stringResource(R.string.rename), fontSize = 12.sp, color = ObsidianPalette.Accent)
                        }
                        val pinned = pinnedBinderId == binderObj.id
                        OutlinedButton(
                            onClick = {
                                pinnedBinderId = if (pinned) null else binderObj.id
                                viewPrefs.edit().putString(PINNED_BINDER_KEY, pinnedBinderId).apply()
                            },
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, ObsidianPalette.Border),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(stringResource(if (pinned) R.string.unpin_from_home else R.string.pin_to_home), fontSize = 12.sp, color = ObsidianPalette.TextPrimary)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    onEngine { engine.deleteBinder(binderObj.id) }
                                    dest = CollectionDest.Hub
                                    loadDestination(CollectionDest.Hub)
                                    onCollectionUpdated()
                                }
                            },
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, ObsidianPalette.Danger.copy(alpha = 0.5f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(stringResource(R.string.delete), fontSize = 12.sp, color = ObsidianPalette.Danger)
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                if (customSlots.isEmpty()) {
                    EmptyBinderState(stringResource(R.string.binder_empty))
                } else {
                    SlotCollection(
                        slots = customSlots,
                        gridCols = gridCols,
                        listMode = listMode,
                        onOpen = { slot -> onOpenCard(slot.cardId) },
                        onQuickAdd = { slot -> onOpenCard(slot.cardId) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // ================= NIVEAU 2 : MASTER SET PAR PERSONNAGE =================
            is CollectionDest.MasterSet -> {
                val owned = masterSlots.count { it.ownedQuantity > 0u }
                val suggestions = listOf("Dracaufeu", "Pikachu", "Noctali", "Mew", "Ectoplasma", "Luffy", "Elsa")
                DetailTopBar(
                    title = "Master Set · ${masterQuery.ifBlank { stringResource(R.string.search_word) }}",
                    subtitle = stringResource(R.string.all_printings),
                    badge = "$owned/${masterSlots.size}",
                    listMode = listMode,
                    onToggleList = { toggleListMode() },
                    gridCols = gridCols,
                    onToggleCols = { cycleGridCols() },
                    onBack = { dest = CollectionDest.Hub }
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = masterQuery,
                    onValueChange = { masterQuery = it },
                    placeholder = { Text(stringResource(R.string.master_set_query_hint), color = ObsidianPalette.TextMuted) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(suggestions) { name ->
                        val active = masterQuery.equals(name, ignoreCase = true)
                        Surface(
                            onClick = { masterQuery = name },
                            shape = RoundedCornerShape(9.dp),
                            color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.Surface,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                        ) {
                            Text(name, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall, color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                var pendingMasterSlot by remember { mutableStateOf<FfiBinderSlot?>(null) }
                if (masterSlots.isEmpty()) {
                    EmptyBinderState(stringResource(R.string.master_no_card, masterQuery))
                } else {
                    SlotCollection(
                        slots = masterSlots,
                        gridCols = gridCols,
                        listMode = listMode,
                        onOpen = { slot -> onOpenCard(slot.cardId) },
                        onQuickAdd = { slot -> pendingMasterSlot = slot },
                        modifier = Modifier.weight(1f)
                    )
                }

                pendingMasterSlot?.let { slot ->
                    QuickAddCardDialog(
                        cardName = slot.name,
                        cardNumber = slot.number,
                        defaultLanguage = if (slot.cardId.startsWith("pkmn-jp-")) "JP" else preferredCardLanguage(),
                        marketPriceEurCents = slot.marketPriceEurCents,
                        onDismiss = { pendingMasterSlot = null },
                        onConfirm = { lang, cond, qty, paidCents ->
                            pendingMasterSlot = null
                            onQuickAddCard(slot.cardId, lang, cond, qty, paidCents, "Master Set $masterQuery")
                        }
                    )
                }
            }

            // ================= NIVEAU 2 : POKÉDEX NATIONAL =================
            is CollectionDest.Pokedex -> {
                DetailTopBar(
                    title = stringResource(R.string.national_pokedex),
                    subtitle = stringResource(R.string.unique_species),
                    badge = "${pokedex.ownedSpecies}/${pokedex.nationalTotal}",
                    gridCols = gridCols,
                    onToggleCols = { cycleGridCols() },
                    onBack = { dest = CollectionDest.Hub }
                )
                Spacer(Modifier.height(10.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridCols),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    // Clé en Int : un UInt n'entre pas dans un Bundle et fait planter la grille à l'affichage.
                    items(pokedex.slots, key = { it.pokedexNumber.toInt() }) { slot ->
                        val owned = slot.ownedQuantity > 0u
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(ObsidianPalette.Surface)
                                .border(1.dp, if (owned) ObsidianPalette.Accent.copy(alpha = 0.6f) else ObsidianPalette.Border, RoundedCornerShape(10.dp))
                                .clickable { onOpenCard(slot.representativeCardId) }
                                .padding(5.dp)
                        ) {
                            Box(
                                modifier = Modifier.fillMaxWidth().aspectRatio(63f / 88f).clip(RoundedCornerShape(6.dp)).background(ObsidianPalette.SurfaceElevated)
                            ) {
                                CardArtworkImage(
                                    imageUrl = slot.imageUrl,
                                    cardName = slot.name,
                                    cardNumber = "#${slot.pokedexNumber}",
                                    imageAlpha = if (owned) 1f else 0.30f,
                                    thumbnail = true,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Text(
                                    text = "#${slot.pokedexNumber}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = ObsidianPalette.TextPrimary,
                                    modifier = Modifier.align(Alignment.TopStart).padding(3.dp).background(ObsidianPalette.Background.copy(alpha = 0.78f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                                if (owned) {
                                    Text(
                                        text = "×${slot.ownedQuantity}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ObsidianPalette.Background,
                                        modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).background(ObsidianPalette.Accent, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = slot.name,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // ================= NIVEAU 2 : WISHLIST =================
            is CollectionDest.Wishlist -> {
                DetailTopBar(
                    title = stringResource(R.string.wishlist),
                    subtitle = stringResource(R.string.tracked_cards),
                    badge = "${wishlist.size}",
                    gridCols = gridCols,
                    onToggleCols = { cycleGridCols() },
                    onBack = { dest = CollectionDest.Hub }
                )
                Spacer(Modifier.height(10.dp))
                if (wishlist.isEmpty()) {
                    EmptyBinderState(stringResource(R.string.wishlist_empty))
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridCols),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(wishlist, key = { "${it.card.id}_${it.language}" }) { item ->
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ObsidianPalette.Surface)
                                    .border(1.dp, ObsidianPalette.Danger.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                    .clickable { onOpenCard(item.card.id) }
                                    .padding(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().aspectRatio(63f / 88f).clip(RoundedCornerShape(6.dp)).background(ObsidianPalette.SurfaceElevated)
                                ) {
                                    CardArtworkImage(
                                        imageUrl = item.card.imageUrl,
                                        cardName = item.card.name,
                                        cardNumber = item.card.number,
                                        thumbnail = true,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Icon(Icons.Rounded.Favorite, contentDescription = stringResource(R.string.favourite), tint = ObsidianPalette.Danger, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(15.dp))
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(item.card.name, fontSize = 11.sp, color = ObsidianPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                item.card.marketPriceEurCents?.let {
                                    Text(formatCents(it), fontSize = 11.sp, color = ObsidianPalette.Gain)
                                }
                            }
                        }
                    }
                }
            }

            // ================= NIVEAU 2 : DOUBLONS =================
            is CollectionDest.Duplicates -> {
                DetailTopBar(
                    title = stringResource(R.string.duplicates),
                    subtitle = stringResource(R.string.duplicates_subtitle),
                    badge = "${duplicates.size}",
                    listMode = listMode,
                    onToggleList = { toggleListMode() },
                    gridCols = gridCols,
                    onToggleCols = { cycleGridCols() },
                    onBack = { dest = CollectionDest.Hub }
                )
                Spacer(Modifier.height(10.dp))
                if (duplicates.isEmpty()) {
                    EmptyBinderState(stringResource(R.string.duplicates_empty))
                } else {
                    SlotCollection(
                        slots = duplicates,
                        gridCols = gridCols,
                        listMode = listMode,
                        onOpen = { slot -> onOpenCard(slot.cardId) },
                        onQuickAdd = { slot -> onOpenCard(slot.cardId) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (showCreateBinder) {
        AlertDialog(
            onDismissRequest = { showCreateBinder = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(stringResource(R.string.new_binder)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newBinderName,
                        onValueChange = { newBinderName = it },
                        label = { Text(stringResource(R.string.binder_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("pokemon" to "Pokémon", "one_piece" to "One Piece", "lorcana" to "Lorcana").forEach { (code, label) ->
                            val active = newBinderGame == code
                            Surface(
                                onClick = { newBinderGame = code },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                            ) {
                                Text(label, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("FR", "EN", "JP").forEach { lang ->
                            val active = newBinderLang == lang
                            Surface(
                                onClick = { newBinderLang = lang },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                            ) {
                                Text(lang, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = newBinderName.isNotBlank(),
                    onClick = {
                        val name = newBinderName.trim()
                        showCreateBinder = false
                        scope.launch {
                            val createdId = onEngine { engine.createCustomBinder(name, newBinderGame, newBinderLang, null) }
                            dest = CollectionDest.CustomBinderDetail(createdId)
                            onCollectionUpdated()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent)
                ) { Text(stringResource(R.string.create)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateBinder = false }) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted) }
            }
        )
    }

    val activeCustom = dest as? CollectionDest.CustomBinderDetail
    if (showRenameDialog && activeCustom != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(stringResource(R.string.rename_binder)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text(stringResource(R.string.new_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        val newName = renameText.trim()
                        showRenameDialog = false
                        scope.launch {
                            onEngine { engine.renameBinder(activeCustom.binderId, newName) }
                            loadDestination(dest)
                            onCollectionUpdated()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.Background)
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted) }
            }
        )
    }
}
