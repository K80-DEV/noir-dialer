package dev.k80.noir.dialer.ui

import android.app.TimePickerDialog
import android.content.Intent
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Announcer
import dev.k80.noir.dialer.call.AppCallListener
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.data.SpamList
import dev.k80.noir.dialer.record.CallRecorder
import dev.k80.noir.dialer.record.HelperLink
import dev.k80.noir.dialer.record.Recordings
import dev.k80.noir.dialer.rules.BlockEntry
import dev.k80.noir.dialer.rules.DialPlan
import dev.k80.noir.dialer.rules.Match
import dev.k80.noir.dialer.rules.Numbers
import dev.k80.noir.dialer.rules.RecordWhom
import dev.k80.noir.dialer.rules.Schedule
import java.time.DayOfWeek
import java.time.format.TextStyle
import dev.k80.noir.dialer.voicemail.CarrierVoicemail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsPage(app: PhoneApp, change: Int, look: Look, first: String? = null, updatesRequest: Int = 0, onLook: (Look) -> Unit) {
    val scope = rememberCoroutineScope()
    var part by rememberSaveable { mutableStateOf(Part.entries.firstOrNull { it.name == first }) }
    LaunchedEffect(updatesRequest) { if (updatesRequest > 0) part = Part.ABOUT }
    BackHandler(part != null) { part = null }
    key(part) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(10.dp)) {
            val open = part
            if (open != null) TextButton({ part = null }) { Text("‹ " + stringResource(open.title), style = MaterialTheme.typography.titleLarge) }
            when (open) {
                null -> {
                    for (item in Part.entries) Card({ part = item }, Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(stringResource(item.title), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(item.about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Title(R.string.experimental)
                    Text(stringResource(R.string.experimental_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Part.AGENT -> AgentPart(app)
                Part.RECORDING -> RecordingPart(app)
                Part.BLOCKING -> BlockingPart(app, change, scope)
                Part.UPLOADS -> UploadPart(app, change)
                Part.CALLING -> CallingPart(app)
                Part.PLANS -> PlansPart(app, change, scope)
                Part.SIP -> SipPart(app, change)
                Part.BACKUP -> BackupPart(app)
                Part.HOME -> HomePart(app)
                Part.ABOUT -> AboutPart()
                Part.LOOK -> Choice(Look.entries, look, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, onLook)
            }
        }
    }
}

internal enum class Part(val title: Int, val about: Int) {
    AGENT(R.string.agent, R.string.about_agent), RECORDING(R.string.recording, R.string.about_recording), BLOCKING(R.string.blocking, R.string.about_blocking),
    UPLOADS(R.string.uploads, R.string.about_uploads), CALLING(R.string.calling_part, R.string.about_calling), PLANS(R.string.dial_plans, R.string.about_plans), SIP(R.string.sip, R.string.about_sip), BACKUP(R.string.backup, R.string.about_backup), HOME(R.string.home_page, R.string.about_home), LOOK(R.string.look, R.string.about_look), ABOUT(R.string.about, R.string.about_about),
}

@Composable
internal fun Title(text: Int) = Text(stringResource(text), Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Choice(all: List<T>, chosen: T, name: @Composable (T) -> String, onChoose: (T) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    for (item in all) FilterChip(item == chosen, { onChoose(item) }, { Text(name(item)) })
}

@Composable
internal fun Switched(app: PhoneApp, text: Int, key: String, usual: Boolean = false) {
    var on by remember { mutableStateOf(app.settings.on(key, usual)) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(text), Modifier.weight(1f).padding(end = 12.dp))
        Switch(on, { on = it; app.settings.set(key, it) })
    }
}

@Composable
internal fun <T> Saved(app: PhoneApp, key: String, all: List<Pair<String, T>>, usual: String, name: @Composable (T) -> String) {
    var value by remember { mutableStateOf(app.settings.text(key, usual)) }
    Choice(all, all.firstOrNull { it.first == value } ?: all.first(), { name(it.second) }) { value = it.first; app.settings.set(key, it.first) }
}

/** A list of numbers that is kept in the settings. */
@Composable
private fun NumberList(app: PhoneApp, title: Int, key: String) {
    var all by remember { mutableStateOf(app.settings.list(key)) }
    fun save(now: List<String>) { all = now; app.settings.set(key, now) }
    AddNumber(title) { save((all + it).distinct()) }
    for (number in all) Entry(number, "") { save(all - number) }
}

@Composable
private fun AddNumber(title: Int, add: (String) -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(title)) }, singleLine = true,
        trailingIcon = { if (Numbers.clean(typed).isNotEmpty()) TextButton({ add(Numbers.clean(typed)); typed = "" }) { Text(stringResource(R.string.add)) } })
}

@Composable
private fun RecordingPart(app: PhoneApp) {
    val context = LocalContext.current
    var checkTick by remember { mutableIntStateOf(0) }
    val state by produceState<HelperLink.State?>(null, checkTick) {
        // A way of its own. Asking on the one of a running recording would end that recording.
        value = withContext(Dispatchers.IO) { HelperLink(app).run { try { state() } finally { release() } } }
    }
    val agentAudio by produceState<Int?>(null, checkTick) {
        value = withContext(Dispatchers.IO) { HelperLink(app).run { try { agentState() } finally { release() } } }
    }
    state?.let {
        Text(stringResource(when (it) {
            HelperLink.State.READY -> R.string.helper_ready
            HelperLink.State.MISSING -> R.string.helper_missing
            HelperLink.State.FOREIGN -> R.string.helper_foreign
            HelperLink.State.SILENT -> R.string.helper_silent
            else -> R.string.record_no_access
        }), color = if (it == HelperLink.State.READY) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
    }
    agentAudio?.let { code ->
        Text(
            stringResource(
                when (code) {
                    0 -> R.string.helper_audio_ready
                    1 -> R.string.agent_helper_manager_unreachable
                    2 -> R.string.agent_helper_permission
                    else -> R.string.agent_helper_audio_unavailable
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = if (code == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
    }
    val diagScope = rememberCoroutineScope()
    var dryRunBusy by remember { mutableStateOf(false) }
    var dryRunResult by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { checkTick++ }) { Text(stringResource(R.string.helper_reconnect)) }
        val power = context.getSystemService(android.os.PowerManager::class.java)
        if (power != null && !power.isIgnoringBatteryOptimizations(context.packageName)) {
            OutlinedButton(onClick = {
                runCatching {
                    context.startActivity(
                        Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.fromParts("package", context.packageName, null))
                    )
                }
            }) { Text(stringResource(R.string.battery_unrestricted)) }
        }
        OutlinedButton(
            enabled = !dryRunBusy,
            onClick = {
                dryRunBusy = true
                dryRunResult = ""
                diagScope.launch {
                    dryRunResult = withContext(Dispatchers.IO) { app.agent.dryRun() }
                    dryRunBusy = false
                }
            },
        ) { Text(stringResource(if (dryRunBusy) R.string.agent_dry_run_running else R.string.agent_dry_run)) }
    }
    if (dryRunResult.isNotEmpty()) {
        Text(dryRunResult, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(stringResource(R.string.record_whom))
    Saved(app, Settings.RECORD_WHOM, RecordWhom.entries.map { it.name to it }, RecordWhom.NOBODY.name) {
        stringResource(when (it) {
            RecordWhom.NOBODY -> R.string.whom_nobody
            RecordWhom.EVERYONE -> R.string.whom_everyone
            RecordWhom.UNKNOWN -> R.string.whom_unknown
            RecordWhom.CONTACTS -> R.string.whom_contacts
            RecordWhom.CHOSEN -> R.string.whom_chosen
        })
    }
    Text(stringResource(R.string.record_law), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Switched(app, R.string.incoming_calls, Settings.RECORD_IN, true)
    Switched(app, R.string.outgoing_calls, Settings.RECORD_OUT, true)
    Switched(app, R.string.app_calls, Settings.RECORD_APPS)
    if (remember { !AppCallListener.allowed(context) }) OutlinedButton({ runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }) { Text(stringResource(R.string.app_calls_allow)) }
    Text(stringResource(R.string.app_calls_allow_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.app_calls_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    NumberList(app, R.string.always_record, Settings.RECORD_ALWAYS)
    NumberList(app, R.string.never_record, Settings.RECORD_NEVER)
    Text(stringResource(R.string.format))
    Saved(app, CallRecorder.FORMAT, listOf("m4a" to R.string.format_small, CallRecorder.WAV to R.string.format_wav), "m4a") { stringResource(it) }
    Text(stringResource(R.string.quality))
    Saved(app, CallRecorder.RATE, listOf("8000", "16000", "48000").map { it to it.toInt() / 1000 }, "16000") { "$it kHz" }
    Text(stringResource(R.string.gain))
    Saved(app, CallRecorder.GAIN, listOf("0", "3", "6", "10", "15").map { it to it }, "0") { "+$it dB" }
    Switched(app, R.string.transcribe_all, Settings.TRANSCRIBE)
    Text(stringResource(R.string.transcribe_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.keep_for))
    Saved(app, Recordings.KEEP_DAYS, listOf(0, 7, 30, 90, 365).map { "$it" to it }, "0") { if (it == 0) stringResource(R.string.keep_all) else stringResource(R.string.days, it) }
    Text(stringResource(R.string.keep_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The country of the SIM as a dialling code, only for the most common ones. The user can change it. */
private fun homeCode(context: android.content.Context) = when (context.getSystemService(android.telephony.TelephonyManager::class.java).simCountryIso.lowercase()) {
    "us", "ca" -> "1"; "gb" -> "44"; "de" -> "49"; "at" -> "43"; "ch" -> "41"; "fr" -> "33"; "es" -> "34"; "it" -> "39"; "nl" -> "31"; "au" -> "61"; "br" -> "55"; "mx" -> "52"; "jp" -> "81"; "kr" -> "82"
    else -> ""
}

private fun clock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

@Composable
private fun BlockingPart(app: PhoneApp, change: Int, scope: CoroutineScope) {
    val context = LocalContext.current
    Switched(app, R.string.block_hidden, Settings.BLOCK_HIDDEN)
    Switched(app, R.string.block_unknown, Settings.BLOCK_UNKNOWN)
    Text(stringResource(R.string.block_unknown_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    var spam by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf(false) }
    var country by rememberSaveable { mutableStateOf(homeCode(context).let { if (it.isEmpty()) "" else "+$it" }) }
    LaunchedEffect(Unit) { spam = withContext(Dispatchers.IO) { app.spam.size } }
    Switched(app, R.string.block_spam, Settings.BLOCK_SPAM)
    Text(stringResource(R.string.spam_text, spam), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { place ->
        if (place != null) scope.launch {
            val count = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(place)?.use { app.spam.load(it, country) } ?: 0 }.getOrDefault(0) }
            problem = count == 0
            if (count > 0) spam = count
        }
    }
    OutlinedButton({ file.launch(arrayOf("text/*", "application/octet-stream")) }) { Text(stringResource(R.string.spam_load)) }
    if (problem) Text(stringResource(R.string.spam_empty), color = MaterialTheme.colorScheme.error)
    var ftc by remember { mutableStateOf(app.settings.on(SpamList.FTC)) }
    var sources by remember { mutableStateOf(app.spam.sources()) }
    var troubles by remember { mutableStateOf(emptyMap<String, String>()) }
    var loading by remember { mutableStateOf(false) }
    fun refresh() {
        loading = true
        scope.launch { troubles = withContext(Dispatchers.IO) { app.spam.refresh() }; spam = withContext(Dispatchers.IO) { app.spam.size }; loading = false }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.spam_ftc))
            Text(stringResource(R.string.spam_ftc_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(ftc, { on -> ftc = on; scope.launch(Dispatchers.IO) { app.spam.setFtc(on); if (on) withContext(Dispatchers.Main) { refresh() } } }, enabled = !loading)
    }
    var link by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(link, { link = it.trim() }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.spam_link)) }, supportingText = { Text(stringResource(R.string.spam_link_text)) }, singleLine = true)
    OutlinedTextField(country, { country = it.filter { sign -> sign.isDigit() || sign == '+' }.take(5) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.spam_country)) }, singleLine = true)
    if (link.startsWith("https://") && link.length > 12) TextButton({ app.spam.add(SpamList.Source(link, country)); link = ""; sources = app.spam.sources(); refresh() }) { Text(stringResource(R.string.add)) }
    for (source in sources) Entry(source.address, "") { app.spam.remove(source); sources = app.spam.sources() }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    for ((address, wrong) in troubles) Text(stringResource(R.string.spam_failed, if (address == SpamList.FTC) "FTC" else address, wrong), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

    Text(stringResource(R.string.suspects), Modifier.padding(top = 8.dp))
    Text(stringResource(R.string.suspects_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Switched(app, R.string.suspect_waves, Settings.WAVES)
    Switched(app, R.string.suspect_neighbours, Settings.NEIGHBOURS)
    NumberList(app, R.string.own_numbers, Settings.OWN_NUMBERS)
    Switched(app, R.string.suspect_twice, Settings.TWICE)
    Switched(app, R.string.suspects_block, Settings.SUSPECTS_BLOCK)
    val blocks by loaded(emptyList(), change) { app.data.blocks() }
    var match by rememberSaveable { mutableStateOf(Match.RELAXED) }
    Text(stringResource(R.string.block_list), Modifier.padding(top = 8.dp))
    Choice(Match.entries, match, { matchName(it) }) { match = it }
    AddNumber(R.string.block_number) { scope.launch(Dispatchers.IO) { app.data.block(BlockEntry(it, match)) } }
    for ((id, entry) in blocks) BlockRow(entry, { scope.launch(Dispatchers.IO) { app.data.block(it, id) } }) { scope.launch(Dispatchers.IO) { app.data.unblock(id) } }
    val allowed by loaded(emptyList(), change) { app.data.allowed() }
    AddNumber(R.string.never_block) { scope.launch(Dispatchers.IO) { app.data.allow(it) } }
    for (number in allowed) Entry(number, "") { scope.launch(Dispatchers.IO) { app.data.disallow(number) } }
}

@Composable
private fun CallingPart(app: PhoneApp) {
    val context = LocalContext.current
    val dialer = remember { Dialer(context) }
    val systemBlocksUnavailable = stringResource(R.string.system_blocks_unavailable)
    val systemBlocksImported = stringResource(R.string.system_blocks_imported)
    val ruleAllowed = stringResource(R.string.rule_tester_allowed)
    val ruleBlocked = stringResource(R.string.rule_tester_blocked)
    val ruleSpam = stringResource(R.string.rule_tester_spam)
    val ruleNormal = stringResource(R.string.rule_tester_normal)
    val syncRequested = stringResource(R.string.contacts_sync_requested)
    val syncNoAccount = stringResource(R.string.contacts_sync_no_account)
    var accounts by remember { mutableStateOf(dialer.accounts()) }
    var showForwarding by rememberSaveable { mutableStateOf(false) }

    Text(stringResource(R.string.announce))
    Saved(app, Settings.ANNOUNCE, listOf(Announcer.OFF to R.string.announce_off, Announcer.HEADPHONES to R.string.announce_headphones, Announcer.ALWAYS to R.string.announce_always), Announcer.OFF) { stringResource(it) }
    Text(stringResource(R.string.redial))
    Saved(app, Settings.REDIAL, listOf(0, 3, 10, 30).map { "$it" to it }, "0") { if (it == 0) stringResource(R.string.announce_off) else stringResource(R.string.redial_times, it) }
    Saved(app, Settings.REDIAL_SECONDS, listOf(10, 30, 60, 300).map { "$it" to it }, "30") { stringResource(R.string.after_seconds, it) }

    if (accounts.size > 1) {
        Title(R.string.sim_settings_title)
        Text(stringResource(R.string.default_sim_label))
        var defaultKey by remember { mutableStateOf(app.settings.text(Settings.DEFAULT_SIM)) }
        val options = listOf("" to stringResource(R.string.default_sim_none)) + accounts.map { it.key to it.name.ifEmpty { it.handle.id } }
        Choice(options, options.firstOrNull { it.first == defaultKey } ?: options.first(), { it.second }) { chosen ->
            defaultKey = chosen.first
            app.settings.set(Settings.DEFAULT_SIM, chosen.first)
        }
        Text(stringResource(R.string.default_sim_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        var renaming by remember { mutableStateOf<Dialer.Account?>(null) }
        var toneSimKey by remember { mutableStateOf<String?>(null) }
        val tonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val key = toneSimKey ?: return@rememberLauncherForActivityResult
            if (res.resultCode == android.app.Activity.RESULT_OK) {
                @Suppress("DEPRECATION")
                val uri = res.data?.getParcelableExtra<android.net.Uri>(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                app.settings.set(Settings.SIM_RINGTONE_PREFIX + key, uri?.toString().orEmpty())
            }
            toneSimKey = null
        }
        var renameDraft by remember { mutableStateOf("") }
        Text(stringResource(R.string.sim_order_label), Modifier.padding(top = 8.dp))
        accounts.forEachIndexed { index, sim ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    val dotColor = sim.color?.let { androidx.compose.ui.graphics.Color(it.toULong() or 0xFF000000uL) }
                    if (dotColor != null) {
                        androidx.compose.foundation.Canvas(Modifier.size(10.dp)) { drawCircle(dotColor) }
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("${index + 1}. ${sim.name.ifEmpty { sim.handle.id }}")
                }
                TextButton(onClick = {
                    renameDraft = app.settings.text(Settings.SIM_LABEL_PREFIX + sim.key)
                    renaming = sim
                }) { Text(stringResource(R.string.sim_rename)) }
                TextButton(onClick = {
                    toneSimKey = sim.key
                    val existing = app.settings.text(Settings.SIM_RINGTONE_PREFIX + sim.key).takeIf { it.isNotEmpty() }?.let(android.net.Uri::parse)
                    tonePicker.launch(
                        Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER)
                            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, android.media.RingtoneManager.TYPE_RINGTONE)
                            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existing)
                    )
                }) { Text(stringResource(R.string.sim_ringtone)) }
                TextButton(
                    enabled = index > 0,
                    onClick = {
                        val moved = accounts.toMutableList()
                        val item = moved.removeAt(index)
                        moved.add(index - 1, item)
                        app.settings.setOrderedList(Settings.SIM_ORDER, moved.map { it.key })
                        accounts = moved
                    },
                ) { Text("↑") }
                TextButton(
                    enabled = index < accounts.lastIndex,
                    onClick = {
                        val moved = accounts.toMutableList()
                        val item = moved.removeAt(index)
                        moved.add(index + 1, item)
                        app.settings.setOrderedList(Settings.SIM_ORDER, moved.map { it.key })
                        accounts = moved
                    },
                ) { Text("↓") }
            }
            val simPalette = listOf(null, 0xFF2196F3L, 0xFF4CAF50L, 0xFFFF9800L, 0xFF9C27B0L, 0xFFE91E63L)
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.sim_color_label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                simPalette.forEach { hex ->
                    val active = sim.color == hex
                    Surface(
                        modifier = Modifier.size(20.dp).clickable {
                            app.settings.set(Settings.SIM_COLOR_PREFIX + sim.key, hex?.toString().orEmpty())
                            accounts = Dialer(context).accounts()
                        },
                        shape = androidx.compose.foundation.shape.CircleShape,
                        color = hex?.let { androidx.compose.ui.graphics.Color(it.toULong() or 0xFF000000uL) } ?: MaterialTheme.colorScheme.surfaceVariant,
                        border = if (active) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface) else null,
                    ) {}
                }
            }
        }
        renaming?.let { target ->
            AlertDialog(
                onDismissRequest = { renaming = null },
                title = { Text(stringResource(R.string.sim_rename_title)) },
                text = {
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.sim_rename_hint)) },
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        app.settings.set(Settings.SIM_LABEL_PREFIX + target.key, renameDraft.trim())
                        accounts = Dialer(context).accounts()
                        renaming = null
                    }) { Text(stringResource(R.string.save)) }
                },
                dismissButton = {
                    TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }

    Switched(app, R.string.ask_sim, Settings.ASK_SIM)
    var quietOn by remember { mutableStateOf(app.settings.on(Settings.AGENT_QUIET_ON)) }
    var quietFrom by remember { mutableStateOf(app.settings.text(Settings.AGENT_QUIET_FROM, "1320").toIntOrNull() ?: 1320) }
    var quietUntil by remember { mutableStateOf(app.settings.text(Settings.AGENT_QUIET_UNTIL, "420").toIntOrNull() ?: 420) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.agent_quiet_on), Modifier.weight(1f))
        Switch(quietOn, {
            quietOn = it
            app.settings.set(Settings.AGENT_QUIET_ON, it)
        })
    }
    if (quietOn) {
        fun pickQuiet(now: Int, done: (Int) -> Unit) = TimePickerDialog(
            context,
            { _, hour, minute -> done(hour * 60 + minute) },
            now / 60,
            now % 60,
            DateFormat.is24HourFormat(context),
        ).show()
        Row {
            TextButton({
                pickQuiet(quietFrom) {
                    quietFrom = it
                    app.settings.set(Settings.AGENT_QUIET_FROM, it.toString())
                }
            }) { Text(stringResource(R.string.from_time, clock(quietFrom))) }
            TextButton({
                pickQuiet(quietUntil) {
                    quietUntil = it
                    app.settings.set(Settings.AGENT_QUIET_UNTIL, it.toString())
                }
            }) { Text(stringResource(R.string.until_time, clock(quietUntil))) }
        }
    }
    Text(stringResource(R.string.agent_quiet_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.ring_picture))
    PicturePart(app, null)
    var carrier by remember { mutableStateOf(app.settings.on(Settings.CARRIER_VOICEMAIL)) }
    val scope = rememberCoroutineScope()
    val sms = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.carrier_voicemail), Modifier.weight(1f))
        Switch(carrier, {
            carrier = it
            app.settings.set(Settings.CARRIER_VOICEMAIL, it)
            if (it && context.checkSelfPermission(android.Manifest.permission.SEND_SMS) != android.content.pm.PackageManager.PERMISSION_GRANTED) sms.launch(android.Manifest.permission.SEND_SMS)
            scope.launch(Dispatchers.IO) { runCatching { Dialer(context).sims().forEach { sim -> if (it) app.carrier.begin(sim) else app.carrier.end(sim) } }.onFailure { wrong -> app.settings.set(CarrierVoicemail.STATE, wrong.message.orEmpty()) }; app.carrier.plan(false) }
        })
    }
    val state by produceState("", carrier) { while (carrier) { value = app.settings.text(CarrierVoicemail.STATE); kotlinx.coroutines.delay(1_500) }; value = "" }
    Text(stringResource(R.string.carrier_voicemail_text) + if (state.isEmpty()) "" else "\n" + state, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    var declineReplies by remember { mutableStateOf(app.settings.text(Settings.DECLINE_REPLIES)) }
    OutlinedTextField(
        value = declineReplies,
        onValueChange = {
            declineReplies = it
            app.settings.set(Settings.DECLINE_REPLIES, it)
        },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        label = { Text(stringResource(R.string.decline_replies_label)) },
        supportingText = { Text(stringResource(R.string.decline_replies_help)) },
        minLines = 2,
        maxLines = 4,
    )
    var showSpeedDial by remember { mutableStateOf(false) }
    var blockImportResult by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
        OutlinedButton(onClick = { showSpeedDial = true }) { Text(stringResource(R.string.speed_dial_title)) }
        OutlinedButton(onClick = {
            scope.launch(Dispatchers.IO) {
                val imported = runCatching {
                    val uri = android.provider.BlockedNumberContract.BlockedNumbers.CONTENT_URI
                    val existing = app.data.blocks().map { Numbers.clean(it.second.number) }.toSet()
                    var count = 0
                    context.contentResolver.query(uri, arrayOf(android.provider.BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER), null, null, null)?.use { c ->
                        while (c.moveToNext()) {
                            val num = c.getString(0).orEmpty().trim()
                            if (num.isNotEmpty() && Numbers.clean(num) !in existing) {
                                app.data.block(BlockEntry(num, Match.EXACT))
                                count++
                            }
                        }
                    }
                    count
                }.getOrDefault(-1)
                blockImportResult = if (imported < 0) systemBlocksUnavailable
                else systemBlocksImported.format(imported)
            }
        }) { Text(stringResource(R.string.import_system_blocks)) }
    }
    if (blockImportResult.isNotEmpty()) {
        Text(blockImportResult, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (showSpeedDial) {
        AlertDialog(
            onDismissRequest = { showSpeedDial = false },
            title = { Text(stringResource(R.string.speed_dial_title)) },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (digit in '2'..'9') {
                        var value by remember(digit) { mutableStateOf(app.settings.text(Settings.SPEED_DIAL_PREFIX + digit)) }
                        OutlinedTextField(
                            value = value,
                            onValueChange = {
                                value = it
                                app.settings.set(Settings.SPEED_DIAL_PREFIX + digit, it.trim())
                            },
                            singleLine = true,
                            label = { Text(stringResource(R.string.speed_dial_key, digit.toString())) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = { TextButton({ showSpeedDial = false }) { Text(stringResource(R.string.done)) } },
        )
    }
    var showStats by remember { mutableStateOf(false) }
    var spamKeepDays by remember { mutableStateOf(app.settings.text(Settings.SPAM_KEEP_DAYS, "30")) }
    OutlinedTextField(
        value = spamKeepDays,
        onValueChange = { raw ->
            val digits = raw.filter { it in '0'..'9' }.take(4)
            spamKeepDays = digits
            app.settings.set(Settings.SPAM_KEEP_DAYS, digits.ifEmpty { "0" })
        },
        singleLine = true,
        label = { Text(stringResource(R.string.spam_keep_days)) },
        supportingText = { Text(stringResource(R.string.spam_keep_days_help)) },
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    OutlinedButton(onClick = { showStats = true }, modifier = Modifier.padding(top = 4.dp)) {
        Text(stringResource(R.string.call_stats_button))
    }
    if (showStats) {
        val logs by loaded(emptyList<dev.k80.noir.dialer.data.LoggedCall>(), showStats) { dev.k80.noir.dialer.data.CallLogs(context).newest(500) }
        val spamCount by loaded(0, showStats) { app.data.talks().count { it.ending == dev.k80.noir.dialer.agent.Ending.SPAM || it.ending == dev.k80.noir.dialer.agent.Ending.SILENT } }
        val simLabels = remember { Dialer(context).simLabels(onlyWhenMultiple = false) }
        AlertDialog(
            onDismissRequest = { showStats = false },
            title = { Text(stringResource(R.string.call_stats_title)) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val grouped = logs.groupBy { simLabels[it.account] ?: "Primary" }
                    for ((simName, rows) in grouped) {
                        val totalSec = rows.sumOf { it.seconds }
                        val missed = rows.count { it.type == android.provider.CallLog.Calls.MISSED_TYPE }
                        Text(
                            "$simName: ${rows.size} calls · $missed missed · ${totalSec / 60}m talk",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(
                        stringResource(R.string.call_stats_spam, spamCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = { TextButton({ showStats = false }) { Text(stringResource(R.string.done)) } },
        )
    }
    var testNumber by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf("") }
    val exportBlocks = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching {
                val lines = buildList {
                    add("number,match")
                    app.data.blocks().forEach { add("${it.second.number},${it.second.match.name}") }
                }
                context.contentResolver.openOutputStream(uri)?.use { it.write(lines.joinToString("\n").toByteArray()) }
            }
        }
    }
    OutlinedTextField(
        value = testNumber,
        onValueChange = { testNumber = it },
        singleLine = true,
        label = { Text(stringResource(R.string.rule_tester_label)) },
        trailingIcon = {
            if (testNumber.isNotBlank()) TextButton(onClick = {
                scope.launch(Dispatchers.IO) {
                    val blocks = app.data.blocks().map { it.second }
                    val allowed = app.data.allowed().toSet()
                    val clean = Numbers.clean(testNumber)
                    val matched = blocks.any { b ->
                        when (b.match) {
                            Match.EXACT -> clean == Numbers.clean(b.number)
                            Match.RELAXED -> Numbers.relaxed(clean, b.number)
                            Match.STARTS -> clean.startsWith(Numbers.clean(b.number))
                            Match.REGEX -> BlockEntry.matchesRegex(b.number, testNumber)
                        }
                    }
                    testResult = when {
                        clean in allowed -> ruleAllowed
                        matched -> ruleBlocked
                        app.spam.lists(clean) -> ruleSpam
                        else -> ruleNormal
                    }
                }
            }) { Text(stringResource(R.string.rule_tester_run)) }
        },
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    if (testResult.isNotEmpty()) Text(testResult, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    OutlinedButton(onClick = { exportBlocks.launch("noir-blocks.csv") }, modifier = Modifier.padding(top = 4.dp)) {
        Text(stringResource(R.string.export_blocks))
    }
    OutlinedButton(onClick = { showForwarding = true }, modifier = Modifier.padding(top = 4.dp)) {
        Text(stringResource(R.string.forwarding_button))
    }
    if (showForwarding) ForwardingDialog(onDismiss = { showForwarding = false })

    Title(R.string.contacts_sync_title)
    var syncEnabled by remember { mutableStateOf(app.settings.on(Settings.SYNC_GOOGLE_CONTACTS)) }
    var syncStatus by remember { mutableStateOf("") }
    var lastSync by remember { mutableStateOf(dev.k80.noir.dialer.data.ContactsSync.lastSyncLabel(context)) }
    val provider = remember { dev.k80.noir.dialer.data.ContactsSync.provider(context) }
    val providerLabel = stringResource(
        when (provider) {
            dev.k80.noir.dialer.data.GoogleProvider.MICROG -> R.string.contacts_sync_provider_microg
            dev.k80.noir.dialer.data.GoogleProvider.GOOGLE -> R.string.contacts_sync_provider_google
            dev.k80.noir.dialer.data.GoogleProvider.NONE -> R.string.contacts_sync_provider_none
        }
    )
    Text(stringResource(R.string.contacts_sync_provider, providerLabel), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.contacts_sync_toggle), Modifier.weight(1f))
        Switch(syncEnabled, { desired ->
            syncEnabled = desired
            app.settings.set(Settings.SYNC_GOOGLE_CONTACTS, desired)
            val changed = dev.k80.noir.dialer.data.ContactsSync.setGoogleAutoSync(context, desired)
            if (desired) {
                val requested = dev.k80.noir.dialer.data.ContactsSync.syncNow(context, onlyGoogle = true)
                lastSync = dev.k80.noir.dialer.data.ContactsSync.lastSyncLabel(context)
                syncStatus = if (requested > 0 || changed > 0) syncRequested.format(requested)
                    else syncNoAccount
            } else {
                syncStatus = ""
            }
        })
    }
    Text(stringResource(R.string.contacts_sync_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (lastSync.isNotEmpty()) {
        Text(stringResource(R.string.contacts_sync_last, lastSync), style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            val requested = dev.k80.noir.dialer.data.ContactsSync.syncNow(context, onlyGoogle = false)
            lastSync = dev.k80.noir.dialer.data.ContactsSync.lastSyncLabel(context)
            syncStatus = if (requested > 0) syncRequested.format(requested)
                else syncNoAccount
        }) { Text(stringResource(R.string.contacts_sync_now)) }
        TextButton(onClick = { dev.k80.noir.dialer.data.ContactsSync.openSyncSettings(context) }) {
            Text(stringResource(R.string.contacts_sync_settings))
        }
    }
    if (syncStatus.isNotEmpty()) Text(syncStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}

/** Chooses what is seen while it rings, for one number or for everybody. */
@Composable
fun PicturePart(app: PhoneApp, number: String?) {
    val scope = rememberCoroutineScope()
    var has by remember(number) { mutableStateOf(app.pictures.has(number)) }
    var problem by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { place ->
        if (place != null) scope.launch { problem = !withContext(Dispatchers.IO) { app.pictures.set(number, place) }; has = app.pictures.has(number) }
    }
    Row {
        OutlinedButton({ pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }) { Text(stringResource(if (has) R.string.picture_change else R.string.picture_choose)) }
        if (has) TextButton({ app.pictures.remove(number); has = false }) { Text(stringResource(R.string.delete)) }
    }
    if (problem) Text(stringResource(R.string.picture_problem), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun matchName(match: Match) = stringResource(when (match) { Match.EXACT -> R.string.match_exact; Match.RELAXED -> R.string.match_relaxed; Match.STARTS -> R.string.match_starts; Match.REGEX -> R.string.match_regex })

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlockRow(entry: BlockEntry, save: (BlockEntry) -> Unit, remove: () -> Unit) {
    val context = LocalContext.current
    val language = LocalConfiguration.current.locales[0]
    val plan = entry.schedule
    Entry(entry.number, matchName(entry.match), remove)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.only_at_times), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Switch(plan != null, { save(entry.copy(schedule = if (it) Schedule(from = 22 * 60, until = 7 * 60) else null)) })
    }
    if (plan != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (day in DayOfWeek.entries) FilterChip(day in plan.days, { save(entry.copy(schedule = plan.copy(days = if (day in plan.days) plan.days - day else plan.days + day))) }, { Text(day.getDisplayName(TextStyle.SHORT, language)) })
        }
        fun pick(now: Int, done: (Int) -> Unit) = TimePickerDialog(context, { _, hour, minute -> done(hour * 60 + minute) }, now / 60, now % 60, DateFormat.is24HourFormat(context)).show()
        Row {
            TextButton({ pick(plan.from) { save(entry.copy(schedule = plan.copy(from = it))) } }) { Text(stringResource(R.string.from_time, clock(plan.from))) }
            TextButton({ pick(plan.until) { save(entry.copy(schedule = plan.copy(until = it))) } }) { Text(stringResource(R.string.until_time, clock(plan.until))) }
        }
    }
}

@Composable
private fun PlansPart(app: PhoneApp, change: Int, scope: CoroutineScope) {
    val context = LocalContext.current
    val accounts = remember { Dialer(context).accounts() }
    val plans by loaded(emptyList(), change) { app.data.plans() }
    Text(stringResource(R.string.dial_plans_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (accounts.size > 1) {
        var account by remember { mutableStateOf(accounts.first()) }
        Choice(accounts, account, { it.name }) { account = it }
        AddNumber(R.string.number_starts) { scope.launch(Dispatchers.IO) { app.data.plan(DialPlan(it, Match.STARTS, account.key)) } }
    }
    for ((id, plan) in plans) Entry(plan.number, accounts.firstOrNull { it.key == plan.account }?.name ?: stringResource(R.string.sim_missing)) { scope.launch(Dispatchers.IO) { app.data.removePlan(id) } }
}
