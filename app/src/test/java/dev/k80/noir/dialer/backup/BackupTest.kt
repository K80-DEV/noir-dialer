package dev.k80.noir.dialer.backup

import androidx.test.core.app.ApplicationProvider
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.TestPhoneApp
import dev.k80.noir.dialer.data.Note
import dev.k80.noir.dialer.data.Recording
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.BlockEntry
import dev.k80.noir.dialer.rules.Match
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestPhoneApp::class)
class BackupTest {
    private val app = ApplicationProvider.getApplicationContext<PhoneApp>()
    private val word = "correct horse".toCharArray()

    @Test fun everythingComesBackOnlyOnce() {
        val sound = File(app.recorder.folder, "a.m4a").apply { writeBytes(ByteArray(3_000_000) { it.toByte() }) }
        app.data.save(Recording(0, "a.m4a", "+1555", "Sam", true, 5, 6, note = "it's \"odd\" ☎"))
        app.data.save(Note(0, "+1555", "hello", 7))
        app.data.block(BlockEntry("+1900", Match.STARTS))
        app.settings.set(Settings.BLOCK_HIDDEN, true)
        app.settings.set(Settings.HOME_ACT, true)
        val file = ByteArrayOutputStream().also { Backup(app).write(it, word, true, 1000) }.toByteArray()
        assertFalse(String(file, Charsets.ISO_8859_1).contains("hello"))

        assertEquals(0, Backup(app).read(file.inputStream(), word).entries)
        val recordings = app.data.recordings()
        val blocks = app.data.blocks().map { it.second }
        app.data.recordings().forEach { app.data.removeRecording(it.id) }
        app.data.notes().forEach { app.data.removeNote(it.id) }
        app.data.blocks().forEach { app.data.unblock(it.first) }
        val before = sound.readBytes()
        sound.delete()
        app.settings.set(Settings.BLOCK_HIDDEN, false)
        app.settings.set(Settings.HOME_ACT, false)
        val count = Backup(app).read(file.inputStream(), word)
        assertEquals(3 to 1, count.entries to count.recordings)
        assertEquals(recordings.map { it.copy(id = 0) }, app.data.recordings().map { it.copy(id = 0) })
        assertEquals(blocks, app.data.blocks().map { it.second })
        assertArrayEquals(before, sound.readBytes())
        assertTrue(app.settings.on(Settings.BLOCK_HIDDEN))
        // A file must never open the phone to others.
        assertFalse(app.settings.on(Settings.HOME_ACT))

        assertThrows(WrongPassword::class.java) { Backup(app).read(file.inputStream(), "wrong".toCharArray()) }
        assertThrows(IOException::class.java) { Sealed.read(file.copyOf(file.size - 40).inputStream(), word).readBytes() }
        assertThrows(IOException::class.java) { Sealed.read(file.clone().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }.inputStream(), word).readBytes() }
    }

    @Test fun aFileCannotWriteOutsideOfItsFolder() {
        val made = ByteArrayOutputStream()
        ZipOutputStream(Sealed.write(made, word, 1000)).use { zip ->
            fun put(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
            put("about.json", """{"format":1}""")
            put("sounds/../../databases/evil.m4a", "x")
            put("data.json", """{"notes":[{"number":"1","text":"a","at":3,"id":9,"x); DROP TABLE notes;--":1}],"sqlite_master":[{"a":1}]}""")
        }
        assertEquals(1, Backup(app).read(made.toByteArray().inputStream(), word).entries)
        assertTrue(File(app.recorder.folder, "evil.m4a").exists())
        assertFalse(File(app.dataDir, "databases/evil.m4a").exists())
    }
}
