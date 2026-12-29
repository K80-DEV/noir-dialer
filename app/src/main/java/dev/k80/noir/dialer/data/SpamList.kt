package dev.k80.noir.dialer.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.rules.Numbers
import dev.k80.noir.dialer.rules.SpamText
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.concurrent.thread

/**
 * Known spam numbers from files and links that the user has chosen.
 * Whole lists are fetched and searched on the phone, so nobody learns who calls.
 */
class SpamList(private val context: Context) {
    data class Source(val address: String, val country: String)

    private val settings get() = PhoneApp.of(context).settings
    private val folder = File(context.filesDir, "spam").apply { mkdirs() }

    @Volatile private var known: Map<String, Int>? = null

    private fun numbers(): Map<String, Int> = known ?: synchronized(this) {
        known ?: HashMap<String, Int>().also { all ->
            for (file in folder.listFiles { found -> found.name.endsWith(".list") }.orEmpty()) runCatching {
                file.forEachLine { line -> all.merge(line.substringBefore(' '), line.substringAfter(' ', "1").toIntOrNull() ?: 1, Int::plus) }
            }
            known = all
        }
    }

    /** How many reports it takes. Lists that somebody has checked name every number once. */
    fun lists(number: String): Boolean {
        val clean = Numbers.clean(number)
        if (clean.length <= 5) return false
        val all = numbers()
        return (all[clean] ?: all[clean.removePrefix("+")] ?: 0) >= 1
    }

    val size get() = numbers().size

    fun sources(): List<Source> = settings.list(SOURCES).map { Source(it.substringAfter(' '), it.substringBefore(' ')) }

    fun add(source: Source) {
        require(source.address.startsWith("https://")) { "Only https links." }
        settings.set(SOURCES, settings.list(SOURCES) + (source.country + " " + source.address))
        plan()
    }

    fun remove(source: Source) {
        settings.set(SOURCES, settings.list(SOURCES) - (source.country + " " + source.address))
        file(source.address).delete()
        known = null
        plan()
    }

    private fun file(name: String) = File(folder, Integer.toHexString(name.hashCode()) + ".list")

    /** From a file of the user. A list without any number leaves the old one as it is. */
    fun load(source: InputStream, country: String): Int {
        val found = LinkedHashMap<String, Int>()
        source.bufferedReader().useLines { SpamText.count(it, country, found, MOST) }
        return save("own", found, 1)
    }

    private fun save(name: String, found: Map<String, Int>, least: Int): Int {
        val good = found.filterValues { it >= least }
        if (good.isEmpty()) return 0
        val part = File(folder, "part")
        part.bufferedWriter().use { out -> for ((number, count) in good) out.append(number).append(' ').append("$count").append('\n') }
        check(part.renameTo(file(name))) { "The list could not be saved." }
        known = null
        return good.size
    }

    /** Fetches all links again. Answers what went wrong, by address. */
    fun refresh(): Map<String, String> = buildMap {
        for (source in sources()) try {
            val found = LinkedHashMap<String, Int>()
            get(source.address) { SpamText.count(it, source.country, found, MOST) }
            if (save(source.address, found, 1) == 0) put(source.address, "0")
        } catch (wrong: Exception) {
            put(source.address, wrong.message ?: "?")
        }
        if (settings.on(FTC)) try { ftc() } catch (wrong: Exception) { put(FTC, wrong.message ?: "?") }
    }

    /** Complaints of the last weeks to the FTC in the USA. Nobody checks them, so a number needs several. */
    private fun ftc() {
        val found = LinkedHashMap<String, Int>()
        val today = LocalDate.now(ZoneId.of("America/New_York"))
        var problem: Exception? = null
        for (day in (0L..21L).map(today::minusDays)) {
            if (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY) continue
            // A holiday has no file. A refusal counts for all days, and asking on would be rude.
            try { get("https://www.ftc.gov/sites/default/files/DNC_Complaint_Numbers_$day.csv") { SpamText.count(it, "+1", found, MOST) } }
            catch (missing: Missing) { problem = missing }
        }
        if (save(FTC, found, REPORTS) == 0) throw problem ?: IOException("0")
    }

    fun setFtc(on: Boolean) {
        settings.set(FTC, on)
        if (!on) { file(FTC).delete(); known = null }
        plan()
    }

    private class Missing : IOException("404")

    private fun get(address: String, read: (Sequence<String>) -> Unit) {
        val open = URL(address).openConnection() as HttpURLConnection
        try {
            open.connectTimeout = 15_000
            open.readTimeout = 30_000
            // Android itself never follows a link from https to http.
            if (open.responseCode == 404) throw Missing()
            if (open.responseCode != 200) throw IOException("HTTP ${open.responseCode}")
            if (open.contentType.orEmpty().startsWith("text/html")) throw IOException("HTML")
            var left = MOST_BYTES
            val limited = object : java.io.FilterInputStream(open.inputStream) {
                override fun read(): Int = super.read().also { if (it >= 0 && --left < 0) throw IOException("> 60 MB") }
                override fun read(part: ByteArray, from: Int, most: Int): Int = super.read(part, from, most).also { if (it > 0) { left -= it; if (left < 0) throw IOException("> 60 MB") } }
            }
            limited.bufferedReader().useLines(read)
        } finally {
            open.disconnect()
        }
    }

    /** Once a day, only if there is something to fetch. */
    fun plan() {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (sources().isEmpty() && !settings.on(FTC)) return jobs.cancel(JOB)
        if (jobs.getPendingJob(JOB) != null) return
        jobs.schedule(JobInfo.Builder(JOB, ComponentName(context, SpamJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPeriodic(24 * 3_600_000L).setPersisted(true).build())
    }

    companion object {
        const val FTC = "spam_ftc"
        private const val SOURCES = "spam_sources"
        private const val MOST = 500_000
        private const val MOST_BYTES = 60_000_000L
        private const val REPORTS = 3
        private const val JOB = 1
    }
}

class SpamJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "spam lists") { runCatching { PhoneApp.of(this).spam.refresh() }; jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
