package dev.k80.noir.dialer.update

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import dev.k80.noir.dialer.BuildConfig
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal object DialerUpdates {
    private const val RELEASES = "https://api.github.com/repos/K80-DEV/noir-dialer/releases/latest"
    private const val DOWNLOADS = "https://github.com/K80-DEV/noir-dialer/releases/download"
    private const val JOB_ID = 527150
    private const val MAX_APK_BYTES = 150L * 1024 * 1024
    private const val MAX_METADATA_BYTES = 1024L * 1024
    private val version = Regex("""v?(0|[1-9][0-9]{0,8})(?:\.(0|[1-9][0-9]{0,8})){0,5}""")
    private val client = OkHttpClient.Builder().followSslRedirects(false).callTimeout(10, TimeUnit.MINUTES)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val checker = client.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()

    internal data class Release(val tag: String, val name: String, val bytes: Long, val sha256: String? = null, val notes: String = "", val helperAsset: String? = null)

    fun preferences(context: Context) = context.getSharedPreferences("release_updates", Context.MODE_PRIVATE)
    fun enabled(context: Context) = preferences(context).getBoolean("enabled", false)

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

    internal fun parseRelease(metadata: JSONObject, installed: String): Release? {
        if (metadata.optBoolean("draft") || metadata.optBoolean("prerelease")) return null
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
        val hasHelper = (0 until assets.length()).map(assets::getJSONObject).any {
            it.optString("name") == helperName && it.optString("state") == "uploaded"
        }
        val notes = metadata.optString("body").trim().take(2_000)
        return Release(tag, name, bytes, digest, notes, if (hasHelper) helperName else null)
    }

    fun check(): Release? {
        val request = Request.Builder().url(RELEASES).header("Accept", "application/vnd.github+json").build()
        return checker.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "GitHub update check failed (HTTP ${response.code})." }
            val source = checkNotNull(response.body).source()
            check(!source.request(MAX_METADATA_BYTES + 1)) { "GitHub returned an oversized release listing." }
            parseRelease(JSONObject(source.readUtf8()), BuildConfig.VERSION_NAME)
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
}

