package dev.k80.noir.dialer.call

import android.app.Notification
import android.telecom.Call
import androidx.test.core.app.ApplicationProvider
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.ui.BackToCall
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PhoneApp::class)
class CallNotifierTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<PhoneApp>()

    private fun call(state: Int): LiveCall {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val empty = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Call::class.java) as Call
        return LiveCall(1, empty, "+15550100123", "Sam Example", state, false, false, 1L, true, false, false, false)
    }

    private fun Notification.isCall() = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty().contains("CallStyle")

    /** The rule of Android, which Robolectric does not know: the look of a call needs a full screen intent or a foreground service. */
    private fun rule(made: Notification) { if (made.isCall()) requireNotNull(made.fullScreenIntent) { "Not posted" } }

    @Test fun androidTakesTheNotificationInEveryStateOfACall() {
        val shown = mutableListOf<Notification>()
        val notifier = CallNotifier(app) { _, made -> rule(made); shown += made }
        val states = listOf(Call.STATE_CONNECTING, Call.STATE_DIALING, Call.STATE_RINGING, Call.STATE_ACTIVE, Call.STATE_HOLDING, Call.STATE_SELECT_PHONE_ACCOUNT)
        states.forEach { notifier.show(call(it)) }
        assertEquals(states.size, shown.count { it.isCall() })
    }

    @Test fun aRefusedNotificationIsReplacedByAPlainOneThatCanHangUp() {
        val shown = mutableListOf<Notification>()
        CallNotifier(app) { _, made -> require(!made.isCall()) { "Not posted" }; shown += made }.show(call(Call.STATE_ACTIVE))
        assertEquals(1, shown.single().actions.size)
        assertNotNull(shown.single().contentIntent)
        // And if Android takes none at all, the call goes on.
        CallNotifier(app) { _, _ -> throw IllegalArgumentException("Not posted") }.show(call(Call.STATE_ACTIVE))
    }

    @Test fun aCallForTheAgentStaysQuietAndRingsIfTheAgentCannot() {
        val shown = mutableListOf<Notification>()
        val notifier = CallNotifier(app) { _, made -> rule(made); shown += made }
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        fun loudness(made: Notification) = manager.getNotificationChannel(made.channelId).importance
        val ringing = call(Call.STATE_RINGING)
        notifier.show(ringing.copy(silent = true, forAgent = true))
        shown.last().let {
            assertEquals(null, it.fullScreenIntent)
            assertEquals(android.app.NotificationManager.IMPORTANCE_LOW, loudness(it))
            assertEquals("answer and hang up", 2, it.actions.size)
            assertEquals(0, it.flags and Notification.FLAG_INSISTENT)
        }
        notifier.show(ringing)
        shown.last().let {
            assertNotNull(it.fullScreenIntent)
            assertEquals(android.app.NotificationManager.IMPORTANCE_HIGH, loudness(it))
        }
    }

    @Test fun theAppLeadsBackToTheCall() {
        var opened = 0
        Calls.all.value = listOf(call(Call.STATE_ACTIVE))
        compose.setContent { BackToCall { opened++ } }
        compose.onNodeWithText("Back to the call: Sam Example").performClick()
        assertEquals(1, opened)
        Calls.all.value = emptyList()
    }
}
