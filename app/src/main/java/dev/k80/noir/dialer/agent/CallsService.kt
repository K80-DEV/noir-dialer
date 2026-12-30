package dev.k80.noir.dialer.agent

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.provider.CallLog
import dev.k80.noir.calls.INoirCalls
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Reminders
import dev.k80.noir.dialer.data.CallLogs
import dev.k80.noir.dialer.data.Note
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.BlockEntry
import dev.k80.noir.dialer.rules.Match
import dev.k80.noir.dialer.rules.Numbers
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Lets the agent of NOIR look at calls, if the user has allowed it. */
class CallsService : Service() {
    /** Every app could connect, so each question is checked: only NOIR, and only signed by the same person. */
    private fun check() {
        val uid = Binder.getCallingUid()
        if (packageManager.getPackagesForUid(uid)?.contains("dev.k80.noir.android") != true || packageManager.checkSignatures(uid, Process.myUid()) != PackageManager.SIGNATURE_MATCH) throw SecurityException("Only for NOIR")
    }

    override fun onBind(intent: Intent?): IBinder = object : INoirCalls.Stub() {
        private fun <T> alone(work: () -> T): T {
            check()
            val before = Binder.clearCallingIdentity()
            try { return work() } finally { Binder.restoreCallingIdentity(before) }
        }

        override fun version() = 1
        override fun read(what: String?, search: String?, most: Int): String? = alone { CallsBook(PhoneApp.of(this@CallsService)).read(what.orEmpty(), search.orEmpty(), most) }
        override fun change(what: String?, number: String?, text: String?, at: Long): String? = alone { CallsBook(PhoneApp.of(this@CallsService)).change(what.orEmpty(), number.orEmpty(), text.orEmpty(), at) }
    }
}

/** The calls as text for the agent. */
class CallsBook(private val app: PhoneApp, private val zone: ZoneId = ZoneId.systemDefault()) {
    private fun time(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES).toString()

    fun read(what: String, search: String, most: Int): String? {
        if (!app.settings.on(Settings.AGENT_READS)) return null
        val rows: Sequence<String> = when (what) {
            "log" -> CallLogs(app).all(app.data, 2_000).asSequence().map {
                val kind = when (it.type) { CallLog.Calls.OUTGOING_TYPE -> "outgoing"; CallLog.Calls.MISSED_TYPE -> "missed"; CallLog.Calls.REJECTED_TYPE -> "declined"; CallLog.Calls.BLOCKED_TYPE -> "blocked"; else -> "incoming" }
                listOf(time(it.at), kind, it.name.ifEmpty { app.data.tag(it.number).orEmpty() }, it.number.ifEmpty { "hidden number" }, it.app, "${it.seconds} s").filter(String::isNotEmpty).joinToString(" | ")
            }
            "messages" -> app.data.talks().asSequence().map { listOf(time(it.at), it.facts.name.ifEmpty { it.name }, it.number, it.facts.company, it.facts.reason, it.facts.message).filter(String::isNotEmpty).joinToString(" | ") }
            "recordings" -> app.data.recordings().asSequence().map {
                listOf(time(it.started), if (it.incoming) "incoming" else "outgoing", it.name, it.number, it.app, "${it.millis / 1000} s", it.note).filter(String::isNotEmpty).joinToString(" | ") +
                    if (it.transcript.isEmpty()) " | not written down" else "\n" + it.transcript.take(8_000)
            }
            "notes" -> {
                val target = Numbers.clean(search)
                if (target.isEmpty()) return "Error: pass a phone number to read notes."
                app.data.notes(target).asSequence().map {
                    "${time(it.at)} | $target | ${it.text}"
                }
            }
            else -> return ""
        }
        val found = StringBuilder()
        for (row in rows.filter { search.isBlank() || it.contains(search.trim(), true) || (Numbers.clean(search).length > 5 && Numbers.clean(search) in it) }.take(most.coerceIn(1, 100))) {
            // More does not fit through the door between two apps, and no model needs it at once.
            if (found.length + row.length > 60_000) break
            found.append(row).append("\n\n")
        }
        return found.toString().trim().ifEmpty { "Nothing found." }
    }

    fun change(what: String, number: String, text: String, at: Long): String? {
        if (!app.settings.on(Settings.AGENT_READS)) return null
        val clean = Numbers.clean(number)
        if (clean.isEmpty()) return "Error: this is not a number."
        when (what) {
            "block" -> {
                if (app.data.blocks().any { Numbers.exact(it.second.number, clean) }) return "It was blocked already."
                app.data.block(BlockEntry(clean, Match.RELAXED))
            }
            "note" -> { if (text.isBlank()) return "Error: the note is empty."; app.data.save(Note(0, clean, text.take(5_000), System.currentTimeMillis())) }
            "note_append" -> {
                if (text.isBlank()) return "Error: the note line is empty."
                val line = text.trim().take(2_000)
                val latest = app.data.notes(clean).firstOrNull()
                if (latest == null) {
                    app.data.save(Note(0, clean, line, System.currentTimeMillis()))
                } else {
                    val combined = (latest.text.trimEnd() + "\n" + line).take(5_000)
                    app.data.save(Note(latest.id, clean, combined, System.currentTimeMillis()))
                }
            }
            "remind" -> { if (at < System.currentTimeMillis()) return "Error: this time is over."; Reminders(app).add(clean, text.take(500), at) }
            else -> return "Error: unknown."
        }
        // The user sees everything the agent changes here.
        app.notifier.changed(app.getString(when (what) { "block" -> R.string.agent_blocked; "note" -> R.string.agent_noted; else -> R.string.agent_reminds }, app.people.label(clean) ?: clean))
        return "Done."
    }
}
