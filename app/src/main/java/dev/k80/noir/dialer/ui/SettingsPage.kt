package dev.k80.noir.dialer.ui

import android.app.TimePickerDialog
import android.content.Intent
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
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
        val open = part
        Column(Modifier.fillMaxSize()) {
        PageTitle(stringResource(open?.title ?: R.string.settings), if (open == null) null else ({ part = null }))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(10.dp)) {
            when (open) {
                null -> {
                    for ((title, items) in GROUPS) {
                        Title(title)
                        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Column {
                                for (item in items) ListItem(
                                    { Text(stringResource(item.title)) }, Modifier.clickable { part = item }, supportingContent = { Text(stringResource(item.about)) },
                                    leadingContent = { Icon(painterResource(item.icon), null, tint = MaterialTheme.colorScheme.primary) },
                                    trailingContent = { Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp)) },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                )
                            }
                        }
                    }
                    Text(stringResource(R.string.experimental) + ". " + stringResource(R.string.experimental_text), Modifier.padding(4.dp, 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                Part.LOOK -> LookPart(look, onLook)
            }
        }
        }
    }
}

internal enum class Part(val title: Int, val about: Int, val icon: Int) {
    CALLING(R.string.calling_part, R.string.about_calling, R.drawable.ic_call), BLOCKING(R.string.blocking, R.string.about_blocking, R.drawable.ic_blocked),
    PLANS(R.string.dial_plans, R.string.about_plans, R.drawable.ic_sim), SIP(R.string.sip, R.string.about_sip, R.drawable.ic_globe),
    AGENT(R.string.agent, R.string.about_agent, R.drawable.ic_agent), RECORDING(R.string.recording, R.string.about_recording, R.drawable.ic_record), UPLOADS(R.string.uploads, R.string.about_uploads, R.drawable.ic_upload),
    LOOK(R.string.look, R.string.about_look, R.drawable.ic_palette), BACKUP(R.string.backup, R.string.about_backup, R.drawable.ic_lock), HOME(R.string.home_page, R.string.about_home, R.drawable.ic_home),
    ABOUT(R.string.about, R.string.about_about, R.drawable.ic_info),
}

private val GROUPS = listOf(
    R.string.settings_calls to listOf(Part.CALLING, Part.BLOCKING, Part.PLANS, Part.SIP),
    R.string.settings_agent to listOf(Part.AGENT, Part.RECORDING, Part.UPLOADS),
    R.string.settings_app to listOf(Part.LOOK, Part.BACKUP, Part.HOME, Part.ABOUT),
)

/** Every palette shows its own colors, so that nobody has to try them all. */
@Composable
private fun LookPart(look: Look, onLook: (Look) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    for (item in Look.entries) Surface(
        { onLook(item) }, Modifier.fillMaxWidth().semantics { selected = item == look }, shape = RoundedCornerShape(16.dp), color = Color(item.back), contentColor = Color(item.text),
        border = BorderStroke(if (item == look) 3.dp else 1.dp, Color(if (item == look) item.accent else item.border)),
    ) {
        Row(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(item.name.lowercase().replaceFirstChar(Char::uppercase), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            for (color in listOf(item.surface, item.accent, item.second)) Box(Modifier.size(22.dp).clip(CircleShape).background(Color(color)).border(1.dp, Color(item.border), CircleShape))
        }
    }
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
    // The whole row can be tapped, not only the small switch.
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, role = Role.Switch) { on = it; app.settings.set(key, it) }, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(text), Modifier.weight(1f).padding(end = 12.dp))
        Switch(on, null)
    }
}

@Composable
internal fun <T> Saved(app: PhoneApp, key: String, all: List<Pair<String, T>>, usual: String, name: @Composable (T) -> String) {
    var value by remember { mutableStateOf(app.settings.text(key, usual)) }
    Choice(all, all.firstOrNull { it.first == value } ?: all.first(), { name(it.second) }) { value = it.first; app.settings.set(key, it.first) }
}

/** A list of numbers that is kept in the settings. */
@Composable
internal fun NumberList(app: PhoneApp, title: Int, key: String) {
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

@OptIn(ExperimentalLayoutApi::class)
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
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    Title(R.string.record_whom)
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
    Title(R.string.section_sound)
    Text(stringResource(R.string.format))
    Saved(app, CallRecorder.FORMAT, listOf("m4a" to R.string.format_small, CallRecorder.WAV to R.string.format_wav), "m4a") { stringResource(it) }
    Text(stringResource(R.string.quality))
    Saved(app, CallRecorder.RATE, listOf("8000", "16000", "48000").map { it to it.toInt() / 1000 }, "16000") { "$it kHz" }
    Text(stringResource(R.string.gain))
    Saved(app, CallRecorder.GAIN, listOf("0", "3", "6", "10", "15").map { it to it }, "0") { "+$it dB" }
    Title(R.string.section_after)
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

internal fun clock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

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

    Title(R.string.suspects)
    Text(stringResource(R.string.suspects_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Switched(app, R.string.suspect_waves, Settings.WAVES)
    Switched(app, R.string.suspect_neighbours, Settings.NEIGHBOURS)
    NumberList(app, R.string.own_numbers, Settings.OWN_NUMBERS)
    Switched(app, R.string.suspect_twice, Settings.TWICE)
    Switched(app, R.string.suspects_block, Settings.SUSPECTS_BLOCK)
    val blocks by loaded(emptyList(), change) { app.data.blocks() }
    var match by rememberSaveable { mutableStateOf(Match.RELAXED) }
    Title(R.string.block_list)
    Choice(Match.entries, match, { matchName(it) }) { match = it }
    AddNumber(R.string.block_number) { scope.launch(Dispatchers.IO) { app.data.block(BlockEntry(it, match)) } }
    for ((id, entry) in blocks) BlockRow(entry, { scope.launch(Dispatchers.IO) { app.data.block(it, id) } }) { scope.launch(Dispatchers.IO) { app.data.unblock(id) } }
    val allowed by loaded(emptyList(), change) { app.data.allowed() }
    AddNumber(R.string.never_block) { scope.launch(Dispatchers.IO) { app.data.allow(it) } }
    for (number in allowed) Entry(number, "") { scope.launch(Dispatchers.IO) { app.data.disallow(number) } }
    Title(R.string.section_tools)
    BlockTools(app)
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
