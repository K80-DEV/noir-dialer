package dev.k80.noir.dialer.helper

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HelperActivity : ComponentActivity() {
    private val access by lazy { SoundAccess(this, "sound_test") }
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(darkColorScheme(primary = Color(0xFF00E5FF), secondary = Color(0xFFFF2D95), background = Color(0xFF05070D), surface = Color(0xFF0B111C), onSurface = Color(0xFFDFE9F5), onBackground = Color(0xFFDFE9F5))) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Page() }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) Thread { access.release() }.start()
        super.onDestroy()
    }

    @Composable
    private fun Page() {
        val scope = rememberCoroutineScope()
        var state by remember { mutableIntStateOf(1) }
        var backup by remember { mutableStateOf(false) }
        var microphone by remember { mutableStateOf(false) }
        var step by remember { mutableStateOf<SoundTest.Step?>(null) }
        var running by remember { mutableStateOf(false) }
        var report by remember { mutableStateOf("") }
        var heard by remember { mutableStateOf("") }
        // Permission and service can change in another app at any time.
        LaunchedEffect(Unit) { while (true) { state = withContext(Dispatchers.IO) { access.state() }; backup = BackupEar.active; microphone = BackupEar.allowed(this@HelperActivity); delay(1_500) } }
        Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(14.dp)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace)
                Text(stringResource(R.string.experimental), color = MaterialTheme.colorScheme.secondary)
                Text(stringResource(when (state) { 0 -> R.string.ready; 1 -> R.string.not_running; else -> R.string.not_allowed }))
                if (state == 2) Button({ access.ask() }) { Text(stringResource(R.string.allow)) }
                HorizontalDivider()
                Text(stringResource(R.string.backup_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (backup && microphone) R.string.backup_on else R.string.backup_text))
                if (!microphone) OutlinedButton({ ask.launch(Manifest.permission.RECORD_AUDIO) }) { Text(stringResource(R.string.backup_microphone)) }
                else if (!backup) OutlinedButton({ startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text(stringResource(R.string.backup_open)) }
                HorizontalDivider()
                Text(stringResource(R.string.test_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.test_text))
                Button({
                    running = true; report = ""; heard = ""
                    scope.launch {
                        report = withContext(Dispatchers.IO) { runCatching { SoundTest(this@HelperActivity, access).run { step = it } }.getOrElse { "test=${it.message}" } }
                        step = null; running = false
                    }
                }, enabled = state == 0 && !running) { Text(stringResource(R.string.start)) }
                step?.let { Text(stringResource(it.text), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary) }
                if (report.isNotEmpty()) Result(report, heard) { heard = it }
            }
        }
    }

    @Composable
    private fun Result(report: String, heard: String, onHeard: (String) -> Unit) {
        fun has(line: String) = report.lineSequence().any { it.startsWith(line) }
        if (has("call=no")) return Text(stringResource(R.string.no_call), color = MaterialTheme.colorScheme.error)
        if (has("access=no")) return Text(stringResource(R.string.no_access), color = MaterialTheme.colorScheme.error)
        if (!has("recording=not")) Text(stringResource(when {
            has("recording=BOTH") -> R.string.result_both
            has("recording=ONLY_YOU") -> R.string.result_you
            has("recording=ONLY_OTHER") -> R.string.result_other
            else -> R.string.result_none
        }))
        if (has("speaking=sent")) {
            Text(stringResource(R.string.heard_question), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(heard == "yes", { onHeard("yes") }, { Text(stringResource(R.string.yes)) })
                FilterChip(heard == "no", { onHeard("no") }, { Text(stringResource(R.string.no)) })
            }
        } else Text(stringResource(R.string.result_no_speaking))
        val all = report + if (heard.isEmpty()) "" else "\nheard=$heard"
        SelectionContainer { Text(all, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        OutlinedButton({ getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("NOIR", all)) }) { Text(stringResource(R.string.copy)) }
    }
}
