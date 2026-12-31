package dev.k80.noir.dialer.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.k80.noir.dialer.agent.Ending
import dev.k80.noir.dialer.agent.Facts
import dev.k80.noir.dialer.agent.Role
import dev.k80.noir.dialer.rules.BlockEntry
import dev.k80.noir.dialer.rules.DialPlan
import dev.k80.noir.dialer.rules.Match
import dev.k80.noir.dialer.rules.Numbers
import dev.k80.noir.dialer.rules.Proof
import dev.k80.noir.dialer.rules.Schedule
import dev.k80.noir.dialer.rules.Topic
import dev.k80.noir.dialer.rules.Trust
import dev.k80.noir.dialer.send.Kind
import dev.k80.noir.dialer.send.Target
import dev.k80.noir.dialer.sip.SipAccount
import java.time.DayOfWeek
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class Recording(
    val id: Long, val file: String, val number: String, val name: String, val incoming: Boolean,
    val started: Long, val millis: Long, val app: String = "", val note: String = "", val transcript: String = "", val starred: Boolean = false,
)

data class Note(val id: Long, val number: String, val text: String, val at: Long)

/** Rings like a call at its time, without being one. */
data class Reminder(val id: Long, val number: String, val text: String, val at: Long)

/** A call in another app, such as a messenger. [seconds] is 0 if nobody answered. */
data class AppCall(val id: Long, val app: String, val name: String, val incoming: Boolean, val at: Long, val seconds: Long)

/** A copy of a recording on its way to a place. */
data class Upload(val recording: Long, val target: Long, val state: Int = WAITING, val tries: Int = 0, val problem: String = "") {
    companion object { const val WAITING = 0; const val SENT = 1; const val FAILED = 2 }
}

/** A call that the agent took. [file] is empty if there is no sound. */
data class Talk(val id: Long, val number: String, val name: String, val at: Long, val role: Role, val ending: Ending, val facts: Facts, val text: String, val file: String, val read: Boolean = false)

/** Everything the app keeps for itself. The call log and the contacts stay with Android. */
class PhoneData(context: Context, private val vault: Vault = Vault(), private val shouldEncrypt: () -> Boolean = { true }) : SQLiteOpenHelper(context, "phone.db", null, 1) {
    private fun sealIfOn(text: String) = if (shouldEncrypt()) vault.sealField(text) else text
    private val changes = MutableStateFlow(0)

    /** Goes up with every change, so that open pages read again. */
    val version: StateFlow<Int> = changes

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE recordings (id INTEGER PRIMARY KEY, file TEXT NOT NULL UNIQUE, number TEXT NOT NULL, name TEXT NOT NULL, incoming INTEGER NOT NULL, started INTEGER NOT NULL, millis INTEGER NOT NULL, app TEXT NOT NULL, note TEXT NOT NULL, transcript TEXT NOT NULL, starred INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX recordings_started ON recordings(started)")
        db.execSQL("CREATE TABLE blocks (id INTEGER PRIMARY KEY, number TEXT NOT NULL, kind TEXT NOT NULL, days INTEGER, start INTEGER, stop INTEGER)")
        db.execSQL("CREATE TABLE allowed (number TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE plans (id INTEGER PRIMARY KEY, number TEXT NOT NULL, kind TEXT NOT NULL, account TEXT NOT NULL)")
        db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY, number TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE reminders (id INTEGER PRIMARY KEY, number TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE appcalls (id INTEGER PRIMARY KEY, app TEXT NOT NULL, name TEXT NOT NULL, incoming INTEGER NOT NULL, at INTEGER NOT NULL, seconds INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE talks (id INTEGER PRIMARY KEY, number TEXT NOT NULL, name TEXT NOT NULL, at INTEGER NOT NULL, role TEXT NOT NULL, ending TEXT NOT NULL, caller TEXT NOT NULL, company TEXT NOT NULL, reason TEXT NOT NULL, asks TEXT NOT NULL, message TEXT NOT NULL, text TEXT NOT NULL, file TEXT NOT NULL, read INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE trust (number TEXT PRIMARY KEY, topics TEXT NOT NULL, code TEXT NOT NULL, text TEXT NOT NULL, proof TEXT NOT NULL)")
        db.execSQL("CREATE TABLE targets (id INTEGER PRIMARY KEY, kind TEXT NOT NULL, name TEXT NOT NULL, sealed TEXT NOT NULL, auto INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE sips (id INTEGER PRIMARY KEY, name TEXT NOT NULL, sealed TEXT NOT NULL)")
        db.execSQL("CREATE TABLE voicemails (sim TEXT NOT NULL, uid INTEGER NOT NULL, talk INTEGER NOT NULL, PRIMARY KEY (sim, uid))")
        db.execSQL("CREATE TABLE uploads (recording INTEGER NOT NULL, target INTEGER NOT NULL, state INTEGER NOT NULL, tries INTEGER NOT NULL, problem TEXT NOT NULL, PRIMARY KEY (recording, target))")
        db.execSQL("CREATE TABLE tags (number TEXT PRIMARY KEY, name TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    private fun <T> list(sql: String, vararg args: String, read: Cursor.() -> T): List<T> =
        readableDatabase.rawQuery(sql, args).use { rows -> buildList { while (rows.moveToNext()) add(rows.read()) } }

    private fun put(table: String, vararg values: Pair<String, Any?>): Long {
        val row = ContentValues().apply {
            for ((name, value) in values) when (value) {
                null -> putNull(name)
                is String -> put(name, value)
                is Long -> put(name, value)
                is Int -> put(name, value)
                is Boolean -> put(name, if (value) 1 else 0)
                else -> error("Unknown kind of value for $name")
            }
        }
        return writableDatabase.insertWithOnConflict(table, null, row, SQLiteDatabase.CONFLICT_REPLACE).also { changed() }
    }

    private fun remove(table: String, where: String, vararg args: String) {
        writableDatabase.delete(table, where, args)
        changed()
    }

    private fun changed() = changes.update { it + 1 }

    /** The tables of a backup. Places for copies are missing: their passwords only open on this phone. */
    fun dump(): JSONObject = JSONObject().apply {
        for (table in SAVED) {
            val sealedCols = SEALED_COLS[table].orEmpty()
            put(table, JSONArray(list("SELECT * FROM $table") {
                JSONObject().also { row ->
                    for (at in 0 until columnCount) {
                        val col = getColumnName(at)
                        if (col != "id" && !isNull(at)) {
                            if (getType(at) == Cursor.FIELD_TYPE_INTEGER) row.put(col, getLong(at))
                            else {
                                val raw = getString(at)
                                row.put(col, if (col in sealedCols) vault.openField(raw) else raw)
                            }
                        }
                    }
                }
            }))
        }
    }

    /** Adds rows that are not here yet. Answers how many. */
    fun merge(all: JSONObject, now: Long = System.currentTimeMillis()): Int {
        var added = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (table in SAVED) {
                val rows = all.optJSONArray(table) ?: continue
                val columns = db.rawQuery("SELECT * FROM $table LIMIT 0", null).use { it.columnNames.filter { name -> name != "id" } }
                val sealedCols = SEALED_COLS[table].orEmpty()
                // Rows already in this database, as plaintext. Sealed columns are opened here so a
                // backup row is still recognised: sealing the backup's plaintext again would use a
                // fresh random IV and never equal the ciphertext stored when the row was saved.
                val here = db.rawQuery("SELECT * FROM $table", null).use { c ->
                    val names = c.columnNames
                    val seen = mutableSetOf<List<String?>>()
                    while (c.moveToNext()) {
                        seen.add(columns.map { col ->
                            val at = names.indexOf(col)
                            when {
                                c.isNull(at) -> null
                                c.getType(at) == Cursor.FIELD_TYPE_INTEGER -> c.getLong(at).toString()
                                col in sealedCols -> vault.openField(c.getString(at))
                                else -> c.getString(at)
                            }
                        })
                    }
                    seen
                }
                for (at in 0 until rows.length()) {
                    val row = rows.getJSONObject(at)
                    // Its time was over long ago. It would ring at once, together with all others of an old backup.
                    if (table == "reminders" && row.optLong("at") < now) continue
                    // Names of columns come from this app, never from the file.
                    val values = columns.map { col ->
                        if (!row.has(col)) null
                        else {
                            val raw = row.get(col).toString()
                            if (col in sealedCols) sealIfOn(raw) else raw
                        }
                    }
                    // dump() stores plaintext for sealed columns, so the backup side is already
                    // plaintext; integers arrive as JSON numbers and stringify like the DB side.
                    val signature = columns.map { col -> if (row.has(col)) row.get(col).toString() else null }
                    if (signature in here) continue
                    val made = ContentValues().apply { columns.forEachIndexed { index, name -> put(name, values[index]) } }
                    if (db.insertWithOnConflict(table, null, made, SQLiteDatabase.CONFLICT_IGNORE) >= 0) added++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
        return added
    }

    fun recordings(): List<Recording> = list("SELECT id,file,number,name,incoming,started,millis,app,note,transcript,starred FROM recordings ORDER BY started DESC") {
        Recording(getLong(0), getString(1), getString(2), getString(3), getInt(4) != 0, getLong(5), getLong(6), getString(7), vault.openField(getString(8)), vault.openField(getString(9)), getInt(10) != 0)
    }

    fun save(recording: Recording): Long = put(
        "recordings", "id" to recording.id.takeIf { it > 0 }, "file" to recording.file, "number" to recording.number, "name" to recording.name,
        "incoming" to recording.incoming, "started" to recording.started, "millis" to recording.millis, "app" to recording.app,
        "note" to sealIfOn(recording.note), "transcript" to sealIfOn(recording.transcript), "starred" to recording.starred,
    )

    fun removeRecording(id: Long) { remove("uploads", "recording=?", "$id"); remove("recordings", "id=?", "$id") }

    /** Places that cannot be opened, because their key is gone, come back empty and have to be filled in again. */
    fun targets(vault: Vault): List<Target> = list("SELECT id,kind,name,sealed,auto FROM targets ORDER BY id") {
        Kind.entries.firstOrNull { it.name == getString(1) }?.let { Target(getLong(0), it, getString(2), vault.open(getString(3))?.let(Target::values).orEmpty(), getInt(4) != 0) }
    }.filterNotNull()
    fun save(target: Target, vault: Vault): Long = put("targets", "id" to target.id.takeIf { it > 0 }, "kind" to target.kind.name, "name" to target.name, "sealed" to vault.seal(target.json()), "auto" to target.auto)
    fun removeTarget(id: Long) { remove("uploads", "target=?", "$id"); remove("targets", "id=?", "$id") }

    fun sips(vault: Vault): List<SipAccount> = list("SELECT id,name,sealed FROM sips ORDER BY id") { vault.open(getString(2))?.let { json -> runCatching { SipAccount.of(getLong(0), getString(1), json) }.getOrNull() } }.filterNotNull()
    fun save(line: SipAccount, vault: Vault): Long = put("sips", "id" to line.id.takeIf { it > 0 }, "name" to line.name, "sealed" to vault.seal(line.json()))
    fun removeSip(id: Long) = remove("sips", "id=?", "$id")

    /** Which message of the carrier is which one here. */
    fun voicemails(sim: String): Map<Long, Long> = list("SELECT uid,talk FROM voicemails WHERE sim=?", sim) { getLong(0) to getLong(1) }.toMap()
    fun voicemail(sim: String, uid: Long, talk: Long) = put("voicemails", "sim" to sim, "uid" to uid, "talk" to talk)
    fun forgetVoicemails(sim: String, uids: Set<Long>) = uids.forEach { remove("voicemails", "sim=? AND uid=?", sim, "$it") }

    fun uploads(): List<Upload> = list("SELECT recording,target,state,tries,problem FROM uploads ORDER BY recording") { Upload(getLong(0), getLong(1), getInt(2), getInt(3), getString(4)) }
    fun save(upload: Upload): Long = put("uploads", "recording" to upload.recording, "target" to upload.target, "state" to upload.state, "tries" to upload.tries, "problem" to upload.problem)
    fun removeUpload(upload: Upload) = remove("uploads", "recording=? AND target=?", "${upload.recording}", "${upload.target}")

    fun blocks(): List<Pair<Long, BlockEntry>> = list("SELECT id,number,kind,days,start,stop FROM blocks ORDER BY id DESC") {
        val schedule = if (isNull(3)) null else Schedule(DayOfWeek.entries.filter { getInt(3) shr it.ordinal and 1 == 1 }.toSet(), getInt(4), getInt(5))
        getLong(0) to BlockEntry(getString(1), match(getString(2)), schedule)
    }

    fun block(entry: BlockEntry, id: Long = 0): Long = put(
        "blocks", "id" to id.takeIf { it > 0 }, "number" to entry.number, "kind" to entry.match.name,
        "days" to entry.schedule?.days?.sumOf { 1 shl it.ordinal }, "start" to entry.schedule?.from, "stop" to entry.schedule?.until,
    )

    fun unblock(id: Long) = remove("blocks", "id=?", "$id")

    fun allowed(): List<String> = list("SELECT number FROM allowed ORDER BY number") { getString(0) }
    fun allow(number: String) = put("allowed", "number" to Numbers.clean(number))
    fun disallow(number: String) = remove("allowed", "number=?", number)

    fun plans(): List<Pair<Long, DialPlan>> = list("SELECT id,number,kind,account FROM plans ORDER BY id") {
        getLong(0) to DialPlan(getString(1), match(getString(2)), getString(3))
    }

    fun plan(plan: DialPlan, id: Long = 0): Long = put("plans", "id" to id.takeIf { it > 0 }, "number" to plan.number, "kind" to plan.match.name, "account" to plan.account)
    fun removePlan(id: Long) = remove("plans", "id=?", "$id")

    fun notes(): List<Note> = list("SELECT id,number,text,at FROM notes ORDER BY at DESC") { Note(getLong(0), getString(1), vault.openField(getString(2)), getLong(3)) }
    fun notes(number: String) = notes().filter { Numbers.relaxed(it.number, number) }
    fun save(note: Note): Long = put("notes", "id" to note.id.takeIf { it > 0 }, "number" to note.number, "text" to sealIfOn(note.text), "at" to note.at)
    fun removeNote(id: Long) = remove("notes", "id=?", "$id")

    fun reminders(): List<Reminder> = list("SELECT id,number,text,at FROM reminders ORDER BY at") { Reminder(getLong(0), getString(1), vault.openField(getString(2)), getLong(3)) }
    fun save(reminder: Reminder): Long = put("reminders", "id" to reminder.id.takeIf { it > 0 }, "number" to reminder.number, "text" to sealIfOn(reminder.text), "at" to reminder.at)
    fun removeReminder(id: Long) = remove("reminders", "id=?", "$id")

    fun appCalls(): List<AppCall> = list("SELECT id,app,name,incoming,at,seconds FROM appcalls ORDER BY at DESC LIMIT 500") { AppCall(getLong(0), getString(1), getString(2), getInt(3) != 0, getLong(4), getLong(5)) }
        // Older versions also wrote these down.
        .filterNot { dev.k80.noir.dialer.rules.AppCallRules.assistant(it.app) }
    fun save(call: AppCall): Long = put("appcalls", "id" to call.id.takeIf { it > 0 }, "app" to call.app, "name" to call.name, "incoming" to call.incoming, "at" to call.at, "seconds" to call.seconds)
    fun removeAppCall(id: Long) = remove("appcalls", "id=?", "$id")

    fun talks(): List<Talk> = list("SELECT id,number,name,at,role,ending,caller,company,reason,asks,message,text,file,read FROM talks ORDER BY at DESC") {
        Talk(getLong(0), getString(1), getString(2), getLong(3), Role.entries.firstOrNull { it.name == getString(4) } ?: Role.SCREEN, Ending.entries.firstOrNull { it.name == getString(5) } ?: Ending.MESSAGE,
            Facts(getString(6), getString(7), vault.openField(getString(8)), vault.openField(getString(9)), vault.openField(getString(10))), vault.openField(getString(11)), getString(12), getInt(13) != 0)
    }

    fun save(talk: Talk): Long = put(
        "talks", "id" to talk.id.takeIf { it > 0 }, "number" to talk.number, "name" to talk.name, "at" to talk.at, "role" to talk.role.name, "ending" to talk.ending.name,
        "caller" to talk.facts.name, "company" to talk.facts.company, "reason" to sealIfOn(talk.facts.reason), "asks" to sealIfOn(talk.facts.asksFor), "message" to sealIfOn(talk.facts.message), "text" to sealIfOn(talk.text), "file" to talk.file, "read" to talk.read,
    )

    /** Without opening anything that is sealed, which takes a while for a long list. */
    fun talkHeads(): List<Talk> = list("SELECT id,number,name,at,ending,caller,company,file,read FROM talks ORDER BY at DESC") {
        Talk(getLong(0), getString(1), getString(2), getLong(3), Role.SCREEN, Ending.entries.firstOrNull { it.name == getString(4) } ?: Ending.MESSAGE, Facts(getString(5), getString(6)), "", getString(7), getInt(8) != 0)
    }

    /** What one caller has said, in a few words, or "" if there was nothing. */
    fun talkWords(id: Long): String = list("SELECT message,reason FROM talks WHERE id=$id") { vault.openField(getString(0)).ifBlank { vault.openField(getString(1)) }.trim() }.firstOrNull().orEmpty()

    /** Number and time of each message that was not opened yet. */
    fun unreadTalks(): List<Pair<Long, Long>> = list("SELECT id,at FROM talks WHERE read=0") { getLong(0) to getLong(1) }

    fun removeTalk(id: Long) = remove("talks", "id=?", "$id")

    /** Deletes SPAM/SILENT agent talk logs older than [days]. Returns number removed. */
    fun pruneSpamTalks(days: Int): Int {
        if (days <= 0) return 0
        val cutoff = System.currentTimeMillis() - days.toLong() * 86_400_000L
        val removed = writableDatabase.delete("talks", "(ending='SPAM' OR ending='SILENT') AND at < ?", arrayOf(cutoff.toString()))
        if (removed > 0) changed()
        return removed
    }

    fun trusted(): List<Trust> = list("SELECT number,topics,code,text,proof FROM trust") {
        Trust(getString(0), getString(1).split(',').mapNotNull { name -> Topic.entries.firstOrNull { it.name == name } }.toSet(), getString(2), getString(3), Proof.entries.firstOrNull { it.name == getString(4) } ?: Proof.EITHER)
    }

    fun save(trust: Trust): Long = put("trust", "number" to Numbers.clean(trust.number), "topics" to trust.topics.joinToString(",") { it.name }, "code" to trust.codeWord, "text" to trust.text, "proof" to trust.proof.name)
    fun distrust(number: String) = remove("trust", "number=?", number)

    fun tags(): Map<String, String> = list("SELECT number,name FROM tags") { getString(0) to getString(1) }.toMap()
    fun tag(number: String): String? = tags().entries.firstOrNull { Numbers.relaxed(it.key, number) }?.value
    fun tag(number: String, name: String) {
        if (name.isBlank()) remove("tags", "number=?", Numbers.clean(number)) else put("tags", "number" to Numbers.clean(number), "name" to name.trim())
    }

    /** Encrypts any legacy plaintext sensitive columns in-place using AES-256-GCM. Safe to run on every startup. */
    fun migrateSealedFields(): Int {
        val db = writableDatabase
        var updated = 0
        db.beginTransaction()
        try {
            fun sealTable(table: String, cols: List<String>) {
                val sql = "SELECT id,${cols.joinToString(",")} FROM $table"
                val pending = mutableListOf<Pair<Long, android.content.ContentValues>>()
                db.rawQuery(sql, null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val values = android.content.ContentValues()
                        var changed = false
                        cols.forEachIndexed { idx, col ->
                            val raw = c.getString(idx + 1).orEmpty()
                            if (raw.isNotEmpty() && !raw.startsWith(Vault.PREFIX)) {
                                values.put(col, vault.sealField(raw))
                                changed = true
                            }
                        }
                        if (changed) pending.add(id to values)
                    }
                }
                for ((id, values) in pending) {
                    db.update(table, values, "id=?", arrayOf(id.toString()))
                    updated++
                }
            }
            sealTable("recordings", listOf("note", "transcript"))
            sealTable("notes", listOf("text"))
            sealTable("reminders", listOf("text"))
            sealTable("talks", listOf("reason", "asks", "message", "text"))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (updated > 0) changed()
        return updated
    }

    private companion object {
        val SAVED = listOf("recordings", "blocks", "allowed", "plans", "notes", "reminders", "appcalls", "talks", "trust", "tags")
        val SEALED_COLS = mapOf(
            "recordings" to setOf("note", "transcript"),
            "notes" to setOf("text"),
            "reminders" to setOf("text"),
            "talks" to setOf("reason", "asks", "message", "text"),
        )
    }

    private fun match(name: String) = Match.entries.firstOrNull { it.name == name } ?: Match.EXACT
}
