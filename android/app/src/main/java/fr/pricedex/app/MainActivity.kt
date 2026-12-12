package fr.pricedex.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import fr.pricedex.app.ui.BinderGridScreen
import fr.pricedex.app.ui.QrCodeView
import fr.pricedex.app.ui.ScannerScreen
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.FfiTradeBalance
import uniffi.pricedex_ffi.FfiTriggeredAlert
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var engine: PriceDexEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dbFile = File(filesDir, "pricedex.db")
        engine = PriceDexEngine(dbFile.absolutePath)

        // First-launch merge of bundled offline TCGdex catalog snapshot (FR/EN/JP)
        mergeBundledCatalogOnce()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PriceDexRoot(engine = engine)
            }
        }
    }

    private fun mergeBundledCatalogOnce() {
        val marker = File(filesDir, ".catalog_v020_merged")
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
}

@Composable
fun PriceDexRoot(engine: PriceDexEngine) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var portfolio by remember { mutableStateOf(engine.getPortfolioSummary("EUR", null)) }
    var binders by remember { mutableStateOf(engine.listBinders()) }
    var sets by remember { mutableStateOf(engine.listSets()) }
    var alerts by remember { mutableStateOf(engine.checkTriggeredAlerts()) }
    var query by remember { mutableStateOf("") }
    var cards by remember { mutableStateOf(engine.searchCards("", 80u)) }
    var sealedProducts by remember { mutableStateOf(engine.listSealedProducts()) }
    var trade by remember { mutableStateOf(engine.createTradeSession("EUR")) }
    var tradeQrUri by remember { mutableStateOf<String?>(null) }

    fun refreshAll() {
        portfolio = engine.getPortfolioSummary("EUR", null)
        binders = engine.listBinders()
        sets = engine.listSets()
        alerts = engine.checkTriggeredAlerts()
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { refreshAll(); selectedTab = 0 },
                    label = { Text("Portfolio") },
                    icon = { Text("€") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    label = { Text("Classeur") },
                    icon = { Text("⊞") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    label = { Text("Scanner") },
                    icon = { Text("📷") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    label = { Text("Catalogue") },
                    icon = { Text("🔍") }
                )
                NavigationBarItem(
                    selected = selectedTab == 4,
                    onClick = { selectedTab = 4 },
                    label = { Text("Échange") },
                    icon = { Text("⇄") }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (selectedTab) {
                0 -> PortfolioScreen(
                    summary = portfolio,
                    binders = binders,
                    alerts = alerts,
                    onCreateSampleAlert = {
                        engine.createPriceAlert("pkmn-sv3pt5-199", "FR", "above", 18000L, "EUR")
                        refreshAll()
                    },
                    onRemoveEntry = { entryId ->
                        engine.removeCollectionEntry(entryId)
                        refreshAll()
                    }
                )
                1 -> BinderGridScreen(
                    engine = engine,
                    sets = sets,
                    onCollectionUpdated = { refreshAll() }
                )
                2 -> ScannerScreen(
                    engine = engine,
                    onCollectionUpdated = { refreshAll() },
                    onTradeQrScanned = { uri ->
                        trade = engine.importTradeQrUri(uri)
                        tradeQrUri = uri
                        selectedTab = 4
                    }
                )
                3 -> CatalogScreen(
                    query = query,
                    cards = cards,
                    sealedProducts = sealedProducts,
                    onQueryChange = {
                        query = it
                        cards = engine.searchCards(it, 80u)
                    },
                    onAddCard = { card, asPsa10 ->
                        engine.addCardToCollection(
                            FfiAddCardRequest(
                                catalogId = card.id,
                                binderId = "binder-default-151-fr",
                                language = "FR",
                                finish = "alt_art",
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
                4 -> TradeScreen(
                    balance = trade,
                    qrUri = tradeQrUri,
                    cards = cards,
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
                    onReset = {
                        trade = engine.createTradeSession("EUR")
                        tradeQrUri = null
                    }
                )
            }
        }
    }
}

@Composable
private fun PortfolioScreen(
    summary: FfiPortfolioSummary,
    binders: List<FfiBinder>,
    alerts: List<FfiTriggeredAlert>,
    onCreateSampleAlert: () -> Unit,
    onRemoveEntry: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "PriceDex v0.2",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Cœur 100% Rust · Hors-ligne · OCR + TCGdex",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF38BDF8)
                    )
                }
                OutlinedButton(onClick = onCreateSampleAlert) {
                    Text("🔔 Alerte")
                }
            }
        }

        if (alerts.isNotEmpty()) {
            item {
                ElevatedCard(
                    colors = CardDefaults.elevatedCardColors(containerColor = Color(0xFF1E3A5F)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("🔔 ${alerts.size} alerte(s) de prix déclenchée(s)", fontWeight = FontWeight.Bold, color = Color(0xFFFACC15))
                        alerts.forEach { a ->
                            Text(
                                "${a.catalogId} : ${formatCents(a.currentPriceCents)} (seuil ${a.direction} ${formatCents(a.thresholdCents)})",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }

        item {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Valeur estimée (${summary.currency})", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = formatCents(summary.totalMarketValueCents),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    val pnlColor = if (summary.unrealizedPnlCents >= 0) Color(0xFF34D399) else Color(0xFFF87171)
                    Text(
                        "P&L latent : ${formatCents(summary.unrealizedPnlCents)} (${String.format("%.1f", summary.roiPercent)}%)",
                        color = pnlColor,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text("Liquidité moyenne : ${summary.averageLiquidityScore}/100 · ${summary.totalItems} objets")
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Brutes : ${formatCents(summary.singlesValueCents)}", style = MaterialTheme.typography.bodySmall)
                        Text("Gradées : ${formatCents(summary.gradedValueCents)}", style = MaterialTheme.typography.bodySmall)
                        Text("Scellé : ${formatCents(summary.sealedValueCents)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (binders.isNotEmpty()) {
            item {
                Text("Classeurs guidés", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            items(binders) { b ->
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(b.name, fontWeight = FontWeight.SemiBold)
                            Text("${b.ownedUnique}/${b.totalTarget} (${String.format("%.1f", b.completionPercent)}%)")
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { (b.completionPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        item {
            Text(
                if (summary.entries.isEmpty()) "Ta collection est vide — ajoute une carte depuis le Classeur, le Catalogue ou le Scanner !"
                else "Mes objets (${summary.entries.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        items(summary.entries) { entry ->
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${entry.catalogId} ×${entry.quantity}", fontWeight = FontWeight.SemiBold)
                        Text(
                            "${formatCents(entry.totalMarketValueCents)} · ${entry.liquidityLabel} (${entry.liquidityScore}/100)",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    TextButton(onClick = { onRemoveEntry(entry.entryId) }) {
                        Text("Retirer", color = Color(0xFFF87171))
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogScreen(
    query: String,
    cards: List<FfiCard>,
    sealedProducts: List<FfiSealedProduct>,
    onQueryChange: (String) -> Unit,
    onAddCard: (FfiCard, Boolean) -> Unit,
    onAddSealed: (FfiSealedProduct) -> Unit
) {
    var showSealed by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !showSealed, onClick = { showSealed = false }, label = { Text("Cartes (${cards.size})") })
            FilterChip(selected = showSealed, onClick = { showSealed = true }, label = { Text("Scellé (${sealedProducts.size})") })
        }
        Spacer(Modifier.height(8.dp))

        if (!showSealed) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                label = { Text("Recherche hors-ligne (nom FR/EN/JP, n°, artiste)") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(cards, key = { it.id }) { card ->
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                                        .clip(RoundedCornerShape(6.dp))
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${card.nameFr} (${card.number})", fontWeight = FontWeight.SemiBold)
                                Text("${card.rarity} · ${card.illustrator ?: card.setId}", style = MaterialTheme.typography.bodySmall)
                                card.marketPriceEurCents?.let {
                                    Text(
                                        "Cote FR : ${formatCents(it)} · ${card.sales30d} ventes/30j",
                                        color = Color(0xFF38BDF8),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(onClick = { onAddCard(card, false) }) { Text("+1 NM") }
                                    OutlinedButton(onClick = { onAddCard(card, true) }) { Text("+1 PSA 10") }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sealedProducts) { product ->
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(product.nameFr, fontWeight = FontWeight.SemiBold)
                                Text("EAN : ${product.eanBarcode ?: "—"}", style = MaterialTheme.typography.bodySmall)
                                product.marketPriceEurCents?.let {
                                    Text("Cote : ${formatCents(it)}", color = Color(0xFF38BDF8))
                                }
                            }
                            Button(onClick = { onAddSealed(product) }) { Text("+1") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TradeScreen(
    balance: FfiTradeBalance,
    qrUri: String?,
    cards: List<FfiCard>,
    onAddItem: (String, FfiCard) -> Unit,
    onReset: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Salon ${balance.roomCode}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            TextButton(onClick = onReset) { Text("Nouveau") }
        }
        Spacer(Modifier.height(8.dp))
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Mon côté : ${formatCents(balance.myTotalCents)}")
                    Text("Partenaire : ${formatCents(balance.partnerTotalCents)}")
                    Text("Écart : ${formatCents(balance.deltaForMeCents)} (${String.format("%.1f", balance.imbalancePercent)}%)")
                    Spacer(Modifier.height(4.dp))
                    Text("Verdict : ${balance.verdict}", fontWeight = FontWeight.Bold, color = Color(0xFF34D399))
                }
                qrUri?.let { uri ->
                    Spacer(Modifier.width(10.dp))
                    QrCodeView(content = uri, size = 104.dp)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("Ajouter une carte à l'échange :", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(cards.take(30)) { card ->
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(card.nameFr, fontWeight = FontWeight.Medium)
                            Text(formatCents(card.marketPriceEurCents ?: 0L), style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { onAddItem("mine", card) }) { Text("Moi") }
                            OutlinedButton(onClick = { onAddItem("partner", card) }) { Text("Lui") }
                        }
                    }
                }
            }
        }
    }
}

private fun formatCents(cents: Long): String = String.format("%.2f €", cents / 100.0)
