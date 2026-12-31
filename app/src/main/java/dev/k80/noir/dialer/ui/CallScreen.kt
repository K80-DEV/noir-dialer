package dev.k80.noir.dialer.ui

import android.telecom.Call
import android.telecom.CallAudioState
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.agent.CallAgent
import dev.k80.noir.dialer.call.CallRoutes
import dev.k80.noir.dialer.call.Calls
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.call.LiveCall
import dev.k80.noir.dialer.call.OutputType
import dev.k80.noir.dialer.data.Note
import dev.k80.noir.dialer.data.PhoneData
import dev.k80.noir.dialer.data.Pictures
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.record.CallRecorder
import dev.k80.noir.dialer.sip.SipConnections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun CallScreen(
    calls: List<LiveCall>,
    audio: CallAudioState?,
    recording: CallRecorder.State,
    agent: CallAgent,
    agentOn: Boolean,
    pictures: Pictures? = null,
    onAdd: () -> Unit = {},
    outputs: CallRoutes = CallRoutes.legacy(audio),
    data: PhoneData? = null,
    onRecord: (LiveCall) -> Unit,
) {
    val talk by agent.state.collectAsState()
    val call = Calls.front(calls)
    val rest by Calls.rest.collectAsState()
    val picture = remember(call?.number, call?.ringing) { if (call?.ringing == true) pictures?.find(call.number) else null }
    // On a picture only white text can be read.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = if (picture == null) MaterialTheme.colorScheme.onBackground else Color.White) {
        picture?.let { RingBackground(it) }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (call == null) {
                Spacer(Modifier.weight(1f))
                Text(stringResource(R.string.ended), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.weight(1f))
                return@Column
            }
            for (other in calls.filter { it.id != call.id && !it.over }) Waiting(other)
            if (talk.queuedCount > 0) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(bottom = 8.dp),
                ) {
                    Text(
                        stringResource(R.string.agent_queued_calls, talk.queuedCount),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            var keys by rememberSaveable { mutableStateOf(false) }
            // Kept here, so that closing the keypad does not lose it.
            var pressed by rememberSaveable(call.id) { mutableStateOf("") }
            var notesOpen by remember(call.id) { mutableStateOf(false) }
            // Stays in place while a long talk below it scrolls.
            val agentActive = talk.call == call.id && talk.phase != CallAgent.Phase.IDLE
            // A picture of its own, or a talk that needs the room, takes its place.
            if (picture == null && !agentActive && !keys) {
                val where = LocalContext.current
                val photo by loaded<String?>(null, call.number) { PhoneApp.of(where).people.photo(call.number) }
                Box(Modifier.padding(top = 24.dp)) { Avatar(call.name.takeIf { it != call.number }.orEmpty(), photo, 96.dp) }
            }
            Text(pretty(call.name).ifEmpty { stringResource(R.string.hidden_number) }, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // The buttons keep to the bottom, where the thumb is, as long as there is room.
            BoxWithConstraints(Modifier.weight(1f)) { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (call.number != call.name) Text(pretty(call.number), color = MaterialTheme.colorScheme.onSurfaceVariant)
                val areaHint = remember(call.number) { dev.k80.noir.dialer.rules.AreaCodes.lookup(call.number) }
                if (areaHint != null && call.name == call.number) {
                    Text(areaHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (call.incoming) when {
                    call.genuine == false -> Text("⚠ " + stringResource(R.string.number_faked), color = MaterialTheme.colorScheme.error)
                    call.spam -> Text("⚠ " + stringResource(R.string.maybe_spam), color = MaterialTheme.colorScheme.error)
                    call.genuine == true -> Text("✓ " + stringResource(R.string.number_genuine), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                Text(status(call), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                val callContext = LocalContext.current
                val disabledCalls by Calls.proximityDisabled.collectAsState()
                val proximityOff = call.id in disabledCalls
                val onEarpiece = call.state == Call.STATE_ACTIVE && outputs.current?.type == dev.k80.noir.dialer.call.OutputType.EARPIECE
                if (onEarpiece && !keys) {
                    AssistChip(
                        onClick = { Calls.setProximityDisabled(call.id, !proximityOff) },
                        label = { Text(stringResource(if (proximityOff) R.string.proximity_enable else R.string.proximity_disable)) },
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                val simLabel = remember(call.id, call.call.details?.accountHandle) {
                    Dialer(callContext).labelFor(call.call.details?.accountHandle, onlyWhenMultiple = false)
                }
                if (!simLabel.isNullOrBlank() && !keys) {
                    Text(
                        simLabel,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (data != null && call.number.isNotEmpty()) {
                    val ver by data.version.collectAsState()
                    val noteCount by loaded(0, call.number, ver) { data.notes(call.number).size }
                    if (noteCount > 0) {
                        AssistChip(
                            onClick = { notesOpen = true },
                            label = { Text(stringResource(R.string.call_notes_badge, noteCount)) },
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                if (recording.recording) Text("● " + stringResource(R.string.recording), color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(top = 8.dp))
                if (recording.problem.isNotEmpty()) Text(recording.problem, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                if (agentActive) AgentCard(talk, agent::takeOver, agent::notNow)
                else {
                    if (talk.call == call.id && talk.problem.isNotEmpty()) Text(talk.problem, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                    if (!keys && agentOn && call.sip == null && !call.emergency && !call.conference && (call.ringing || call.state == Call.STATE_ACTIVE)) FilledTonalButton({ agent.hand(call) }, Modifier.padding(top = 12.dp)) { Icon(painterResource(R.drawable.ic_agent), null, Modifier.padding(end = 8.dp)); Text(stringResource(R.string.to_agent)) }
                }
              }
              Column(Modifier.padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                rest?.takeIf { it.first == call.id }?.let { (_, digits) -> Button({ call.call.postDialContinue(true); Calls.rest.value = null }) { Text(stringResource(R.string.send_digits, digits)) } }
                if (call.state == Call.STATE_SELECT_PHONE_ACCOUNT) Sims(call)
                else if (!call.ringing) if (keys) ToneKeys(call, pressed) { pressed += it } else Actions(call, outputs, recording, onAdd, if (agentActive) null else onRecord, data, notesOpen) { notesOpen = true }
              }
            } }
            // The same three columns as the buttons above, so that hanging up is in the middle.
            if (call.ringing) Ringing(call, calls.any { it.id != call.id && it.state == Call.STATE_ACTIVE }) else Row(Modifier.padding(top = 20.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Action(R.string.keypad, R.drawable.ic_keys, keys) { keys = !keys }
                Round(stringResource(R.string.hang_up), DANGER, Modifier.width(96.dp)) { Calls.hangUp(call) }
                Spacer(Modifier.width(96.dp))
            }
            if (notesOpen && data != null && call.number.isNotEmpty()) {
                CallNotesDialog(call, data) { notesOpen = false }
            }
        }
    }
}

private val DANGER = Color(0xFFD32F45)
private val GO = Color(0xFF1E8E4E)

@Composable
private fun status(call: LiveCall): String {
    val music by Calls.music.collectAsState()
    if (music == call.id && call.state == Call.STATE_ACTIVE) return stringResource(if (Calls.musicPlays.collectAsState().value) R.string.on_hold_music else R.string.on_hold_open)
    if (call.state != Call.STATE_ACTIVE || call.since <= 0) return stringResource(when (call.state) {
        Call.STATE_RINGING -> R.string.incoming_call
        Call.STATE_HOLDING -> R.string.on_hold
        Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING -> R.string.ended
        Call.STATE_ACTIVE -> R.string.ongoing_call
        else -> R.string.calling
    })
    val seconds by produceState((System.currentTimeMillis() - call.since) / 1000, call.id) {
        while (true) { value = (System.currentTimeMillis() - call.since) / 1000; delay(500) }
    }
    return duration(seconds)
}

fun duration(seconds: Long): String {
    val all = seconds.coerceAtLeast(0)
    val rest = "%02d:%02d".format(all / 60 % 60, all % 60)
    return if (all >= 3600) "${all / 3600}:$rest" else rest
}

/** Android asks which SIM to use, if there is no fixed one. Spacious cards + confirm prevent accidental taps. */
@Composable
private fun Sims(call: LiveCall) {
    val context = LocalContext.current
    val accounts = remember { Dialer(context).accounts() }
    val defaultKey = remember { PhoneApp.of(context).settings.text(Settings.DEFAULT_SIM) }
    var selectedKey by remember(accounts, defaultKey) {
        mutableStateOf(accounts.firstOrNull { it.key == defaultKey }?.key ?: accounts.firstOrNull()?.key.orEmpty())
    }
    Text(stringResource(R.string.which_sim), Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.titleMedium)
    Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        accounts.forEachIndexed { index, sim ->
            val selected = sim.key == selectedKey
            val isDefault = defaultKey.isNotEmpty() && sim.key == defaultKey
            OutlinedCard(
                modifier = Modifier.fillMaxWidth().clickable { selectedKey = sim.key },
                border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface,
                ),
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("${index + 1}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        }
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(sim.name.ifEmpty { sim.handle.id }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (isDefault) Text(stringResource(R.string.sim_default_badge), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    RadioButton(selected = selected, onClick = { selectedKey = sim.key })
                }
            }
        }
        val chosen = accounts.firstOrNull { it.key == selectedKey }
        Button(
            onClick = { chosen?.let { call.call.phoneAccountSelected(it.handle, false) } },
            enabled = chosen != null,
            modifier = Modifier.fillMaxWidth().height(52.dp).padding(top = 4.dp),
        ) {
            Text(stringResource(R.string.call))
        }
    }
}

@Composable
private fun Waiting(call: LiveCall) = Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(call.name.ifEmpty { stringResource(R.string.hidden_number) }, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status(call), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (call.held) TextButton({ Calls.hold(call) }) { Text(stringResource(R.string.resume)) }
        TextButton({ Calls.hangUp(call) }) { Text(stringResource(R.string.hang_up)) }
    }
}

@Composable
private fun Ringing(call: LiveCall, busy: Boolean) {
    val context = LocalContext.current
    var texts by remember(call.id) { mutableStateOf(false) }
    val defaults = listOf(stringResource(R.string.reply_late), stringResource(R.string.reply_text), stringResource(R.string.reply_way))
    val replies = remember(defaults) {
        dev.k80.noir.dialer.PhoneApp.of(context).settings.text(dev.k80.noir.dialer.data.Settings.DECLINE_REPLIES)
            .lines().map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { defaults }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (texts) for (words in replies) {
            OutlinedButton({ Calls.decline(call, words) }, Modifier.fillMaxWidth()) { Text(words) }
        } else if (call.number.isNotEmpty()) TextButton({ texts = true }) { Text(stringResource(R.string.message)) }
        Row(Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(vertical = 16.dp), Arrangement.SpaceEvenly) {
            Round(stringResource(R.string.decline), DANGER) { Calls.hangUp(call) }
            // Android puts the call that is going on on hold by itself.
            if (busy) Round(stringResource(R.string.end_and_answer), GO, Modifier.width(96.dp)) { Calls.endAndAnswer(call) }
            Round(stringResource(if (busy) R.string.hold_and_answer else R.string.answer), GO, if (busy) Modifier.width(96.dp) else Modifier) { Calls.answer(call) }
        }
    }
}

@Composable
private fun Round(label: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    FilledIconButton(onClick, Modifier.size(72.dp), shape = CircleShape, colors = IconButtonDefaults.filledIconButtonColors(color, Color.White)) {
        // The handset lies down to hang up, as everywhere.
        Icon(painterResource(R.drawable.ic_call), label, Modifier.size(32.dp).rotate(if (color == DANGER) 135f else 0f))
    }
    Text(label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
}

@Suppress("DEPRECATION")
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(
    call: LiveCall,
    audio: CallRoutes,
    recording: CallRecorder.State,
    onAdd: () -> Unit,
    onRecord: ((LiveCall) -> Unit)?,
    data: PhoneData? = null,
    notesOpen: Boolean = false,
    onOpenNotes: () -> Unit = {},
) {
    var mergeMenu by remember(call.id) { mutableStateOf(false) }
    var manage by remember(call.id) { mutableStateOf(false) }
    FlowRow(Modifier.width(312.dp), Arrangement.spacedBy(12.dp), Arrangement.spacedBy(16.dp), maxItemsInEachRow = 3) {
        Action(R.string.mute, R.drawable.ic_mute, audio.muted) { Calls.mute(!audio.muted) }
        AudioOutput(audio)
        if (data != null && call.number.isNotEmpty()) Action(R.string.call_notes, R.drawable.ic_messages, notesOpen, onOpenNotes)
        if (call.state == Call.STATE_ACTIVE && !call.emergency) MicrophoneOptions(call)
        if (onRecord != null && !call.emergency && call.state == Call.STATE_ACTIVE) Action(R.string.record, R.drawable.ic_record, recording.recording) { onRecord(call) }
        val waiting = call.held || Calls.music.collectAsState().value == call.id
        if (call.canHold || waiting) Action(if (waiting) R.string.resume else R.string.hold, R.drawable.ic_hold, waiting) { Calls.hold(call) }
        if (call.sip != null && call.state == Call.STATE_ACTIVE) Transfer(call)
        if (call.canMerge) Box {
            Action(R.string.merge, R.drawable.ic_merge, false) {
                if (call.call.conferenceableCalls.size > 1) mergeMenu = true else Calls.merge(call)
            }
            DropdownMenu(mergeMenu, { mergeMenu = false }) {
                for (other in call.call.conferenceableCalls) DropdownMenuItem(
                    { Text(Calls.number(other.details).ifEmpty { stringResource(R.string.hidden_number) }) },
                    {
                        mergeMenu = false
                        if (other in call.call.conferenceableCalls) call.call.conference(other)
                    })
            }
        }
        val held = Calls.all.collectAsState().value.singleOrNull { it.id != call.id && it.held && it.canHold }
        if (call.canSwap || (call.state == Call.STATE_ACTIVE && held != null)) {
            Action(R.string.swap_calls, R.drawable.ic_hold, false) {
                if (call.canSwap) call.call.swapConference() else held?.let(Calls::hold)
            }
        }
        if (call.participants.isNotEmpty()) {
            Action(R.string.manage_conference, R.drawable.ic_merge, false) { manage = true }
        }
        if (!call.emergency && call.state == Call.STATE_ACTIVE) Action(R.string.add_call, R.drawable.ic_add_call, false, onAdd)
    }
    if (audio.changeFailed) Text(stringResource(R.string.route_failed), color = MaterialTheme.colorScheme.error)
    if (manage && call.participants.isNotEmpty()) AlertDialog(
        onDismissRequest = { manage = false },
        title = { Text(stringResource(R.string.manage_conference)) },
        confirmButton = { TextButton({ manage = false }) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                for (participant in call.participants) {
                    Text(participant.name.ifEmpty { stringResource(R.string.hidden_number) })
                    if (participant.canSeparate) TextButton({ participant.call.splitFromConference() }) { Text(stringResource(R.string.split_call)) }
                    if (participant.canDisconnect) TextButton({ participant.call.disconnect() }) { Text(stringResource(R.string.hang_up)) }
                }
            }
        },
    )
}

/** Quick notes during an active call, saved to the caller's number and visible later in NumberSheet. */
@Composable
private fun CallNotesDialog(call: LiveCall, data: PhoneData, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(call.id) { mutableStateOf("") }
    val version by data.version.collectAsState()
    val notes by loaded(emptyList(), call.number, version) { data.notes(call.number) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.call_notes_title, call.name.ifEmpty { call.number })) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.note_or_reminder)) },
                    minLines = 2,
                    maxLines = 5,
                )
                Button(
                    enabled = draft.isNotBlank(),
                    onClick = {
                        val words = draft.trim()
                        draft = ""
                        scope.launch(Dispatchers.IO) {
                            data.save(Note(0, call.number, words, System.currentTimeMillis()))
                        }
                    },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(stringResource(R.string.save_note))
                }
                if (notes.isEmpty()) {
                    Text(
                        stringResource(R.string.call_notes_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    for (note in notes) {
                        Entry(
                            DateUtils.formatDateTime(context, note.at, NOTE_WHEN),
                            note.text,
                        ) { scope.launch(Dispatchers.IO) { data.removeNote(note.id) } }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        },
    )
}

private const val NOTE_WHEN = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL

/** To a number, or to the other person on the line. */
@Composable
private fun Transfer(call: LiveCall) {
    var open by remember(call.id) { mutableStateOf(false) }
    var to by rememberSaveable(call.id) { mutableStateOf("") }
    val others by Calls.all.collectAsState()
    Action(R.string.transfer, R.drawable.ic_merge, false) { open = true }
    if (open) AlertDialog({ open = false }, { TextButton({ open = false; Calls.transfer(call, to.trim()) }, enabled = to.isNotBlank()) { Text(stringResource(R.string.transfer)) } }, title = { Text(stringResource(R.string.transfer)) },
        dismissButton = { TextButton({ open = false }) { Text(stringResource(R.string.cancel)) } }, text = {
            Column {
                OutlinedTextField(to, { to = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.transfer_to)) })
                others.firstOrNull { it.id != call.id && !it.sip.isNullOrEmpty() && it.held }?.let { other -> OutlinedButton({ open = false; Calls.join(call, other) }, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.transfer_join, other.name.ifEmpty { stringResource(R.string.hidden_number) })) } }
            }
        })
}

@Composable
private fun Action(label: Int, icon: Int, on: Boolean, onClick: () -> Unit) = Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    FilledTonalIconToggleButton(on, { onClick() }, Modifier.size(64.dp), shape = CircleShape, colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
        MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface, checkedContainerColor = MaterialTheme.colorScheme.primary, checkedContentColor = MaterialTheme.colorScheme.onPrimary)) {
        Icon(painterResource(icon), stringResource(label), Modifier.size(28.dp))
    }
    Text(stringResource(label), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 1)
}

@Composable
private fun MicrophoneOptions(call: LiveCall) {
    var open by remember(call.id) { mutableStateOf(false) }
    Action(R.string.mic_processing, R.drawable.ic_mic_processing, false) { open = true }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.mic_processing)) },
        confirmButton = { TextButton({ open = false }) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column {
                val settings = call.micProcessing
                if (call.sip == null) Text(stringResource(R.string.carrier_mic_processing))
                else if (settings == null) Text(stringResource(R.string.sip_mic_waiting))
                else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.echo_limiter), Modifier.weight(1f))
                        Switch(settings.echoLimiter, { Calls.micProcessing(call, SipConnections.ECHO_LIMITER, it) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.sip_noise_suppression), Modifier.weight(1f))
                        Switch(settings.noiseSuppression, { Calls.micProcessing(call, SipConnections.NOISE_SUPPRESSION, it) })
                    }
                    Text(stringResource(R.string.sip_noise_next_stream), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
    )
}

@Composable
private fun AudioOutput(audio: CallRoutes) {
    var open by remember { mutableStateOf(false) }
    val current = audio.current
    val options = audio.options()
    Box {
        Action(current?.type?.label ?: R.string.sound, current?.type?.icon ?: R.drawable.ic_speaker, false) {
            val simpleToggle = current != null && options.size == 2 &&
                options.any { it.type == OutputType.SPEAKER } &&
                options.any { it.type == OutputType.EARPIECE || it.type == OutputType.WIRED }
            if (simpleToggle) options.firstOrNull { it.id != current?.id }?.let(Calls::route)
            else if (options.isNotEmpty()) open = true
        }
        DropdownMenu(open, { open = false }) {
            for (option in options) {
                DropdownMenuItem(
                    text = { Text((option.device ?: stringResource(option.type.label)) +
                        if (option.id == current?.id) " ✓" else "") },
                    leadingIcon = { Icon(painterResource(option.type.icon), null) },
                    onClick = {
                        open = false
                        if (option.id != current?.id) Calls.route(option)
                    },
                )
            }
        }
    }
}

private val OutputType.label: Int get() = when (this) {
    OutputType.EARPIECE -> R.string.earpiece
    OutputType.SPEAKER -> R.string.speaker
    OutputType.WIRED -> R.string.headset
    OutputType.BLUETOOTH -> R.string.bluetooth
    OutputType.STREAMING -> R.string.streamed_audio
    OutputType.OTHER -> R.string.sound
}

private val OutputType.icon: Int get() = when (this) {
    OutputType.EARPIECE -> R.drawable.ic_call
    OutputType.WIRED -> R.drawable.ic_headset
    OutputType.BLUETOOTH -> R.drawable.ic_bluetooth
    OutputType.STREAMING -> R.drawable.ic_audio_stream
    else -> R.drawable.ic_speaker
}

/** What is pressed here goes to the other end of the call. It has a line of its own, so that nobody takes it for the caller's number. */
@Composable
private fun ToneKeys(call: LiveCall, pressed: String, press: (Char) -> Unit) = Column(Modifier.widthIn(max = 360.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), RoundedCornerShape(16.dp), MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.padding(16.dp, 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.keys_pressed), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(pressed.ifEmpty { "–" }, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.StartEllipsis)
        }
    }
    for (row in listOf("123", "456", "789", "*0#")) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        for (sign in row) Box(
            Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                .semantics { role = Role.Button; onClick { Calls.tone(call, sign); Calls.toneOff(call); press(sign); true } }
                // The tone sounds as long as the finger stays, as some answering machines want it.
                .pointerInput(call.id) { awaitEachGesture { awaitFirstDown(); press(sign); Calls.tone(call, sign); try { waitForUpOrCancellation() } finally { Calls.toneOff(call) } } },
            Alignment.Center,
        ) { Text("$sign", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.headlineSmall) }
    }
}
