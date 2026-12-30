package dev.k80.noir.dialer

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.k80.noir.dialer.ui.BackToCall
import dev.k80.noir.dialer.ui.Look
import dev.k80.noir.dialer.ui.MainScreen
import dev.k80.noir.dialer.ui.NoirTheme

class MainActivity : ComponentActivity() {
    /** A number from a link or another app. It is only filled in, never called by itself. */
    private val typed = mutableStateOf("")
    private val refresh = mutableIntStateOf(0)
    private val openUpdates = mutableIntStateOf(0)
    private val openKeypad = mutableIntStateOf(0)
    private val messages = mutableIntStateOf(0)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh.intValue++ }
    private val role = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh.intValue++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent)
        val app = PhoneApp.of(this)
        setContent {
            var look by remember { mutableStateOf(Look.entries.firstOrNull { it.name == app.settings.text("look") } ?: Look.NEON) }
            NoirTheme(look) {
                androidx.compose.foundation.layout.Column {
                BackToCall { startActivity(dev.k80.noir.dialer.call.CallActivity.intent(this@MainActivity)) }
                MainScreen(app, messages.intValue, typed.value, { typed.value = it }, refresh.intValue, look, { look = it; app.settings.set("look", it.name) }, ::holds, ::askRole, openKeypad = openKeypad.intValue, openUpdates = openUpdates.intValue) { permissions.launch(NEEDED) }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh.intValue++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent) {
        if (intent.action == UPDATES) openUpdates.intValue++
        if (intent.action == MESSAGES) messages.intValue++
        if (intent.action == ADD_CALL) {
            typed.value = ""
            openKeypad.intValue++
        }
        intent.data?.takeIf { it.scheme == "tel" }?.schemeSpecificPart?.let { typed.value = it.take(60) }
    }

    private fun holds(name: String) = getSystemService(RoleManager::class.java).isRoleHeld(name)
    private fun askRole(name: String) = role.launch(getSystemService(RoleManager::class.java).createRequestRoleIntent(name))

    companion object {
        const val ADD_CALL = "dev.k80.noir.dialer.ADD_CALL"
        const val UPDATES = "dev.k80.noir.dialer.UPDATES"
        const val MESSAGES = "messages"
        private val NEEDED = arrayOf(
            Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG,
            Manifest.permission.READ_PHONE_STATE, "android.permission.POST_NOTIFICATIONS",
        )
    }
}
