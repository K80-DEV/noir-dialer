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
import org.json.JSONObject

internal object DialerUpdates {
    private const val RELEASES = "https://api.github.com/repos/K80-DEV/noir-dialer/releases/latest"
    private const val RELEASES_LIST = "https://api.github.com/repos/K80-DEV/noir-dialer/releases?per_page=10"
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
                body.byteStream().use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var received = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            check(received <= release.helperBytes) { "Helper APK is larger than the release listing." }
                            hasher.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            _progress.value = DownloadProgress(received, release.helperBytes, running = true)
                        }
                        check(received == release.helperBytes) { "Helper download was incomplete." }
                    }
                }
            }
            val actual = hasher.digest().joinToString("") { "%02x".format(it) }
            check(actual == release.helperSha256) { "Helper checksum did not match the release listing." }
            verifyHelper(context, release, partial)
            val file = File(folder, name)
            if (file.exists()) file.delete()
            check(partial.renameTo(file)) { "Could not save the verified helper update." }
            folder.listFiles()?.filter { it != file && it.extension == "apk" }?.forEach { it.delete() }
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
        val url = if (allowPrerelease) RELEASES_LIST else RELEASES
        val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json").build()
        return checker.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "GitHub update check failed (HTTP ${response.code})." }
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
                body.byteStream().use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var received = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            check(received <= release.bytes) { "APK is larger than the release listing." }
                            hasher?.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            _progress.value = DownloadProgress(received, release.bytes, running = true)
                        }
                        check(received == release.bytes) { "APK download was incomplete." }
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
            folder.listFiles()?.filter { it != file && it.extension == "apk" }?.forEach { it.delete() }
            return file
        } finally {
            partial.delete()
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

