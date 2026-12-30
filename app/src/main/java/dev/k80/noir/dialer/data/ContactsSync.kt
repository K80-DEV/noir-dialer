package dev.k80.noir.dialer.data

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings as AndroidSettings
import java.text.DateFormat
import java.util.Date

enum class GoogleProvider { GOOGLE, MICROG, NONE }

data class SyncAccountInfo(
    val name: String,
    val type: String,
    val autoSync: Boolean,
    val active: Boolean,
    val pending: Boolean,
)

/**
 * Opt-in Android Contacts sync helper using standard AccountManager + ContentResolver APIs.
 * Zero Google Play Services SDK dependency: works with Google Play Services, microG, and CardDAV (DAVx5).
 */
object ContactsSync {
    const val GOOGLE_ACCOUNT_TYPE = "com.google"
    private const val GMS_PACKAGE = "com.google.android.gms"

    fun provider(context: Context): GoogleProvider {
        val pm = context.packageManager
        val info = runCatching { pm.getPackageInfo(GMS_PACKAGE, 0) }.getOrNull() ?: return GoogleProvider.NONE
        val version = info.versionName.orEmpty().lowercase()
        val label = runCatching { info.applicationInfo?.let { pm.getApplicationLabel(it).toString() } }
            .getOrNull().orEmpty().lowercase()
        return if ("microg" in version || "microg" in label || "gmscore" in label) {
            GoogleProvider.MICROG
        } else {
            GoogleProvider.GOOGLE
        }
    }

    /** Returns accounts configured on the device that are syncable for ContactsContract. */
    fun accounts(context: Context): List<SyncAccountInfo> {
        val am = context.getSystemService(AccountManager::class.java) ?: return emptyList()
        val all = runCatching { am.accounts }.getOrDefault(emptyArray())
        return all.filter { account ->
            runCatching { ContentResolver.getIsSyncable(account, ContactsContract.AUTHORITY) > 0 }
                .getOrDefault(account.type == GOOGLE_ACCOUNT_TYPE)
        }.map { account ->
            SyncAccountInfo(
                name = account.name,
                type = account.type,
                autoSync = runCatching { ContentResolver.getSyncAutomatically(account, ContactsContract.AUTHORITY) }.getOrDefault(false),
                active = runCatching { ContentResolver.isSyncActive(account, ContactsContract.AUTHORITY) }.getOrDefault(false),
                pending = runCatching { ContentResolver.isSyncPending(account, ContactsContract.AUTHORITY) }.getOrDefault(false),
            )
        }
    }

    /** Triggers an expedited manual sync for Google accounts (or all syncable contacts accounts). Returns count requested. */
    fun syncNow(context: Context, onlyGoogle: Boolean = false): Int {
        val am = context.getSystemService(AccountManager::class.java) ?: return 0
        val targets: List<Account> = runCatching {
            if (onlyGoogle) am.getAccountsByType(GOOGLE_ACCOUNT_TYPE).toList()
            else am.accounts.filter {
                runCatching { ContentResolver.getIsSyncable(it, ContactsContract.AUTHORITY) > 0 }
                    .getOrDefault(it.type == GOOGLE_ACCOUNT_TYPE)
            }
        }.getOrDefault(emptyList())
        val extras = Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        }
        var requested = 0
        for (account in targets) {
            runCatching {
                ContentResolver.requestSync(account, ContactsContract.AUTHORITY, extras)
                requested++
            }
        }
        if (requested > 0) {
            dev.k80.noir.dialer.PhoneApp.of(context).settings
                .set(Settings.LAST_CONTACTS_SYNC, System.currentTimeMillis().toString())
        }
        return requested
    }

    /** Enables or disables automatic Contacts sync for Google accounts (GMS or microG). */
    fun setGoogleAutoSync(context: Context, enabled: Boolean): Int {
        val am = context.getSystemService(AccountManager::class.java) ?: return 0
        val google = runCatching { am.getAccountsByType(GOOGLE_ACCOUNT_TYPE) }.getOrDefault(emptyArray())
        var changed = 0
        for (account in google) {
            runCatching {
                ContentResolver.setSyncAutomatically(account, ContactsContract.AUTHORITY, enabled)
                changed++
            }
        }
        return changed
    }

    fun lastSyncLabel(context: Context): String {
        val raw = dev.k80.noir.dialer.PhoneApp.of(context).settings.text(Settings.LAST_CONTACTS_SYNC)
        val ts = raw.toLongOrNull() ?: return ""
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ts))
    }

    fun openSyncSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(AndroidSettings.ACTION_SYNC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
