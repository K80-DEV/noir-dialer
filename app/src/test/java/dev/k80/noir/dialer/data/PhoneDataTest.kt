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
}
