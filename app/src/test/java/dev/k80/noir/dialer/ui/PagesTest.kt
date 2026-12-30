package dev.k80.noir.dialer.ui

import android.graphics.Bitmap
import android.telecom.Call
import android.telecom.CallAudioState
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.TestPhoneApp
import dev.k80.noir.dialer.agent.CallAgent
import dev.k80.noir.dialer.agent.Ending
import dev.k80.noir.dialer.agent.Facts
import dev.k80.noir.dialer.agent.Line
import dev.k80.noir.dialer.agent.Role
import dev.k80.noir.dialer.call.LiveCall
import dev.k80.noir.dialer.data.Recording
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.data.Talk
import dev.k80.noir.dialer.record.CallRecorder
import dev.k80.noir.dialer.rules.Topic
import dev.k80.noir.dialer.rules.Trust
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Opens every page. With NOIR_SHOTS set to a folder, it also keeps pictures of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestPhoneApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PagesTest {
    @get:Rule val compose = createComposeRule()

    @Test @Config(qualifiers = "en-w400dp-h900dp-xhdpi") fun folded() = pages("folded")
    @Test @Config(qualifiers = "en-w850dp-h880dp-hdpi") fun unfolded() = pages("unfolded")
    @Test @Config(qualifiers = "en-w400dp-h5200dp-mdpi") fun long() = pages("long", listOf("settings", "sheet") + Part.entries.map { it.name })

    private fun call(state: Int, genuine: Boolean? = true, spam: Boolean = false): LiveCall {
        // Android gives calls only to phone apps, so an empty one has to do.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val empty = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Call::class.java) as Call
        return LiveCall(1, empty, "+15550100123", "Sam Example", state, true, false, System.currentTimeMillis() - 65_000, true, false, false, false, genuine, spam)
    }

    private fun pages(name: String, only: List<String>? = null) {
        val app = ApplicationProvider.getApplicationContext<PhoneApp>()
        val now = System.currentTimeMillis()
        app.settings.set(Settings.AGENT_ON, true)
        app.settings.set(Settings.AGENT_NOT_ME, listOf("Maria Example"))
        app.data.save(Talk(0, "+15550100123", "Sam, Garage", now - 600_000, Role.SCREEN, Ending.MESSAGE, Facts("Sam", "Garage", "Car", "", "The car is ready and can be picked up until six."), "» Hi, who is calling?\nSam from the garage. The car is ready.", ""))
        app.data.save(Talk(0, "+15550100177", "Quick Collections", now - 6_000_000, Role.SCREEN, Ending.TAKEN, Facts("", "Quick Collections", "A letter", "Maria"), "", "", read = true))
        app.data.save(Recording(0, "x.m4a", "+15550100123", "Sam Example", true, now - 9_000_000, 65_000))
        app.data.save(Trust("+15550100123", setOf(Topic.OWN_TEXT, Topic.WHERE), "purple cheese", "At the lake until Sunday"))
        val lines = listOf(Line(false, "Hi, this is Robin, an AI assistant. Who is calling, please, and what is it about?", 0), Line(true, "Sam from the garage, it is about the car.", 0), Line(false, "One moment, I will see whether they are available.", 0))
        var page by mutableStateOf("")
        compose.setContent {
            NoirTheme(Look.NEON) { Surface { key(page) {
                val quiet = CallRecorder.State()
                fun agent(state: CallAgent.State) = CallAgent(app).also { it.state.value = state }
                when (page) {
                    "ringing" -> CallScreen(listOf(call(Call.STATE_RINGING)), null, quiet, agent(CallAgent.State()), true) {}
                    "spam" -> CallScreen(listOf(call(Call.STATE_RINGING, false, true)), null, quiet, agent(CallAgent.State(1, problem = "NOIR does not answer.")), true) {}
                    "active" -> CallScreen(listOf(call(Call.STATE_ACTIVE)), CallAudioState(false, CallAudioState.ROUTE_EARPIECE, CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER), CallRecorder.State(1, true), agent(CallAgent.State()), true) {}
                    "agent" -> CallScreen(listOf(call(Call.STATE_ACTIVE)), null, quiet, agent(CallAgent.State(1, CallAgent.Phase.TALKING, lines.take(2))), true) {}
                    "asks" -> CallScreen(listOf(call(Call.STATE_ACTIVE)), null, quiet, agent(CallAgent.State(1, CallAgent.Phase.ASKING_USER, lines, Facts("Sam", "Garage", "Car"))), true) {}
                    "sheet" -> NumberSheet(app, "+15550100123", 1, {}) {}
                    "settings" -> SettingsPage(app, 1, Look.NEON) {}
                    "messages" -> MainScreen(app, 1, "", {}, 0, Look.NEON, {}, { true }, {}) {}
                    "keys" -> MainScreen(app, 0, "555010", {}, 0, Look.NEON, {}, { true }, {}) {}
                    "setup" -> MainScreen(app, 0, "", {}, 0, Look.NEON, {}, { false }, {}) {}
                    "recordings" -> RecordingsPage(app, 1)
                    else -> SettingsPage(app, 1, Look.NEON, page) {}
                }
            } } }
        }
        compose.mainClock.autoAdvance = false
        for (each in only ?: listOf("ringing", "spam", "active", "agent", "asks", "messages", "keys", "setup", "recordings", "settings", "sheet") + Part.entries.map { it.name }) {
            page = each
            repeat(8) { compose.mainClock.advanceTimeBy(250); Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(30) }
            val folder = System.getenv("NOIR_SHOTS") ?: continue
            compose.runOnUiThread {
                val view = android.view.inspector.WindowInspector.getGlobalWindowViews().last()
                val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(picture))
                File(folder, "$name-$each.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
