package dev.k80.noir.dialer.ui

import android.telecom.Call
import android.telecom.CallAudioState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.agent.CallAgent
import dev.k80.noir.dialer.call.Calls
import dev.k80.noir.dialer.call.CallRoutes
import dev.k80.noir.dialer.call.OutputType
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.call.LiveCall
import dev.k80.noir.dialer.data.Pictures
import dev.k80.noir.dialer.record.CallRecorder
import dev.k80.noir.dialer.sip.SipConnections
import kotlinx.coroutines.delay

@Composable
fun CallScreen(calls: List<LiveCall>, audio: CallAudioState?, recording: CallRecorder.State, agent: CallAgent, agentOn: Boolean, pictures: Pictures? = null, onAdd: () -> Unit = {}, outputs: CallRoutes = CallRoutes.legacy(audio), onRecord: (LiveCall) -> Unit) {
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
            var keys by rememberSaveable { mutableStateOf(false) }
            // Stays in place while a long talk below it scrolls.
            Text(call.name.ifEmpty { stringResource(R.string.hidden_number) }, Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                if (call.number != call.name) Text(call.number, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (call.incoming) when {
                    call.genuine == false -> Text("⚠ " + stringResource(R.string.number_faked), color = MaterialTheme.colorScheme.error)
                    call.spam -> Text("⚠ " + stringResource(R.string.maybe_spam), color = MaterialTheme.colorScheme.error)
                    call.genuine == true -> Text("✓ " + stringResource(R.string.number_genuine), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                Text(status(call), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                if (recording.recording) Text("● " + stringResource(R.string.recording), color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(top = 8.dp))
                if (recording.problem.isNotEmpty()) Text(recording.problem, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                val agentActive = talk.call == call.id && talk.phase != CallAgent.Phase.IDLE
                if (agentActive) AgentCard(talk, agent::takeOver, agent::notNow)
                else {
                    if (talk.call == call.id && talk.problem.isNotEmpty()) Text(talk.problem, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                    if (agentOn && call.sip == null && !call.emergency && !call.conference && (call.ringing || call.state == Call.STATE_ACTIVE)) FilledTonalButton({ agent.hand(call) }, Modifier.padding(top = 12.dp)) { Icon(painterResource(R.drawable.ic_agent), null, Modifier.padding(end = 8.dp)); Text(stringResource(R.string.to_agent)) }
                }
                Spacer(Modifier.height(24.dp))
                rest?.takeIf { it.first == call.id }?.let { (_, digits) -> Button({ call.call.postDialContinue(true); Calls.rest.value = null }) { Text(stringResource(R.string.send_digits, digits)) } }
                if (call.state == Call.STATE_SELECT_PHONE_ACCOUNT) Sims(call)
                else if (!call.ringing) if (keys) ToneKeys(call) else Actions(call, outputs, recording, onAdd, if (agentActive) null else onRecord)
            }
            if (call.ringing) Ringing(call) else Row(Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceEvenly, Alignment.Top) {
                Action(R.string.keypad, R.drawable.ic_keys, keys) { keys = !keys }
                Round(stringResource(R.string.hang_up), DANGER) { Calls.hangUp(call) }
            }
        }
    }
}

private val DANGER = Color(0xFFD32F45)
private val GO = Color(0xFF1E8E4E)

@Composable
private fun status(call: LiveCall): String {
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

/** Android asks which SIM to use, if there is no fixed one. */
@Composable
private fun Sims(call: LiveCall) {
    val context = LocalContext.current
    Text(stringResource(R.string.which_sim), Modifier.padding(bottom = 8.dp))
    for (sim in remember { Dialer(context).accounts() }) Button({ call.call.phoneAccountSelected(sim.handle, false) }, Modifier.widthIn(max = 420.dp).fillMaxWidth()) { Text(sim.name.ifEmpty { sim.handle.id }) }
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
private fun Ringing(call: LiveCall) {
    var texts by remember(call.id) { mutableStateOf(false) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (texts) for (text in listOf(R.string.reply_late, R.string.reply_text, R.string.reply_way)) {
            val words = stringResource(text)
            OutlinedButton({ Calls.decline(call, words) }, Modifier.fillMaxWidth()) { Text(words) }
        } else if (call.number.isNotEmpty()) TextButton({ texts = true }) { Text(stringResource(R.string.message)) }
        Row(Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(vertical = 16.dp), Arrangement.SpaceEvenly) {
            Round(stringResource(R.string.decline), DANGER) { Calls.hangUp(call) }
            Round(stringResource(R.string.answer), GO) { Calls.answer(call) }
        }
    }
}

@Composable
private fun Round(label: String, color: Color, onClick: () -> Unit) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    FilledIconButton(onClick, Modifier.size(72.dp), shape = CircleShape, colors = IconButtonDefaults.filledIconButtonColors(color, Color.White)) {
        // The handset lies down to hang up, as everywhere.
        Icon(painterResource(R.drawable.ic_call), label, Modifier.size(32.dp).rotate(if (color == DANGER) 135f else 0f))
    }
    Text(label, Modifier.padding(top = 6.dp))
}

@Suppress("DEPRECATION")
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(call: LiveCall, audio: CallRoutes, recording: CallRecorder.State, onAdd: () -> Unit, onRecord: ((LiveCall) -> Unit)?) {
    var mergeMenu by remember(call.id) { mutableStateOf(false) }
    var manage by remember(call.id) { mutableStateOf(false) }
    FlowRow(Modifier.widthIn(max = 420.dp).fillMaxWidth(), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(16.dp), maxItemsInEachRow = 3) {
        Action(R.string.mute, R.drawable.ic_mute, audio.muted) { Calls.mute(!audio.muted) }
        AudioOutput(audio)
        if (call.state == Call.STATE_ACTIVE && !call.emergency) MicrophoneOptions(call)
        if (onRecord != null && !call.emergency && call.state == Call.STATE_ACTIVE) Action(R.string.record, R.drawable.ic_record, recording.recording) { onRecord(call) }
        if (call.canHold || call.held) Action(if (call.held) R.string.resume else R.string.hold, R.drawable.ic_hold, call.held) { Calls.hold(call) }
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
        Icon(painterResource(icon), null, Modifier.size(28.dp))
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

@Composable
private fun ToneKeys(call: LiveCall) {
    var typed by rememberSaveable(call.id) { mutableStateOf("") }
    Text(typed.takeLast(20), style = MaterialTheme.typography.headlineSmall)
    for (row in listOf("123", "456", "789", "*0#")) Row {
        for (sign in row) Box(Modifier.size(84.dp, 60.dp).semantics { role = Role.Button; onClick { Calls.tone(call, sign); Calls.toneOff(call); typed += sign; true } }
            // The tone sounds as long as the finger stays, as some answering machines want it.
            .pointerInput(call.id) { awaitEachGesture { awaitFirstDown(); typed += sign; Calls.tone(call, sign); try { waitForUpOrCancellation() } finally { Calls.toneOff(call) } } }, Alignment.Center) {
            Text("$sign", style = MaterialTheme.typography.headlineMedium)
        }
    }
}
