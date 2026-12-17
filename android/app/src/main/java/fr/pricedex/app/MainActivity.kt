package fr.pricedex.app

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.PriceDexObsidianTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.pricedex_ffi.PriceDexEngine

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
