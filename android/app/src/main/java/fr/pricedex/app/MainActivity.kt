package fr.pricedex.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.pricedex.app.ui.ScannerScreen
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.FfiTradeBalance
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var engine: PriceDexEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dbFile = File(filesDir, "pricedex.db")
        engine = PriceDexEngine(dbFile.absolutePath)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PriceDexRoot(engine = engine)
            }
        }
    }
}

@Composable
fun PriceDexRoot(engine: PriceDexEngine) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var portfolio by remember { mutableStateOf(engine.getPortfolioSummary("EUR", null)) }
    var query by remember { mutableStateOf("") }
    var cards by remember { mutableStateOf(engine.searchCards("", 50u)) }
    var trade by remember { mutableStateOf(engine.createTradeSession("EUR")) }

    fun refreshPortfolio() {
        portfolio = engine.getPortfolioSummary("EUR", null)
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { refreshPortfolio(); selectedTab = 0 },
                    label = { Text("Portfolio") },
                    icon = { Text("€") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    label = { Text("Scanner") },
                    icon = { Text("📷") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    label = { Text("Catalogue") },
                    icon = { Text("🔍") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    label = { Text("Échange") },
                    icon = { Text("⇄") }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (selectedTab) {
                0 -> PortfolioScreen(summary = portfolio)
                1 -> ScannerScreen(engine = engine, onCollectionUpdated = { refreshPortfolio() })
                2 -> CatalogScreen(
                    query = query,
                    cards = cards,
                    onQueryChange = {
                        query = it
                        cards = engine.searchCards(it, 50u)
                    },
                    onAddCard = { card ->
                        engine.addCardToCollection(
                            FfiAddCardRequest(
                                catalogId = card.id,
                                binderId = "binder-default-151-fr",
                                language = "FR",
                                finish = "alt_art",
                                condition = "NM",
                                gradedCompany = null,
                                gradedScore = null,
                                gradedCert = null,
                                quantity = 1u,
                                purchasePriceCents = card.marketPriceEurCents,
                                purchaseCurrency = "EUR",
                                notes = null
                            )
                        )
                        refreshPortfolio()
                    }
                )
                3 -> TradeScreen(
                    balance = trade,
                    onSimulateAddMine = {
                        trade = engine.addTradeItem(
                            sessionId = trade.sessionId,
                            side = "mine",
                            catalogId = "pkmn-sv3pt5-199",
                            displayName = "Dracaufeu ex 199/165",
                            unitValueCents = 19800L,
                            quantity = 1u
                        )
                    },
                    onSimulateAddPartner = {
                        trade = engine.addTradeItem(
                            sessionId = trade.sessionId,
                            side = "partner",
                            catalogId = "sealed-sv3pt5-etb-fr",
                            displayName = "ETB 151 FR",
                            unitValueCents = 13200L,
                            quantity = 1u
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun PortfolioScreen(summary: FfiPortfolioSummary) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("PriceDex Portfolio", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Valeur estimée (${summary.currency})", style = MaterialTheme.typography.labelMedium)
                Text(
                    text = formatCents(summary.totalMarketValueCents),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
                Text("P&L latent : ${formatCents(summary.unrealizedPnlCents)} (${String.format("%.1f", summary.roiPercent)}%)")
                Text("Indice de liquidité moyen : ${summary.averageLiquidityScore}/100")
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Cartes brutes : ${formatCents(summary.singlesValueCents)}")
        Text("Gradées : ${formatCents(summary.gradedValueCents)}")
        Text("Scellé : ${formatCents(summary.sealedValueCents)}")
    }
}

@Composable
private fun CatalogScreen(
    query: String,
    cards: List<FfiCard>,
    onQueryChange: (String) -> Unit,
    onAddCard: (FfiCard) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text("Rechercher hors-ligne (nom, n°, artiste)") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(cards) { card ->
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${card.nameFr} (${card.number})", fontWeight = FontWeight.SemiBold)
                            Text("${card.rarity} · ${card.illustrator ?: "Inconnu"}", style = MaterialTheme.typography.bodySmall)
                            card.marketPriceEurCents?.let {
                                Text("Cote FR : ${formatCents(it)} (${card.sales30d} ventes/30j)")
                            }
                        }
                        Button(onClick = { onAddCard(card) }) {
                            Text("+1")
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
    onSimulateAddMine: () -> Unit,
    onSimulateAddPartner: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Mode Échange · Salon ${balance.roomCode}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Mon côté : ${formatCents(balance.myTotalCents)}")
                Text("Partenaire : ${formatCents(balance.partnerTotalCents)}")
                Spacer(Modifier.height(6.dp))
                Text("Verdict : ${balance.verdict}", fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onSimulateAddMine) { Text("+ Ma carte") }
            Button(onClick = onSimulateAddPartner) { Text("+ Partenaire") }
        }
    }
}

private fun formatCents(cents: Long): String = String.format("%.2f €", cents / 100.0)
