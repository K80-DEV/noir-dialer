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

    @Test fun comparesUpToSixSegmentsWithZeroPadding() {
        val four = release("v0.5.8.1", "NOIR-Dialer-v0.5.8.1.apk")
        assertEquals("NOIR-Dialer-v0.5.8.1.apk", DialerUpdates.parseRelease(four, "0.5.8")?.name)
        assertEquals("NOIR-Dialer-v0.5.8.1.apk", DialerUpdates.parseRelease(four, "0.5.8.0")?.name)
        assertNull(DialerUpdates.parseRelease(four, "0.5.9"))
        val three = release("v0.5.8", "NOIR-Dialer-v0.5.8.apk")
        assertNull(DialerUpdates.parseRelease(three, "0.5.8.0.0.0"))
        assertEquals("NOIR-Dialer-v0.5.8.apk", DialerUpdates.parseRelease(three, "0.5.7.9")?.name)
        val six = release("v1.0.0.0.0.0", "NOIR-Dialer-v1.0.0.0.0.0.apk")
        assertEquals("NOIR-Dialer-v1.0.0.0.0.0.apk", DialerUpdates.parseRelease(six, "0.9.9.9.9.9")?.name)
        assertThrows(IllegalStateException::class.java) {
            DialerUpdates.parseRelease(release("v1.0.0.0.0.0.0", "NOIR-Dialer-v1.0.0.0.0.0.0.apk"), "0.5.8")
        }
    }

    @Test fun readsHelperAssetSizeAndDigest() {
        val metadata = JSONObject().put("tag_name", "v0.5.9")
            .put("assets", JSONArray(listOf(
                JSONObject().put("name", "NOIR-Dialer-v0.5.9.apk").put("state", "uploaded").put("size", 128),
                JSONObject().put("name", "NOIR-Dialer-Helper-v0.5.9.apk").put("state", "uploaded").put("size", 64).put("digest", "sha256:ABCDEF"),
            )))
        val found = DialerUpdates.parseRelease(metadata, "0.5.8")
        assertEquals("NOIR-Dialer-Helper-v0.5.9.apk", found?.helperAsset)
        assertEquals(64L, found?.helperBytes)
        assertEquals("abcdef", found?.helperSha256)
        // A release without the helper simply has none.
        val plain = DialerUpdates.parseRelease(release("v0.5.9", "NOIR-Dialer-v0.5.9.apk"), "0.5.8")
        assertNull(plain?.helperAsset)
        assertEquals(0L, plain?.helperBytes)
        assertNull(plain?.helperSha256)
    }
    private fun release(tag: String, vararg assets: String) = JSONObject()
        .put("tag_name", tag)
        .put("assets", JSONArray(assets.map { JSONObject().put("name", it).put("state", "uploaded").put("size", 128) }))
}
