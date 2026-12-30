package dev.k80.noir.dialer.data

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant

/** Local-only last-crash stacktrace capture for easier field debugging without adb. */
object CrashLog {
    private const val FILE = "last_crash.txt"

    fun file(context: Context): File = File(context.filesDir, FILE)

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val text = "${Instant.now()} [${thread.name}]\n$sw"
                file(appContext).writeText(text.take(32_000))
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun read(context: Context): String = runCatching {
        file(context).takeIf { it.isFile }?.readText().orEmpty()
    }.getOrDefault("")

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }
}
