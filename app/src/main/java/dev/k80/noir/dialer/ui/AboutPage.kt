package dev.k80.noir.dialer.ui

import android.content.Intent
import android.content.ClipData
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.core.content.FileProvider
import dev.k80.noir.dialer.update.DialerUpdates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.net.Uri
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.k80.noir.dialer.BuildConfig
import dev.k80.noir.dialer.R

/** Parts of other people, with their licences. The names stay as they are in every language. */
internal val CREDITS = listOf(
    Triple("Linphone SDK 5.5.53, Belledonne Communications", "GPL-3.0", "https://www.linphone.org"),
    Triple("JSch, JCraft and Matthias Wiedemann", "BSD-3-Clause", "https://github.com/mwiede/jsch"),
    Triple("OkHttp and Okio, Square", "Apache-2.0", "https://square.github.io/okhttp/"),
    Triple("AndroidX and Jetpack Compose, The Android Open Source Project", "Apache-2.0", "https://developer.android.com/jetpack/androidx"),
    Triple("Kotlin and coroutines, JetBrains", "Apache-2.0", "https://kotlinlang.org"),
    Triple("JetBrains Mono", "OFL-1.1", "https://www.jetbrains.com/lp/mono/"),
)

@Composable
internal fun AboutPart() {
    val context = LocalContext.current
    fun open(link: String) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) } }
    Text("NOIR Dialer " + BuildConfig.VERSION_NAME, style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.experimental) + ". " + stringResource(R.string.experimental_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.about_license), color = MaterialTheme.colorScheme.onSurfaceVariant)
    UpdateOptions()
    Title(R.string.about_parts)
    for ((name, license, link) in CREDITS) TextButton({ open(link) }) { Text("$name · $license") }
    Title(R.string.about_licenses)
    var shown by rememberSaveable { mutableStateOf("") }
    for (name in context.assets.list("licenses").orEmpty()) {
        TextButton({ shown = if (shown == name) "" else name }) { Text(name.removeSuffix(".txt")) }
        if (shown == name) SelectionContainer { Text(remember { context.assets.open("licenses/$name").bufferedReader().use { it.readText() } }, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun UpdateOptions() {
    val context = LocalContext.current
    val failedText = stringResource(R.string.dialer_update_failed)
    val checkingText = stringResource(R.string.dialer_update_checking)
    val currentText = stringResource(R.string.dialer_update_current)
    val availableFormat = stringResource(R.string.dialer_update_available)
    val allowInstallText = stringResource(R.string.dialer_update_allow_install)
    val downloadingText = stringResource(R.string.dialer_update_downloading)
    val installerText = stringResource(R.string.dialer_update_installer)
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(DialerUpdates.enabled(context)) }
    var includePre by remember { mutableStateOf(DialerUpdates.includePrereleases(context)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var release by remember { mutableStateOf<DialerUpdates.Release?>(null) }
    Title(R.string.dialer_updates)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.dialer_update_automatic), androidx.compose.ui.Modifier.weight(1f))
        Switch(enabled, { desired ->
            runCatching { DialerUpdates.setEnabled(context, desired) }.onSuccess { enabled = desired }
                .onFailure { status = it.message ?: failedText }
        })
    }
    Text(stringResource(R.string.dialer_update_explainer), style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.dialer_update_prereleases), androidx.compose.ui.Modifier.weight(1f))
        Switch(includePre, { desired ->
            includePre = desired
            DialerUpdates.setIncludePrereleases(context, desired)
        })
    }
    TextButton(enabled = !busy, onClick = {
        busy = true
        release = null
        status = checkingText
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { DialerUpdates.check(includePre) }
                release = found
                status = if (found == null) currentText
                    else availableFormat.format(found.tag)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = error.message ?: failedText
            } finally {
                busy = false
            }
        }
    }) { Text(stringResource(R.string.dialer_update_check)) }
    release?.let { found ->
        if (found.notes.isNotBlank()) {
            Text(found.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (found.helperAsset != null) {
            Text(
                stringResource(R.string.dialer_update_helper_also, found.helperAsset),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
            TextButton(enabled = !busy, onClick = {
                busy = true
                status = downloadingText
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) { DialerUpdates.downloadHelper(context, found.tag, found.helperAsset) }
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                        val install = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        install.clipData = ClipData.newRawUri(file.name, uri)
                        context.startActivity(install)
                        status = installerText
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        status = error.message ?: failedText
                    } finally {
                        busy = false
                    }
                }
            }) { Text(stringResource(R.string.dialer_update_helper_install)) }
        }
        TextButton(enabled = !busy, onClick = {
            DialerUpdates.skipTag(context, found.tag)
            release = null
            status = currentText
        }) { Text(stringResource(R.string.dialer_update_skip, found.tag)) }
        TextButton(enabled = !busy, onClick = {
            if (!context.packageManager.canRequestPackageInstalls()) {
                status = allowInstallText
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", context.packageName, null)))
                }.onFailure { status = failedText }
                return@TextButton
            }
            busy = true
            status = downloadingText
            scope.launch {
                try {
                    val file = withContext(Dispatchers.IO) { DialerUpdates.download(context, found) }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    val install = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    install.clipData = ClipData.newRawUri(file.name, uri)
                    context.startActivity(install)
                    status = installerText
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    status = error.message ?: failedText
                } finally {
                    busy = false
                }
            }
        }) { Text(stringResource(R.string.dialer_update_install)) }
    }
    val dlProgress by DialerUpdates.progress.collectAsState()
    if (dlProgress.running) {
        val pct = dlProgress.fraction
        if (pct != null) LinearProgressIndicator(progress = { pct }, modifier = androidx.compose.ui.Modifier.fillMaxWidth())
        else LinearProgressIndicator(modifier = androidx.compose.ui.Modifier.fillMaxWidth())
        Text("${dlProgress.received / 1024} / ${dlProgress.total / 1024} KB", style = MaterialTheme.typography.bodySmall)
    }
    if (status.isNotEmpty()) Text(status)
    var crashText by remember { mutableStateOf(dev.k80.noir.dialer.data.CrashLog.read(context)) }
    if (crashText.isNotEmpty()) {
        var showCrash by remember { mutableStateOf(false) }
        Row {
            TextButton(onClick = { showCrash = !showCrash }) {
                Text(stringResource(if (showCrash) R.string.crash_hide else R.string.crash_show))
            }
            TextButton(onClick = {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("NOIR crash", crashText))
            }) { Text(stringResource(R.string.copy)) }
            TextButton(onClick = {
                dev.k80.noir.dialer.data.CrashLog.clear(context)
                crashText = ""
                showCrash = false
            }) { Text(stringResource(R.string.crash_clear)) }
        }
        if (showCrash) SelectionContainer {
            Text(crashText, style = MaterialTheme.typography.bodySmall)
        }
    }
}
