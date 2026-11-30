package cyou.rime.telemetry.collector

import org.json.JSONObject

/** Release tags as the release workflow names them: r97, the workflow's run number. */
internal object ReleaseTags {
    private val pattern = Regex("^r(\\d{1,9})$")

    fun number(tag: String?): Int? = tag?.trim()?.let { pattern.matchEntire(it) }?.groupValues?.get(1)?.toIntOrNull()

    /**
     * Whether [latest] is a later release than [own]. False when either is not
     * a release tag, so a build made from a branch never says it is behind.
     */
    fun newer(latest: String?, own: String?): Boolean {
        val latestNumber = number(latest) ?: return false
        val ownNumber = number(own) ?: return false
        return latestNumber > ownNumber
    }
}

/** What GitHub answered: its status, its ETag and the body. */
internal data class ReleaseAnswer(val status: Int, val etag: String?, val body: String?)

/** The latest release the phone has seen, and the ETag of that answer. */
internal data class ReleaseSeen(val tag: String? = null, val url: String? = null, val etag: String? = null)

/**
 * GitHub's latest release, asked with the ETag of the last answer, so an
 * unchanged release costs a 304 and no body.
 */
internal object ReleaseCheck {
    /** The If-None-Match to send: only with a release already saved, so a 304 always has something to keep. */
    fun ifNoneMatch(seen: ReleaseSeen): String? = seen.etag?.takeIf { it.isNotBlank() && seen.tag != null }

    /** What is kept after [answer]; null (not reached) and refusals keep what was seen. */
    fun after(seen: ReleaseSeen, answer: ReleaseAnswer?): ReleaseSeen {
        if (answer == null || answer.status != 200) return seen
        val release = runCatching { JSONObject(answer.body.orEmpty()) }.getOrNull() ?: return seen
        val tag = release.optString("tag_name").trim()
        if (ReleaseTags.number(tag) == null || release.optBoolean("draft") || release.optBoolean("prerelease")) return seen
        val url = release.optString("html_url").takeIf { it.startsWith("https://github.com/") }
        return ReleaseSeen(tag, url, answer.etag?.takeIf { it.isNotBlank() })
    }
}
