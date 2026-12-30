package dev.k80.noir.dialer.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.call.Reminders
import dev.k80.noir.dialer.data.Note
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.BlockEntry
import dev.k80.noir.dialer.rules.Numbers
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Everything about one number: quick action tiles (call, message, copy, block, remind), label, notes, and reminders. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NumberSheet(app: PhoneApp, number: String, change: Int, call: (String) -> Unit, onPickSim: ((String) -> Unit)? = null, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun work(act: () -> Unit) { scope.launch(Dispatchers.IO) { act() } }
    val multiSim = remember { Dialer(context).accounts().size > 1 }
    val contact by loaded<String?>(null, number) { app.people.name(number) }
    val tag by loaded("", number, change) { app.data.tag(number).orEmpty() }
    val blocks by loaded(emptyList(), number, change) { app.data.blocks().filter { Numbers.relaxed(it.second.number, number) } }
    val notes by loaded(emptyList(), number, change) { app.data.notes(number) }
    val reminders by loaded(emptyList(), number, change) { app.data.reminders().filter { Numbers.relaxed(it.number, number) } }
    val copiedText = stringResource(R.string.copied_number)
    var label by rememberSaveable(number, tag) { mutableStateOf(tag) }
    var text by rememberSaveable(number) { mutableStateOf("") }
    // One anchor only: this sheet's content is taller than the screen and its rows land
    // asynchronously, so a second (partially-expanded) anchor would spring against the
    // swipe. Expanded + inner scroll is the stable shape for a tall sheet.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(close, sheetState = sheetState) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp), Arrangement.spacedBy(12.dp)) {
            Text(contact ?: tag.ifEmpty { number }, style = MaterialTheme.typography.titleLarge)
            if (contact != null || tag.isNotEmpty()) Text(number, color = MaterialTheme.colorScheme.onSurfaceVariant)

            // Action tiles row
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile(
                    icon = R.drawable.ic_call,
                    label = stringResource(R.string.call),
                    emphasized = true,
                    modifier = Modifier.weight(1f),
                ) { call(number); close() }
                ActionTile(
                    icon = R.drawable.ic_messages,
                    label = stringResource(R.string.message_action),
                    modifier = Modifier.weight(1f),
                ) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)))
                    }
                    close()
                }
                ActionTile(
                    icon = R.drawable.ic_keys,
                    label = stringResource(R.string.copy),
                    modifier = Modifier.weight(1f),
                ) {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Number", number))
                    Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                }
                ActionTile(
                    icon = R.drawable.ic_recent,
                    label = stringResource(R.string.remind_me),
                    modifier = Modifier.weight(1f),
                ) {
                    val today = LocalDate.now()
                    DatePickerDialog(context, { _, year, month, day ->
                        TimePickerDialog(context, { _, hour, minute ->
                            val at = LocalDateTime.of(year, month + 1, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                            val words = text
                            text = ""
                            work { Reminders(context).add(number, words, at) }
                        }, 9, 0, DateFormat.is24HourFormat(context)).show()
                    }, today.year, today.monthValue - 1, today.dayOfMonth).show()
                }
            }

            // Secondary tiles/actions row
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (multiSim && onPickSim != null) {
                    OutlinedButton({ onPickSim(number); close() }) { Text(stringResource(R.string.call_with_sim)) }
                }
                if (multiSim) {
                    val simAccounts = remember { Dialer(context).accounts() }
                    var pinMenu by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { pinMenu = true }) { Text(stringResource(R.string.always_use_sim)) }
                        DropdownMenu(pinMenu, { pinMenu = false }) {
                            for (sim in simAccounts) {
                                DropdownMenuItem(
                                    text = { Text(sim.name.ifEmpty { sim.handle.id }) },
                                    onClick = {
                                        pinMenu = false
                                        work { app.data.plan(dev.k80.noir.dialer.rules.DialPlan(Numbers.clean(number), dev.k80.noir.dialer.rules.Match.EXACT, sim.key)) }
                                    },
                                )
                            }
                        }
                    }
                }
                OutlinedButton({ work { if (blocks.isEmpty()) app.data.block(BlockEntry(number)) else blocks.forEach { app.data.unblock(it.first) } } }) {
                    Text(stringResource(if (blocks.isEmpty()) R.string.block else R.string.unblock))
                }
            }

            if (contact == null) {
                OutlinedTextField(label, { label = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.label)) }, supportingText = { Text(stringResource(R.string.label_text)) }, singleLine = true)
                if (label != tag) TextButton({ val name = label; work { app.data.tag(number, name) } }) { Text(stringResource(R.string.save)) }
            }
            PicturePart(app, number)
            if (app.settings.on(Settings.AGENT_ON)) TrustPart(app, number, change)
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.note_or_reminder)) })
            if (text.isNotBlank()) TextButton({ val words = text.trim(); text = ""; work { app.data.save(Note(0, number, words, System.currentTimeMillis())) } }) { Text(stringResource(R.string.save_note)) }
            for (item in reminders) Entry("⏰ " + DateUtils.formatDateTime(context, item.at, WHEN), item.text) { work { Reminders(context).remove(item.id) } }
            for (note in notes) Entry(DateUtils.formatDateTime(context, note.at, WHEN), note.text) { work { app.data.removeNote(note.id) } }
        }
    }
}

@Composable
private fun ActionTile(icon: Int, label: String, modifier: Modifier = Modifier, emphasized: Boolean = false, onClick: () -> Unit) {
    val bg = if (emphasized) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (emphasized) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private const val WHEN = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL

@Composable
fun Entry(title: String, text: String, remove: () -> Unit) = Row(Modifier.fillMaxWidth()) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (text.isNotEmpty()) Text(text)
    }
    TextButton(remove) { Text(stringResource(R.string.delete)) }
}
