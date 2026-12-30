package dev.k80.noir.dialer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Dialer

/**
 * Safer two-step SIM picker: spacious cards with numbered slot badges, default marker,
 * and an explicit confirm button so it is hard to tap the wrong SIM by accident.
 */
@Composable
fun SimPickerDialog(
    accounts: List<Dialer.Account>,
    defaultKey: String,
    numberLabel: String = "",
    onDismiss: () -> Unit,
    onConfirm: (Dialer.Account) -> Unit,
) {
    var selectedKey by remember(accounts, defaultKey) {
        mutableStateOf(
            accounts.firstOrNull { it.key == defaultKey }?.key
                ?: accounts.firstOrNull()?.key.orEmpty(),
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(stringResource(R.string.which_sim))
                if (numberLabel.isNotBlank()) {
                    Text(
                        numberLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                accounts.forEachIndexed { index, sim ->
                    val selected = sim.key == selectedKey
                    val isDefault = defaultKey.isNotEmpty() && sim.key == defaultKey
                    val border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    val container = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surface
                    OutlinedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedKey = sim.key },
                        border = border,
                        colors = CardDefaults.outlinedCardColors(containerColor = container),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val customColor = sim.color?.let { androidx.compose.ui.graphics.Color(it.toULong() or 0xFF000000uL) }
                            val badgeBg = when {
                                customColor != null -> customColor
                                selected -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            }
                            val badgeFg = if (customColor != null || selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            Surface(
                                shape = CircleShape,
                                color = badgeBg,
                                contentColor = badgeFg,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("${index + 1}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                }
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(
                                    sim.name.ifEmpty { sim.handle.id },
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isDefault) {
                                    Text(
                                        stringResource(R.string.sim_default_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            RadioButton(selected = selected, onClick = { selectedKey = sim.key })
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            val chosen = accounts.firstOrNull { it.key == selectedKey }
            Button(
                enabled = chosen != null,
                onClick = { chosen?.let(onConfirm) },
            ) {
                Text(stringResource(R.string.call))
            }
        },
    )
}
