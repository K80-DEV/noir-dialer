package dev.k80.noir.dialer.backup

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.CallLogs
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Everything of this app in one file that only opens with its password. Sign-ins of other places are left out, because they only work on this phone. */
class Backup(private val context: Context) {
    data class Count(val entries: Int = 0, val calls: Int = 0, val recordings: Int = 0, val contacts: File? = null)

    private val app = PhoneApp.of(context)

    fun write(target: OutputStream, password: CharArray, sounds: Boolean, rounds: Int? = null) {
        writeZip(if (rounds == null) Sealed.write(target, password) else Sealed.write(target, password, rounds), sounds)
    }

    /** Writes a plain, unencrypted ZIP backup (for portability when you explicitly accept the risk). */
    fun writeUnencrypted(target: OutputStream, sounds: Boolean) {
        writeZip(target, sounds)
    }

    private fun writeZip(stream: OutputStream, sounds: Boolean) {
        ZipOutputStream(stream).use { zip ->
            // Sound does not get any smaller. Trying it only costs battery.
            zip.setLevel(1)
            fun put(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
            put("about.json", JSONObject().put("format", 1).put("at", System.currentTimeMillis()).toString())
            put("data.json", app.data.dump().toString())
            put("settings.json", app.settings.dump().toString())
            put("calls.json", JSONArray(CallLogs(context).newest(20_000).map { JSONObject().put("number", it.number).put("name", it.name).put("type", it.type).put("at", it.at).put("seconds", it.seconds) }).toString())
            contacts { zip.putNextEntry(ZipEntry("contacts.vcf")); it.copyTo(zip); zip.closeEntry() }
            if (sounds) for (file in app.recorder.folder.listFiles().orEmpty().filter { it.isFile }) {
                zip.putNextEntry(ZipEntry("sounds/" + file.name))
                dev.k80.noir.dialer.data.AudioVault.decryptToStream(file, zip, app.vault)
                zip.closeEntry()
            }
        }
    }

    /** Android itself writes the contacts as vCards. */
    private fun contacts(use: (InputStream) -> Unit) {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return
        val keys = context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts.LOOKUP_KEY), null, null, null)?.use { buildList { while (it.moveToNext()) it.getString(0)?.let(::add) } }.orEmpty()
        val folder = File(context.cacheDir, "contacts.vcf")
        folder.outputStream().use { out ->
            // Many at once make an address that is too long.
            for (some in keys.chunked(50)) runCatching {
                context.contentResolver.openInputStream(Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_MULTI_VCARD_URI, Uri.encode(some.joinToString(":"))))?.use { it.copyTo(out) }
            }
        }
        if (folder.length() > 0) folder.inputStream().use(use)
        folder.delete()
    }

    /** Adds what is missing. Nothing that is here already is changed or deleted. */
    fun read(source: InputStream, password: CharArray): Count {
        var count = Count()
        var known = false
        val folder = app.recorder.folder
        ZipInputStream(Sealed.read(source, password)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (name == "about.json") {
                    if (JSONObject(text(zip)).optInt("format") != 1) throw IOException("made by a newer version")
                    known = true
                    continue
                }
                if (!known) throw IOException("not a backup of NOIR Dialer")
                when {
                    name == "data.json" -> count = count.copy(entries = app.data.merge(JSONObject(text(zip))))
                    name == "settings.json" -> app.settings.merge(JSONObject(text(zip)))
                    name == "calls.json" -> count = count.copy(calls = calls(JSONArray(text(zip))))
                    name == "contacts.vcf" -> {
                        val file = File(File(context.cacheDir, "share").apply { mkdirs() }, "contacts.vcf")
                        file.outputStream().use { zip.copyTo(it) }
                        count = count.copy(contacts = file)
                    }
                    name.startsWith("sounds/") -> {
                        // Only the last part of the name counts, so nothing can land outside of the folder.
                        val file = File(folder, File(name).name)
                        if (file.name.isEmpty() || file.name.startsWith(".") || file.exists()) continue
                        val part = File(folder, file.name + ".part")
                        try { part.outputStream().use { zip.copyTo(it) } } catch (wrong: IOException) { part.delete(); throw wrong }
                        if (part.renameTo(file)) { if (app.settings.on(dev.k80.noir.dialer.data.Settings.ENCRYPT_RECORDINGS, false)) runCatching { dev.k80.noir.dialer.data.AudioVault.encryptFile(file, app.vault) }; count = count.copy(recordings = count.recordings + 1) }
                    }
                }
            }
        }
        if (!known) throw IOException("not a backup of NOIR Dialer")
        return count
    }

    private fun text(zip: InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val part = ByteArray(65_536)
        while (true) {
            val got = zip.read(part)
            if (got < 0) return out.toString("UTF-8")
            if (out.size() + got > 200_000_000) throw IOException("too large")
            out.write(part, 0, got)
        }
    }

    private fun calls(all: JSONArray): Int {
        if (context.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return 0
        val here = CallLogs(context).newest(100_000).mapTo(HashSet()) { it.at to it.number }
        val rows = (0 until all.length()).map(all::getJSONObject).filter { here.add(it.getLong("at") to it.optString("number")) }.map {
            ContentValues().apply {
                val number = it.optString("number")
                put(CallLog.Calls.NUMBER, number)
                put(CallLog.Calls.NUMBER_PRESENTATION, if (number.isEmpty()) CallLog.Calls.PRESENTATION_RESTRICTED else CallLog.Calls.PRESENTATION_ALLOWED)
                put(CallLog.Calls.CACHED_NAME, it.optString("name"))
                put(CallLog.Calls.TYPE, it.optInt("type", CallLog.Calls.INCOMING_TYPE))
                put(CallLog.Calls.DATE, it.getLong("at"))
                put(CallLog.Calls.DURATION, it.optLong("seconds"))
                // An old missed call is no news.
                put(CallLog.Calls.NEW, 0)
                put(CallLog.Calls.IS_READ, 1)
            }
        }
        return rows.chunked(200).sumOf { context.contentResolver.bulkInsert(CallLog.Calls.CONTENT_URI, it.toTypedArray()) }
    }
}
