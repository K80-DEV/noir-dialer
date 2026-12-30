package dev.k80.noir.dialer.ui

import android.app.role.RoleManager
import android.provider.CallLog
import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.data.LoggedCall
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.Numbers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Tab(val label: Int, val icon: Int) {
    KEYS(R.string.keypad, R.drawable.ic_keys), RECENT(R.string.recents, R.drawable.ic_recent), PEOPLE(R.string.contacts, R.drawable.ic_person),
    MESSAGES(R.string.messages, R.drawable.ic_messages), SETTINGS(R.string.settings, R.drawable.ic_settings),
}

@Composable
fun <T> loaded(start: T, vararg keys: Any?, read: () -> T): State<T> = produceState(start, *keys) { value = withContext(Dispatchers.IO) { read() } }

@Composable
fun MainScreen(app: PhoneApp, messages: Int, typed: String, onTyped: (String) -> Unit, refresh: Int, look: Look, onLook: (Look) -> Unit, holds: (String) -> Boolean, askRole: (String) -> Unit, openKeypad: Int = 0, openUpdates: Int = 0, askPermissions: () -> Unit) {
    val context = LocalContext.current
    val dialer = remember { Dialer(context) }
    var tab by rememberSaveable { mutableStateOf(Tab.KEYS) }
    var sounds by rememberSaveable { mutableStateOf(!app.settings.on(Settings.AGENT_ON)) }
    LaunchedEffect(openKeypad) { if (openKeypad > 0) { tab = Tab.KEYS; sounds = false } }
    LaunchedEffect(messages) { if (messages > 0) { tab = Tab.MESSAGES; sounds = false } }
    val change by app.data.version.collectAsState()
    // Read as soon as the app opens, not only when somebody goes to the list.
    val recent by loaded(app.recent.last, refresh, change) { app.recent.read() }
    var ask by rememberSaveable { mutableStateOf("") }
    fun place(number: String, account: Dialer.Account? = null) { if (!dialer.call(number, account)) askPermissions() }
    val call: (String) -> Unit = { number ->
        val accounts = dialer.accounts()
        val hasDefault = app.settings.text(Settings.DEFAULT_SIM).let { key -> key.isNotEmpty() && accounts.any { it.key == key } }
        if (app.settings.on(Settings.ASK_SIM) && !hasDefault && !dialer.emergency(number) && accounts.size > 1) ask = number
        else place(number)
    }
    val pickSim: (String) -> Unit = { number ->
        if (dialer.accounts().size > 1 && !dialer.emergency(number)) ask = number else place(number)
    }
    if (ask.isNotEmpty()) {
        val accounts = dialer.accounts()
        val defaultKey = app.settings.text(Settings.DEFAULT_SIM)
        SimPickerDialog(
            accounts = accounts,
            defaultKey = defaultKey,
            numberLabel = ask,
            onDismiss = { ask = "" },
            onConfirm = { sim ->
                val number = ask
                ask = ""
                place(number, sim)
            },
        )
    }
    var chosen by rememberSaveable { mutableStateOf("") }
    if (chosen.isNotEmpty()) NumberSheet(app, chosen, change, call, onPickSim = pickSim) { chosen = "" }
    LaunchedEffect(typed) { if (typed.isNotEmpty()) tab = Tab.KEYS }
    LaunchedEffect(openUpdates) { if (openUpdates > 0) tab = Tab.SETTINGS }
    Scaffold(bottomBar = {
        NavigationBar { for (item in Tab.entries) NavigationBarItem(tab == item, { tab = item }, { Icon(painterResource(item.icon), null) }, label = { Text(stringResource(item.label), maxLines = 1) }) }
    }) { space ->
        Box(Modifier.padding(space).fillMaxSize(), Alignment.TopCenter) { Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            val main = remember(refresh) { holds(RoleManager.ROLE_DIALER) }
            if (!main) Setup(R.string.make_default) { askRole(RoleManager.ROLE_DIALER) }
            else if (remember(refresh) { !holds(RoleManager.ROLE_CALL_SCREENING) }) Setup(R.string.make_screening) { askRole(RoleManager.ROLE_CALL_SCREENING) }
            when (tab) {
                Tab.KEYS -> {
                    val accounts = remember(refresh, change, tab) { dialer.accounts() }
                    val defaultName = accounts.firstOrNull { it.key == app.settings.text(Settings.DEFAULT_SIM) }?.name
                    Keys(typed, onTyped, { dialer.voicemail() }, call, accounts.size > 1, defaultName, pickSim)
                }
                Tab.RECENT -> Recents(recent, call) { chosen = it }
                Tab.PEOPLE -> Contacts(app, refresh, call) { chosen = it }
                Tab.MESSAGES -> {
                    Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                        FilterChip(!sounds, { sounds = false }, { Text(stringResource(R.string.agent)) })
                        FilterChip(sounds, { sounds = true }, { Text(stringResource(R.string.recordings)) })
                    }
                    if (sounds) RecordingsPage(app, change) else MessagesPage(app, change, call)
                }
                Tab.SETTINGS -> SettingsPage(app, change, look, updatesRequest = openUpdates, onLook = onLook)
            }
        } }
    }
}

@Composable
private fun Setup(text: Int, onClick: () -> Unit) = Card(Modifier.fillMaxWidth().padding(12.dp)) {
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(R.string.experimental), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.experimental_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick, Modifier.padding(top = 8.dp)) { Text(stringResource(text)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.Keys(
    typed: String,
    onTyped: (String) -> Unit,
    voicemail: () -> Unit,
    call: (String) -> Unit,
    multiSim: Boolean = false,
    defaultSimName: String? = null,
    onPickSim: (String) -> Unit = call,
) = Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 420.dp).weight(1f)) {
    Spacer(Modifier.weight(1f))
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(typed, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.StartEllipsis)
        if (typed.isNotEmpty()) TextButton({ onTyped(typed.dropLast(1)) }) { Text("⌫", style = MaterialTheme.typography.titleLarge) }
    }
    val letters = listOf("", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ", "", "+", "")
    for (row in 0..3) Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
        for (column in 0..2) {
            val index = row * 3 + column
            val sign = "123456789*0#"[index]
            Column(
                Modifier.size(96.dp, 68.dp).combinedClickable(onLongClick = {
                    when (sign) { '0' -> onTyped("$typed+"); '1' -> if (typed.isEmpty()) voicemail() else onTyped(typed + sign); else -> onTyped(typed + sign) }
                }) { onTyped(typed + sign) }, Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                Text("$sign", style = MaterialTheme.typography.headlineMedium)
                Text(letters[index], style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Row(
        Modifier.align(Alignment.CenterHorizontally).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            color = if (typed.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (typed.isNotEmpty()) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            shape = ButtonDefaults.shape,
            modifier = Modifier
                .height(56.dp)
                .combinedClickable(
                    enabled = typed.isNotEmpty(),
                    onClick = { call(typed) },
                    onLongClick = { if (multiSim) onPickSim(typed) else call(typed) },
                ),
        ) {
            Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_call), null)
                Text(stringResource(R.string.call), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
        if (multiSim) {
            OutlinedButton(
                onClick = { if (typed.isNotEmpty()) onPickSim(typed) },
                enabled = typed.isNotEmpty(),
                modifier = Modifier.height(56.dp),
            ) {
                Text(
                    defaultSimName?.ifBlank { stringResource(R.string.sim_choose_short) } ?: stringResource(R.string.sim_choose_short),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Line(title: String, below: String, red: Boolean = false, onClick: () -> Unit, end: @Composable () -> Unit = {}) = ListItem(
    { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (red) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) },
    Modifier.clickable(onClick = onClick), supportingContent = { Text(below, maxLines = 2, overflow = TextOverflow.Ellipsis) }, trailingContent = end,
)

@Composable
private fun Empty(text: Int) = Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
private fun Recents(rows: List<Pair<LoggedCall, String>>?, call: (String) -> Unit, more: (String) -> Unit) {
    if (rows == null) return
    if (rows.isEmpty()) return Empty(R.string.no_calls)
    val context = LocalContext.current
    val simLabels = remember { Dialer(context).simLabels(onlyWhenMultiple = true) }
    LazyColumn {
        items(rows, { it.first.id }) { (item, name) ->
            val missed = item.type == CallLog.Calls.MISSED_TYPE
            val kind = stringResource(when (item.type) {
                CallLog.Calls.MISSED_TYPE -> R.string.missed
                CallLog.Calls.OUTGOING_TYPE -> R.string.outgoing
                CallLog.Calls.BLOCKED_TYPE -> R.string.blocked
                CallLog.Calls.REJECTED_TYPE -> R.string.declined
                CallLog.Calls.VOICEMAIL_TYPE -> R.string.voicemail
                else -> R.string.incoming
            })
            val time = DateUtils.getRelativeTimeSpanString(item.at).toString()
            val simLabel = if (item.app.isEmpty() && item.account.isNotEmpty()) simLabels[item.account] else null
            Line(name.ifEmpty { stringResource(R.string.hidden_number) }, listOfNotNull(item.app.takeIf { it.isNotEmpty() }, simLabel, kind, time, duration(item.seconds).takeIf { item.seconds > 0 }).joinToString(" · "), missed, { if (item.number.isNotEmpty()) call(item.number) }) { if (item.number.isNotEmpty()) TextButton({ more(item.number) }) { Text(stringResource(R.string.more)) } }
        }
    }
}

@Composable
private fun Contacts(app: PhoneApp, refresh: Int, call: (String) -> Unit, more: (String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val people by loaded(emptyList(), refresh) { app.people.all().sortedByDescending { it.starred } }
    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(12.dp), label = { Text(stringResource(R.string.search)) }, singleLine = true)
    val digits = Numbers.clean(search)
    val found = remember(people, search) { people.filter { it.name.contains(search.trim(), true) || digits.length > 2 && digits in Numbers.clean(it.number) } }
    if (found.isEmpty()) return Empty(R.string.no_contacts)
    LazyColumn { items(found, { "${it.id} ${it.number}" }) { Line((if (it.starred) "★ " else "") + it.name, it.number, onClick = { call(it.number) }) { TextButton({ more(it.number) }) { Text(stringResource(R.string.more)) } } } }
}
