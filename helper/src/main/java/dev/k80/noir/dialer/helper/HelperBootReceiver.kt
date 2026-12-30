package dev.k80.noir.dialer.helper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Wakes the helper service after reboot or app update so Shevery/Shizuku reconnects before the first call. */
class HelperBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!HelperPrefs.warmOnBoot(context)) return
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                runCatching {
                    context.startService(
                        Intent(context, HelperService::class.java).setAction(HelperService.ACTION_WARM),
                    )
                }
            }
        }
    }
}
