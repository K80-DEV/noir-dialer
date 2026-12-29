package dev.k80.noir.dialer.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.k80.noir.dialer.BuildConfig
import dev.k80.noir.dialer.R

/** Parts of other people, with their licences. The names stay as they are in every language. */
internal val CREDITS = listOf(
    Triple("Linphone SDK 5.5.53, Belledonne Communications", "GPL-3.0", "https://www.linphone.org"),
    Triple("JSch, JCraft and Matthias Wiedemann", "BSD-3-Clause", "https://github.com/mwiede/jsch"),
    Triple("OkHttp and Okio, Square", "Apache-2.0", "https://square.github.io/okhttp/"),
    Triple("AndroidX and Jetpack Compose, The Android Open Source Project", "Apache-2.0", "https://developer.android.com/jetpack/androidx"),
    Triple("Kotlin and coroutines, JetBrains", "Apache-2.0", "https://kotlinlang.org"),
    Triple("JetBrains Mono", "OFL-1.1", "https://www.jetbrains.com/lp/mono/"),
)

@Composable
internal fun AboutPart() {
    val context = LocalContext.current
    fun open(link: String) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) } }
    Text("NOIR Dialer " + BuildConfig.VERSION_NAME, style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.experimental) + ". " + stringResource(R.string.experimental_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.about_license), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Title(R.string.about_parts)
    for ((name, license, link) in CREDITS) TextButton({ open(link) }) { Text("$name · $license") }
    Title(R.string.about_licenses)
    var shown by rememberSaveable { mutableStateOf("") }
    for (name in context.assets.list("licenses").orEmpty()) {
        TextButton({ shown = if (shown == name) "" else name }) { Text(name.removeSuffix(".txt")) }
        if (shown == name) SelectionContainer { Text(remember { context.assets.open("licenses/$name").bufferedReader().use { it.readText() } }, style = MaterialTheme.typography.bodySmall) }
    }
}
