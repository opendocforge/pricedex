package fr.pepite.app

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.PriceDexEngine

/**
 * Sauvegarde automatique d'Android : seule la collection (quelques Ko en JSON) part dans le compte
 * Google de l'utilisateur, pas la base entière, qui dépasse la limite de 25 Mo du système
 * (voir res/xml/data_extraction_rules.xml et backup_rules.xml).
 *
 * Après une réinstallation, le système remet le fichier en place avant le premier lancement ;
 * [restoreIfPending] le relit une fois le catalogue installé.
 */
internal object CollectionBackup {
    private const val PATH = "backup/collection.json"

    /** Posé dès que ce fichier est celui de cette installation. Jamais sauvegardé. */
    private const val MARKER = ".collection_backup_ready"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    /** Une sauvegarde d'une installation précédente attend d'être relue. */
    fun isPending(context: Context): Boolean =
        isPending(context.filesDir)

    internal fun isPending(filesDir: File): Boolean =
        File(filesDir, PATH).exists() && !File(filesDir, MARKER).exists()

    /** Relit la sauvegarde d'une installation précédente, sans écraser ce qui a été ajouté depuis. */
    fun restoreIfPending(context: Context, engine: PriceDexEngine): Int =
        restoreIfPending(context.filesDir) { engine.restoreUserBackup(it).toInt() }

    internal fun restoreIfPending(filesDir: File, restore: (String) -> Int): Int = synchronized(lock) {
        if (!isPending(filesDir)) return@synchronized 0
        val file = File(filesDir, PATH)
        val restored = runCatching { restore(file.readText(Charsets.UTF_8)) }.getOrElse {
            // Illisible : mise de côté plutôt qu'écrasée par la prochaine sauvegarde.
            file.copyTo(File(filesDir, "collection-illisible.json"), overwrite = true)
            0
        }
        File(filesDir, MARKER).writeText("ok")
        restored
    }

    /** Écrit la sauvegarde ; sans effet tant qu'une sauvegarde plus ancienne attend d'être relue. */
    fun write(context: Context, engine: PriceDexEngine) {
        write(context.filesDir) { engine.exportUserBackup() }
    }

    internal fun write(filesDir: File, export: () -> String): Boolean = synchronized(lock) {
        if (isPending(filesDir)) return@synchronized false
        val json = runCatching(export).getOrNull() ?: return@synchronized false
        val file = File(filesDir, PATH).apply { parentFile?.mkdirs() }
        File(filesDir, MARKER).writeText("ok")
        if (file.exists() && file.readText(Charsets.UTF_8) == json) return@synchronized true
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(json.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
            true
        } catch (_: java.io.IOException) {
            atomic.failWrite(out)
            false
        }
    }

    /** À l'arrière-plan : la collection vient peut-être de changer. */
    fun writeInBackground(context: Context) {
        val app = context.applicationContext
        val engine = EngineHolder.peek() ?: return
        scope.launch { write(app, engine) }
    }
}
