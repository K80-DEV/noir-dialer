package dev.k80.noir.dialer.record

import android.content.Context
import dev.k80.noir.dialer.link.IPhoneHelper

/** The way to the helper app. */
class HelperLink(context: Context) : AppLink<IPhoneHelper>(context, listOf(PACKAGE), "$PACKAGE.HelperService", IPhoneHelper.Stub::asInterface) {
    enum class State { MISSING, FOREIGN, SILENT, NOT_RUNNING, NOT_ALLOWED, READY }

    suspend fun state(): State {
        when (trouble()) { Trouble.MISSING -> return State.MISSING; Trouble.FOREIGN -> return State.FOREIGN; null -> Unit }
        val helper = connect() ?: return State.SILENT
        return when (ask(3) { helper.state() }) {
            0 -> State.READY
            1 -> State.NOT_RUNNING
            2 -> State.NOT_ALLOWED
            else -> State.SILENT
        }
    }

    /** True agent-audio readiness (does not count recording-only BackupEar on helper v4+). */
    suspend fun agentState(): Int {
        if (trouble() != null) return 1
        val helper = connect(5_000) ?: return 3
        val version = ask(3) { helper.version() } ?: return 3
        if (version < 3) return 3
        return ask(9) { if (version >= 4) helper.agentAccess() else helper.state() } ?: 3
    }

    companion object {
        const val PACKAGE = "dev.k80.noir.dialer.helper"

        /** Returns (appVersionCode, helperVersionCode) if helper is installed with a different versionCode. */
        fun versionMismatch(context: Context): Pair<Long, Long>? = runCatching {
            val pm = context.packageManager
            val appCode = pm.getPackageInfo(context.packageName, 0).longVersionCode
            val helperCode = pm.getPackageInfo(PACKAGE, 0).longVersionCode
            if (appCode != helperCode) appCode to helperCode else null
        }.getOrNull()
    }
}
