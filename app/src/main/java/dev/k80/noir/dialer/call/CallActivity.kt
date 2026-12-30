package dev.k80.noir.dialer.call

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.telecom.Call
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.k80.noir.dialer.MainActivity
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.ui.CallScreen
import dev.k80.noir.dialer.ui.Look
import dev.k80.noir.dialer.ui.NoirTheme
import kotlinx.coroutines.delay

/** Shown above the lock screen, so it offers nothing but the call itself. */
class CallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        if (savedInstanceState == null) answer(intent)
        val app = PhoneApp.of(this)
        setContent {
            val calls by Calls.all.collectAsState()
            val audio by Calls.audio.collectAsState()
            val recording by app.recorder.state.collectAsState()
            LaunchedEffect(calls.isEmpty()) {
                if (calls.isEmpty()) { delay(800); finishAndRemoveTask() }
            }
            NoirTheme(Look.entries.firstOrNull { it.name == app.settings.text("look") } ?: Look.NEON) {
                CallScreen(
                    calls = calls,
                    audio = null,
                    recording = recording,
                    agent = app.agent,
                    agentOn = app.settings.on(Settings.AGENT_ON),
                    pictures = app.pictures,
                    data = app.data,
                    onAdd = { startActivity(Intent(this, MainActivity::class.java).setAction(MainActivity.ADD_CALL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) },
                    outputs = audio,
                    onRecord = { if (recording.recording) app.recorder.stop(recording.call) else app.recorder.start(it.taped) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        answer(intent)
    }

    /** From the button in the notification. */
    private fun answer(intent: Intent) {
        val id = intent.getIntExtra(CALL, 0)
        Calls.all.value.firstOrNull { it.id == id && it.state == Call.STATE_RINGING }?.let(Calls::answer)
    }

    companion object {
        const val CALL = "call"
        fun intent(context: Context, answer: Int = 0): Intent = Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(CALL, answer).setAction("call$answer")
    }
}
