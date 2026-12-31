package dev.k80.noir.dialer.ui

import android.provider.CallLog
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import dev.k80.noir.dialer.data.LoggedCall
import dev.k80.noir.dialer.data.Person
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.Numbers
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Incoming, missed and so on, or what the agent made of the call. */
@Composable
internal fun kindOf(item: LoggedCall): String {
    return when (item.agentEnding) {
        dev.k80.noir.dialer.agent.Ending.MESSAGE -> stringResource(R.string.recent_agent_message)
        dev.k80.noir.dialer.agent.Ending.SPAM -> stringResource(R.string.recent_agent_spam)
        dev.k80.noir.dialer.agent.Ending.NOT_ME -> stringResource(R.string.recent_agent_not_me)
        dev.k80.noir.dialer.agent.Ending.TAKEN -> stringResource(R.string.recent_agent_taken)
        dev.k80.noir.dialer.agent.Ending.CARRIER -> stringResource(R.string.recent_agent_carrier)
        dev.k80.noir.dialer.agent.Ending.SILENT,
        dev.k80.noir.dialer.agent.Ending.TROUBLE -> stringResource(R.string.recent_agent_screened)
        null -> stringResource(when (item.type) {
            CallLog.Calls.MISSED_TYPE -> R.string.missed
            CallLog.Calls.OUTGOING_TYPE -> R.string.outgoing
            CallLog.Calls.BLOCKED_TYPE -> R.string.blocked
            CallLog.Calls.REJECTED_TYPE -> R.string.declined
            CallLog.Calls.VOICEMAIL_TYPE -> R.string.voicemail
            else -> R.string.incoming
        })
    }
}

/** An arrow for each kind of call, so that a list can be read at a glance. */
@Composable
internal fun KindIcon(item: LoggedCall) {
    val missed = isMissed(item)
    Icon(
        painterResource(when {
            item.agentEnding != null -> R.drawable.ic_agent
            missed -> R.drawable.ic_missed
            item.type == CallLog.Calls.OUTGOING_TYPE -> R.drawable.ic_out
            item.type == CallLog.Calls.BLOCKED_TYPE || item.type == CallLog.Calls.REJECTED_TYPE -> R.drawable.ic_blocked
            else -> R.drawable.ic_in
        }), null, Modifier.size(16.dp),
        tint = if (missed) MaterialTheme.colorScheme.error else if (item.agentEnding != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

internal fun isMissed(item: LoggedCall) = item.type == CallLog.Calls.MISSED_TYPE && item.agentEnding == null

/** What the caller told the agent. While the private pages are locked, it is only shown there. */
internal fun words(app: PhoneApp, item: LoggedCall): String =
    if (item.talkId == 0L || app.settings.on(Settings.PRIVACY_LOCK, false)) "" else app.data.talkWords(item.talkId)

private enum class Filter(val label: Int, val fits: (LoggedCall) -> Boolean) {
    ALL(R.string.filter_all, { true }), MISSED(R.string.missed, ::isMissed), AGENT(R.string.agent, { it.agentEnding != null }),
    IN(R.string.incoming, { it.type == CallLog.Calls.INCOMING_TYPE && it.agentEnding == null }), OUT(R.string.outgoing, { it.type == CallLog.Calls.OUTGOING_TYPE }),
}

@Composable
internal fun Recents(app: PhoneApp, rows: List<Pair<LoggedCall, String>>?, call: (String) -> Unit, more: (String) -> Unit) {
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var grouped by rememberSaveable { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    PageTitle(stringResource(R.string.recents)) {
        Box {
            IconButton({ menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more)) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.filter_grouped)) }, { grouped = !grouped; menu = false }, trailingIcon = { Checkbox(grouped, null) })
            }
        }
    }
    if (rows == null) return
    if (rows.isEmpty()) return Nothing(R.drawable.ic_recent, R.string.no_calls)
    val context = LocalContext.current
    val sims = remember { Dialer(context).simLabels(onlyWhenMultiple = true) }
    val days = remember(rows, filter, query, grouped) {
        val wanted = query.trim()
        val digits = Numbers.clean(wanted)
        val found = rows.filter { (item, name) ->
            filter.fits(item) && (wanted.isEmpty() || name.contains(wanted, true) || item.agentName.contains(wanted, true) || digits.length > 2 && digits in Numbers.clean(item.number))
        }
        val zone = ZoneId.systemDefault()
        (if (grouped) found.groupBy { Numbers.clean(it.first.number).ifEmpty { "${it.first.id}" } }.values.map { Triple(it[0].first, it[0].second, it.size) } else found.map { Triple(it.first, it.second, 1) })
            .sortedByDescending { it.first.at }.groupBy { Instant.ofEpochMilli(it.first.at).atZone(zone).toLocalDate() }
    }
    // What was read stays, so that nothing flickers while the list moves.
    val said = remember(rows) { mutableStateMapOf<Long, String>() }
    val photos = remember(rows) { mutableStateMapOf<String, String>() }
    SearchBox(query, R.string.search_calls) { query = it }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        for (item in Filter.entries) FilterChip(filter == item, { filter = item }, { Text(stringResource(item.label)) })
    }
    if (days.isEmpty()) return Nothing(R.drawable.ic_search, R.string.no_calls)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        for ((day, items) in days) {
            item("day $day") { Heading(dayName(day)) }
            items(items, { it.first.id }) { (item, name, count) ->
                LaunchedEffect(item.id, said) {
                    if (item.talkId != 0L && item.talkId !in said) withContext(Dispatchers.IO) { words(app, item) }.let { said[item.talkId] = it }
                    if (item.number.isNotEmpty() && item.number !in photos) withContext(Dispatchers.IO) { app.people.photo(item.number) }.let { photos[item.number] = it.orEmpty() }
                }
                CallRow(item, name, count, said[item.talkId].orEmpty(), photos[item.number]?.ifEmpty { null }, sims[item.account], call, more)
            }
        }
    }
}

@Composable
private fun CallRow(item: LoggedCall, name: String, count: Int, words: String, photo: String?, sim: String?, call: (String) -> Unit, more: (String) -> Unit) {
    val context = LocalContext.current
    val missed = isMissed(item)
    val known = item.number.isNotEmpty()
    ListItem(
        headlineContent = {
            Text(pretty(name).ifEmpty { stringResource(R.string.hidden_number) } + if (count > 1) " ($count)" else "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        },
        modifier = if (known) Modifier.clickable { more(item.number) } else Modifier,
        leadingContent = { Avatar(name, photo) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    KindIcon(item)
                    Text(
                        listOfNotNull(kindOf(item), DateUtils.formatDateTime(context, item.at, DateUtils.FORMAT_SHOW_TIME), duration(item.seconds).takeIf { item.seconds > 0 }, item.app.ifEmpty { null }, sim).joinToString(" · "),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (words.isNotEmpty()) Text(words, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
        trailingContent = if (known) ({ CallButton(name) { call(item.number) } }) else null,
    )
}

@Composable
private fun CallButton(name: String, onClick: () -> Unit) = IconButton(onClick) { Icon(painterResource(R.drawable.ic_call), stringResource(R.string.call_name, name), tint = MaterialTheme.colorScheme.primary) }

@Composable
private fun dayName(day: LocalDate): String {
    val today = LocalDate.now()
    return when (day) {
        today -> stringResource(R.string.today)
        today.minusDays(1) -> stringResource(R.string.yesterday)
        else -> DateUtils.formatDateTime(LocalContext.current, day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE)
    }
}

@Composable
internal fun Contacts(app: PhoneApp, refresh: Int, call: (String) -> Unit, more: (String) -> Unit) {
    val all by loaded<List<Person>?>(null, refresh) { app.people.all() }
    PageTitle(stringResource(R.string.contacts))
    val people = all ?: return
    ContactList(people, call, more)
}

@Composable
internal fun ContactList(people: List<Person>, call: (String) -> Unit, more: (String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    if (people.isEmpty()) return Nothing(R.drawable.ic_person, R.string.no_contacts)
    SearchBox(search, R.string.search_contacts) { search = it }
    val letters = remember(people, search) {
        val digits = Numbers.clean(search)
        people.filter { it.name.contains(search.trim(), true) || digits.length > 2 && digits in Numbers.clean(it.number) }
            .groupBy { person -> person.name.firstOrNull()?.takeIf(Char::isLetter)?.uppercase() ?: "#" }
    }
    val favorites = remember(people) { people.filter { it.starred }.distinctBy { it.id }.take(12) }
    if (letters.isEmpty()) return Nothing(R.drawable.ic_search, R.string.no_contacts)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (search.isBlank() && favorites.isNotEmpty()) item("favorites") {
            Heading(stringResource(R.string.favorites))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                for (person in favorites) Column(
                    Modifier.width(84.dp).clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = stringResource(R.string.call)) { call(person.number) }.padding(8.dp),
                    Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
                ) {
                    Avatar(person.name, person.photo, 56.dp)
                    Text(person.name.substringBefore(' '), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        for ((letter, group) in letters) {
            item("letter $letter") { Heading(letter) }
            items(group, { "${it.id} ${it.number}" }) { person ->
                ListItem(
                    { Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { more(person.number) },
                    leadingContent = { Avatar(person.name, person.photo) }, supportingContent = { Text(pretty(person.number)) },
                    trailingContent = { CallButton(person.name) { call(person.number) } },
                )
            }
        }
    }
}
