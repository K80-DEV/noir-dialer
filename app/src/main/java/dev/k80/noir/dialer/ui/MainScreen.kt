package dev.k80.noir.dialer.ui

import android.app.role.RoleManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.k80.noir.dialer.data.Seen
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Tab(val label: Int, val icon: Int) {
    KEYS(R.string.keypad, R.drawable.ic_keys), RECENT(R.string.recents, R.drawable.ic_recent), PEOPLE(R.string.contacts, R.drawable.ic_person),
    MESSAGES(R.string.messages, R.drawable.ic_messages), SETTINGS(R.string.settings, R.drawable.ic_settings),
}

@Composable
fun <T> loaded(start: T, vararg keys: Any?, read: () -> T): State<T> = produceState(start, *keys) { value = withContext(Dispatchers.IO) { read() } }

/** Runs [done] when the user goes to another page or leaves the app while [shown]. */
@Composable
private fun WhenLeft(shown: Boolean, done: () -> Unit) {
    val now by rememberUpdatedState(done)
    val life = LocalLifecycleOwner.current.lifecycle
    if (shown) DisposableEffect(life) {
        val watch = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) now() }
        life.addObserver(watch)
        onDispose {
            life.removeObserver(watch)
            // Whoever left the app before has not seen what came since.
            if (life.currentState.isAtLeast(Lifecycle.State.STARTED)) now()
        }
    }
}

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
    val unread by loaded(emptyList(), change) { app.data.unreadTalks() }
    val seen = remember { Seen(app.settings) }
    var looked by remember { mutableIntStateOf(0) }
    val unreadTalks = remember(unread, looked) { seen.messages(unread) }
    val recentMissed = remember(recent, looked) { seen.missed(recent.orEmpty().map { it.first }) }
    WhenLeft(tab == Tab.RECENT) {
        recent?.let { rows -> seen.sawCalls(rows.map { it.first }); app.notifier.seen("missed"); looked++ }
    }
    WhenLeft(tab == Tab.MESSAGES && !sounds) { seen.sawMessages(unread); app.notifier.seen("message"); looked++ }
    Scaffold(bottomBar = {
        NavigationBar {
            for (item in Tab.entries) {
                val badgeCount = when (item) {
                    Tab.RECENT -> recentMissed
                    Tab.MESSAGES -> unreadTalks
                    else -> 0
                }
                NavigationBarItem(
                    tab == item,
                    { tab = item },
                    {
                        if (badgeCount > 0) {
                            BadgedBox(badge = { Badge { Text(if (badgeCount > 99) "99+" else "$badgeCount") } }) {
                                Icon(painterResource(item.icon), null)
                            }
                        } else {
                            Icon(painterResource(item.icon), null)
                        }
                    },
                    label = { Text(stringResource(item.label), maxLines = 1) },
                )
            }
        }
    }) { space ->
        Box(Modifier.padding(space).fillMaxSize(), Alignment.TopCenter) { Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            val main = remember(refresh) { holds(RoleManager.ROLE_DIALER) }
            if (!main) Setup(R.string.make_default) { askRole(RoleManager.ROLE_DIALER) }
            else if (remember(refresh) { !holds(RoleManager.ROLE_CALL_SCREENING) }) Setup(R.string.make_screening) { askRole(RoleManager.ROLE_CALL_SCREENING) }
            val mismatch = remember(refresh) { dev.k80.noir.dialer.record.HelperLink.versionMismatch(context) }
            if (mismatch != null) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.helper_version_mismatch, mismatch.first, mismatch.second),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { tab = Tab.SETTINGS }) { Text(stringResource(R.string.open_settings)) }
                    }
                }
            }
            when (tab) {
                Tab.KEYS -> {
                    val accounts = remember(refresh, change, tab) { dialer.accounts() }
                    val defaultName = accounts.firstOrNull { it.key == app.settings.text(Settings.DEFAULT_SIM) }?.name
                    Keys(typed, onTyped, { dialer.voicemail() }, call, accounts.size > 1, defaultName, pickSim, app, refresh)
                }
                Tab.RECENT -> Recents(app, recent, call) { chosen = it }
                Tab.PEOPLE -> Contacts(app, refresh, call) { chosen = it }
                Tab.MESSAGES -> {
                    PageTitle(stringResource(R.string.messages))
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        SegmentedButton(!sounds, { sounds = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text(stringResource(R.string.agent)) }
                        SegmentedButton(sounds, { sounds = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text(stringResource(R.string.recordings)) }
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
