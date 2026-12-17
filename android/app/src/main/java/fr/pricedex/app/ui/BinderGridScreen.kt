package fr.pricedex.app.ui

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiAddCardRequest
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
    onOpenTrade: () -> Unit = {},
    onOpenAlerts: () -> Unit = {}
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

    var gridCols by remember { mutableIntStateOf(3) }
    var selectedGame by remember { mutableStateOf<String?>(null) }
    var setSearch by remember { mutableStateOf("") }
    var onlyMissing by remember { mutableStateOf(false) }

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
    val groupedSets = remember(filteredSets, otherSetsLabel) {
        filteredSets.groupBy { it.series.ifBlank { otherSetsLabel } }
    }

    BackHandler(enabled = dest != CollectionDest.Hub) {
        dest = CollectionDest.Hub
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
                        onValueChange = { setSearch = it },
                        placeholder = { Text(stringResource(R.string.filter_set_hint), color = ObsidianPalette.TextMuted, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(19.dp)) },
                        trailingIcon = if (setSearch.isNotEmpty()) {
                            {
                                IconButton(onClick = { setSearch = "" }) {
                                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.clear), tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                                }
                            }
                        } else null,
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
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
                    Spacer(Modifier.height(8.dp))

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
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Text(
                                    text = label,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Liste verticale d'extensions groupées par Bloc / Série
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        groupedSets.forEach { (seriesName, seriesSets) ->
                            item(key = "hdr_$seriesName") {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = seriesName.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.ChampagneGold,
                                        letterSpacing = 1.1.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "${seriesSets.size} ext.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.TextMuted
                                    )
                                }
                            }
                            items(seriesSets, key = { it.id }) { set ->
                                val ownedInSet = ownedBySet[set.id] ?: 0
                                val totalInSet = set.totalCards.toInt().coerceAtLeast(1)
                                val pct = (ownedInSet.toFloat() / totalInSet.toFloat()).coerceIn(0f, 1f)
                                HairlineCard(
                                    cornerRadius = 14.dp,
                                    borderColor = if (ownedInSet > 0) ObsidianPalette.Emerald.copy(alpha = 0.45f) else ObsidianPalette.Border,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onlyMissing = false
                                            dest = CollectionDest.SetDetail(set)
                                        }
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(9.dp),
                                                color = ObsidianPalette.SurfaceElevated,
                                                border = BorderStroke(1.dp, ObsidianPalette.Border)
                                            ) {
                                                Text(
                                                    text = set.code.take(7),
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = ObsidianPalette.ChampagneGold
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = set.nameFr,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = ObsidianPalette.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = pluralStringResource(R.plurals.set_card_count, set.totalCards.toInt(), set.totalCards.toInt()) + " · " + (if (set.id.startsWith("pkmn-jp-")) "Pokémon JP" else gameLabel(set.game)),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = ObsidianPalette.TextMuted
                                                )
                                            }
                                            if (ownedInSet > 0) {
                                                StatusPill(
                                                    text = "$ownedInSet/${set.totalCards}",
                                                    textColor = ObsidianPalette.EmeraldBright,
                                                    backgroundColor = ObsidianPalette.EmeraldTint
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
                                                        .background(ObsidianPalette.Emerald)
                                                )
                                            }
                                        }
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
                                        accent = ObsidianPalette.EmeraldBright,
                                        title = stringResource(R.string.national_pokedex),
                                        subtitle = stringResource(R.string.pokedex_species_count, pokedex.ownedSpecies.toInt(), pokedex.nationalTotal.toInt()),
                                        modifier = Modifier.weight(1f),
                                        onClick = { dest = CollectionDest.Pokedex }
                                    )
                                    ListTileCard(
                                        icon = Icons.Rounded.AutoAwesome,
                                        accent = ObsidianPalette.ChampagneGold,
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
                                        accent = ObsidianPalette.EmeraldBright,
                                        title = stringResource(R.string.trade_tile_title),
                                        subtitle = stringResource(R.string.trade_tile_subtitle),
                                        modifier = Modifier.weight(1f),
                                        onClick = onOpenTrade
                                    )
                                    ListTileCard(
                                        icon = Icons.Rounded.NotificationsActive,
                                        accent = ObsidianPalette.ChampagneGold,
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
                                    color = ObsidianPalette.ChampagneTint,
                                    border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.65f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, tint = ObsidianPalette.ChampagneGold, modifier = Modifier.size(14.dp))
                                        Text(stringResource(R.string.new_label), fontSize = 11.sp, color = ObsidianPalette.ChampagneGold, fontWeight = FontWeight.SemiBold)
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
                                            color = ObsidianPalette.ChampagneTint
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Folder,
                                                contentDescription = null,
                                                tint = ObsidianPalette.ChampagneGold,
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
            is CollectionDest.SetDetail -> {
                val ownedCount = setSlots.count { it.ownedQuantity > 0u }
                val progress = ownedCount.toFloat() / setSlots.size.coerceAtLeast(1).toFloat()
                val missingValueCents = setSlots.filter { it.ownedQuantity == 0u }.sumOf { it.marketPriceEurCents ?: 0L }

                DetailTopBar(
                    title = current.set.nameFr,
                    subtitle = "${current.set.series} · ${current.set.code}",
                    badge = "$ownedCount/${setSlots.size}",
                    gridCols = gridCols,
                    onToggleCols = { gridCols = if (gridCols == 3) 4 else 3 },
                    onBack = { dest = CollectionDest.Hub }
                )

                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(ObsidianPalette.SurfaceElevated)
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(ObsidianPalette.Emerald)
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
                    Surface(
                        onClick = { onlyMissing = !onlyMissing },
                        shape = RoundedCornerShape(8.dp),
                        color = if (onlyMissing) ObsidianPalette.EmeraldTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (onlyMissing) ObsidianPalette.Emerald else ObsidianPalette.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (onlyMissing) Icons.Rounded.Check else Icons.Rounded.FilterList,
                                contentDescription = null,
                                tint = if (onlyMissing) ObsidianPalette.EmeraldBright else ObsidianPalette.TextMuted,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(stringResource(R.string.missing_label), fontSize = 11.sp, color = if (onlyMissing) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary)
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                var pendingQuickAddSlot by remember { mutableStateOf<FfiBinderSlot?>(null) }
                val visibleSlots = if (onlyMissing) setSlots.filter { it.ownedQuantity == 0u } else setSlots
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridCols),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(visibleSlots, key = { it.cardId }) { slot ->
                        BinderCardTile(
                            slot = slot,
                            compact = gridCols == 4,
                            onOpenDetail = { onOpenCard(slot.cardId) },
                            onQuickAdd = { pendingQuickAddSlot = slot }
                        )
                    }
                }

                pendingQuickAddSlot?.let { slot ->
                    QuickAddCardDialog(
                        cardName = slot.nameFr,
                        cardNumber = slot.number,
                        defaultLanguage = if (current.set.id.startsWith("pkmn-jp-")) "JP" else preferredCardLanguage(),
                        marketPriceEurCents = slot.marketPriceEurCents,
                        onDismiss = { pendingQuickAddSlot = null },
                        onConfirm = { lang, cond, qty, paidCents ->
                            pendingQuickAddSlot = null
                            scope.launch {
                                onEngine {
                                    engine.addCardToCollection(
                                        FfiAddCardRequest(
                                            catalogId = slot.cardId,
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
                                }
                                loadDestination(dest)
                                onCollectionUpdated()
                            }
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
                    gridCols = gridCols,
                    onToggleCols = { gridCols = if (gridCols == 3) 4 else 3 },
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
                            border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.6f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(stringResource(R.string.rename), fontSize = 12.sp, color = ObsidianPalette.ChampagneGold)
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
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridCols),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(customSlots, key = { it.cardId }) { slot ->
                            BinderCardTile(
                                slot = slot,
                                compact = gridCols == 4,
                                onOpenDetail = { onOpenCard(slot.cardId) },
                                onQuickAdd = { onOpenCard(slot.cardId) }
                            )
                        }
                    }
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
                    gridCols = gridCols,
                    onToggleCols = { gridCols = if (gridCols == 3) 4 else 3 },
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
                            color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                        ) {
                            Text(name, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                var pendingMasterSlot by remember { mutableStateOf<FfiBinderSlot?>(null) }
                if (masterSlots.isEmpty()) {
                    EmptyBinderState(stringResource(R.string.master_no_card, masterQuery))
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridCols),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(masterSlots, key = { it.cardId }) { slot ->
                            BinderCardTile(
                                slot = slot,
                                compact = gridCols == 4,
                                onOpenDetail = { onOpenCard(slot.cardId) },
                                onQuickAdd = { pendingMasterSlot = slot }
                            )
                        }
                    }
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
                            scope.launch {
                                onEngine {
                                    engine.addCardToCollection(
                                        FfiAddCardRequest(
                                            catalogId = slot.cardId,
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
                                            notes = "Master Set $masterQuery"
                                        )
                                    )
                                }
                                loadDestination(dest)
                                onCollectionUpdated()
                            }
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
                    onToggleCols = { gridCols = if (gridCols == 3) 4 else 3 },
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
                    items(pokedex.slots, key = { it.pokedexNumber }) { slot ->
                        val owned = slot.ownedQuantity > 0u
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(ObsidianPalette.Surface)
                                .border(1.dp, if (owned) ObsidianPalette.Emerald.copy(alpha = 0.6f) else ObsidianPalette.Border, RoundedCornerShape(10.dp))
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
                                        modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).background(ObsidianPalette.Emerald, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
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
                    onToggleCols = { gridCols = if (gridCols == 3) 4 else 3 },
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
                                    Text(String.format("%.2f €", it / 100.0), fontSize = 11.sp, color = ObsidianPalette.EmeraldBright)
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
                    gridCols = gridCols,
                    onToggleCols = { gridCols = if (gridCols == 3) 4 else 3 },
                    onBack = { dest = CollectionDest.Hub }
                )
                Spacer(Modifier.height(10.dp))
                if (duplicates.isEmpty()) {
                    EmptyBinderState(stringResource(R.string.duplicates_empty))
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridCols),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(duplicates, key = { it.cardId }) { slot ->
                            BinderCardTile(
                                slot = slot,
                                compact = gridCols == 4,
                                onOpenDetail = { onOpenCard(slot.cardId) },
                                onQuickAdd = { onOpenCard(slot.cardId) }
                            )
                        }
                    }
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
                                color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                            ) {
                                Text(label, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("FR", "EN", "JP").forEach { lang ->
                            val active = newBinderLang == lang
                            Surface(
                                onClick = { newBinderLang = lang },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Text(lang, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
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
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Emerald, contentColor = ObsidianPalette.OnEmerald)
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
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.ChampagneGold, contentColor = ObsidianPalette.Background)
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
    onBack: () -> Unit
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
            Surface(
                onClick = onToggleCols,
                shape = RoundedCornerShape(8.dp),
                color = ObsidianPalette.Surface,
                border = BorderStroke(1.dp, ObsidianPalette.Border)
            ) {
                Text(
                    text = if (gridCols == 3) "3×3" else "4×4",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.ChampagneGold,
                    fontWeight = FontWeight.SemiBold
                )
            }
            StatusPill(text = badge, textColor = ObsidianPalette.EmeraldBright, backgroundColor = ObsidianPalette.EmeraldTint)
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
            .border(1.dp, if (owned) ObsidianPalette.ChampagneGold.copy(alpha = 0.55f) else ObsidianPalette.Border, RoundedCornerShape(10.dp))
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
                    modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).background(ObsidianPalette.ChampagneGold, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
                )
            } else {
                Surface(
                    onClick = onQuickAdd,
                    shape = RoundedCornerShape(6.dp),
                    color = ObsidianPalette.Background.copy(alpha = 0.78f),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.quick_add), tint = ObsidianPalette.ChampagneGold, modifier = Modifier.padding(3.dp).size(13.dp))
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
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(slot.number, fontSize = 11.sp, color = ObsidianPalette.TextMuted, maxLines = 1)
            slot.marketPriceEurCents?.let {
                Text(formatCompactEuroCents(it), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.EmeraldBright, maxLines = 1)
            }
        }
    }
}

private fun gameLabel(code: String): String = when (code) {
    "one_piece" -> "One Piece"
    "lorcana" -> "Lorcana"
    else -> "Pokémon"
}
