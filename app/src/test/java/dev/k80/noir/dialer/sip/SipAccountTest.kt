package dev.k80.noir.dialer.sip

import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.Vault
import dev.k80.noir.dialer.rules.Numbers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PhoneApp::class)
class SipAccountTest {
    private val line = SipAccount(3, "Home", "me", "sip.example.org:5071", "pass word", "login", "", SipWay.UDP, SipSound.ALWAYS, false)

    @Test fun addresses() {
        assertEquals("sip:me@sip.example.org:5071", line.identity)
        assertEquals("sip:sip.example.org:5071;transport=udp", line.server)
        assertEquals("sip:+15550100123@sip.example.org:5071", line.address("+15550100123"))
        assertEquals("sip:sam@other.example", line.address("sip:sam@other.example"))
        // Nothing may add settings of its own to an address.
        assertEquals("sip:a%3Bmaddr%3Devil%3Fx@sip.example.org:5071".replace("%3D", "="), line.address("a;maddr=evil?x"))
        assertThrows(IllegalArgumentException::class.java) { line.address("a@evil>\r\nX: y") }
        assertFalse(line.problem)
        assertTrue(line.copy(domain = "a b").problem && line.copy(proxy = "x;y").problem && line.copy(password = "").problem)
    }

    @Test fun keptAndSealed() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<PhoneApp>()
        val vault = Vault { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 3 }, "AES") }
        val id = app.data.save(line.copy(id = 0), vault)
        assertEquals(listOf(line.copy(id = id)), app.data.sips(vault))
        app.data.readableDatabase.rawQuery("SELECT sealed FROM sips", null).use { it.moveToFirst(); assertFalse("pass" in it.getString(0)) }
        app.data.removeSip(id)
        assertTrue(app.data.sips(vault).isEmpty())
    }

    @Test fun callersWithoutNumbersAreNotHidden() {
        assertEquals("sam@example.org", Numbers.clean("sip:Sam@Example.org"))
        assertTrue(Numbers.exact("sam@example.org", "Sam@example.org"))
        assertFalse(Numbers.relaxed("5550100123@example.org", "5550100123@other.example"))
    }
}
