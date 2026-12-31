package dev.k80.noir.dialer.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Settings

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.Keys(
    typed: String,
    onTyped: (String) -> Unit,
    voicemail: () -> Unit,
    call: (String) -> Unit,
    multiSim: Boolean = false,
    defaultSimName: String? = null,
    onPickSim: (String) -> Unit = call,
    app: PhoneApp? = null,
    refresh: Int = 0,
) = Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 420.dp).weight(1f)) {
    val people by loaded(emptyList(), app, refresh) { app?.people?.all().orEmpty() }
    val t9Matches = remember(typed, people) {
        if (typed.length < 2) emptyList()
        else people.filter { dev.k80.noir.dialer.rules.T9.matches(typed, it.name, it.number) }.take(3)
    }
    val keyContext = LocalContext.current
    val pastedNumber = remember(typed, refresh) {
        if (typed.isNotEmpty()) null
        else runCatching {
            val board = keyContext.getSystemService(android.content.ClipboardManager::class.java)
            // Reading the clipboard makes Android tell the user, so it is only done if Android thinks that a phone number is in there.
            val phone = android.os.Build.VERSION.SDK_INT < 31 || (board?.primaryClipDescription?.getConfidenceScore(android.view.textclassifier.TextClassifier.TYPE_PHONE) ?: 0f) > 0.4f
            val clip = if (phone) board?.primaryClip else null
            val raw = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(keyContext)?.toString().orEmpty().trim()
            val digits = raw.filter { it in '0'..'9' }
            if (digits.length in 7..15 && raw.all { it in "0123456789+()-. \u00A0" }) raw else null
        }.getOrNull()
    }
    Spacer(Modifier.weight(1f))
    if (pastedNumber != null) {
        AssistChip(
            onClick = { onTyped(pastedNumber) },
            label = { Text(stringResource(R.string.paste_number, pastedNumber), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp),
        )
    }
    for (person in t9Matches) Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).clickable { call(person.number) }.padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Avatar(person.name, person.photo, 32.dp)
        Text(person.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(pretty(person.number), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(pretty(typed), Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.StartEllipsis)
    fun held(sign: Char) {
        val direct = if (typed.isEmpty() && sign in '2'..'9') app?.settings?.text(Settings.SPEED_DIAL_PREFIX + sign).orEmpty().trim() else ""
        when {
            sign == '0' -> onTyped("$typed+")
            sign == '1' && typed.isEmpty() -> voicemail()
            direct.isNotEmpty() -> call(direct)
            else -> onTyped(typed + sign)
        }
    }
    val letters = listOf("", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ", "", "+", "")
    for (row in 0..3) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), Arrangement.spacedBy(10.dp)) {
        for (column in 0..2) {
            val index = row * 3 + column
            val sign = "123456789*0#"[index]
            Column(
                Modifier.weight(1f).height(64.dp).clip(RoundedCornerShape(32.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                    .combinedClickable(onLongClick = { held(sign) }) { onTyped(typed + sign) }, Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                Text("$sign", style = MaterialTheme.typography.headlineSmall)
                if (letters[index].isNotEmpty()) Text(letters[index], style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f), Alignment.Center) {
            if (multiSim) TextButton({ onPickSim(typed) }, enabled = typed.isNotEmpty()) {
                Icon(painterResource(R.drawable.ic_sim), null, Modifier.size(18.dp))
                Text(defaultSimName?.ifBlank { null } ?: stringResource(R.string.sim_choose_short), Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(
            Modifier.weight(1f).height(64.dp).clip(RoundedCornerShape(32.dp)).background(if (typed.isEmpty()) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primary)
                .combinedClickable(enabled = typed.isNotEmpty(), role = Role.Button, onLongClick = { if (multiSim) onPickSim(typed) else call(typed) }) { call(typed) }, Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_call), stringResource(R.string.call), Modifier.size(28.dp), tint = if (typed.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimary)
        }
        Box(Modifier.weight(1f), Alignment.Center) {
            // A long press clears the whole number.
            if (typed.isNotEmpty()) Box(Modifier.size(56.dp).clip(CircleShape).combinedClickable(role = Role.Button, onLongClick = { onTyped("") }) { onTyped(typed.dropLast(1)) }, Alignment.Center) {
                Icon(painterResource(R.drawable.ic_backspace), stringResource(R.string.delete_digit))
            }
        }
    }
}
