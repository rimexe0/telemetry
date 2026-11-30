package cyou.rime.telemetry.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseCheckTest {
    private fun release(tag: String, extra: String = "") =
        """{"tag_name":"$tag","html_url":"https://github.com/rimexe0/telemetry/releases/tag/$tag"$extra}"""

    @Test
    fun aLaterRunNumberIsNewerComparedAsNumbersNotText() {
        assertTrue(ReleaseTags.newer("r98", "r97"))
        assertTrue(ReleaseTags.newer("r100", "r99"))
        assertFalse(ReleaseTags.newer("r97", "r97"))
        assertFalse(ReleaseTags.newer("r96", "r97"))
        assertFalse(ReleaseTags.newer("r99", "r100"))
    }

    @Test
    fun aBuildWithoutAReleaseTagIsNeverBehind() {
        assertFalse(ReleaseTags.newer("r98", ""))
        assertFalse(ReleaseTags.newer("r98", null))
        assertFalse(ReleaseTags.newer("v1.2", "r97"))
        assertFalse(ReleaseTags.newer(null, "r97"))
        assertNull(ReleaseTags.number("r"))
        assertEquals(97, ReleaseTags.number(" r97 "))
    }

    @Test
    fun theSavedEtagIsSentOnlyWithASavedRelease() {
        assertEquals("W/\"a\"", ReleaseCheck.ifNoneMatch(ReleaseSeen("r97", null, "W/\"a\"")))
        assertNull(ReleaseCheck.ifNoneMatch(ReleaseSeen(null, null, "W/\"a\"")))
        assertNull(ReleaseCheck.ifNoneMatch(ReleaseSeen("r97", null, "")))
        assertNull(ReleaseCheck.ifNoneMatch(ReleaseSeen()))
    }

    @Test
    fun notModifiedKeepsTheReleaseAndItsEtag() {
        val seen = ReleaseSeen("r97", "https://github.com/rimexe0/telemetry/releases/tag/r97", "W/\"a\"")
        assertEquals(seen, ReleaseCheck.after(seen, ReleaseAnswer(304, "W/\"a\"", null)))
    }

    @Test
    fun aNewAnswerReplacesTheReleaseAndTheEtag() {
        val seen = ReleaseSeen("r97", null, "W/\"a\"")
        val after = ReleaseCheck.after(seen, ReleaseAnswer(200, "W/\"b\"", release("r98")))
        assertEquals(ReleaseSeen("r98", "https://github.com/rimexe0/telemetry/releases/tag/r98", "W/\"b\""), after)
    }

    @Test
    fun anAnswerWithoutAnEtagForgetsTheOldOne() {
        val after = ReleaseCheck.after(ReleaseSeen("r97", null, "W/\"a\""), ReleaseAnswer(200, null, release("r98")))
        assertEquals("r98", after.tag)
        assertNull(after.etag)
    }

    @Test
    fun failuresAndOddAnswersKeepWhatWasSeen() {
        val seen = ReleaseSeen("r97", null, "W/\"a\"")
        assertEquals(seen, ReleaseCheck.after(seen, null))
        assertEquals(seen, ReleaseCheck.after(seen, ReleaseAnswer(403, "W/\"x\"", null)))
        assertEquals(seen, ReleaseCheck.after(seen, ReleaseAnswer(200, "W/\"x\"", "not json")))
        assertEquals(seen, ReleaseCheck.after(seen, ReleaseAnswer(200, "W/\"x\"", release("latest"))))
        assertEquals(seen, ReleaseCheck.after(seen, ReleaseAnswer(200, "W/\"x\"", release("r98", ",\"prerelease\":true"))))
    }
}
