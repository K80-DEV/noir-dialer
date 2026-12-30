package dev.k80.noir.dialer.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DialerUpdatesTest {
    @Test fun selectsDialerInsteadOfHelperAndComparesNumericVersions() {
        val release = release("v0.5.10", "NOIR-Dialer-Helper-v0.5.10.apk", "NOIR-Dialer-v0.5.10.apk")
        assertEquals("NOIR-Dialer-v0.5.10.apk", DialerUpdates.parseRelease(release, "0.5.9")?.name)
        assertNull(DialerUpdates.parseRelease(release, "0.5.10"))
        assertNull(DialerUpdates.parseRelease(release, "0.6.0"))
    }

    @Test fun skipsPrereleases() {
        assertNull(DialerUpdates.parseRelease(release("v0.6.0").put("prerelease", true), "0.5.4"))
    }

    @Test fun rejectsMissingDialerApkAndMalformedTags() {
        assertThrows(IllegalStateException::class.java) {
            DialerUpdates.parseRelease(release("v0.6.0", "NOIR-Dialer-Helper-v0.6.0.apk"), "0.5.4")
        }
        assertThrows(IllegalStateException::class.java) {
            DialerUpdates.parseRelease(release("v0.6.0/../../other"), "0.5.4")
        }
    }

    private fun release(tag: String, vararg assets: String) = JSONObject()
        .put("tag_name", tag)
        .put("assets", JSONArray(assets.map { JSONObject().put("name", it).put("state", "uploaded").put("size", 128) }))
}
