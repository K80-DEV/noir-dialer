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

    companion object {
        const val PACKAGE = "dev.k80.noir.dialer.helper"
    }
}
