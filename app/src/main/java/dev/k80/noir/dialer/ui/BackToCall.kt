package dev.k80.noir.dialer.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Calls

/** During a call, a bar at the top of the app leads back to it. */
@Composable
fun BackToCall(open: () -> Unit) {
    val calls by Calls.all.collectAsState()
    val call = calls.firstOrNull { !it.over } ?: return
    Surface(open, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
        Text(stringResource(R.string.back_to_call, call.name.ifEmpty { stringResource(R.string.hidden_number) }), Modifier.statusBarsPadding().padding(16.dp, 14.dp))
    }
}
