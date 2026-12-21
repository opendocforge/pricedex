package fr.pepite.app.ui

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
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CatchingPokemon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiBinderSlot
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiPokedexSummary
import uniffi.pricedex_ffi.FfiWishlistItem
import uniffi.pricedex_ffi.PriceDexEngine

enum class CollectionQuickJump { POKEDEX, WISHLIST, DUPLICATES, MASTER }

private sealed interface CollectionDest {
    data object Hub : CollectionDest
    data class SetDetail(val set: FfiCardSet) : CollectionDest
    data class Family(val family: SeriesFamily) : CollectionDest
    data class CustomBinderDetail(val binderId: String) : CollectionDest
    data object MasterSet : CollectionDest
    data object Pokedex : CollectionDest
    data object Wishlist : CollectionDest
    data object Duplicates : CollectionDest
}

@Composable
fun BinderGridScreen(
    engine: PriceDexEngine,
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
    /** Recherche du catalogue (cartes et scellés), fusionnée dans Collection. */
    catalogQuery: String = "",
    onCatalogQueryChange: (String) -> Unit = {},
    catalogResults: (@Composable (Modifier) -> Unit)? = null
) {
    var hubTab by remember { mutableIntStateOf(0) } // 0 = Extensions, 1 = Mes Listes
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
            is CollectionDest.Family -> Unit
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
            it.nameFr.contains(q, ignoreCase = true) ||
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        when (val current = dest) {
            // ================= NIVEAU 1 : HUB COLLECTION =================
            is CollectionDest.Hub -> {
                Text(
                    text = stringResource(R.string.tab_collection),
                    style = MaterialTheme.typography.headlineMedium,
                    color = ObsidianPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(10.dp))

                // Switch sobre 2 choix : Extensions / Mes Listes
                HairlineCard(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(0 to stringResource(R.string.binder_tab_sets, filteredSets.size), 1 to stringResource(R.string.binder_tab_lists)).forEach { (idx, label) ->
                            val active = hubTab == idx
                            Surface(
                                onClick = { hubTab = idx },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(9.dp),
                                color = if (active) ObsidianPalette.SurfaceElevated else Color.Transparent,
                                border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null
                            ) {
                                Box(Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (hubTab == 0) {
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
                        modifier = Modifier.fillMaxWidth()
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
                                                text = set.nameFr,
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
                                        text = stringResource(section.titleRes).uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.Accent,
                                        letterSpacing = 1.1.sp,
                                        fontWeight = FontWeight.SemiBold,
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
                                        icon = Icons.Rounded.CatchingPokemon,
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
                                    text = "MES CLASSEURS (${customBinders.size})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ObsidianPalette.TextMuted,
                                    letterSpacing = 1.1.sp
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
                    title = current.set.nameFr,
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
                        text = stringResource(R.string.binder_missing_value, String.format("%.2f €", missingValueCents / 100.0)),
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
                        cardName = slot.nameFr,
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
                        cardName = slot.nameFr,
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
                                    cardName = slot.nameFr,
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
                                text = slot.nameFr,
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
                                        cardName = item.card.nameFr,
                                        cardNumber = item.card.number,
                                        thumbnail = true,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Icon(Icons.Rounded.Favorite, contentDescription = stringResource(R.string.favourite), tint = ObsidianPalette.Danger, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(15.dp))
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(item.card.nameFr, fontSize = 11.sp, color = ObsidianPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                item.card.marketPriceEurCents?.let {
                                    Text(String.format("%.2f €", it / 100.0), fontSize = 11.sp, color = ObsidianPalette.Gain)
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

@Composable
private fun DetailTopBar(
    title: String,
    subtitle: String,
    badge: String,
    gridCols: Int,
    onToggleCols: () -> Unit,
    onBack: () -> Unit,
    /** null : cet écran n'a pas d'affichage en liste. */
    listMode: Boolean? = null,
    onToggleList: () -> Unit = {}
) {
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (listMode != null) {
                Surface(
                    onClick = onToggleList,
                    shape = RoundedCornerShape(8.dp),
                    color = ObsidianPalette.Surface,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(
                        imageVector = if (listMode) Icons.Rounded.GridView else Icons.AutoMirrored.Rounded.ViewList,
                        contentDescription = stringResource(if (listMode) R.string.view_as_grid else R.string.view_as_list),
                        tint = ObsidianPalette.Accent,
                        modifier = Modifier.padding(6.dp).size(16.dp)
                    )
                }
            }
            if (listMode != true) {
                Surface(
                    onClick = onToggleCols,
                    shape = RoundedCornerShape(8.dp),
                    color = ObsidianPalette.Surface,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(Icons.Rounded.GridView, contentDescription = null, tint = ObsidianPalette.Accent, modifier = Modifier.size(13.dp))
                        Text(
                            text = stringResource(R.string.grid_columns, gridCols),
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianPalette.Accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            StatusPill(text = badge, textColor = ObsidianPalette.Gain, backgroundColor = ObsidianPalette.GainTint)
        }
    }
}

@Composable
private fun ListTileCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    HairlineCard(
        cornerRadius = 16.dp,
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(shape = RoundedCornerShape(10.dp), color = accent.copy(alpha = 0.14f)) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.padding(8.dp).size(20.dp))
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary, maxLines = 1)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, maxLines = 1)
            }
        }
    }
}

@Composable
private fun EmptyBinderState(text: String) {
    HairlineCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = text,
            modifier = Modifier.padding(20.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianPalette.TextSecondary
        )
    }
}

@Composable
private fun BinderCardTile(
    slot: FfiBinderSlot,
    compact: Boolean,
    onOpenDetail: () -> Unit,
    onQuickAdd: () -> Unit
) {
    val owned = slot.ownedQuantity > 0u
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(ObsidianPalette.Surface)
            .border(1.dp, if (owned) ObsidianPalette.Accent.copy(alpha = 0.55f) else ObsidianPalette.Border, RoundedCornerShape(10.dp))
            .clickable(onClick = onOpenDetail)
            .padding(5.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(63f / 88f).clip(RoundedCornerShape(6.dp)).background(ObsidianPalette.SurfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            CardArtworkImage(
                imageUrl = slot.imageUrl,
                cardName = slot.nameFr,
                cardNumber = slot.number,
                imageAlpha = if (owned) 1f else 0.42f,
                thumbnail = true,
                modifier = Modifier.fillMaxSize()
            )
            if (owned) {
                Text(
                    text = "×${slot.ownedQuantity}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.Background,
                    modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).background(ObsidianPalette.Accent, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
                )
            } else {
                Surface(
                    onClick = onQuickAdd,
                    shape = RoundedCornerShape(6.dp),
                    color = ObsidianPalette.Background.copy(alpha = 0.78f),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.quick_add), tint = ObsidianPalette.Accent, modifier = Modifier.padding(3.dp).size(13.dp))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = slot.nameFr,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // En 4 colonnes, « 001 » au lieu de « 001/165 » : le prix garde sa place.
            Text(
                if (compact) slot.number.substringBefore('/') else slot.number,
                fontSize = 11.sp,
                color = ObsidianPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            slot.marketPriceEurCents?.let {
                Text(
                    if (compact) formatCompactEuroCents(it) else "${priceFlag(slot.cardId)} ${formatCompactEuroCents(it)}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.Gain,
                    maxLines = 1
                )
            }
        }
    }
}

private fun gameLabel(code: String): String = when (code) {
    "one_piece" -> "One Piece"
    "lorcana" -> "Lorcana"
    else -> "Pokémon"
}

/** Logo de l'extension (TCGdex, en français puis en anglais), sinon une pastille neutre. */
@Composable
private fun SetLogo(set: FfiCardSet, modifier: Modifier = Modifier.width(64.dp).height(34.dp)) {
    var model by remember(set.logoUrl) { mutableStateOf(set.logoUrl) }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val url = model
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = set.nameFr,
                contentScale = ContentScale.Fit,
                onError = { model = if ("/fr/" in url) url.replace("/fr/", "/en/") else null },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Sans logo : pastille neutre (le code de l'extension est déjà écrit à côté).
            Surface(
                shape = RoundedCornerShape(9.dp),
                color = ObsidianPalette.SurfaceElevated,
                border = BorderStroke(1.dp, ObsidianPalette.BorderSubtle),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Style, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** Collections en cours : grandes tuiles sur deux colonnes, logo, progression et pourcentage. */
@Composable
private fun InProgressSets(
    sets: List<FfiCardSet>,
    ownedBySet: Map<String, Int>,
    showAll: Boolean,
    onToggleShowAll: () -> Unit,
    onOpenSet: (FfiCardSet) -> Unit
) {
    val previewCount = 4
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.in_progress_title).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.Accent,
                letterSpacing = 1.1.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = pluralStringResource(R.plurals.series_set_count, sets.size, sets.size),
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.TextMuted
            )
        }
        val visible = if (showAll) sets else sets.take(previewCount)
        visible.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { set ->
                    InProgressTile(set, ownedBySet[set.id] ?: 0, Modifier.weight(1f)) { onOpenSet(set) }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (sets.size > previewCount) {
            TextButton(onClick = onToggleShowAll, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(
                    text = if (showAll) stringResource(R.string.in_progress_show_less) else stringResource(R.string.in_progress_show_all, sets.size),
                    color = ObsidianPalette.TextSecondary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun InProgressTile(set: FfiCardSet, owned: Int, modifier: Modifier, onClick: () -> Unit) {
    val total = set.totalCards.toInt().coerceAtLeast(1)
    val pct = (owned.toFloat() / total).coerceIn(0f, 1f)
    val complete = owned >= total
    val barColor = if (complete) ObsidianPalette.Gain else ObsidianPalette.Accent
    HairlineCard(
        cornerRadius = 16.dp,
        borderColor = if (complete) ObsidianPalette.Gain.copy(alpha = 0.6f) else ObsidianPalette.Accent.copy(alpha = 0.45f),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            SetLogo(set, Modifier.fillMaxWidth().height(58.dp))
            Spacer(Modifier.height(10.dp))
            Text(
                text = set.nameFr,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = ObsidianPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = "$owned/${set.totalCards}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = ObsidianPalette.TextSecondary
                )
                Text(
                    text = stringResource(R.string.in_progress_percent, (pct * 100).roundToInt()),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = if (complete) ObsidianPalette.Gain else ObsidianPalette.TextPrimary
                )
            }
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ObsidianPalette.SurfaceElevated)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(pct)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(barColor)
                )
            }
        }
    }
}

/** « 2023-09-22 » → « sept. 2023 » dans la langue de l'appareil. */
internal fun formatReleaseMonth(isoDate: String?): String? = isoDate?.let {
    runCatching {
        java.time.LocalDate.parse(it.take(10))
            .format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.getDefault()))
    }.getOrNull()
}

/** Drapeau de la langue d'impression dont la cote est affichée. */
internal fun priceFlag(cardId: String): String = if (cardId.startsWith("pkmn-jp-")) "🇯🇵" else "🇫🇷"

/** Cartes d'un classeur, en grille (2 à 4 colonnes) ou en liste. */
@Composable
private fun SlotCollection(
    slots: List<FfiBinderSlot>,
    gridCols: Int,
    listMode: Boolean,
    onOpen: (FfiBinderSlot) -> Unit,
    onQuickAdd: (FfiBinderSlot) -> Unit,
    modifier: Modifier = Modifier
) {
    if (listMode) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = modifier
        ) {
            items(slots, key = { it.cardId }) { slot ->
                BinderCardRow(slot, onOpenDetail = { onOpen(slot) }, onQuickAdd = { onQuickAdd(slot) })
            }
        }
    } else {
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridCols),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = modifier
        ) {
            items(slots, key = { it.cardId }) { slot ->
                BinderCardTile(
                    slot = slot,
                    compact = gridCols == 4,
                    onOpenDetail = { onOpen(slot) },
                    onQuickAdd = { onQuickAdd(slot) }
                )
            }
        }
    }
}

@Composable
private fun BinderCardRow(slot: FfiBinderSlot, onOpenDetail: () -> Unit, onQuickAdd: () -> Unit) {
    val owned = slot.ownedQuantity > 0u
    HairlineCard(
        cornerRadius = 12.dp,
        borderColor = if (owned) ObsidianPalette.Accent.copy(alpha = 0.45f) else ObsidianPalette.Border,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenDetail)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardArtworkImage(
                imageUrl = slot.imageUrl,
                cardName = slot.nameFr,
                cardNumber = slot.number,
                imageAlpha = if (owned) 1f else 0.45f,
                compactPlaceholder = true,
                modifier = Modifier.width(36.dp).aspectRatio(63f / 88f).clip(RoundedCornerShape(4.dp))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    slot.nameFr,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    listOf(slot.number, slot.rarity).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                slot.marketPriceEurCents?.let {
                    Text("${priceFlag(slot.cardId)} ${formatCompactEuroCents(it)}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.Gain, maxLines = 1)
                }
                if (owned) {
                    Text("×${slot.ownedQuantity}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = ObsidianPalette.Accent)
                }
            }
            if (!owned) {
                Surface(
                    onClick = onQuickAdd,
                    shape = RoundedCornerShape(8.dp),
                    color = ObsidianPalette.SurfaceElevated,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.quick_add), tint = ObsidianPalette.Accent, modifier = Modifier.padding(5.dp).size(16.dp))
                }
            }
        }
    }
}

/** Une extension dans une liste : logo, nom, code, nombre de cartes, date, progression. */
@Composable
private fun SetListRow(set: FfiCardSet, ownedInSet: Int, onClick: () -> Unit) {
    val totalInSet = set.totalCards.toInt().coerceAtLeast(1)
    val pct = (ownedInSet.toFloat() / totalInSet.toFloat()).coerceIn(0f, 1f)
    HairlineCard(
        cornerRadius = 14.dp,
        borderColor = if (ownedInSet > 0) ObsidianPalette.Accent.copy(alpha = 0.45f) else ObsidianPalette.Border,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SetLogo(set)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = set.nameFr,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = set.code.take(8),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = ObsidianPalette.TextSecondary,
                            modifier = Modifier
                                .border(1.dp, ObsidianPalette.Border, RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                        val details = listOfNotNull(
                            pluralStringResource(R.plurals.set_card_count, set.totalCards.toInt(), set.totalCards.toInt()),
                            formatReleaseMonth(set.releaseDate),
                            if (set.id.startsWith("pkmn-jp-")) "🇯🇵" else null
                        ).joinToString(" · ")
                        Text(
                            text = details,
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianPalette.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (ownedInSet > 0) {
                    StatusPill(
                        text = "$ownedInSet/${set.totalCards}",
                        textColor = ObsidianPalette.Gain,
                        backgroundColor = ObsidianPalette.GainTint
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = ObsidianPalette.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (ownedInSet > 0) {
                Spacer(Modifier.height(7.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianPalette.SurfaceElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(pct)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(ObsidianPalette.Accent)
                    )
                }
            }
        }
    }
}

/** Une famille d'extensions (XY, McDonald's…) : logo de sa dernière extension, nombre, années, progression. */
@Composable
private fun FamilyRow(group: FamilyGroup, ownedBySet: Map<String, Int>, onClick: () -> Unit) {
    val owned = group.sets.sumOf { ownedBySet[it.id] ?: 0 }
    val total = group.sets.sumOf { it.totalCards.toInt() }.coerceAtLeast(1)
    HairlineCard(
        cornerRadius = 16.dp,
        borderColor = if (owned > 0) ObsidianPalette.Accent.copy(alpha = 0.45f) else ObsidianPalette.Border,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SetLogo(group.sets.first(), Modifier.width(84.dp).height(46.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.family.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = ObsidianPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOfNotNull(
                            pluralStringResource(R.plurals.series_set_count, group.sets.size, group.sets.size),
                            familyYears(group.sets)
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted,
                        maxLines = 1
                    )
                }
                if (owned > 0) {
                    StatusPill(
                        text = pluralStringResource(R.plurals.family_owned_cards, owned, owned),
                        textColor = ObsidianPalette.Gain,
                        backgroundColor = ObsidianPalette.GainTint
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = ObsidianPalette.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (owned > 0) {
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianPalette.SurfaceElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((owned.toFloat() / total).coerceIn(0.01f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(ObsidianPalette.Accent)
                    )
                }
            }
        }
    }
}
