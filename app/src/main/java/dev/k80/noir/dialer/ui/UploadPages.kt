package dev.k80.noir.dialer.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.data.Upload
import dev.k80.noir.dialer.send.CloudLogin
import dev.k80.noir.dialer.send.CloudSender
import dev.k80.noir.dialer.send.Field
import dev.k80.noir.dialer.send.Kind
import dev.k80.noir.dialer.send.Target
import dev.k80.noir.dialer.send.Web
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun UploadPart(app: PhoneApp, change: Int) {
    Switched(app, R.string.upload_agent, Settings.UPLOAD_AGENT)
    var edit by remember { mutableStateOf<Target?>(null) }
    edit?.let { return TargetPart(app, it) { edit = null } }
    val scope = rememberCoroutineScope()
    val targets by loaded(emptyList<Target>(), change) { app.data.targets(app.vault) }
    val uploads by loaded(emptyList<Upload>(), change) { app.data.uploads() }
    Small(R.string.upload_text)
    for (target in targets) Card({ edit = target }, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(target.name, style = MaterialTheme.typography.titleMedium)
            val own = uploads.filter { it.target == target.id }
            Text(stringResource(if (target.auto) R.string.upload_auto else R.string.upload_by_hand) + " · " + stringResource(R.string.upload_counts, own.count { it.state == Upload.SENT }, own.count { it.state == Upload.WAITING }, own.count { it.state == Upload.FAILED }),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            own.lastOrNull { it.problem.isNotEmpty() }?.let { Text(it.problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (uploads.any { it.state == Upload.FAILED }) OutlinedButton({ scope.launch(Dispatchers.IO) { app.uploads.again() } }) { Text(stringResource(R.string.upload_again)) }
    Switched(app, R.string.upload_any_net, Settings.UPLOAD_ANY_NET)
    Text(stringResource(R.string.upload_add))
    Choice(Kind.entries, null, { it?.let { kind -> kindName(kind) }.orEmpty() }) { if (it != null) edit = Target(0, it, "", emptyMap(), true) }
}

@Composable
private fun Small(text: Int, vararg args: Any) = Text(stringResource(text, *args), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun kindName(kind: Kind) = when (kind) {
    Kind.FOLDER -> stringResource(R.string.kind_folder)
    Kind.EMAIL -> stringResource(R.string.kind_email)
    Kind.WEBDAV -> "WebDAV / Nextcloud"
    Kind.WEBHOOK -> "Webhook"
    Kind.DROPBOX -> "Dropbox"
    Kind.DRIVE -> "Google Drive"
    Kind.ONEDRIVE -> "OneDrive"
    Kind.BOX -> "Box"
    else -> kind.name
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TargetPart(app: PhoneApp, start: Target, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val usual = kindName(start.kind)
    // Kept only in memory: passwords must not end up in what Android saves of a screen.
    var target by remember { mutableStateOf(if (start.id == 0L) start.copy(name = usual) else start) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var good by remember { mutableStateOf(false) }
    val well = stringResource(R.string.upload_works)
    val back = stringResource(R.string.login_done)
    fun put(key: String, value: String) { target = target.copy(values = target.values + (key to value)); result = "" }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { place ->
        if (place != null) runCatching {
            context.contentResolver.takePersistableUriPermission(place, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            put(Target.TREE, place.toString())
        }.onFailure { result = it.message.orEmpty() }
    }
    OutlinedTextField(target.name, { target = target.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.name)) }, singleLine = true)
    if (target.kind == Kind.FOLDER) OutlinedButton({ folder.launch(null) }) { Text(stringResource(if (target.values[Target.TREE] == null) R.string.folder_choose else R.string.folder_other)) }
    for (field in target.kind.fields) OutlinedTextField(target[field], { put(field.name, it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(when (field) {
        Field.ADDRESS -> R.string.field_address
        Field.USER -> if (target.kind == Kind.EMAIL) R.string.field_mail else R.string.field_user
        Field.PASSWORD -> R.string.field_password
        Field.FOLDER -> R.string.field_folder
        Field.TO -> R.string.field_to
        Field.APP_ID -> R.string.field_app_id
        Field.APP_SECRET -> R.string.field_app_secret
        Field.TOKEN -> R.string.field_token
    })) }, placeholder = { if (field == Field.ADDRESS) Text(when (target.kind) {
        Kind.WEBDAV -> "https://cloud.example.org/remote.php/dav/files/me/Calls"
        Kind.WEBHOOK -> "https://example.org/calls"
        Kind.EMAIL -> "smtp.example.org"
        else -> "nas.example.org"
    }) }, visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (field.secret) KeyboardType.Password else if (field == Field.ADDRESS) KeyboardType.Uri else KeyboardType.Text))
    if (target.kind == Kind.FTP) Small(R.string.ftp_text)
    if (target.kind == Kind.WEBHOOK) Small(R.string.webhook_text)
    if (target.kind == Kind.EMAIL) Small(R.string.mail_text)
    target.values[Target.HOST_KEY]?.let { Small(R.string.host_key, it); TextButton({ target = target.copy(values = target.values - Target.HOST_KEY) }) { Text(stringResource(R.string.host_key_forget)) } }
    if (target.kind.cloud) {
        Small(R.string.cloud_text)
        SelectionContainer { Text(CloudLogin.BACK) }
        Button({
            busy = true; result = ""
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) { CloudLogin(target) }.use { login ->
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(login.address)))
                        withContext(Dispatchers.IO) { login.finish(CloudSender(Web()), back) }
                    }
                }.onSuccess { target = target.copy(values = target.values + it); good = true; result = back }.onFailure { good = false; result = it.message ?: it.javaClass.simpleName }
                busy = false
            }
        }, enabled = !busy && target[Field.APP_ID].isNotBlank()) { Text(stringResource(R.string.sign_in)) }
    }
    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(stringResource(R.string.upload_every), Modifier.weight(1f))
        androidx.compose.material3.Switch(target.auto, { target = target.copy(auto = it) })
    }
    if (result.isNotEmpty()) Text(result, color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
    val ready = target.name.isNotBlank() && target.kind.fields.all { it.optional || target[it].isNotBlank() } && (target.kind != Kind.FOLDER || target.values[Target.TREE] != null) && (!target.kind.cloud || target.values[Target.REFRESH] != null)
    FlowRow {
        Button({
            busy = true
            scope.launch {
                // Saved first: a place may answer with something to remember, such as its key.
                val problem = withContext(Dispatchers.IO) {
                    val id = app.data.save(target, app.vault)
                    val wrong = app.uploads.test(target.copy(id = id))
                    app.data.targets(app.vault).firstOrNull { it.id == id }?.let { target = it }
                    wrong
                }
                good = problem == null
                result = problem ?: well
                busy = false
            }
        }, enabled = ready && !busy) { Text(stringResource(R.string.save_and_test)) }
        TextButton(close) { Text(stringResource(R.string.close)) }
        if (target.id != 0L) TextButton({ scope.launch { withContext(Dispatchers.IO) { app.data.removeTarget(target.id) }; close() } }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
    }
}

/** Sends one recording by hand. */
@Composable
internal fun SendTo(app: PhoneApp, recording: dev.k80.noir.dialer.data.Recording) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val targets by loaded(emptyList<Target>()) { app.data.targets(app.vault) }
    if (targets.isEmpty()) return
    androidx.compose.foundation.layout.Box {
        TextButton({ open = true }) { Text(stringResource(R.string.send_to)) }
        androidx.compose.material3.DropdownMenu(open, { open = false }) {
            for (target in targets) androidx.compose.material3.DropdownMenuItem({ Text(target.name) }, { open = false; scope.launch(Dispatchers.IO) { app.uploads.send(recording, target) } })
        }
    }
}
