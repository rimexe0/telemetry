package cyou.rime.telemetry.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.time.Instant

/** A door asked for or cancelled on the phone shows at once, before the server answers (owner 2026-11-30). */
class DoorPendingTest {
    private val waitingDoor = """{"id": 7, "state": "waiting", "requested_at": "2026-11-26T10:00:00Z", "opens_at": "2026-11-26T10:10:00Z"}"""

    private fun budget(door: String?) = Budget.parse("""
        {"budget":{"enabled": true, "day": "2026-11-26", "left": 100, "door": ${door ?: "null"},
          "door_available": true, "settings": {"wait_minutes": 10}}}
    """.trimIndent())!!

    @Test
    fun nothingPendingLeavesTheBudgetAsItIs() {
        val budget = budget(waitingDoor)
        assertSame(budget, DoorPending().apply(budget))
        assertNull(DoorPending().apply(null))
    }

    @Test
    fun aDoorAskedForHereWaitsAtOnceForTheSettingsWait() {
        val asked = Instant.parse("2026-11-26T12:00:00Z")
        val door = DoorPending(requestedAt = asked).apply(budget(null))!!.door!!
        assertEquals(Door.LOCAL_ID, door.id)
        assertEquals("waiting", door.state)
        assertEquals(asked, door.requestedAt)
        assertEquals(Instant.parse("2026-11-26T12:10:00Z"), door.opensAt)
        assertEquals("Opens in 10:00", BudgetText.wait(door, asked))
    }

    @Test
    fun theServersDoorWinsOverOneAskedForHere() {
        val budget = budget(waitingDoor)
        assertEquals(7L, DoorPending(requestedAt = Instant.parse("2026-11-26T12:00:00Z")).apply(budget)!!.door!!.id)
    }

    @Test
    fun aCancelHereTakesTheWaitingDoorOffAtOnce() {
        assertNull(DoorPending(cancels = setOf(7L)).apply(budget(waitingDoor))!!.door)
        // Only a waiting door can be cancelled; an open one stays as the server says.
        val open = budget("""{"id": 7, "state": "open", "opens_at": "2026-11-26T10:10:00Z"}""")
        assertEquals("open", DoorPending(cancels = setOf(7L)).apply(open)!!.door!!.state)
    }

    @Test
    fun aDoorOverOnTheServerMakesRoomForOneAskedHere() {
        val ended = budget("""{"id": 7, "state": "ended"}""")
        assertEquals(Door.LOCAL_ID, DoorPending(requestedAt = Instant.parse("2026-11-26T12:00:00Z")).apply(ended)!!.door!!.id)
    }
}
