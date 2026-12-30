package dev.k80.noir.dialer.call

import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import androidx.annotation.RequiresApi

enum class OutputType { EARPIECE, SPEAKER, WIRED, BLUETOOTH, STREAMING, OTHER }

data class CallOutput(val id: String, val type: OutputType, val device: String? = null)
data class CallRoutes(val current: CallOutput? = null, val available: List<CallOutput> = emptyList(),
    val muted: Boolean = false, val changeFailed: Boolean = false) {
    fun options(): List<CallOutput> = (listOfNotNull(current) + available).distinctBy { it.id }

    companion object {
        @Suppress("DEPRECATION")
        fun legacy(state: CallAudioState?): CallRoutes {
            if (state == null) return CallRoutes()
            val outputs = listOf(
                CallAudioState.ROUTE_EARPIECE to OutputType.EARPIECE,
                CallAudioState.ROUTE_SPEAKER to OutputType.SPEAKER,
                CallAudioState.ROUTE_WIRED_HEADSET to OutputType.WIRED,
                CallAudioState.ROUTE_BLUETOOTH to OutputType.BLUETOOTH,
                CallAudioState.ROUTE_STREAMING to OutputType.STREAMING,
            )
            return CallRoutes(outputs.firstOrNull { it.first == state.route }?.toOutput(),
                outputs.filter { (it.first and state.supportedRouteMask) != 0 }.map { it.toOutput() }, state.isMuted)
        }

        private fun Pair<Int, OutputType>.toOutput() = CallOutput(first.toString(), second)
    }
}

@RequiresApi(34)
internal fun CallEndpoint.toOutput() = CallOutput(identifier.toString(), when (endpointType) {
    CallEndpoint.TYPE_EARPIECE -> OutputType.EARPIECE
    CallEndpoint.TYPE_SPEAKER -> OutputType.SPEAKER
    CallEndpoint.TYPE_WIRED_HEADSET -> OutputType.WIRED
    CallEndpoint.TYPE_BLUETOOTH -> OutputType.BLUETOOTH
    CallEndpoint.TYPE_STREAMING -> OutputType.STREAMING
    else -> OutputType.OTHER
}, endpointName.toString().takeIf { endpointType == CallEndpoint.TYPE_BLUETOOTH || endpointType == CallEndpoint.TYPE_UNKNOWN })
