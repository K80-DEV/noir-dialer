package dev.k80.noir.dialer.ui

import android.Manifest
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.agent.CallAgent
import dev.k80.noir.dialer.agent.Ending
import dev.k80.noir.dialer.agent.OwnSound
import dev.k80.noir.dialer.agent.TalkExport
import dev.k80.noir.dialer.agent.WaitPlayer
import dev.k80.noir.dialer.agent.WaitSound
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.data.Talk
import dev.k80.noir.dialer.rules.AgentAccess
import dev.k80.noir.dialer.rules.BlockEntry
import dev.k80.noir.dialer.rules.Numbers
import dev.k80.noir.dialer.rules.Proof
import dev.k80.noir.dialer.rules.Screens
import dev.k80.noir.dialer.rules.Topic
import dev.k80.noir.dialer.rules.Trust
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What callers told the agent. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessagesPage(app: PhoneApp, change: Int, call: (String) -> Unit) {
    PrivacyGate(app, stringResource(R.string.messages)) { MessagesPageBody(app, change, call) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessagesPageBody(app: PhoneApp, change: Int, call: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val talks by loaded(emptyList<Talk>(), change) { app.data.talks() }
    var open by rememberSaveable { mutableLongStateOf(0L) }
    var all by rememberSaveable { mutableStateOf(false) }
    var spamOnly by rememberSaveable { mutableStateOf(false) }
    fun work(act: () -> Unit) { scope.launch(Dispatchers.IO) { act() } }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { place ->
        if (place != null) work { runCatching { val notesByNumber = talks.map { it.number }.filter { it.isNotEmpty() }.distinct().associateWith { num -> app.data.notes(num).joinToString(" | ") { it.text } }
        context.contentResolver.openOutputStream(place)?.use { it.write(TalkExport.csv(talks, notesByNumber = notesByNumber).toByteArray()) } } }
    }
    val shown = talks.filter { if (spamOnly) (it.ending == Ending.SPAM || it.ending == Ending.SILENT) else (all || it.ending == Ending.MESSAGE || it.ending == Ending.TROUBLE || it.ending == Ending.TAKEN || it.ending == Ending.CARRIER) }
    var menu by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<Talk?>(null) }
    var blocks by remember { mutableStateOf(false) }
    asked?.let { talk ->
        AlertDialog({ asked = null }, {
            TextButton({ asked = null; work { if (blocks) app.data.block(BlockEntry(talk.number)); dev.k80.noir.dialer.record.Recordings(context).delete(talk) } }) {
                Text(stringResource(if (blocks) R.string.block_and_delete else R.string.delete), color = MaterialTheme.colorScheme.error)
            }
        }, dismissButton = { TextButton({ asked = null }) { Text(stringResource(R.string.cancel)) } }, text = { Text(stringResource(R.string.delete_message_sure)) })
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    FilterChip(!all && !spamOnly, { all = false; spamOnly = false }, { Text(stringResource(R.string.messages)) })
                    FilterChip(spamOnly, { spamOnly = true }, { Text(stringResource(R.string.talks_spam)) })
                    FilterChip(all && !spamOnly, { all = true; spamOnly = false }, { Text(stringResource(R.string.filter_all)) })
                }
                Box {
                    IconButton({ menu = true }, enabled = talks.isNotEmpty()) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more)) }
                    DropdownMenu(menu, { menu = false }) { DropdownMenuItem({ Text(stringResource(R.string.talks_export)) }, { menu = false; export.launch("noir-calls.csv") }) }
                }
            }
            if (shown.isEmpty()) Nothing(R.drawable.ic_messages, R.string.no_talks)
        }
        items(shown, { it.id }) { talk ->
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface)) {
                Column(Modifier.clickable { open = if (open == talk.id) 0 else talk.id; if (!talk.read) work { app.data.save(talk.copy(read = true)) } }.padding(16.dp).fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(talk.name, size = 40.dp)
                        Column(Modifier.weight(1f)) {
                            Text(pretty(talk.name).ifEmpty { stringResource(R.string.hidden_number) }, fontWeight = if (talk.read) FontWeight.Normal else FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(stringResource(ending(talk.ending)), DateUtils.getRelativeTimeSpanString(talk.at).toString()).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!talk.read) Badge(containerColor = MaterialTheme.colorScheme.primary)
                    }
                    val words = talk.facts.message.ifBlank { talk.facts.reason }
                    if (words.isNotBlank()) Text(words)
                    if (open == talk.id) {
                        if (talk.number.isNotEmpty() && talk.number != talk.name) Text(pretty(talk.number), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val sound = File(app.recorder.folder, File(talk.file).name)
                        if (talk.file.isNotEmpty() && sound.exists()) Player(sound.path)
                        if (talk.text.isNotEmpty()) Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.background) {
                            Text(talk.text, Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (talk.number.isNotEmpty()) Button({ call(talk.number) }) {
                            Icon(painterResource(R.drawable.ic_call), null, Modifier.size(18.dp))
                            Text(stringResource(R.string.call_back), Modifier.padding(start = 8.dp))
                        }
                        FlowRow {
                            val wanted = talk.facts.asksFor
                            if (wanted.isNotBlank() && wanted !in app.settings.list(Settings.AGENT_NOT_ME)) TextButton({
                                work { app.settings.set(Settings.AGENT_NOT_ME, app.settings.list(Settings.AGENT_NOT_ME) + wanted); app.data.save(talk.copy(ending = Ending.NOT_ME, read = true)) }
                            }) { Text(stringResource(R.string.not_me, wanted)) }
                            if (talk.number.isNotEmpty()) {
                                TextButton({ work { app.data.block(BlockEntry(talk.number)) } }) { Text(stringResource(R.string.block)) }
                                TextButton({ blocks = true; asked = talk }) { Text(stringResource(R.string.block_and_delete), color = MaterialTheme.colorScheme.error) }
                            }
                            TextButton({ blocks = false; asked = talk }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
}

private fun ending(ending: Ending) = when (ending) {
    Ending.MESSAGE -> R.string.ending_message
    Ending.NOT_ME -> R.string.ending_not_me
    Ending.SPAM -> R.string.ending_spam
    Ending.SILENT -> R.string.ending_silent
    Ending.TAKEN -> R.string.ending_taken
    Ending.TROUBLE -> R.string.ending_trouble
    Ending.CARRIER -> R.string.ending_carrier
}

@Composable
private fun Small(text: Int) = Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** A text in the settings that is saved while typing. */
@Composable
private fun Words(app: PhoneApp, key: String, label: Int, below: Int? = null, usual: Int? = null, lines: Int = 1) {
    var text by remember { mutableStateOf(app.settings.text(key)) }
    OutlinedTextField(text, { text = it; app.settings.set(key, it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, minLines = lines,
        placeholder = usual?.let { { Text(stringResource(it)) } }, supportingText = below?.let { { Text(stringResource(it)) } })
}

@Composable
private fun NameList(app: PhoneApp, key: String, label: Int, below: Int) {
    var all by remember { mutableStateOf(app.settings.list(key)) }
    var typed by rememberSaveable { mutableStateOf("") }
    fun save(now: List<String>) { all = now; app.settings.set(key, now) }
    OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, supportingText = { Text(stringResource(below)) }, singleLine = true,
        trailingIcon = { if (typed.isNotBlank()) TextButton({ save((all + typed.trim()).distinct()); typed = "" }) { Text(stringResource(R.string.add)) } })
    for (name in all) Entry(name, "") { save(all - name) }
}

@Composable
fun AgentPart(app: PhoneApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(app.settings.on(Settings.AGENT_ON)) }
    Row(Modifier.fillMaxWidth()) { Text(stringResource(R.string.agent_on), Modifier.weight(1f)); Switch(on, { on = it; app.settings.set(Settings.AGENT_ON, it) }) }
    Small(R.string.agent_on_text)
    Switched(app, R.string.agent_reads, Settings.AGENT_READS)
    Small(R.string.agent_reads_text)
    if (!on) return
    // Which services on the internet would get to hear callers. Nothing goes there before the user has agreed.
    var online by remember { mutableStateOf<List<String>?>(null) }
    var problem by remember { mutableStateOf("") }
    var agreed by remember { mutableStateOf(app.settings.list(Settings.AGENT_AGREED)) }
    val missing = stringResource(R.string.noir_missing)
    val incomplete = stringResource(R.string.noir_incomplete)
    suspend fun look() {
        problem = ""
        val link = dev.k80.noir.dialer.agent.NoirLink(context)
        try {
            val talk = link.connect(8_000)
            if (talk == null) problem = missing else link.info(talk).let { online = it.online; if (it.missing.isNotEmpty()) problem = incomplete.format(it.missing.joinToString()) }
        } catch (wrong: kotlinx.coroutines.CancellationException) {
            throw wrong
        } catch (wrong: Exception) {
            problem = wrong.message ?: missing
        } finally {
            link.release()
        }
    }
    LaunchedEffect(Unit) { look() }
    if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
    online?.let { names ->
        if (names.isEmpty()) Small(R.string.agent_offline)
        else if (agreed.containsAll(names)) Text(stringResource(R.string.agent_online_agreed, names.joinToString()), style = MaterialTheme.typography.bodySmall)
        else Card {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.agent_online, names.joinToString()))
                Button({ agreed = (agreed + names).distinct(); app.settings.set(Settings.AGENT_AGREED, agreed) }, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.agree)) }
            }
        }
    }
    TextButton({ scope.launch { look() } }) { Text(stringResource(R.string.check_again)) }

    Title(R.string.agent_screens)
    Saved(app, Settings.AGENT_SCREENS, Screens.entries.map { it.name to it }, Screens.NOBODY.name) {
        stringResource(when (it) { Screens.NOBODY -> R.string.whom_nobody; Screens.SUSPECTS -> R.string.screens_suspects; Screens.UNKNOWN -> R.string.whom_unknown; Screens.ALL -> R.string.whom_everyone })
    }
    Small(R.string.agent_screens_text)
    QuietPart(app)
    Switched(app, R.string.agent_voicemail, Settings.AGENT_VOICEMAIL)
    Saved(app, Settings.AGENT_SECONDS, listOf(10, 15, 18, 25, 40).map { "$it" to it }, "18") { stringResource(R.string.after_seconds, it) }
    Small(R.string.agent_voicemail_text)
    val sims = remember { Dialer(context).accounts() }
    if (sims.size > 1) {
        var own by remember { mutableStateOf(app.settings.list(Settings.AGENT_SIMS)) }
        Text(stringResource(R.string.agent_sims))
        for (sim in sims) Row(Modifier.fillMaxWidth()) {
            Text(sim.name, Modifier.weight(1f))
            Switch(sim.handle.id in own, { own = if (it) own + sim.handle.id else own - sim.handle.id; app.settings.set(Settings.AGENT_SIMS, own) })
        }
    }
    Title(R.string.section_names)
    NameList(app, Settings.AGENT_NOT_ME, R.string.not_me_names, R.string.not_me_text)
    NameList(app, Settings.AGENT_USER_NAMES, R.string.user_names, R.string.user_names_text)
    Switched(app, R.string.agent_name_all, Settings.AGENT_NAME_ALL)
    Words(app, Settings.AGENT_PROMPT, R.string.agent_prompt, R.string.agent_prompt_text, lines = 3)
    Title(R.string.agent_sentences)
    Words(app, Settings.SAY_SCREEN, R.string.label_screen, usual = R.string.say_screen)
    Words(app, Settings.SAY_VOICEMAIL, R.string.label_voicemail, usual = R.string.say_voicemail)
    Words(app, Settings.SAY_HANDED, R.string.label_handed, usual = R.string.say_handed)
    Words(app, Settings.SAY_NOT_ME, R.string.label_not_me, usual = R.string.say_not_me)
    Small(R.string.agent_sentences_text)
    Title(R.string.section_during)
    Switched(app, R.string.agent_tape, Settings.AGENT_TAPE, true)
    Switched(app, R.string.agent_tell_tape, Settings.AGENT_TELL_TAPE, true)
    Small(R.string.record_law)
    Text(stringResource(R.string.agent_pause))
    Saved(app, Settings.AGENT_PAUSE, listOf("700" to "0.7", "1000" to "1", "1300" to "1.3", "1800" to "1.8", "2500" to "2.5"), "1300") { stringResource(R.string.pause_seconds, it) }
    Small(R.string.agent_pause_text)
    WaitPart(app)
    Words(app, Settings.SAY_MOMENT, R.string.label_moment, R.string.agent_wait_text, usual = R.string.say_moment)
    Text(stringResource(R.string.agent_ring))
    Saved(app, Settings.AGENT_RING, listOf(10, 15, 25, 40, 60).map { "$it" to it }, "25") { stringResource(R.string.ring_seconds, it) }
    Small(R.string.agent_ring_text)
    Switched(app, R.string.agent_rescue, Settings.AGENT_RESCUE, true)
    Small(R.string.agent_rescue_text)
    Switched(app, R.string.agent_mute, Settings.AGENT_MUTE, true)
    Small(R.string.agent_mute_text)
    Title(R.string.agent_facts)
    Small(R.string.agent_facts_text)
    Words(app, Settings.AGENT_CALL_BACK, R.string.topic_call_back)
    Words(app, Settings.AGENT_WHERE, R.string.topic_where)
    Title(R.string.hold_music_title)
    val holdContext = LocalContext.current
    var holdName by remember { mutableStateOf(dev.k80.noir.dialer.agent.HoldMusic.displayName(holdContext)) }
    var holdPlaying by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { dev.k80.noir.dialer.agent.HoldMusic.stop() } }
    val pickHold = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { dev.k80.noir.dialer.agent.HoldMusic.save(holdContext, uri) }
                .onSuccess { holdName = it }
        }
    }
    Text(
        if (holdName.isNotEmpty()) stringResource(R.string.hold_music_current, holdName) else stringResource(R.string.hold_music_none),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { pickHold.launch(arrayOf("audio/*")) }) { Text(stringResource(R.string.hold_music_upload)) }
        if (holdName.isNotEmpty()) {
            OutlinedButton(onClick = {
                if (holdPlaying) {
                    dev.k80.noir.dialer.agent.HoldMusic.stop()
                    holdPlaying = false
                } else {
                    holdPlaying = dev.k80.noir.dialer.agent.HoldMusic.start(holdContext)
                }
            }) { Text(stringResource(if (holdPlaying) R.string.hold_music_stop else R.string.hold_music_preview)) }
            TextButton(onClick = {
                dev.k80.noir.dialer.agent.HoldMusic.clear(holdContext)
                holdPlaying = false
                holdName = ""
            }) { Text(stringResource(R.string.delete)) }
        }
    }
    Switched(app, R.string.hold_music_on_hold, Settings.HOLD_MUSIC_ON_HOLD, true)
    Small(R.string.hold_music_text)
    Switched(app, R.string.hold_open, Settings.HOLD_OPEN, true)
    Small(R.string.hold_open_text)
}

/** What callers hear if an answer takes long, and after how much silence. */
@Composable
private fun WaitPart(app: PhoneApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chosen by remember { mutableStateOf(WaitSound.of(app.settings.text(Settings.AGENT_WAIT))) }
    var name by remember { mutableStateOf(app.settings.text(Settings.AGENT_WAIT_NAME)) }
    var problem by remember { mutableStateOf("") }
    fun choose(sound: WaitSound) { chosen = sound; app.settings.set(Settings.AGENT_WAIT, sound.name) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { place ->
        if (place != null) scope.launch {
            val made = withContext(Dispatchers.IO) { runCatching { OwnSound.save(context, place) } }
            made.onSuccess { name = it; problem = ""; choose(WaitSound.OWN) }.onFailure { problem = it.message ?: it.javaClass.simpleName }
        }
    }
    Text(stringResource(R.string.agent_wait))
    Choice(WaitSound.entries, chosen, {
        stringResource(when (it) {
            WaitSound.CHIME -> R.string.wait_chime
            WaitSound.PAGES -> R.string.wait_pages
            WaitSound.TYPING -> R.string.wait_typing
            WaitSound.BELL -> R.string.wait_bell
            WaitSound.DROPS -> R.string.wait_drops
            WaitSound.PULSE -> R.string.wait_pulse
            WaitSound.OWN -> R.string.wait_own
            WaitSound.WORDS -> R.string.wait_words
            WaitSound.NOTHING -> R.string.wait_nothing
        })
    }) { if (it == WaitSound.OWN && name.isEmpty()) file.launch(arrayOf("audio/*")) else choose(it) }
    if (chosen == WaitSound.OWN) {
        if (name.isNotEmpty()) Text(name, style = MaterialTheme.typography.bodySmall)
        TextButton({ file.launch(arrayOf("audio/*")) }) { Text(stringResource(R.string.wait_pick)) }
        Text(stringResource(R.string.wait_own_text, OwnSound.MOST_SECONDS), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    if (chosen.isSound) TextButton({ val sound = chosen; scope.launch(Dispatchers.IO) { WaitPlayer.play(OwnSound.of(context, sound)) } }) { Text(stringResource(R.string.wait_listen)) }
    if (chosen == WaitSound.NOTHING) return
    Text(stringResource(R.string.agent_wait_after))
    Saved(app, Settings.AGENT_WAIT_AFTER, listOf(2, 3, 5, 8, 12, 20).map { "$it" to it }, "8") { stringResource(R.string.ring_seconds, it) }
}

/** What the agent may tell one person, and how they prove who they are. */
@Composable
fun TrustPart(app: PhoneApp, number: String, change: Int) {
    val scope = rememberCoroutineScope()
    val saved by loaded<Trust?>(null, number, change) { AgentAccess.person(number, app.data.trusted()) }
    val calendar = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val now = saved ?: Trust(Numbers.clean(number), emptySet())
    fun save(trust: Trust) { scope.launch(Dispatchers.IO) { if (trust.topics.isEmpty() && trust.codeWord.isBlank() && trust.text.isBlank()) app.data.distrust(now.number) else app.data.save(trust) } }
    Text(stringResource(R.string.trust), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    for (topic in Topic.entries) Row(Modifier.fillMaxWidth()) {
        Text(stringResource(when (topic) {
            Topic.FREE_OR_BUSY -> R.string.topic_free
            Topic.CALL_BACK_TIME -> R.string.topic_call_back
            Topic.CALENDAR_TIMES -> R.string.topic_calendar
            Topic.WHERE -> R.string.topic_where
            Topic.OWN_TEXT -> R.string.topic_text
        }), Modifier.weight(1f))
        Switch(topic in now.topics, {
            if (it && (topic == Topic.FREE_OR_BUSY || topic == Topic.CALENDAR_TIMES)) calendar.launch(Manifest.permission.READ_CALENDAR)
            save(now.copy(topics = if (it) now.topics + topic else now.topics - topic))
        })
    }
    if (now.topics.isEmpty()) return
    var code by rememberSaveable(number, now.codeWord) { mutableStateOf(now.codeWord) }
    var text by rememberSaveable(number, now.text) { mutableStateOf(now.text) }
    if (Topic.OWN_TEXT in now.topics) OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.topic_text)) })
    Text(stringResource(R.string.proof))
    Choice(Proof.entries, now.proof, {
        stringResource(when (it) { Proof.EITHER -> R.string.proof_either; Proof.BOTH -> R.string.proof_both; Proof.CARRIER -> R.string.proof_carrier; Proof.CODE -> R.string.proof_code; Proof.NONE -> R.string.proof_none })
    }) { save(now.copy(proof = it)) }
    if (now.proof == Proof.NONE) Text(stringResource(R.string.proof_none_text), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    if (now.proof in setOf(Proof.EITHER, Proof.BOTH, Proof.CODE)) {
        val short = code.isNotBlank() && code.count(Char::isLetterOrDigit) < AgentAccess.SHORTEST
        OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.code_word)) }, supportingText = { Text(stringResource(R.string.code_word_text)) }, isError = short, singleLine = true)
    }
    if (code != now.codeWord || text != now.text) TextButton({ save(now.copy(codeWord = code.trim(), text = text.trim())) }) { Text(stringResource(R.string.save)) }
}

/** Shown on the call screen while the agent speaks. */
@Composable
fun AgentCard(state: CallAgent.State, takeOver: () -> Unit, notNow: () -> Unit) = Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
    Column(Modifier.padding(16.dp)) {
        val facts = state.facts
        Text(stringResource(when (state.phase) { CallAgent.Phase.PREPARING -> R.string.agent_prepares; CallAgent.Phase.ASKING_USER -> if (state.waits) R.string.agent_waits_text else R.string.agent_asks_text; else -> R.string.agent_talks }), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.titleSmall)
        val who = listOf(facts.name, facts.company, facts.reason).filter { it.isNotBlank() }.joinToString(" · ")
        if (who.isNotEmpty()) Text(who, Modifier.padding(top = 4.dp), fontWeight = FontWeight.Bold)
        for (line in state.lines.takeLast(8)) Text((if (line.caller) "" else "» ") + line.text, Modifier.padding(top = 4.dp), color = if (line.caller) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.phase != CallAgent.Phase.PREPARING) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
            Button(takeOver) { Text(stringResource(R.string.take_over)) }
            if (state.phase == CallAgent.Phase.ASKING_USER) OutlinedButton(notNow) { Text(stringResource(R.string.not_now)) }
        }
    }
}
