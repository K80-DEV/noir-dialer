package dev.k80.noir.dialer.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.backup.Backup
import dev.k80.noir.dialer.backup.WrongPassword
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.home.HomeService
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun BackupPart(app: PhoneApp) {
    PrivacyGate(app, stringResource(R.string.backup)) { BackupPartBody(app) }
}

@Composable
private fun BackupPartBody(app: PhoneApp) {
    val context = LocalContext.current
    val words = LocalResources.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var sounds by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var good by remember { mutableStateOf(false) }
    var contacts by remember { mutableStateOf<File?>(null) }
    var warnPlain by remember { mutableStateOf(false) }

    fun run(work: () -> String) {
        busy = true; result = ""
        scope.launch {
            val made = runCatching { withContext(Dispatchers.IO) { work() } }
            good = made.isSuccess
            result = made.getOrElse { if (it is WrongPassword) words.getString(R.string.backup_wrong) else it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { place ->
        if (place != null) run {
            Backup(context).write(context.contentResolver.openOutputStream(place, "wt") ?: throw IOException("?"), password.toCharArray(), sounds)
            words.getString(R.string.backup_done)
        }
    }
    val savePlain = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { place ->
        if (place != null) run {
            Backup(context).writeUnencrypted(context.contentResolver.openOutputStream(place, "wt") ?: throw IOException("?"), sounds)
            words.getString(R.string.backup_done_plain)
        }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { place ->
        if (place != null) run {
            val count = Backup(context).read(context.contentResolver.openInputStream(place) ?: throw IOException("?"), password.toCharArray())
            contacts = count.contacts
            app.reminders()
            words.getString(R.string.restore_done, count.entries, count.calls, count.recordings)
        }
    }
    Hint(stringResource(R.string.backup_text))
    for (second in listOf(false, true)) OutlinedTextField(if (second) again else password, { if (second) again = it else password = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(if (second) R.string.password_again else R.string.field_password)) }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password))
    Hint(stringResource(R.string.password_text))
    Row(R.string.backup_sounds, sounds) { sounds = it }
    Button({ save.launch("NOIR-Dialer-${LocalDate.now()}.noirdialer") }, enabled = !busy && password.length >= 8 && password == again) { Text(stringResource(R.string.backup_save)) }
    OutlinedButton({ load.launch(arrayOf("*/*")) }, enabled = !busy && password.isNotEmpty()) { Text(stringResource(R.string.backup_load)) }
    androidx.compose.material3.TextButton(onClick = { warnPlain = true }, enabled = !busy) { Text(stringResource(R.string.backup_save_plain)) }
    if (warnPlain) androidx.compose.material3.AlertDialog(
        onDismissRequest = { warnPlain = false },
        title = { Text(stringResource(R.string.backup_plain_title)) },
        text = { Text(stringResource(R.string.backup_plain_warning)) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                warnPlain = false
                savePlain.launch("NOIR-Dialer-${LocalDate.now()}-UNENCRYPTED.zip")
            }) { Text(stringResource(R.string.backup_plain_confirm)) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { warnPlain = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
    if (busy) Text(stringResource(R.string.please_wait))
    if (result.isNotEmpty()) Text(result, color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
    // Android's own contacts app asks where they shall go.
    contacts?.let { file ->
        Button({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(context, context.packageName + ".files", file), "text/x-vcard").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { result = it.message.orEmpty(); good = false } }) { Text(stringResource(R.string.contacts_import)) }
    }
    Title(R.string.section_protection)
    var encryptFields by remember { mutableStateOf(app.settings.on(dev.k80.noir.dialer.data.Settings.ENCRYPT_FIELDS, true)) }
    var pqSftp by remember { mutableStateOf(app.settings.on(dev.k80.noir.dialer.data.Settings.PQ_SFTP_KEX, true)) }
    Row(R.string.encrypt_fields_on, encryptFields) { on ->
        encryptFields = on
        app.settings.set(dev.k80.noir.dialer.data.Settings.ENCRYPT_FIELDS, on)
        if (on) scope.launch(Dispatchers.IO) { runCatching { app.data.migrateSealedFields() } }
    }
    Hint(stringResource(R.string.encrypt_fields_help))
    var encryptRecordings by remember { mutableStateOf(app.settings.on(dev.k80.noir.dialer.data.Settings.ENCRYPT_RECORDINGS, false)) }
    Row(R.string.encrypt_recordings_on, encryptRecordings) { on ->
        encryptRecordings = on
        app.settings.set(dev.k80.noir.dialer.data.Settings.ENCRYPT_RECORDINGS, on)
        run {
            val count = if (on) dev.k80.noir.dialer.data.AudioVault.migrateFolder(app.recorder.folder, app.vault)
            else dev.k80.noir.dialer.data.AudioVault.decryptFolder(app.recorder.folder, app.vault)
            words.getString(if (on) R.string.encrypt_recordings_done else R.string.decrypt_recordings_done, count)
        }
    }
    Hint(stringResource(R.string.encrypt_recordings_help))
    Row(R.string.pq_sftp_on, pqSftp) { on ->
        pqSftp = on
        app.settings.set(dev.k80.noir.dialer.data.Settings.PQ_SFTP_KEX, on)
        dev.k80.noir.dialer.send.Sftp.preferPqKex = on
    }
    Hint(stringResource(R.string.pq_sftp_help))
    var privacyLock by remember { mutableStateOf(app.settings.on(dev.k80.noir.dialer.data.Settings.PRIVACY_LOCK, false)) }
    Row(R.string.privacy_lock_on, privacyLock) { on ->
        privacyLock = on
        app.settings.set(dev.k80.noir.dialer.data.Settings.PRIVACY_LOCK, on)
    }
    Hint(stringResource(R.string.privacy_lock_help))
}

@Composable
private fun Row(text: Int, on: Boolean, change: (Boolean) -> Unit) = androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
    Text(stringResource(text), Modifier.weight(1f).padding(end = 12.dp))
    androidx.compose.material3.Switch(on, change)
}

@Composable
internal fun HomePart(app: PhoneApp) {
    val context = LocalContext.current
    val state by HomeService.state.collectAsState()
    Hint(stringResource(R.string.home_text))
    val on = state?.takeIf { it.problem.isEmpty() }
    Row(R.string.home_on, on != null) { if (it) HomeService.start(context) else HomeService.stop(context) }
    state?.problem?.takeIf { it.isNotEmpty() }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (on != null && on.code.isNotEmpty()) {
        SelectionContainer { Text(on.addresses.joinToString("\n").ifEmpty { stringResource(R.string.home_no_net) }, style = MaterialTheme.typography.titleMedium) }
        Text(stringResource(R.string.home_code, on.code.chunked(5).joinToString(" ")), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        Hint(stringResource(R.string.home_warning))
        SelectionContainer { Hint(on.key) }
    }
    Switched(app, R.string.home_act, Settings.HOME_ACT)
    Hint(stringResource(R.string.home_act_text))
}
