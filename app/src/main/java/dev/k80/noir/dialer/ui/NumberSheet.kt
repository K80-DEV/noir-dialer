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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.call.Reminders
import dev.k80.noir.dialer.data.CallLogs
import dev.k80.noir.dialer.data.LoggedCall
import dev.k80.noir.dialer.data.Note
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.AreaCodes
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
            val named = contact ?: tag.ifEmpty { null }
            val photo by loaded<String?>(null, number) { app.people.photo(number) }
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Avatar(named.orEmpty(), photo, 80.dp)
                Text(named ?: pretty(number), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                val area = remember(number) { AreaCodes.lookup(number) }
                val below = listOfNotNull(pretty(number).takeIf { named != null }, area).joinToString(" · ")
                if (below.isNotEmpty()) Text(below, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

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
                    icon = R.drawable.ic_copy,
                    label = stringResource(R.string.copy),
                    modifier = Modifier.weight(1f),
                ) {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Number", number))
                    Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                }
                ActionTile(
                    icon = R.drawable.ic_alarm,
                    label = stringResource(R.string.remind),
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

            HistoryPart(app, number, change)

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
            }

            Title(R.string.notes_title)
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.note_or_reminder)) })
            if (text.isNotBlank()) Button({ val words = text.trim(); text = ""; work { app.data.save(Note(0, number, words, System.currentTimeMillis())) } }) { Text(stringResource(R.string.save_note)) }
            for (item in reminders) Entry("⏰ " + DateUtils.formatDateTime(context, item.at, WHEN), item.text) { work { Reminders(context).remove(item.id) } }
            for (note in notes) Entry(DateUtils.formatDateTime(context, note.at, WHEN), note.text) { work { app.data.removeNote(note.id) } }

            Title(R.string.person_settings)
            if (contact == null) {
                OutlinedTextField(label, { label = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.label)) }, supportingText = { Text(stringResource(R.string.label_text)) }, singleLine = true,
                    trailingIcon = if (label == tag) null else ({ TextButton({ val name = label; work { app.data.tag(number, name) } }) { Text(stringResource(R.string.save)) } }))
            }
            PicturePart(app, number)
            AlwaysPart(app, number)
            if (app.settings.on(Settings.AGENT_ON)) TrustPart(app, number, change)
            OutlinedButton({ work { if (blocks.isEmpty()) app.data.block(BlockEntry(number)) else blocks.forEach { app.data.unblock(it.first) } } }, Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Icon(painterResource(R.drawable.ic_blocked), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                Text(stringResource(if (blocks.isEmpty()) R.string.block else R.string.unblock), Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ActionTile(icon: Int, label: String, modifier: Modifier = Modifier, emphasized: Boolean = false, onClick: () -> Unit) {
    val bg = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background
    val fg = if (emphasized) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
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

/** All calls with this number. A few of them at first, so that the rest of the page stays in reach. */
@Composable
private fun HistoryPart(app: PhoneApp, number: String, change: Int) {
    val context = LocalContext.current
    val calls by loaded<List<LoggedCall>?>(null, number, change) { CallLogs(context).with(number, app.data) }
    val sims = remember { Dialer(context).simLabels(onlyWhenMultiple = true) }
    var most by rememberSaveable(number) { mutableIntStateOf(FEW) }
    val rows = calls ?: return
    Title(R.string.call_history)
    if (rows.isEmpty()) Text(stringResource(R.string.no_calls), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            for (item in rows.take(most)) key(item.id) {
                val said by loaded("", item.talkId, change) { words(app, item) }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.padding(top = 3.dp)) { KindIcon(item) }
                    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                        Text(kindOf(item), color = if (isMissed(item)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        Text(
                            listOfNotNull(DateUtils.formatDateTime(context, item.at, WHEN), duration(item.seconds).takeIf { item.seconds > 0 }, sims[item.account]).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (said.isNotEmpty()) Text(said, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
    if (rows.size > most) TextButton({ most += MORE }) { Text(stringResource(R.string.call_history_more, rows.size - most)) }
}

private const val FEW = 5
private const val MORE = 50

/** For people who have to get through, also at night. */
@Composable
private fun AlwaysPart(app: PhoneApp, number: String) {
    fun saved() = app.settings.list(Settings.RING_ALWAYS)
    var on by remember(number) { mutableStateOf(saved().any { Numbers.relaxed(it, number) }) }
    Row(Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.ring_always))
            Text(stringResource(R.string.ring_always_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, {
            on = it
            val others = saved().filterNot { other -> Numbers.relaxed(other, number) }
            app.settings.set(Settings.RING_ALWAYS, if (it) others + Numbers.clean(number) else others)
        })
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
