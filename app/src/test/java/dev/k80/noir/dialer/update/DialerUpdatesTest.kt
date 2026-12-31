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
    @Test fun fallbackLanesReadTagAndDigestFromGithubPages() {
        assertEquals("v0.6.0.1", DialerUpdates.tagFromLatestUrl("https://github.com/K80-DEV/noir-dialer/releases/tag/v0.6.0.1"))
        assertNull(DialerUpdates.tagFromLatestUrl("https://github.com/K80-DEV/noir-dialer/releases"))
        val atom = "<feed><entry><id>a</id><title>v0.7.0-rc1</title></entry><entry><title>v0.6.0.1</title></entry></feed>"
        assertEquals("v0.7.0-rc1", DialerUpdates.newestAtomTag(atom))
        assertEquals("9b26245fe8328f9cd0405d53f2e4fae1da18d4b9bdfe6d6ebbdcf6e9d87be1e0",
            DialerUpdates.digestFromAssetsRow(fragment, "NOIR-Dialer-v0.6.0.1.apk"))
        assertEquals("c4b9b3024cecda67923b523ac39b200cda6d7e20e65e2a1c2ca97b345dd3d87a",
            DialerUpdates.digestFromAssetsRow(fragment, "NOIR-Dialer-Helper-v0.6.0.1.apk"))
        assertNull(DialerUpdates.digestFromAssetsRow(fragment, "NOIR-Dialer-v0.6.0.2.apk"))
    }

    @Test fun fallbackReleaseMatchesApiShapeWithoutExactSizes() {
        val release = DialerUpdates.fallbackRelease("v0.6.0.1", fragment, "0.6.0")
        assertNotNull(release)
        assertEquals("NOIR-Dialer-v0.6.0.1.apk", release!!.name)
        assertEquals(0L, release.bytes)
        assertEquals("9b26245fe8328f9cd0405d53f2e4fae1da18d4b9bdfe6d6ebbdcf6e9d87be1e0", release.sha256)
        assertEquals("NOIR-Dialer-Helper-v0.6.0.1.apk", release.helperAsset)
        assertEquals("c4b9b3024cecda67923b523ac39b200cda6d7e20e65e2a1c2ca97b345dd3d87a", release.helperSha256)
        assertNull(DialerUpdates.fallbackRelease("v0.6.0", fragment, "0.6.0"))
        assertNull(DialerUpdates.fallbackRelease("v0.5.9", fragment, "0.6.0"))
    }

    @Test fun readyFolderWipesStayInTheirOwnFamily() {
        // The dialer APK must survive the helper download: the installer is handed that file after.
        assertTrue(DialerUpdates.isDialerApk("NOIR-Dialer-v0.6.0.4.apk"))
        assertFalse(DialerUpdates.isDialerApk("NOIR-Dialer-Helper-v0.6.0.4.apk"))
        assertTrue(DialerUpdates.isHelperApk("NOIR-Dialer-Helper-v0.6.0.4.apk"))
        assertFalse(DialerUpdates.isHelperApk("NOIR-Dialer-v0.6.0.4.apk"))
        assertFalse(DialerUpdates.isDialerApk("something-else.apk"))
        assertFalse(DialerUpdates.isHelperApk("something-else.apk"))
    }

    private val fragment = """
        <li><a href="/K80-DEV/noir-dialer/releases/download/v0.6.0.1/NOIR-Dialer-v0.6.0.1.apk">d</a>
        <button value="sha256:9B26245FE8328F9CD0405D53F2E4FAE1DA18D4B9BDFE6D6EBBDCF6E9D87BE1E0"></li>
        <li><a href="/K80-DEV/noir-dialer/releases/download/v0.6.0.1/NOIR-Dialer-Helper-v0.6.0.1.apk">h</a>
        <button value="sha256:c4b9b3024cecda67923b523ac39b200cda6d7e20e65e2a1c2ca97b345dd3d87a"></li>
    """
    private fun release(tag: String, vararg assets: String) = JSONObject()
        .put("tag_name", tag)
        .put("assets", JSONArray(assets.map { JSONObject().put("name", it).put("state", "uploaded").put("size", 128) }))
}
