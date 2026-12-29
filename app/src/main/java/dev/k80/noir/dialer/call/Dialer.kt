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
import dev.k80.noir.dialer.rules.DialPlans
import dev.k80.noir.dialer.rules.Numbers

/** Starts calls. */
class Dialer(private val context: Context) {
    private companion object { val SECRET = Regex("\\*#\\*#(.+)#\\*#\\*") }

    data class Account(val key: String, val name: String, val handle: PhoneAccountHandle)

    private val telecom = context.getSystemService(TelecomManager::class.java)
    private fun may(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun accounts(): List<Account> {
        if (!may(Manifest.permission.READ_PHONE_STATE)) return emptyList()
        return runCatching {
            telecom.callCapablePhoneAccounts.map { Account(it.componentName.flattenToShortString() + "/" + it.id, telecom.getPhoneAccount(it)?.label?.toString().orEmpty(), it) }
        }.getOrDefault(emptyList())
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
        val plan = DialPlans.account(clean, PhoneApp.of(context).data.plans().map { it.second }, known.map { it.key }.toSet(), emergency(clean))
        val chosen = account ?: known.firstOrNull { it.key == plan }
        val extras = Bundle()
        if (chosen != null && !emergency(clean)) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, chosen.handle)
        return runCatching { telecom.placeCall(Uri.fromParts(if ('@' in clean) "sip" else "tel", clean, null), extras) }.isSuccess
    }

    @SuppressLint("MissingPermission")
    fun voicemail(): Boolean = may(Manifest.permission.CALL_PHONE) && runCatching { telecom.placeCall(Uri.fromParts("voicemail", "", null), Bundle()) }.isSuccess
}
