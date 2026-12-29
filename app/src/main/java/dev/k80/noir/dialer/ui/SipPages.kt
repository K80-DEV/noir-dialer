package dev.k80.noir.dialer.ui

import android.Manifest
import android.content.Intent
import android.telecom.TelecomManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.sip.SipAccount
import dev.k80.noir.dialer.sip.SipSound
import dev.k80.noir.dialer.sip.SipState
import dev.k80.noir.dialer.sip.SipWay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun Small(text: Int) = Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun SipPart(app: PhoneApp, change: Int) {
    val context = LocalContext.current
    var edit by remember { mutableStateOf<SipAccount?>(null) }
    edit?.let { return LinePart(app, it) { edit = null } }
    val lines by loaded(emptyList<SipAccount>(), change) { app.data.sips(app.vault) }
    val states by produceState(emptyMap<Long, SipState.Line>()) { while (true) { value = withContext(Dispatchers.IO) { SipState.read(context) }; delay(1_500) } }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    Small(R.string.sip_text)
    for (line in lines) Card({ edit = line }, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(line.name, style = MaterialTheme.typography.titleMedium)
            val state = states[line.id]
            Text(when (val now = if (line.receive) state?.state else SipState.OFF) {
                SipState.READY -> stringResource(R.string.sip_ready)
                null, SipState.WAITS -> stringResource(R.string.sip_waits)
                SipState.OFF -> stringResource(R.string.sip_only_out)
                SipState.NOT_ALLOWED -> stringResource(R.string.sip_not_allowed)
                else -> now
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if ((state?.messages ?: 0) > 0) Text(stringResource(R.string.sip_voicemails, state!!.messages), color = MaterialTheme.colorScheme.secondary)
        }
    }
    if (lines.size < SipAccount.MOST) Button({ microphone.launch(Manifest.permission.RECORD_AUDIO); edit = SipAccount(0, "", "", "", "") }) { Text(stringResource(R.string.sip_add)) }
    if (lines.isNotEmpty()) {
        OutlinedButton({ runCatching { context.startActivity(Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS)) } }) { Text(stringResource(R.string.sip_allow)) }
        Small(R.string.sip_allow_text)
    }
}

@Composable
private fun LinePart(app: PhoneApp, start: SipAccount, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var line by remember { mutableStateOf(start) }
    @Composable
    fun put(label: Int, text: String, secret: Boolean = false, hint: String = "", change: (String) -> Unit) = OutlinedTextField(text, change, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(label)) },
        placeholder = { Text(hint) }, visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri))
    put(R.string.name, line.name) { line = line.copy(name = it) }
    put(R.string.sip_user, line.user) { line = line.copy(user = it.trim()) }
    put(R.string.sip_domain, line.domain, hint = "sip.example.org") { line = line.copy(domain = it.trim()) }
    put(R.string.field_password, line.password, true) { line = line.copy(password = it) }
    put(R.string.sip_login, line.login) { line = line.copy(login = it.trim()) }
    put(R.string.sip_proxy, line.proxy) { line = line.copy(proxy = it.trim()) }
    Text(stringResource(R.string.sip_way))
    Choice(SipWay.entries, line.way, { it.name }) { line = line.copy(way = it) }
    if (line.way != SipWay.TLS) Text(stringResource(R.string.sip_open), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.sip_sound))
    Choice(SipSound.entries, line.sound, { stringResource(when (it) { SipSound.OFF -> R.string.sound_off; SipSound.TRY -> R.string.sound_try; SipSound.ALWAYS -> R.string.sound_always }) }) { line = line.copy(sound = it) }
    Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.sip_receive), Modifier.weight(1f)); Switch(line.receive, { line = line.copy(receive = it) }) }
    Small(R.string.sip_receive_text)
    Row {
        Button({ scope.launch { withContext(Dispatchers.IO) { app.data.save(line, app.vault); app.lines() }; close() } }, enabled = !line.problem) { Text(stringResource(R.string.save)) }
        TextButton(close) { Text(stringResource(R.string.cancel)) }
        if (line.id != 0L) TextButton({ scope.launch { withContext(Dispatchers.IO) { app.data.removeSip(line.id); app.lines() }; close() } }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
    }
}
