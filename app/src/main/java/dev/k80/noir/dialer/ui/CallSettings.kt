package dev.k80.noir.dialer.ui

import android.app.TimePickerDialog
import android.content.Intent
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Announcer
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.data.ContactsSync
import dev.k80.noir.dialer.data.GoogleProvider
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.BlockEntry
import dev.k80.noir.dialer.rules.Match
import dev.k80.noir.dialer.rules.Numbers
import dev.k80.noir.dialer.voicemail.CarrierVoicemail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CallingPart(app: PhoneApp) {
    val context = LocalContext.current
    Title(R.string.section_ringing)
    Text(stringResource(R.string.announce))
    Saved(app, Settings.ANNOUNCE, listOf(Announcer.OFF to R.string.announce_off, Announcer.HEADPHONES to R.string.announce_headphones, Announcer.ALWAYS to R.string.announce_always), Announcer.OFF) { stringResource(it) }
    NumberList(app, R.string.ring_always_list, Settings.RING_ALWAYS)
    Text(stringResource(R.string.ring_picture))
    PicturePart(app, null)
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

    Title(R.string.section_calling)
    Text(stringResource(R.string.redial))
    Saved(app, Settings.REDIAL, listOf(0, 3, 10, 30).map { "$it" to it }, "0") { if (it == 0) stringResource(R.string.announce_off) else stringResource(R.string.redial_times, it) }
    Saved(app, Settings.REDIAL_SECONDS, listOf(10, 30, 60, 300).map { "$it" to it }, "30") { stringResource(R.string.after_seconds, it) }
    Text(stringResource(R.string.call_waiting), Modifier.padding(top = 8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // The same codes with nearly every carrier. They only go to the keypad, the user sends them.
        for ((label, code) in listOf(R.string.call_waiting_check to "*#43#", R.string.call_waiting_on to "*43#", R.string.call_waiting_off to "#43#"))
            OutlinedButton({ runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.fromParts("tel", code, null))) } }) { Text(stringResource(label)) }
    }
    Text(stringResource(R.string.call_waiting_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    var showSpeedDial by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { showSpeedDial = true }) { Text(stringResource(R.string.speed_dial_title)) }
        OutlinedButton(onClick = { showStats = true }) { Text(stringResource(R.string.call_stats_button)) }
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
    Switched(app, R.string.ask_sim, Settings.ASK_SIM)
    SimPart(app)
    Title(R.string.section_voicemail)
    VoicemailPart(app)
    SyncPart(app)
}

@Composable
private fun SimPart(app: PhoneApp) {
    val context = LocalContext.current
    var accounts by remember { mutableStateOf(Dialer(context).accounts()) }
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
                    val dotColor = sim.color?.let { Color(it) }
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
                        shape = CircleShape,
                        color = hex?.let { Color(it) } ?: MaterialTheme.colorScheme.surfaceVariant,
                        border = if (active) BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface) else null,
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
}

@Composable
private fun VoicemailPart(app: PhoneApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showForwarding by rememberSaveable { mutableStateOf(false) }
    var carrier by remember { mutableStateOf(app.settings.on(Settings.CARRIER_VOICEMAIL)) }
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
    OutlinedButton(onClick = { showForwarding = true }) { Text(stringResource(R.string.forwarding_button)) }
    if (showForwarding) ForwardingDialog(onDismiss = { showForwarding = false })
}

@Composable
private fun SyncPart(app: PhoneApp) {
    val context = LocalContext.current
    val syncRequested = stringResource(R.string.contacts_sync_requested)
    val syncNoAccount = stringResource(R.string.contacts_sync_no_account)
    Title(R.string.contacts_sync_title)
    var syncEnabled by remember { mutableStateOf(app.settings.on(Settings.SYNC_GOOGLE_CONTACTS)) }
    var syncStatus by remember { mutableStateOf("") }
    var lastSync by remember { mutableStateOf(ContactsSync.lastSyncLabel(context)) }
    val provider = remember { ContactsSync.provider(context) }
    val providerLabel = stringResource(
        when (provider) {
            GoogleProvider.MICROG -> R.string.contacts_sync_provider_microg
            GoogleProvider.GOOGLE -> R.string.contacts_sync_provider_google
            GoogleProvider.NONE -> R.string.contacts_sync_provider_none
        }
    )
    Text(stringResource(R.string.contacts_sync_provider, providerLabel), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.contacts_sync_toggle), Modifier.weight(1f))
        Switch(syncEnabled, { desired ->
            syncEnabled = desired
            app.settings.set(Settings.SYNC_GOOGLE_CONTACTS, desired)
            val changed = ContactsSync.setGoogleAutoSync(context, desired)
            if (desired) {
                val requested = ContactsSync.syncNow(context, onlyGoogle = true)
                lastSync = ContactsSync.lastSyncLabel(context)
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
            val requested = ContactsSync.syncNow(context, onlyGoogle = false)
            lastSync = ContactsSync.lastSyncLabel(context)
            syncStatus = if (requested > 0) syncRequested.format(requested)
                else syncNoAccount
        }) { Text(stringResource(R.string.contacts_sync_now)) }
        TextButton(onClick = { ContactsSync.openSyncSettings(context) }) {
            Text(stringResource(R.string.contacts_sync_settings))
        }
    }
    if (syncStatus.isNotEmpty()) Text(syncStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}

/** When the agent asks unknown callers first, even if it does not do so by day. */
@Composable
internal fun QuietPart(app: PhoneApp) {
    val context = LocalContext.current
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
}

/** Tools for the block list: from Android, into a file, and whether a number would get through. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BlockTools(app: PhoneApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val systemBlocksUnavailable = stringResource(R.string.system_blocks_unavailable)
    val systemBlocksImported = stringResource(R.string.system_blocks_imported)
    val ruleAllowed = stringResource(R.string.rule_tester_allowed)
    val ruleBlocked = stringResource(R.string.rule_tester_blocked)
    val ruleSpam = stringResource(R.string.rule_tester_spam)
    val ruleNormal = stringResource(R.string.rule_tester_normal)
    var blockImportResult by remember { mutableStateOf("") }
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
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        OutlinedButton(onClick = { exportBlocks.launch("noir-blocks.csv") }) { Text(stringResource(R.string.export_blocks)) }
    }
    if (blockImportResult.isNotEmpty()) {
        Text(blockImportResult, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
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
}
