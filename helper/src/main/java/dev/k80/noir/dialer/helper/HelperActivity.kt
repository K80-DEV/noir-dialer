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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
                var tab by remember { mutableIntStateOf(0) }
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace)
                Text(stringResource(R.string.experimental), color = MaterialTheme.colorScheme.secondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(tab == 0, { tab = 0 }, { Text(stringResource(R.string.tab_setup)) })
                    FilterChip(tab == 1, { tab = 1 }, { Text(stringResource(R.string.tab_settings_about)) })
                }
                if (tab == 1) {
                    SettingsAndAbout()
                    return@Column
                }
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
                val haptic = LocalHapticFeedback.current
                var quickReport by remember { mutableStateOf("") }
                var secondsLeft by remember { mutableIntStateOf(0) }
                var runAudioOnly by remember { mutableStateOf(false) }
                LaunchedEffect(step) {
                    val active = step
                    if (active != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        secondsLeft = active.seconds
                        while (secondsLeft > 0) {
                            delay(1_000)
                            secondsLeft--
                        }
                    } else {
                        secondsLeft = 0
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({
                        running = true; runAudioOnly = false; report = ""; heard = ""; quickReport = ""
                        scope.launch {
                            report = withContext(Dispatchers.IO) { runCatching { SoundTest(this@HelperActivity, access).run({ step = it }, audioOnly = false) }.getOrElse { "test=${it.message}" } }
                            step = null; running = false
                        }
                    }, enabled = state == 0 && !running) { Text(stringResource(R.string.start)) }
                    OutlinedButton({
                        running = true; runAudioOnly = true; report = ""; heard = ""; quickReport = ""
                        scope.launch {
                            report = withContext(Dispatchers.IO) { runCatching { SoundTest(this@HelperActivity, access).run({ step = it }, audioOnly = true) }.getOrElse { "test=${it.message}" } }
                            step = null; running = false
                        }
                    }, enabled = state == 0 && !running) { Text(stringResource(R.string.test_audio_only)) }
                }
                OutlinedButton({
                    running = true; quickReport = ""
                    scope.launch {
                        quickReport = withContext(Dispatchers.IO) { runCatching { SoundTest(this@HelperActivity, access).quickCheck() }.getOrElse { "access=no\nerror=${it.message}" } }
                        running = false
                    }
                }, enabled = !running) { Text(stringResource(R.string.quick_check)) }
                if (quickReport.isNotEmpty()) {
                    val ok = quickReport.lineSequence().any { it == "access=ok" }
                    Text(
                        stringResource(if (ok) R.string.quick_check_ok else R.string.no_access),
                        color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                    SelectionContainer { Text(quickReport, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
                step?.let { current ->
                    val steps = if (runAudioOnly) listOf(SoundTest.Step.SPEAK, SoundTest.Step.ANSWER, SoundTest.Step.REPEAT) else SoundTest.Step.entries
                    val index = steps.indexOf(current).takeIf { it >= 0 }?.plus(1) ?: 1
                    val label = if (secondsLeft > 0) stringResource(R.string.step_countdown, index, steps.size, secondsLeft) else stringResource(R.string.step_progress, index, steps.size)
                    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(current.text), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
                }
                if (report.isNotEmpty()) Result(report, heard) { heard = it }
            }
        }
    }

    @Composable
    private fun Result(report: String, heard: String, onHeard: (String) -> Unit) {
        fun has(line: String) = report.lineSequence().any { it.startsWith(line) }
        if (has("call=no")) return Text(stringResource(R.string.no_call), color = MaterialTheme.colorScheme.error)
        if (has("access=no")) return Text(stringResource(R.string.no_access), color = MaterialTheme.colorScheme.error)
        if (!has("recording=not") && !has("recording=skipped")) Text(stringResource(when {
            has("recording=BOTH") -> R.string.result_both
            has("recording=ONLY_YOU") -> R.string.result_you
            has("recording=ONLY_OTHER") -> R.string.result_other
            else -> R.string.result_none
        }))
        val ownVoice = report.lineSequence().firstOrNull { it.startsWith("own voice=") }?.removePrefix("own voice=")?.toIntOrNull()
        val answerLevel = report.lineSequence().firstOrNull { it.startsWith("answer=") }?.removePrefix("answer=")?.toIntOrNull()
        if (has("speaking=sent")) {
            val echoLabel = when {
                ownVoice == null -> stringResource(R.string.verdict_echo_unknown)
                ownVoice < 150 -> stringResource(R.string.verdict_echo_ok, ownVoice)
                else -> stringResource(R.string.verdict_echo_high, ownVoice)
            }
            Text(echoLabel, color = if (ownVoice != null && ownVoice >= 150) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            if (answerLevel != null) {
                Text(stringResource(if (answerLevel > 0) R.string.verdict_answer_ok else R.string.verdict_answer_silent, answerLevel))
            }
        }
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

    @Composable
    private fun SettingsAndAbout() {
        val dialerVersion = remember { HelperPrefs.dialerVersion(this@HelperActivity) }
        val matched = dialerVersion != null && dialerVersion == BuildConfig.VERSION_NAME
        var warmOnBoot by remember { mutableStateOf(HelperPrefs.warmOnBoot(this@HelperActivity)) }
        var recoveryNotices by remember { mutableStateOf(HelperPrefs.recoveryNotices(this@HelperActivity)) }
        val cacheClearedFormat = stringResource(R.string.cache_cleared)
        var cacheStatus by remember { mutableStateOf("") }
        var shownLicense by remember { mutableStateOf("") }

        Text(stringResource(R.string.updates_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.updates_explainer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(
                R.string.version_helper,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
            ),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            when {
                dialerVersion == null -> stringResource(R.string.version_dialer_missing)
                matched -> stringResource(R.string.version_dialer_matched, dialerVersion)
                else -> stringResource(R.string.version_dialer_mismatch, dialerVersion, BuildConfig.VERSION_NAME)
            },
            color = when {
                matched -> MaterialTheme.colorScheme.primary
                dialerVersion == null -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.error
            },
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = {
            val openUpdates = Intent(HelperPrefs.DIALER_UPDATES_ACTION).setClassName(HelperPrefs.DIALER_PACKAGE, "dev.k80.noir.dialer.MainActivity")
            val fallback = packageManager.getLaunchIntentForPackage(HelperPrefs.DIALER_PACKAGE)
            runCatching { startActivity(openUpdates) }
                .onFailure { fallback?.let { runCatching { startActivity(it) } } }
        }, enabled = dialerVersion != null) {
            Text(stringResource(R.string.updates_open_dialer))
        }

        HorizontalDivider()
        Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.setting_warm_on_boot), Modifier.weight(1f))
            Switch(warmOnBoot, { desired ->
                warmOnBoot = desired
                HelperPrefs.setWarmOnBoot(this@HelperActivity, desired)
            })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.setting_recovery_notices), Modifier.weight(1f))
            Switch(recoveryNotices, { desired ->
                recoveryNotices = desired
                HelperPrefs.setRecoveryNotices(this@HelperActivity, desired)
                if (!desired) HelperRecoveryNotice(this@HelperActivity).clear()
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val removed = HelperPrefs.clearCache(this@HelperActivity)
                cacheStatus = cacheClearedFormat.format(removed)
            }) { Text(stringResource(R.string.setting_clear_cache)) }
            OutlinedButton(onClick = {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    )
                }
            }) { Text(stringResource(R.string.setting_notifications)) }
        }
        if (cacheStatus.isNotEmpty()) {
            Text(cacheStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        HorizontalDivider()
        Text(stringResource(R.string.about_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.about_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.about_licenses), style = MaterialTheme.typography.titleSmall)
        val licenses = remember { assets.list("licenses").orEmpty().sorted() }
        for (name in licenses) {
            TextButton(onClick = { shownLicense = if (shownLicense == name) "" else name }) {
                Text(name.removeSuffix(".txt"))
            }
            if (shownLicense == name) {
                SelectionContainer {
                    Text(
                        remember(name) { assets.open("licenses/$name").bufferedReader().use { it.readText() } },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}
