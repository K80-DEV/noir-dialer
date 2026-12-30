package dev.k80.noir.dialer.ui

import android.app.Activity
import android.app.KeyguardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Settings

/**
 * Optional device-credential gate for sensitive pages (Backups, Recordings, Agent Talks).
 * Uses Android's built-in KeyguardManager so no extra biometric dependency is required.
 */
@Composable
@Suppress("DEPRECATION")
internal fun PrivacyGate(
    app: PhoneApp,
    title: String,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val enabled = app.settings.on(Settings.PRIVACY_LOCK, false)
    val keyguard = remember(context) { context.getSystemService(KeyguardManager::class.java) }
    val canSecure = enabled && keyguard != null && keyguard.isDeviceSecure
    var unlocked by remember(enabled) { mutableStateOf(!canSecure) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) unlocked = true
    }

    if (unlocked) {
        content()
    } else {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.privacy_locked_text, title), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = {
                val intent = keyguard?.createConfirmDeviceCredentialIntent(title, null)
                if (intent == null) unlocked = true else runCatching { launcher.launch(intent) }.onFailure { unlocked = true }
            }) {
                Text(stringResource(R.string.privacy_unlock))
            }
        }
    }
}
