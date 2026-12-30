package dev.k80.noir.dialer.call

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.DialPlans
import dev.k80.noir.dialer.rules.Numbers

/** Starts calls. */
class Dialer(private val context: Context) {
    private companion object { val SECRET = Regex("\\*#\\*#(.+)#\\*#\\*") }

    data class Account(val key: String, val name: String, val handle: PhoneAccountHandle, val color: Long? = null)

    private val telecom = context.getSystemService(TelecomManager::class.java)
    private fun may(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Available calling accounts sorted by the user's saved [Settings.SIM_ORDER]. */
    @SuppressLint("MissingPermission")
    fun accounts(): List<Account> {
        if (!may(Manifest.permission.READ_PHONE_STATE)) return emptyList()
        val settings = PhoneApp.of(context).settings
        val raw = runCatching {
            telecom.callCapablePhoneAccounts.map {
                val key = it.componentName.flattenToShortString() + "/" + it.id
                val custom = settings.text(Settings.SIM_LABEL_PREFIX + key).trim()
                val label = custom.ifEmpty { telecom.getPhoneAccount(it)?.label?.toString().orEmpty() }
                val color = settings.text(Settings.SIM_COLOR_PREFIX + key).toLongOrNull()
                Account(key, label, it, color)
            }
        }.getOrDefault(emptyList())
        val order = settings.orderedList(Settings.SIM_ORDER)
        if (order.isEmpty()) return raw
        val rank = order.withIndex().associate { (idx, key) -> key to idx }
        return raw.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
    }

    /** The configured default account, if still present on the device. */
    fun defaultAccount(): Account? {
        val key = PhoneApp.of(context).settings.text(Settings.DEFAULT_SIM)
        if (key.isEmpty()) return null
        return accounts().firstOrNull { it.key == key }
    }

    fun labelFor(handle: PhoneAccountHandle?, onlyWhenMultiple: Boolean = true): String? {
        if (handle == null) return null
        val list = accounts()
        if (onlyWhenMultiple && list.size <= 1) return null
        val idx = list.indexOfFirst { it.handle == handle || it.handle.id == handle.id }
        if (idx < 0) return null
        val name = list[idx].name.ifEmpty { list[idx].handle.id }
        return if (list.size > 1) "SIM ${idx + 1} · $name" else name
    }

    fun simLabels(onlyWhenMultiple: Boolean = true): Map<String, String> {
        val list = accounts()
        if (onlyWhenMultiple && list.size <= 1) return emptyMap()
        return buildMap {
            list.forEachIndexed { idx, sim ->
                val name = sim.name.ifEmpty { sim.handle.id }
                val label = if (list.size > 1) "SIM ${idx + 1} · $name" else name
                put(sim.handle.id, label)
                put(sim.key, label)
            }
        }
    }

    /** Only what is a SIM. */
    @SuppressLint("MissingPermission")
    fun sims(): List<PhoneAccountHandle> = accounts().map { it.handle }.filter { telecom.getPhoneAccount(it)?.hasCapabilities(PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION) == true }

    fun emergency(number: String) = runCatching { context.getSystemService(TelephonyManager::class.java).isEmergencyNumber(number) }.getOrDefault(false)

    /** False if the permission to call is missing. Android asks for the SIM itself if there is no default. */
    @SuppressLint("MissingPermission")
    fun call(number: String, account: Account? = null): Boolean {
        val clean = Numbers.clean(number)
        if (clean.isEmpty()) return false
        SECRET.matchEntire(clean)?.let { return runCatching { context.getSystemService(TelephonyManager::class.java).sendDialerSpecialCode(it.groupValues[1]) }.isSuccess }
        if (!may(Manifest.permission.CALL_PHONE)) return false
        val known = accounts()
        val app = PhoneApp.of(context)
        val isEmergency = emergency(clean)
        val plan = DialPlans.account(clean, app.data.plans().map { it.second }, known.map { it.key }.toSet(), isEmergency)
        val savedDefault = app.settings.text(Settings.DEFAULT_SIM)
        val chosen = account
            ?: known.firstOrNull { it.key == plan }
            ?: known.firstOrNull { savedDefault.isNotEmpty() && it.key == savedDefault }
        val extras = Bundle()
        if (chosen != null && !isEmergency) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, chosen.handle)
        return runCatching { telecom.placeCall(Uri.fromParts(if ('@' in clean) "sip" else "tel", clean, null), extras) }.isSuccess
    }

    @SuppressLint("MissingPermission")
    fun voicemail(): Boolean = may(Manifest.permission.CALL_PHONE) && runCatching { telecom.placeCall(Uri.fromParts("voicemail", "", null), Bundle()) }.isSuccess
}
