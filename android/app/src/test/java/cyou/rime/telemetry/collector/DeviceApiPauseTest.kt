package cyou.rime.telemetry.collector

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceApiPauseTest {
    @Test
    fun failedCallsPauseTheNextOnesForLongerEachTimeUpToAMinute() {
        assertEquals(4_000L, DeviceApi.pauseAfter(1))
        assertEquals(8_000L, DeviceApi.pauseAfter(2))
        assertEquals(60_000L, DeviceApi.pauseAfter(5))
        assertEquals(60_000L, DeviceApi.pauseAfter(9))
    }
}
