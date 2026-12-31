package dev.k80.noir.dialer.ui

import android.content.Intent
import android.media.MediaPlayer
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Recording
import dev.k80.noir.dialer.record.Recordings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RecordingsPage(app: PhoneApp, change: Int) {
    PrivacyGate(app, stringResource(R.string.recordings)) { RecordingsPageBody(app, change) }
}

@Composable
private fun RecordingsPageBody(app: PhoneApp, change: Int) {
    val context = LocalContext.current
    val actions = remember { Recordings(context) }
    val scope = rememberCoroutineScope()
    var search by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableLongStateOf(0L) }
    var message by remember { mutableStateOf("") }
    val rows by loaded(emptyList(), change) { app.data.recordings() }
    val found = remember(rows, search) {
        val words = search.trim()
        rows.filter { row -> words.isEmpty() || listOf(row.name, row.number, row.note, row.transcript).any { it.contains(words, true) } }
    }
    val none = stringResource(R.string.import_none)
    val some = stringResource(R.string.import_some)
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scope.launch {
            val count = withContext(Dispatchers.IO) { runCatching { actions.import(tree) { message = some.format(it) } }.getOrDefault(0) }
            message = if (count == 0) none else some.format(count)
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            if (rows.isNotEmpty()) SearchBox(search, R.string.search_recordings) { search = it }
            else Nothing(R.drawable.ic_record, R.string.no_recordings)
            TextButton({ folder.launch(null) }, Modifier.padding(horizontal = 12.dp)) { Text(stringResource(R.string.import_recordings)) }
            if (message.isNotEmpty()) Text(message, Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(found, { it.id }) { row ->
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface)) {
                Column(Modifier.clickable { open = if (open == row.id) 0 else row.id }.padding(16.dp).fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(row.name, size = 40.dp)
                        Column(Modifier.weight(1f)) {
                            Text(row.name.ifEmpty { pretty(row.number).ifEmpty { stringResource(R.string.hidden_number) } }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(row.app.takeIf { it.isNotEmpty() }, stringResource(if (row.incoming) R.string.incoming else R.string.outgoing), DateUtils.formatDateTime(context, row.started, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL), duration(row.millis / 1000)).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (row.starred) Icon(painterResource(R.drawable.ic_star), stringResource(R.string.star), tint = MaterialTheme.colorScheme.primary)
                    }
                    if (open == row.id) Details(app, actions, row)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Details(app: PhoneApp, actions: Recordings, row: Recording) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by rememberSaveable(row.id) { mutableStateOf(row.note) }
    var sure by remember(row.id) { mutableStateOf(false) }
    var writing by remember(row.id) { mutableStateOf(false) }
    var problem by remember(row.id) { mutableStateOf("") }
    fun save(changed: Recording) { scope.launch(Dispatchers.IO) { app.data.save(changed) } }
    Player(actions.file(row).path)
    OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.note)) })
    if (row.transcript.isNotEmpty()) Text(row.transcript, Modifier.padding(vertical = 8.dp))
    FlowRow {
        if (note != row.note) TextButton({ save(row.copy(note = note)) }) { Text(stringResource(R.string.save)) }
        TextButton({ save(row.copy(note = note, starred = !row.starred)) }) { Text(stringResource(if (row.starred) R.string.unstar else R.string.star)) }
        TextButton({ runCatching { context.startActivity(actions.share(row).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text(stringResource(R.string.share)) }
        TextButton({ writing = true; problem = ""; scope.launch { problem = app.transcriber.write(row).orEmpty(); writing = false } }, enabled = !writing) { Text(stringResource(if (writing) R.string.writing else R.string.transcribe)) }
        SendTo(app, row)
        TextButton({ sure = true }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
    }
    if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
    if (sure) AlertDialog({ sure = false }, { TextButton({ sure = false; scope.launch(Dispatchers.IO) { actions.delete(row) } }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton({ sure = false }) { Text(stringResource(R.string.cancel)) } }, text = { Text(stringResource(R.string.delete_recording)) })
}

@Composable
internal fun Player(path: String) {
    var playing by remember(path) { mutableStateOf(false) }
    var at by remember(path) { mutableFloatStateOf(0f) }
    var fast by remember(path) { mutableStateOf(false) }
    val context = LocalContext.current
    val readablePath = remember(path) { runCatching { dev.k80.noir.dialer.data.AudioVault.openForUse(context, java.io.File(path), dev.k80.noir.dialer.PhoneApp.of(context).vault).path }.getOrDefault(path) }
    val player = remember(readablePath) { MediaPlayer().takeIf { made -> runCatching { made.setDataSource(readablePath); made.prepare() }.onFailure { made.release() }.isSuccess } }
    DisposableEffect(path) {
        player?.setOnCompletionListener { playing = false; at = 0f }
        onDispose { player?.release() }
    }
    if (player == null) return Text(stringResource(R.string.cannot_play), color = MaterialTheme.colorScheme.error)
    LaunchedEffect(playing) { while (playing) { at = player.currentPosition.toFloat(); delay(200) } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ if (playing) player.pause() else { player.start(); player.playbackParams = player.playbackParams.setSpeed(if (fast) 1.5f else 1f) }; playing = !playing }) { Text(stringResource(if (playing) R.string.pause else R.string.play)) }
        Slider(at, { at = it; player.seekTo(it.toInt()) }, Modifier.weight(1f), valueRange = 0f..player.duration.coerceAtLeast(1).toFloat())
        TextButton({ fast = !fast; if (playing) player.playbackParams = player.playbackParams.setSpeed(if (fast) 1.5f else 1f) }) { Text(if (fast) "1.5×" else "1×") }
    }
}
