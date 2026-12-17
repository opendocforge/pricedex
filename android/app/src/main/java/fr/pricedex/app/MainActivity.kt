package fr.pricedex.app

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import android.content.Context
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
            instance = eng
            return eng
        }
    }

    /** True until the bundled catalogue and prices have been installed once. */
    fun needsBundledData(ctx: Context): Boolean =
        !File(ctx.filesDir, CATALOG_MARKER).exists() || !File(ctx.filesDir, PRICES_MARKER).exists()

    /**
     * Installs the bundled catalogue (57 757 cards) then its prices. Slow on first launch
     * (a few seconds on a phone): call it off the main thread while the app is already usable.
     */
    fun installBundledData(appContext: Context, engine: PriceDexEngine) {
        val ctx = appContext.applicationContext
        synchronized(installLock) {
            mergeBundledCatalogOnce(ctx, engine)
            applyBundledPricesIfNewer(ctx, engine)
        }
    }

    private val installLock = Any()
    // À changer à chaque nouveau catalogue embarqué : les installations existantes le refusionnent
    // (ici : empreintes visuelles des 57 757 cartes).
    private const val CATALOG_MARKER = ".catalog_v0111_dhash_merged"
    private const val PRICES_MARKER = ".prices_v0111_applied"

    private fun mergeBundledCatalogOnce(ctx: Context, engine: PriceDexEngine) {
        val marker = File(ctx.filesDir, CATALOG_MARKER)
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
        val marker = File(ctx.filesDir, PRICES_MARKER)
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
            statusBarStyle = SystemBarStyle.dark(ObsidianPalette.Background.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(ObsidianPalette.NavBackground.toArgb())
        )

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
                            Text(stringResource(R.string.startup_error, initError ?: ""), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.Danger)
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
                                contentDescription = stringResource(R.string.cd_logo),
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
                                text = stringResource(R.string.loading_collection),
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
