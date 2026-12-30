package dev.k80.noir.dialer.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Removes downloaded update APKs after the app itself has been replaced/updated. */
class UpdateCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            DialerUpdates.cleanReady(context)
        }
    }
}
