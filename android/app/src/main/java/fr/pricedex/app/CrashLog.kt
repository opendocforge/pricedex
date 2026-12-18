package fr.pricedex.app

import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.OffsetDateTime

/**
 * Local crash reports, without any third-party service: an uncaught exception is written to
 * a file in the app's private storage, and the next launch offers to send it (or discard it).
 * The report holds the stack trace, app version and device model — never collection data.
 */
object CrashLog {
    private const val FILE_NAME = "last-crash.txt"
    private const val MAX_CHARS = 60_000

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(appContext, thread, error) }
            // Keep the system behaviour (crash dialog, process exit).
            previous?.uncaughtException(thread, error)
        }
    }

    /** The report left by the previous run, if it crashed. */
    fun pending(context: Context): String? =
        file(context).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }

    fun discard(context: Context) {
        file(context).delete()
    }

    /** Opens the share sheet with the report as plain text, then forgets it. */
    fun share(context: Context, report: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Pépite crash report")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        context.startActivity(
            Intent.createChooser(send, context.getString(R.string.crash_share_title))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        discard(context)
    }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
        val report = buildString {
            appendLine("Pépite (fr.pricedex.app) $version")
            appendLine("Date: ${OffsetDateTime.now()}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Thread: ${thread.name}")
            appendLine()
            append(trace)
        }
        file(context).writeText(report.take(MAX_CHARS))
    }

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)
}
