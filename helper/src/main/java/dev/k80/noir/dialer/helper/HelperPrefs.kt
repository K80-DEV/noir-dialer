package dev.k80.noir.dialer.helper

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

/** Minimal local-only preferences for NOIR Dialer Helper (no INTERNET, no database). */
object HelperPrefs {
    private const val FILE = "helper_settings"
    private const val KEY_WARM_ON_BOOT = "warm_on_boot"
    private const val KEY_RECOVERY_NOTICES = "recovery_notices"
    const val DIALER_PACKAGE = "dev.k80.noir.dialer"
    const val DIALER_UPDATES_ACTION = "dev.k80.noir.dialer.UPDATES"

    private fun store(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun warmOnBoot(context: Context): Boolean = store(context).getBoolean(KEY_WARM_ON_BOOT, true)
    fun setWarmOnBoot(context: Context, value: Boolean) = store(context).edit().putBoolean(KEY_WARM_ON_BOOT, value).apply()

    fun recoveryNotices(context: Context): Boolean = store(context).getBoolean(KEY_RECOVERY_NOTICES, true)
    fun setRecoveryNotices(context: Context, value: Boolean) = store(context).edit().putBoolean(KEY_RECOVERY_NOTICES, value).apply()

    fun clearCache(context: Context): Int {
        var deleted = 0
        context.cacheDir.listFiles()?.filter { it.isFile && (it.name == "voice.wav" || it.extension == "wav" || it.extension == "tmp") }?.forEach {
            if (it.delete()) deleted++
        }
        File(context.cacheDir, "updates").takeIf { it.exists() }?.deleteRecursively()
        return deleted
    }

    /** Returns the installed main NOIR Dialer versionName, or null if not installed. */
    fun dialerVersion(context: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(DIALER_PACKAGE, PackageManager.PackageInfoFlags.of(0)).versionName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(DIALER_PACKAGE, 0).versionName
        }
    }.getOrNull()
}
