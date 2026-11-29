package cyou.rime.telemetry.collector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class BreakPaintingTest {
    private fun session(id: Long = 41, drops: List<String> = emptyList(), local: Boolean = false) = EarnSession(
        id, "work", 3, "break", Instant.parse("2026-11-29T10:00:00Z"), Instant.parse("2026-11-29T10:25:00Z"),
        Instant.parse("2026-11-29T10:30:00Z"), false, Instant.parse("2026-11-29T10:30:00Z"), 3, false, local = local, drops = drops,
    )

    @Test
    fun readsTheServersDrops() {
        val item = JSONObject("""{"id": 41, "kind": "work", "phase": "break", "drops": ["task", "task", "other", "distraction", "none"]}""")
        assertEquals(listOf("task", "task", "other", "distraction", "none"), Earn.session(item).drops)
        assertEquals(emptyList<String>(), Earn.session(JSONObject("""{"id": 41, "kind": "work"}""")).drops)
    }

    @Test
    fun onePerStretchInTheirColours() {
        val painting = BreakPainting.of(session(drops = listOf("task", "other", "distraction", "none", "something new")))
        val drops = painting.drops(300f)
        assertEquals(5, drops.size)
        assertEquals(listOf(0xFFD9672C.toInt(), 0xFF2F5FA0.toInt(), 0xFF6F6A78.toInt(), 0xFF5A5550.toInt(), 0xFF5A5550.toInt()), drops.map { it.color })
    }

    @Test
    fun withoutDropsTheBreakIsCalm() {
        assertEquals(BreakPainting.CALM, BreakPainting.of(session()).kinds)
        assertEquals(BreakPainting.CALM, BreakPainting.of(null).kinds)
        val colours = BreakPainting.of(null).drops(300f).map { it.color }.toSet()
        assertEquals(setOf(BreakPainting.color("other"), BreakPainting.color("none")), colours)
    }

    @Test
    fun theSameSessionPaintsTheSamePicture() {
        val kinds = listOf("task", "task", "other")
        assertEquals(BreakPainting.of(session(drops = kinds)).drops(300f), BreakPainting.of(session(drops = kinds)).drops(300f))
        assertNotEquals(BreakPainting.of(session(41, kinds)).drops(300f), BreakPainting.of(session(42, kinds)).drops(300f))
        // A session only this phone knows is seeded by its end, not by the shared local id.
        assertEquals(Instant.parse("2026-11-29T10:25:00Z").epochSecond.toInt(), BreakPainting.seedOf(session(EarnLocal.LOCAL_SESSION, local = true)))
    }

    @Test
    fun matchesTheApprovedMocksRandomNumbers() {
        // build/design/break-drops.html: rng(19), first drop x = w*(0.1+0.8*r()).
        var s = 19L
        s = (s * 1664525L + 1013904223L) and 0xFFFFFFFFL
        val first = (s.toDouble() / 4294967296.0).toFloat()
        assertEquals(0.1f + 0.8f * first, BreakPainting(19, listOf("task")).drops(300f).single().x, 1e-6f)
    }

    @Test
    fun theDropsLandInTurnAndAreDoneBeforeTheBreakEnds() {
        for (seconds in listOf(30f, 300f, 900f)) {
            val drops = BreakPainting(7, BreakPainting.SAMPLE).drops(seconds)
            assertEquals(BreakPainting.FIRST_SECONDS, drops.first().start, 0.001f)
            assertTrue(drops.zipWithNext().all { (a, b) -> a.start <= b.start })
            if (seconds >= 60f) assertTrue(drops.last().start + drops.last().spread <= seconds)
            drops.forEach {
                assertTrue(it.x in 0.1f..0.9f && it.y in 0.06f..0.86f && it.radius in 0.32f..0.62f && it.spread in 18f..24f)
            }
        }
    }

    @Test
    fun aDropSpreadsOnceAndStays() {
        val drop = BreakPainting(3, listOf("task")).drops(300f).single()
        assertNull(drop.spreadAt(drop.start - 0.1f))
        assertEquals(0f, drop.spreadAt(drop.start)!!, 1e-6f)
        assertEquals(1f, drop.spreadAt(drop.start + drop.spread)!!, 1e-6f)
        assertEquals(1f, drop.spreadAt(drop.start + 1000f)!!, 1e-6f)
        assertTrue(drop.spreading(drop.start + 1f))
        assertTrue(!drop.spreading(drop.start + drop.spread + 5f))
    }

    @Test
    fun aVeryLongPomodoroIsThinned() {
        val kinds = List(40) { if (it % 2 == 0) "task" else "other" }
        assertEquals(BreakPainting.MAX_DROPS, BreakPainting(1, kinds).drops(600f).size)
    }
}
