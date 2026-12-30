package dev.k80.noir.dialer.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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

/** Everything about one number: call, label, block, notes and reminders. */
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
    var label by rememberSaveable(number, tag) { mutableStateOf(tag) }
    var text by rememberSaveable(number) { mutableStateOf("") }
    ModalBottomSheet(close) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp), Arrangement.spacedBy(10.dp)) {
            Text(contact ?: tag.ifEmpty { number }, style = MaterialTheme.typography.titleLarge)
            if (contact != null || tag.isNotEmpty()) Text(number, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ call(number); close() }) { Text(stringResource(R.string.call)) }
                if (multiSim && onPickSim != null) {
                    OutlinedButton({ onPickSim(number); close() }) { Text(stringResource(R.string.call_with_sim)) }
                }
                if (multiSim) {
                    val simAccounts = remember { dev.k80.noir.dialer.call.Dialer(context).accounts() }
                    var pinMenu by remember { mutableStateOf(false) }
                    androidx.compose.foundation.layout.Box {
                        OutlinedButton(onClick = { pinMenu = true }) { Text(stringResource(R.string.always_use_sim)) }
                        DropdownMenu(pinMenu, { pinMenu = false }) {
                            for (sim in simAccounts) {
                                DropdownMenuItem(
                                    text = { Text(sim.name.ifEmpty { sim.handle.id }) },
                                    onClick = {
                                        pinMenu = false
                                        work { app.data.plan(dev.k80.noir.dialer.rules.DialPlan(dev.k80.noir.dialer.rules.Numbers.clean(number), dev.k80.noir.dialer.rules.Match.EXACT, sim.key)) }
                                    },
                                )
                            }
                        }
                    }
                }
                OutlinedButton({ work { if (blocks.isEmpty()) app.data.block(BlockEntry(number)) else blocks.forEach { app.data.unblock(it.first) } } }) { Text(stringResource(if (blocks.isEmpty()) R.string.block else R.string.unblock)) }
                OutlinedButton({
                    val today = LocalDate.now()
                    DatePickerDialog(context, { _, year, month, day ->
                        TimePickerDialog(context, { _, hour, minute ->
                            val at = LocalDateTime.of(year, month + 1, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                            val words = text
                            text = ""
                            work { Reminders(context).add(number, words, at) }
                        }, 9, 0, DateFormat.is24HourFormat(context)).show()
                    }, today.year, today.monthValue - 1, today.dayOfMonth).show()
                }) { Text(stringResource(R.string.remind_me)) }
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

private const val WHEN = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL

@Composable
fun Entry(title: String, text: String, remove: () -> Unit) = Row(Modifier.fillMaxWidth()) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (text.isNotEmpty()) Text(text)
    }
    TextButton(remove) { Text(stringResource(R.string.delete)) }
}
