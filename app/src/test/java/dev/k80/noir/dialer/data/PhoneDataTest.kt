package dev.k80.noir.dialer.data

import androidx.test.core.app.ApplicationProvider
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.TestPhoneApp
import dev.k80.noir.dialer.agent.Ending
import dev.k80.noir.dialer.agent.Facts
import dev.k80.noir.dialer.agent.Role
import dev.k80.noir.dialer.rules.BlockEntry
import dev.k80.noir.dialer.rules.Match
import dev.k80.noir.dialer.rules.Proof
import dev.k80.noir.dialer.rules.Schedule
import dev.k80.noir.dialer.rules.Topic
import dev.k80.noir.dialer.rules.Trust
import dev.k80.noir.dialer.send.Kind
import dev.k80.noir.dialer.send.Target
import dev.k80.noir.dialer.send.Uploads
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestPhoneApp::class)
class PhoneDataTest {
    private val data get() = ApplicationProvider.getApplicationContext<PhoneApp>().data

    @Test fun copiesAreSentAndPasswordsSealed() {
        val app = ApplicationProvider.getApplicationContext<PhoneApp>()
        val key = javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES")
        val vault = Vault { key }
        val target = Target(0, Kind.WEBDAV, "Home", mapOf("PASSWORD" to "very secret"), true).let { it.copy(id = data.save(it, vault)) }
        assertEquals(listOf(target), data.targets(vault))
        data.readableDatabase.rawQuery("SELECT sealed FROM targets", null).use { it.moveToFirst(); assertTrue("secret" !in it.getString(0)) }
        val other = javax.crypto.spec.SecretKeySpec(ByteArray(32), "AES")
        assertEquals(emptyMap<String, String>(), data.targets(Vault { other }).single().values)
        val recording = Recording(0, "a/b.m4a", "+1555", "A/B: C", true, 0, 2)
        assertEquals("1970-01-01_00-00-00_in_+1555_A B C.m4a", Uploads.name(recording, java.time.ZoneId.of("UTC")))
        data.save(Upload(1, target.id))
        data.save(Upload(1, target.id, Upload.SENT, 2, "x"))
        assertEquals(Upload(1, target.id, Upload.SENT, 2, "x"), data.uploads().single())
        data.removeTarget(target.id)
        assertTrue(data.uploads().isEmpty() && app.data.targets(vault).isEmpty())
    }

    @Test fun aSealedRecordingIsReadableAndLeavesNoOpenCopy() {
        val app = ApplicationProvider.getApplicationContext<PhoneApp>()
        val key = javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES")
        val vault = Vault { key }
        val folder = java.io.File(app.cacheDir, "vault_test").apply { mkdirs() }
        val old = java.io.File(folder, "old.m4a").apply { writeText("said long ago"); setLastModified(System.currentTimeMillis() - 600_000) }
        val running = java.io.File(folder, "running.m4a").apply { writeText("still written") }
        assertEquals(1, AudioVault.migrateFolder(folder, vault))
        assertTrue(AudioVault.isEncrypted(old) && !AudioVault.isEncrypted(running))
        assertEquals("said long ago", AudioVault.openForUse(app, old, vault).readText())
        assertEquals("said long ago", AudioVault.openForUse(app, old, vault).readText())
        assertEquals(listOf("old.m4a"), java.io.File(app.cacheDir, "audio_tmp").list().orEmpty().toList())
        assertEquals(running, AudioVault.openForUse(app, running, vault))
        assertTrue(AudioVault.decryptFile(old, vault))
        assertEquals("said long ago", old.readText())
        assertEquals(setOf("old.m4a", "running.m4a"), folder.list().orEmpty().toSet())
        val recordings = dev.k80.noir.dialer.record.Recordings(app)
        val recording = Recording(0, "plain.m4a", "+15550100123", "Sam", true, 1, 2)
        recordings.file(recording).apply { parentFile?.mkdirs(); writeText("plain") }
        assertEquals("plain", recordings.read(recording) { it.readText() })
        assertTrue(recordings.file(recording).isFile)
    }

    @Test fun aQuietCallOfTheAgentIsNoSuspect() {
        dev.k80.noir.dialer.call.Calls.quietForAgent("+15550100123")
        assertTrue(dev.k80.noir.dialer.call.Calls.wasQuietForAgent("+15550100123"))
        assertTrue(!dev.k80.noir.dialer.call.Calls.wasQuietForAgent("+15550100123"))
    }

    @Test fun theNumbersAtTheTabsGoAwayOnceLooked() {
        val seen = Seen(ApplicationProvider.getApplicationContext<PhoneApp>().settings)
        val now = 1_000_000_000_000L
        fun call(at: Long, type: Int = android.provider.CallLog.Calls.MISSED_TYPE) = LoggedCall(at, "+15550100123", "", type, at, 0, "")
        val calls = listOf(call(now - 1_000), call(now - 2_000), call(now - 500, android.provider.CallLog.Calls.OUTGOING_TYPE), call(now - 90_000_000))
        assertEquals(2, seen.missed(calls, now))
        seen.sawCalls(emptyList())
        assertEquals(2, seen.missed(calls, now))
        seen.sawCalls(calls)
        assertEquals(0, seen.missed(calls, now))
        assertEquals(1, seen.missed(calls + call(now + 5), now + 10))
        val unread = listOf(3L to 300L, 4L to 400L)
        assertEquals(2, seen.messages(unread))
        seen.sawMessages(unread)
        assertEquals(0, seen.messages(unread))
        // One whose call began before the user looked, and one that got the number of a deleted one.
        assertEquals(1, seen.messages(unread + (5L to 350L)))
        assertEquals(1, seen.messages(listOf(3L to 300L, 4L to 500L)))
    }

    @Test fun theAgentOnlyReadsWithPermission() {
        val app = ApplicationProvider.getApplicationContext<PhoneApp>()
        val book = dev.k80.noir.dialer.agent.CallsBook(app)
        data.save(Recording(0, "x.m4a", "+15550100123", "Sam", true, 1, 2, transcript = "the car is ready"))
        assertEquals(null, book.read("recordings", "", 5))
        assertEquals(null, book.change("block", "+15550100123", "", 0))
        assertTrue(data.blocks().isEmpty())
        app.settings.set(Settings.AGENT_READS, true)
        assertTrue("the car is ready" in book.read("recordings", "CAR", 5)!!)
        assertEquals("Nothing found.", book.read("recordings", "boat", 5))
        assertEquals("Done.", book.change("block", "+15550100123", "", 0))
        assertEquals("It was blocked already.", book.change("block", "+1 555 0100123", "", 0))
        assertEquals(1, data.blocks().size)
    }

    @Test fun everythingComesBackAsItWas() {
        val talk = Talk(0, "+15550100123", "Sam", 5, Role.VOICEMAIL, Ending.NOT_ME, Facts("Sam", "Garage", "Car", "Kim", "Ready"), "text", "a.m4a")
        assertEquals(talk.copy(id = data.save(talk)), data.talks().single())
        val trust = Trust("+15550100123", setOf(Topic.WHERE, Topic.OWN_TEXT), "purple cheese", "Hi", Proof.BOTH)
        data.save(trust.copy(topics = emptySet()))
        data.save(trust)
        assertEquals(listOf(trust), data.trusted())
        val block = BlockEntry("+1555", Match.STARTS, Schedule(setOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY), 60, 120))
        data.block(block)
        assertEquals(block, data.blocks().single().second)
        val recording = Recording(0, "a.m4a", "1", "n", true, 1, 2, "app", "note", "words", true)
        assertEquals(recording.copy(id = data.save(recording)), data.recordings().single())
        val other = AppCall(0, "app", "n", false, 3, 4)
        assertEquals(other.copy(id = data.save(other)), data.appCalls().single())
        data.save(AppCall(0, "dev.k80.noir.android", "Voice chat in progress", true, 5, 6))
        assertEquals(1, data.appCalls().size)
        data.distrust(trust.number)
        assertTrue(data.trusted().isEmpty())
    }
    @Test fun theSoundOfADeletedMessageGoesToo() {
        val app = ApplicationProvider.getApplicationContext<PhoneApp>()
        val actions = dev.k80.noir.dialer.record.Recordings(app)
        fun sound(name: String) = java.io.File(app.recorder.folder, name).apply { writeText("sound") }
        fun talk(file: String) = Talk(0, "+15550100123", "Sam", 5, Role.VOICEMAIL, Ending.CARRIER, Facts(), "", file).let { it.copy(id = data.save(it)) }
        val voicemail = sound("carrier_1_1.amr")
        val both = sound("2030_agent1.m4a")
        data.save(Recording(0, both.name, "+15550100123", "Sam", true, 5, 2))
        actions.delete(talk(voicemail.name))
        actions.delete(talk(both.name))
        assertTrue(!voicemail.exists() && both.exists() && data.talks().isEmpty())
        // Left behind by an older version, still in use, and just arriving.
        val left = sound("carrier_1_2.amr").apply { setLastModified(1_000) }
        val used = sound("carrier_1_3.amr").apply { setLastModified(1_000) }.also { talk(it.name) }
        val fresh = sound("carrier_1_4.amr")
        both.setLastModified(1_000)
        actions.sweep()
        assertEquals(listOf(false, true, true, true), listOf(left, used, fresh, both).map { it.exists() })
    }
    @Test fun anOldBackupDoesNotRingForWhatIsLongOver() {
        val row = { at: Long -> org.json.JSONObject().put("number", "+15550100123").put("text", "x").put("at", at) }
        data.merge(org.json.JSONObject().put("reminders", org.json.JSONArray().put(row(1_000)).put(row(9_000))), now = 5_000)
        assertEquals(listOf(9_000L), data.reminders().map { it.at })
    }
    @Test fun aReminderStaysUntilSomebodySeesIt() {
        val app = ApplicationProvider.getApplicationContext<PhoneApp>()
        data.save(Reminder(0, "+15550100123", "Call back", 1_000))
        dev.k80.noir.dialer.call.Reminders(app).ring()
        val shown = app.getSystemService(android.app.NotificationManager::class.java).activeNotifications.single { it.tag == "reminder" }.notification
        assertEquals(0L, shown.timeoutAfter)
        assertTrue(data.reminders().isEmpty())
    }
    @Test fun withoutAccessToTheContactsNobodyIsTakenForAStranger() {
        val app = ApplicationProvider.getApplicationContext<PhoneApp>()
        assertEquals(null, app.people.has("+15550100123"))
        val time = java.time.LocalDateTime.of(2030, 1, 1, 12, 0)
        val strict = dev.k80.noir.dialer.rules.BlockSettings(unknown = true, spam = true)
        fun reason(caller: dev.k80.noir.dialer.rules.Caller) = dev.k80.noir.dialer.rules.BlockRules.reason(caller, strict, time)
        val caller = dev.k80.noir.dialer.rules.Caller("+15550100123")
        assertEquals(dev.k80.noir.dialer.rules.BlockReason.UNKNOWN, reason(caller))
        assertEquals(null, reason(caller.copy(unsure = true)))
        assertEquals(dev.k80.noir.dialer.rules.BlockReason.SPAM, reason(caller.copy(unsure = true, spam = true)))
        assertEquals(null, dev.k80.noir.dialer.rules.Waves.suspicion(caller.copy(unsure = true), emptyList(), dev.k80.noir.dialer.rules.SuspectSettings(twice = true), 0))
    }
    @Test fun anEmptyAnswerOfNoirBecomesAMessage() {
        val app = ApplicationProvider.getApplicationContext<PhoneApp>()
        val wrong = runCatching { dev.k80.noir.dialer.agent.NoirLink(app).facts(null) }.exceptionOrNull()
        assertEquals("NOIR does not answer.", (wrong as java.io.IOException).message)
    }
}
