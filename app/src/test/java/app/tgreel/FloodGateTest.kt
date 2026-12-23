package app.tgreel

import app.tgreel.data.td.FloodGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloodGateTest {

    @Test
    fun opensOnFloodWaitAndClosesAfterSuccessfulProbe() {
        var now = 1_000L
        val gate = FloodGate(clockMs = { now }, probeIntervalMs = 5_000L)

        assertTrue(gate.canSend("history"))
        gate.reportFloodWait("history", retryAfterSec = 10)
        assertEquals(FloodGate.State.OPEN, gate.stateOf("history"))
        assertFalse(gate.canSend("history"))

        // Advance past retry-after -> HALF_OPEN single probe
        now += 10_000L
        assertTrue(gate.canSend("history"))
        assertEquals(FloodGate.State.HALF_OPEN, gate.stateOf("history"))
        // Second immediate call blocked until probeInterval
        assertFalse(gate.canSend("history"))

        // Success closes the breaker
        gate.reportSuccess("history")
        assertEquals(FloodGate.State.CLOSED, gate.stateOf("history"))
        assertTrue(gate.canSend("history"))
    }

    @Test
    fun opensAfterRepeatedSilentTimeouts() {
        var now = 0L
        val gate = FloodGate(clockMs = { now }, timeoutThreshold = 3, timeoutWindowMs = 60_000L)

        gate.reportTimeout("history")
        assertEquals(FloodGate.State.CLOSED, gate.stateOf("history"))
        now += 1_000L
        gate.reportTimeout("history")
        assertEquals(FloodGate.State.CLOSED, gate.stateOf("history"))
        now += 1_000L
        gate.reportTimeout("history")
        assertEquals(FloodGate.State.OPEN, gate.stateOf("history"))
        assertFalse(gate.canSend("history"))
    }
}
