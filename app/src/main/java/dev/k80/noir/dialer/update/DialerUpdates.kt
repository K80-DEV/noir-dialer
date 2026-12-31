package dev.k80.noir.dialer.update

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import dev.k80.noir.dialer.BuildConfig
import dev.k80.noir.dialer.record.HelperLink
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

internal object DialerUpdates {
    private const val RELEASES = "https://api.github.com/repos/K80-DEV/noir-dialer/releases/latest"
    private const val RELEASES_LIST = "https://api.github.com/repos/K80-DEV/noir-dialer/releases?per_page=10"
    private const val LATEST_WEB = "https://github.com/K80-DEV/noir-dialer/releases/latest"
    private const val ATOM_FEED = "https://github.com/K80-DEV/noir-dialer/releases.atom"
    private const val ASSETS_WEB = "https://github.com/K80-DEV/noir-dialer/releases/expanded_assets/"
    private const val DOWNLOADS = "https://github.com/K80-DEV/noir-dialer/releases/download"
    private const val JOB_ID = 527150
    private const val MAX_APK_BYTES = 150L * 1024 * 1024
    private const val MAX_METADATA_BYTES = 1024L * 1024
    private val version = Regex("""v?(0|[1-9][0-9]{0,8})(?:\.(0|[1-9][0-9]{0,8})){0,5}""")
    private val client = OkHttpClient.Builder().followSslRedirects(false).callTimeout(10, TimeUnit.MINUTES)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val checker = client.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()

    internal data class DownloadProgress(val received: Long = 0L, val total: Long = 0L, val running: Boolean = false) {
        val fraction: Float? get() = if (total > 0L) (received.toFloat() / total).coerceIn(0f, 1f) else null
    }
    private val _progress = kotlinx.coroutines.flow.MutableStateFlow(DownloadProgress())
    val progress: kotlinx.coroutines.flow.StateFlow<DownloadProgress> = _progress

    internal data class Release(val tag: String, val name: String, val bytes: Long, val sha256: String? = null, val notes: String = "", val helperAsset: String? = null, val helperBytes: Long = 0, val helperSha256: String? = null)

    fun preferences(context: Context) = context.getSharedPreferences("release_updates", Context.MODE_PRIVATE)
    const val HELPER_PACKAGE = "dev.k80.noir.dialer.helper"
    fun enabled(context: Context) = preferences(context).getBoolean("enabled", false)
    fun includePrereleases(context: Context) = preferences(context).getBoolean("include_prereleases", false)
    fun setIncludePrereleases(context: Context, value: Boolean) = preferences(context).edit().putBoolean("include_prereleases", value).apply()
    fun skippedTag(context: Context): String? = preferences(context).getString("skipped_tag", null)
    fun skipTag(context: Context, tag: String?) = preferences(context).edit().apply {
        if (tag == null) remove("skipped_tag") else putString("skipped_tag", tag)
    }.apply()

    /**
     * The names this updater manages: the dialer is NOIR-Dialer-<tag>.apk, the helper adds -Helper.
     * Each download wipes only its own family from updates/ready, so the verified dialer APK is
     * still there when the helper step finishes and the installer is handed its file.
     */
    internal fun isHelperApk(name: String) = name.startsWith("NOIR-Dialer-Helper")
    internal fun isDialerApk(name: String) = name.startsWith("NOIR-Dialer-") && !isHelperApk(name)

    /** Downloads and checks the companion helper APK, and answers it with its version code. */
    @Synchronized
    fun downloadHelper(context: Context, release: Release): Pair<File, Long> {
        val name = release.helperAsset ?: error("The newer release has no helper APK.")
        val folder = File(context.cacheDir, "updates/ready").apply { mkdirs() }
        val staging = File(context.cacheDir, "updates/staging").apply { mkdirs() }
        staging.listFiles()?.filter { it.name.startsWith("download-") }?.forEach { it.delete() }
        val partial = File.createTempFile("download-", ".apk", staging)
        try {
            val request = Request.Builder().url("$DOWNLOADS/${release.tag}/$name").build()
            val hasher = MessageDigest.getInstance("SHA-256")
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful && response.request.url.isHttps) { "Could not download the helper APK." }
                val body = checkNotNull(response.body)
                val cap = if (release.helperBytes > 0) release.helperBytes else MAX_APK_BYTES
                val expected = if (release.helperBytes > 0) release.helperBytes else body.contentLength().takeIf { it > 0 }
                body.byteStream().use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var received = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            check(received <= cap) { "Helper APK is larger than the release listing." }
                            hasher.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            _progress.value = DownloadProgress(received, expected ?: 0L, running = true)
                        }
                        if (expected != null) check(received == expected) { "Helper download was incomplete." }
                    }
                }
            }
            val actual = hasher.digest().joinToString("") { "%02x".format(it) }
            val helperDigest = checkNotNull(release.helperSha256) { "The release listing did not provide the helper checksum." }
            check(actual == helperDigest) { "Helper checksum did not match the release listing." }
            verifyHelper(context, release, partial)
            val file = File(folder, name)
            if (file.exists()) file.delete()
            check(partial.renameTo(file)) { "Could not save the verified helper update." }
            folder.listFiles()?.filter { it.extension == "apk" && isHelperApk(it.name) && it != file }?.forEach { it.delete() }
            @Suppress("DEPRECATION")
            val version = context.packageManager.getPackageArchiveInfo(file.path, 0)?.longVersionCode ?: 0
            return file to version
        } finally {
            partial.delete()
            _progress.value = DownloadProgress()
        }
    }

    fun cleanReady(context: Context) {
        val folder = File(context.cacheDir, "updates/ready")
        folder.listFiles()?.filter { it.extension == "apk" }?.forEach { it.delete() }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (enabled) {
            check(scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, UpdateCheckJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setPeriodic(TimeUnit.DAYS.toMillis(1))
                .build()) == JobScheduler.RESULT_SUCCESS) { "Android could not schedule update checks." }
        } else {
            scheduler.cancel(JOB_ID)
        }
        preferences(context).edit().putBoolean("enabled", enabled).apply()
    }

    /** One to six dot-separated segments; the shorter side is zero-padded for comparison. */
    private fun versionParts(value: String): List<Int>? =
        version.matchEntire(value)?.value?.removePrefix("v")?.split(".")?.map { it.toInt() }

    internal fun parseRelease(metadata: JSONObject, installed: String, allowPrerelease: Boolean = false): Release? {
        if (metadata.optBoolean("draft") || (!allowPrerelease && metadata.optBoolean("prerelease"))) return null
        val tag = metadata.getString("tag_name")
        val next = versionParts(tag) ?: error("Unsupported release version format.")
        val current = versionParts(installed) ?: error("Unsupported installed version format.")
        val width = maxOf(next.size, current.size)
        val order = (0 until width).map { i -> (next.getOrNull(i) ?: 0).compareTo(current.getOrNull(i) ?: 0) }
        if ((order.firstOrNull { it != 0 } ?: 0) <= 0) return null
        val name = "NOIR-Dialer-$tag.apk"
        val assets = metadata.getJSONArray("assets")
        val asset = (0 until assets.length()).map(assets::getJSONObject).singleOrNull {
            it.optString("name") == name && it.optString("state") == "uploaded"
        } ?: error("The newer release is missing its dialer APK.")
        val bytes = asset.getLong("size")
        require(bytes in 1..MAX_APK_BYTES) { "Unexpected APK size." }
        val digest = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()
        val helperName = "NOIR-Dialer-Helper-$tag.apk"
        val helper = (0 until assets.length()).map(assets::getJSONObject).singleOrNull {
            it.optString("name") == helperName && it.optString("state") == "uploaded"
        }
        val helperBytes = helper?.optLong("size") ?: 0L
        require(helper == null || helperBytes in 1..MAX_APK_BYTES) { "Unexpected helper APK size." }
        val helperDigest = helper?.optString("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()
        val notes = metadata.optString("body").trim().take(2_000)
        return Release(tag, name, bytes, digest, notes, if (helper != null) helperName else null, helperBytes, helperDigest)
    }

    fun check(allowPrerelease: Boolean = false): Release? {
        return try {
            checkViaApi(allowPrerelease)
        } catch (api: Exception) {
            // The API lane is rate-limited (HTTP 403/429) or unreachable. The github.com
            // pages serve the same release data and are not API-rate-limited, so the
            // update carries forward instead of failing in the user's face.
            val fallback = runCatching { checkViaWeb(allowPrerelease) }
            if (fallback.isSuccess) return fallback.getOrNull()
            error("Update check failed (${api.message}); the github.com fallback also failed (${fallback.exceptionOrNull()?.message}).")
        }
    }

    private fun checkViaApi(allowPrerelease: Boolean): Release? {
        val url = if (allowPrerelease) RELEASES_LIST else RELEASES
        val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json").build()
        return checker.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("${laneFailureNote(response)} (HTTP ${response.code}).")
            val source = checkNotNull(response.body).source()
            check(!source.request(MAX_METADATA_BYTES + 1)) { "GitHub returned an oversized release listing." }
            val body = source.readUtf8()
            if (allowPrerelease) {
                val arr = org.json.JSONArray(body)
                (0 until arr.length()).asSequence()
                    .mapNotNull { runCatching { parseRelease(arr.getJSONObject(it), BuildConfig.VERSION_NAME, allowPrerelease = true) }.getOrNull() }
                    .firstOrNull()
            } else {
                parseRelease(JSONObject(body), BuildConfig.VERSION_NAME, allowPrerelease = false)
            }
        }
    }

    /** Says when GitHub rate-limits the network, instead of a bare HTTP code. */
    private fun laneFailureNote(response: Response): String {
        if (response.code != 403 && response.code != 429) return "GitHub update check failed"
        val reset = response.headers["X-RateLimit-Reset"]?.toLongOrNull()?.let { epoch ->
            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, java.util.Locale.US).format(java.util.Date(epoch * 1000))
        }
        return if (reset != null) "GitHub is rate-limiting this network until about $reset" else "GitHub is rate-limiting this network"
    }

    /** The github.com pages: the latest-release redirect and the asset listing carry the same data. */
    private fun checkViaWeb(allowPrerelease: Boolean): Release? {
        val tag = if (allowPrerelease) {
            newestAtomTag(fetchText(ATOM_FEED)) ?: return null
        } else {
            checker.newCall(Request.Builder().url(LATEST_WEB).build()).execute().use { response ->
                check(response.isSuccessful) { "The github.com latest-release page failed (HTTP ${response.code})." }
                tagFromLatestUrl(response.request.url.toString()) ?: error("Unexpected latest-release redirect: ${response.request.url}")
            }
        }
        return fallbackRelease(tag, fetchText("$ASSETS_WEB$tag"), BuildConfig.VERSION_NAME)
    }

    private fun fetchText(url: String): String =
        checker.newCall(Request.Builder().url(url).build()).execute().use { response ->
            check(response.isSuccessful) { "github.com returned HTTP ${response.code} for the update fallback." }
            val source = checkNotNull(response.body).source()
            check(!source.request(MAX_METADATA_BYTES + 1)) { "github.com returned an oversized fallback listing." }
            source.readUtf8()
        }

    /** The release tag from a github.com/releases/latest redirect target. */
    internal fun tagFromLatestUrl(url: String): String? =
        Regex("/releases/tag/([^/?#]+)").find(url)?.groupValues?.get(1)

    /** The newest entry's tag from the releases atom feed; entries are newest-first. */
    internal fun newestAtomTag(atom: String): String? =
        Regex("<entry>.*?</entry>", RegexOption.DOT_MATCHES_ALL).find(atom)?.value
            ?.let { Regex("<title>([^<]+)</title>").find(it)?.groupValues?.get(1) }?.trim()

    /** The SHA-256 the release page shows for one asset, or null when the listing has none. */
    internal fun digestFromAssetsRow(fragment: String, assetName: String): String? =
        fragment.split("<li").firstOrNull { it.contains("/releases/download/") && it.contains("/$assetName\"") }
            ?.let { Regex("value=\"sha256:([0-9a-fA-F]{64})\"").find(it)?.groupValues?.get(1)?.lowercase() }

    /**
     * The same [Release] the API lane builds, from the web asset listing. Exact sizes are not
     * shown there, so bytes stay 0: downloads verify against the response Content-Length and
     * the SHA-256, which is the anchor that matters.
     */
    internal fun fallbackRelease(tag: String, fragment: String, installed: String): Release? {
        val next = versionParts(tag) ?: error("Unsupported release version format.")
        val current = versionParts(installed) ?: error("Unsupported installed version format.")
        val width = maxOf(next.size, current.size)
        val order = (0 until width).map { i -> (next.getOrNull(i) ?: 0).compareTo(current.getOrNull(i) ?: 0) }
        if ((order.firstOrNull { it != 0 } ?: 0) <= 0) return null
        val name = "NOIR-Dialer-$tag.apk"
        val helperName = "NOIR-Dialer-Helper-$tag.apk"
        return Release(tag, name, 0L, digestFromAssetsRow(fragment, name), "",
            if (fragment.contains("/$helperName\"")) helperName else null, 0L, digestFromAssetsRow(fragment, helperName))
    }

    @Synchronized
    fun download(context: Context, release: Release): File {
        val folder = File(context.cacheDir, "updates/ready").apply { mkdirs() }
        val staging = File(context.cacheDir, "updates/staging").apply { mkdirs() }
        staging.listFiles()?.filter { it.name.startsWith("download-") }?.forEach { it.delete() }
        val partial = File.createTempFile("download-", ".apk", staging)
        try {
            val request = Request.Builder().url("$DOWNLOADS/${release.tag}/${release.name}").build()
            val hasher = release.sha256?.let { MessageDigest.getInstance("SHA-256") }
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful && response.request.url.isHttps) { "Could not download the release APK." }
                val body = checkNotNull(response.body)
                val cap = if (release.bytes > 0) release.bytes else MAX_APK_BYTES
                val expected = if (release.bytes > 0) release.bytes else body.contentLength().takeIf { it > 0 }
                body.byteStream().use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var received = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            check(received <= cap) { "APK is larger than the release listing." }
                            hasher?.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            _progress.value = DownloadProgress(received, expected ?: 0L, running = true)
                        }
                        if (expected != null) check(received == expected) { "APK download was incomplete." }
                    }
                }
            }
            if (hasher != null && release.sha256 != null) {
                val actual = hasher.digest().joinToString("") { "%02x".format(it) }
                check(actual == release.sha256) { "APK checksum did not match the release listing." }
            }
            verifyApk(context, release, partial)
            val file = File(folder, release.name)
            if (file.exists()) file.delete()
            check(partial.renameTo(file)) { "Could not save the verified update." }
            folder.listFiles()?.filter { it.extension == "apk" && isDialerApk(it.name) && it != file }?.forEach { it.delete() }
            return file
        } finally {
            partial.delete()
            _progress.value = DownloadProgress()
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(context: Context, release: Release, file: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val incoming = checkNotNull(pm.getPackageArchiveInfo(file.path, flags)) { "The downloaded file is not a valid APK." }
        val installed = pm.getPackageInfo(context.packageName, flags)
        check(incoming.packageName == context.packageName &&
            incoming.longVersionCode > installed.longVersionCode &&
            incoming.versionName?.removePrefix("v") == release.tag.removePrefix("v")) {
            "The APK package or version does not match this update."
        }
        val oldSigners = installed.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val newSigners = incoming.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        check(oldSigners.isNotEmpty() && newSigners == oldSigners) {
            "The update was signed with a different key than the installed app."
        }
    }

    /** The helper's installed version code, or 0 when no helper is installed. */
    fun installedHelperCode(context: Context): Long =
        runCatching { context.packageManager.getPackageInfo(HELPER_PACKAGE, 0).longVersionCode }.getOrDefault(0)

    /**
     * Lets a current helper (version 5 or newer) replace itself through Shevery or Shizuku,
     * after the helper checks the APK again on its own. The answer is never trusted: the
     * install replaces the helper while it answers, so the installed version is the truth.
     */
    suspend fun silentHelperUpdate(context: Context, release: Release, helperFile: File, helperVersion: Long): Boolean {
        val sha256 = release.helperSha256 ?: return false
        val link = HelperLink(context)
        if (link.trouble() != null) return false
        try {
            val helper = link.connect(5_000) ?: return false
            val version = withContext(Dispatchers.IO) { link.ask(3) { helper.version() } } ?: return false
            if (version < 5) return false
            val answer = withContext(Dispatchers.IO) {
                link.ask(210) {
                    ParcelFileDescriptor.open(helperFile, ParcelFileDescriptor.MODE_READ_ONLY).use { apk ->
                        helper.installUpdate(apk, sha256, helperVersion)
                    }
                }
            }
            // A spoken refusal is final. Silence means the helper died mid-install, so the version decides.
            if (answer != null && answer.isNotEmpty()) return false
            return withContext(Dispatchers.IO) {
                val deadline = System.currentTimeMillis() + 60_000
                while (System.currentTimeMillis() < deadline) {
                    if (installedHelperCode(context) >= helperVersion) return@withContext true
                    Thread.sleep(1_000)
                }
                false
            }
        } finally {
            link.release()
        }
    }

    /** The helper is checked against the helper it replaces, or against the dialer when none is installed yet. */
    @Suppress("DEPRECATION")
    private fun verifyHelper(context: Context, release: Release, file: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val incoming = checkNotNull(pm.getPackageArchiveInfo(file.path, flags)) { "The downloaded file is not a valid APK." }
        check(incoming.packageName == HELPER_PACKAGE) { "The helper APK is for another app." }
        check(incoming.versionName?.removePrefix("v") == release.tag.removePrefix("v")) {
            "The helper version does not match this update."
        }
        val installed = runCatching { pm.getPackageInfo(HELPER_PACKAGE, flags) }.getOrNull()
        val own = pm.getPackageInfo(context.packageName, flags)
        val oldSigners = (installed ?: own).signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val newSigners = incoming.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        check(oldSigners.isNotEmpty() && newSigners == oldSigners) {
            "The helper was signed with a different key than the installed apps."
        }
        // Monotonicity is not checked here: a manually installed newer helper must not
        // block the dialer update. The installer itself refuses downgrades, and the
        // caller only installs the helper when its version is actually newer.
    }
}

