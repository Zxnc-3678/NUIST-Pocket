package cn.nuist.pocket.data

import org.junit.Assert.*
import org.junit.Test

class ReleaseCheckTest {
    private fun response(tag: String) = """{"tag_name":"$tag","draft":false,"prerelease":false}"""

    @Test fun comparesVersionComponentsNumerically() {
        assertTrue(compareRelease("1.1.9", response("v1.1.10")).newer)
        assertTrue(compareRelease("1.9.9", response("1.10.0")).newer)
        assertTrue(compareRelease("1.9.9", response("v2.0.0")).newer)
    }

    @Test fun neverRecommendsTheSameOrAnOlderVersion() {
        assertFalse(compareRelease("1.1.1", response("v1.1.1")).newer)
        assertFalse(compareRelease("1.1.1", response("v1.1.0")).newer)
    }

    @Test fun rejectsDraftsPreviewsAndInvalidResponses() {
        val stable = response("v1.2.0")
        listOf(stable.replaceFirst("false", "true"), stable.replace("false}", "true}"),
            response("v1.3.0-beta"), response("../other"), "{}", "not json").forEach {
            assertTrue(runCatching { compareRelease("1.1.1", it) }.isFailure)
        }
    }
}
