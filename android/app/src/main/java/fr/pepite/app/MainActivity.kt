package fr.pepite.app

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.PriceDexObsidianTheme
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
            eng.setLanguage(ctx.getString(R.string.app_language))
            instance = eng
            return eng
        }
    }

    /** True until the bundled catalogue and prices have been installed once. */
    fun needsBundledData(ctx: Context): Boolean =
        !File(ctx.filesDir, CATALOG_MARKER).exists() || !File(ctx.filesDir, PRICES_MARKER).exists() ||
            CollectionBackup.isPending(ctx)

    /**
     * Installs the bundled catalogue then its prices. Slow on first launch
     * (a few seconds on a phone): call it off the main thread while the app is already usable.
     */
    fun installBundledData(appContext: Context, engine: PriceDexEngine) {
        val ctx = appContext.applicationContext
        synchronized(installLock) {
            mergeBundledCatalogOnce(ctx, engine)
            applyBundledPricesIfNewer(ctx, engine)
            // Après le catalogue : un classeur restauré pointe vers son extension.
            CollectionBackup.restoreIfPending(ctx, engine)
        }
    }

    private val installLock = Any()
    // À changer à chaque nouveau catalogue embarqué : les installations existantes le refusionnent
    // (ici : empreintes visuelles des cartes).
    private const val CATALOG_MARKER = ".catalog_v0111_dhash_merged"
    private const val PRICES_MARKER = ".prices_v0111_applied"

    /**
     * Les erreurs remontent à l'appelant ([PriceDexViewModel]) qui les affiche dans le bandeau :
     * sans ce catalogue, l'app ne connaît que les quelques cartes de départ, l'utilisateur doit
     * le savoir. Le marqueur n'est écrit qu'après une fusion réussie, l'essai reprend au lancement suivant.
     */
    private fun mergeBundledCatalogOnce(ctx: Context, engine: PriceDexEngine) {
        val marker = File(ctx.filesDir, CATALOG_MARKER)
        if (marker.exists()) return
        val tmpSnapshot = File(ctx.cacheDir, "pricedex-catalog.db")
        try {
            ctx.assets.open("pricedex-catalog.db").use { input ->
                tmpSnapshot.outputStream().use { output -> input.copyTo(output) }
            }
            engine.mergeCatalogSnapshot(tmpSnapshot.absolutePath)
            marker.writeText("ok")
        } finally {
            tmpSnapshot.delete()
        }
    }

    private fun applyBundledPricesIfNewer(ctx: Context, engine: PriceDexEngine) {
        val marker = File(ctx.filesDir, PRICES_MARKER)
        if (marker.exists()) return
        val json = try {
            ctx.assets.open("prices.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: java.io.FileNotFoundException) {
            // Pas de cotes embarquées dans ce build : la synchro réseau les apportera.
            return
        }
        engine.applyPriceFeedJson(json)
        marker.writeText("ok")
    }
}

class MainActivity : ComponentActivity() {

    /** Carte demandée par une notification d'alerte ; remise à null une fois la fiche ouverte. */
    private var cardToOpen by mutableStateOf<String?>(null)

    /** Extension demandée par le widget « Extension suivie ». */
    private var setToOpen by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Écran recréé (rotation, langue…) : la notification a déjà été suivie.
        if (savedInstanceState == null) follow(intent)
        // Mode clair par défaut, mode sombre si l'utilisateur l'a choisi dans « Plus ».
        ObsidianPalette.load(this)
        window.setBackgroundDrawable(ColorDrawable(ObsidianPalette.Background.toArgb()))

        setContent {
            val dark = ObsidianPalette.isDark
            // Icônes de la barre d'état foncées en mode clair, claires en mode sombre. En style
            // Vitrine, le fond suit la carte affichée : les barres du système changent avec lui.
            val bar = ObsidianPalette.Background.toArgb()
            val nav = ObsidianPalette.NavBackground.toArgb()
            LaunchedEffect(dark, bar, nav) {
                enableEdgeToEdge(
                    statusBarStyle = if (dark) SystemBarStyle.dark(bar) else SystemBarStyle.light(bar, bar),
                    navigationBarStyle = if (dark) SystemBarStyle.dark(nav) else SystemBarStyle.light(nav, nav)
                )
                window.setBackgroundDrawable(ColorDrawable(bar))
            }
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
                    readyEngine != null -> PriceDexRoot(
                        engine = readyEngine!!,
                        cardToOpen = cardToOpen,
                        onCardOpened = { cardToOpen = null },
                        setToOpen = setToOpen,
                        onSetOpened = { setToOpen = null }
                    )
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
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, color = ObsidianPalette.Accent, fontWeight = FontWeight.Bold)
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
                            Icon(
                                painter = painterResource(id = R.drawable.ic_pricedex_mark),
                                contentDescription = stringResource(R.string.cd_logo),
                                tint = ObsidianPalette.TextPrimary,
                                modifier = Modifier.size(72.dp)
                            )
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.headlineLarge,
                                color = ObsidianPalette.TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            CircularProgressIndicator(
                                color = ObsidianPalette.Accent,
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        follow(intent)
    }

    /** Ce que demande une notification ou un widget. */
    private fun follow(intent: Intent) {
        intent.getStringExtra(EXTRA_OPEN_CARD)?.let { cardToOpen = it }
        intent.getStringExtra(EXTRA_OPEN_SET)?.let { setToOpen = it }
    }

    override fun onStop() {
        super.onStop()
        CollectionBackup.writeInBackground(this)
    }

    companion object {
        const val EXTRA_OPEN_CARD = "fr.pepite.app.OPEN_CARD"
        const val EXTRA_OPEN_SET = "fr.pepite.app.OPEN_SET"
    }
}
