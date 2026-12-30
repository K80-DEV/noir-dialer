package dev.k80.noir.dialer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.voicemail.ForwardMode
import dev.k80.noir.dialer.voicemail.VoicemailForwarding

/**
 * Unobtrusive popup helper for forwarding voicemail/missed calls to a secondary SIM.
 * Features a searchable country dropdown, carrier picker, secondary number field,
 * and pre-filled activate / check / turn-off MMI dialer codes.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ForwardingDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val copiedText = stringResource(R.string.forwarding_copied)
    val initialIso = remember {
        runCatching { context.getSystemService(TelephonyManager::class.java).simCountryIso.orEmpty() }
            .getOrDefault("us")
            .ifBlank { "us" }
    }
    var countryQuery by rememberSaveable { mutableStateOf(VoicemailForwarding.byIso(initialIso).name) }
    var selectedIso by rememberSaveable { mutableStateOf(VoicemailForwarding.byIso(initialIso).iso) }
    var countryMenuOpen by remember { mutableStateOf(false) }

    val country = remember(selectedIso) { VoicemailForwarding.byIso(selectedIso) }
    var carrierName by rememberSaveable(selectedIso) { mutableStateOf(country.carriers.first().name) }
    var carrierMenuOpen by remember { mutableStateOf(false) }
    val carrier = remember(country, carrierName) {
        country.carriers.firstOrNull { it.name == carrierName } ?: country.carriers.first()
    }

    var secondaryNumber by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(ForwardMode.ALL_CONDITIONAL) }
    var delaySeconds by rememberSaveable { mutableIntStateOf(0) }

    val activateCode = remember(carrier, mode, secondaryNumber, delaySeconds) {
        carrier.activateCode(mode, secondaryNumber, delaySeconds)
    }
    val disableCode = remember(carrier, mode) { carrier.disableCode(mode) }
    val checkCode = carrier.checkAll.orEmpty()

    fun copy(code: String) {
        val board = context.getSystemService(ClipboardManager::class.java)
        board.setPrimaryClip(ClipData.newPlainText("Forwarding code", code))
        Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
    }

    val ownNumbers = remember {
        dev.k80.noir.dialer.PhoneApp.of(context).settings.list(dev.k80.noir.dialer.data.Settings.OWN_NUMBERS)
            .map { dev.k80.noir.dialer.rules.Numbers.clean(it) }
            .filter { it.isNotEmpty() }
            .toSet()
    }
    val matchesOwnNumber = remember(secondaryNumber, ownNumbers) {
        val cleaned = dev.k80.noir.dialer.rules.Numbers.clean(secondaryNumber)
        cleaned.isNotEmpty() && cleaned in ownNumbers
    }
    fun openDialer(code: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", code, null))
            dev.k80.noir.dialer.call.Dialer(context).defaultAccount()?.handle?.let {
                intent.putExtra(android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it)
            }
            context.startActivity(intent)
        }
    }

    val filteredCountries = remember(countryQuery) {
        val q = countryQuery.trim()
        if (q.isEmpty()) VoicemailForwarding.countries
        else VoicemailForwarding.countries.filter {
            it.name.contains(q, ignoreCase = true) || it.iso.equals(q, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.forwarding_title)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.forwarding_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Searchable country dropdown
                ExposedDropdownMenuBox(
                    expanded = countryMenuOpen,
                    onExpandedChange = { countryMenuOpen = it },
                ) {
                    OutlinedTextField(
                        value = countryQuery,
                        onValueChange = {
                            countryQuery = it
                            countryMenuOpen = true
                        },
                        modifier = Modifier.menuAnchor().fillMaxWidth(),
                        label = { Text(stringResource(R.string.forwarding_country)) },
                        singleLine = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = countryMenuOpen) },
                    )
                    ExposedDropdownMenu(
                        expanded = countryMenuOpen && filteredCountries.isNotEmpty(),
                        onDismissRequest = { countryMenuOpen = false },
                    ) {
                        for (item in filteredCountries) {
                            DropdownMenuItem(
                                text = { Text("${item.name} (${item.iso})") },
                                onClick = {
                                    selectedIso = item.iso
                                    countryQuery = item.name
                                    countryMenuOpen = false
                                },
                            )
                        }
                    }
                }

                // Carrier dropdown
                ExposedDropdownMenuBox(
                    expanded = carrierMenuOpen,
                    onExpandedChange = { carrierMenuOpen = it },
                ) {
                    OutlinedTextField(
                        value = carrier.name,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.menuAnchor().fillMaxWidth(),
                        label = { Text(stringResource(R.string.forwarding_carrier)) },
                        singleLine = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = carrierMenuOpen) },
                    )
                    ExposedDropdownMenu(
                        expanded = carrierMenuOpen,
                        onDismissRequest = { carrierMenuOpen = false },
                    ) {
                        for (item in country.carriers) {
                            DropdownMenuItem(
                                text = { Text(item.name) },
                                onClick = {
                                    carrierName = item.name
                                    carrierMenuOpen = false
                                },
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = secondaryNumber,
                    onValueChange = { secondaryNumber = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.forwarding_secondary_number)) },
                    isError = matchesOwnNumber,
                    supportingText = if (matchesOwnNumber) ({ Text(stringResource(R.string.forwarding_loop_warning)) }) else null,
                    placeholder = { Text("+1 555 010 9999") },
                    singleLine = true,
                )

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (option in ForwardMode.entries) {
                        FilterChip(
                            selected = mode == option,
                            onClick = { mode = option },
                            label = {
                                Text(
                                    stringResource(
                                        when (option) {
                                            ForwardMode.ALL_CONDITIONAL -> R.string.forwarding_mode_all
                                            ForwardMode.NO_ANSWER -> R.string.forwarding_mode_no_answer
                                            ForwardMode.BUSY -> R.string.forwarding_mode_busy
                                            ForwardMode.UNREACHABLE -> R.string.forwarding_mode_unreachable
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }

                if (carrier.supportsDelay && mode == ForwardMode.NO_ANSWER) {
                    Text(stringResource(R.string.forwarding_delay), style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (sec in listOf(0, 5, 10, 15, 20, 30)) {
                            FilterChip(
                                selected = delaySeconds == sec,
                                onClick = { delaySeconds = sec },
                                label = { Text(if (sec == 0) stringResource(R.string.forwarding_default) else "${sec}s") },
                            )
                        }
                    }
                }

                if (activateCode.isNotEmpty()) {
                    CodeCard(stringResource(R.string.forwarding_activate), activateCode, onCopy = { copy(activateCode) }, onDial = { openDialer(activateCode) })
                } else {
                    Text(
                        stringResource(R.string.forwarding_enter_number),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (checkCode.isNotEmpty()) {
                    CodeCard(stringResource(R.string.forwarding_check), checkCode, onCopy = { copy(checkCode) }, onDial = { openDialer(checkCode) })
                }
                if (disableCode.isNotEmpty()) {
                    CodeCard(stringResource(R.string.forwarding_disable), disableCode, onCopy = { copy(disableCode) }, onDial = { openDialer(disableCode) })
                }

                if (carrier.note.isNotEmpty()) {
                    Text(carrier.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        },
    )
}

@Composable
private fun CodeCard(label: String, code: String, onCopy: () -> Unit, onDial: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(code, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onCopy) { Text(stringResource(R.string.forwarding_copy)) }
                FilledTonalButton(onClick = onDial) { Text(stringResource(R.string.forwarding_open_dialer)) }
            }
        }
    }
}
