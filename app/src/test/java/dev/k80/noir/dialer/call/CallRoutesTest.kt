package dev.k80.noir.dialer.call

import android.telecom.CallAudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(sdk = [35])
@RunWith(RobolectricTestRunner::class)
class CallRoutesTest {
    @Test fun legacyUsesActualRouteAndSupportedOutputs() {
        val state = CallAudioState(true, CallAudioState.ROUTE_BLUETOOTH,
            CallAudioState.ROUTE_BLUETOOTH or CallAudioState.ROUTE_SPEAKER)
        val routes = CallRoutes.legacy(state)
        assertEquals(OutputType.BLUETOOTH, routes.current?.type)
        assertTrue(routes.muted)
        assertEquals(listOf(OutputType.BLUETOOTH, OutputType.SPEAKER), routes.options().map { it.type })
    }

    @Test fun separateBluetoothDevicesRemainSelectable() {
        val first = CallOutput("first", OutputType.BLUETOOTH, "Car")
        val second = CallOutput("second", OutputType.BLUETOOTH, "Earbuds")
        assertEquals(listOf(second, first), CallRoutes(second, listOf(first, second)).options())
    }
}
