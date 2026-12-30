package dev.k80.noir.dialer.helper

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * The only way the helper replaces itself: the dialer hands over an APK it already checked,
 * and the helper checks it again before the shell puts it in place. This never runs on a
 * timer and never without the dialer asking — it happens when the user taps the update.
 */
object UpdateInstaller {
    private const val MAX_BYTES = 64L * 1024 * 1024
    private const val DIALER_PACKAGE = "dev.k80.noir.dialer"

    /** Pure checks, answerable in tests: "" when the update may go ahead, else what is wrong. */
    internal fun problem(
        expectedSha256: String,
        actualSha256: String,
        packageName: String,
        ownPackage: String,
        incomingVersion: Long,
        installedVersion: Long?,
        incomingSigners: Set<String>,
        installedSigners: Set<String>,
        familySigners: Set<String>,
    ): String = when {
        expectedSha256.isBlank() -> "no checksum was given"
        !actualSha256.equals(expectedSha256, ignoreCase = true) -> "the checksum did not match"
        packageName != ownPackage -> "that APK is not for this helper"
        incomingSigners.isEmpty() -> "that APK carries no signature"
        installedVersion == null ->
            if (incomingSigners == familySigners && familySigners.isNotEmpty()) ""
            else "that APK is not signed with the dialer's key"
        else -> when {
            incomingVersion <= installedVersion -> "this helper is not newer"
            incomingSigners == installedSigners -> ""
            else -> "that APK is signed with a different key"
        }
    }

    fun install(context: Context, access: SoundAccess, apk: ParcelFileDescriptor, sha256: String, versionCode: Long): String {
        val status = access.awaitManager()
        if (status != 0) return when (status) {
            1 -> "Shizuku or Shevery is not running"
            2 -> "Shizuku or Shevery does not allow the helper yet"
            else -> "the manager cannot be reached"
        }
        val (hash, bytes) = ParcelFileDescriptor.AutoCloseInputStream(apk).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            val digest = MessageDigest.getInstance("SHA-256")
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_BYTES) return "that APK is too large"
                digest.update(buffer, 0, count)
                out.write(buffer, 0, count)
            }
            if (total == 0L) return "the file was empty"
            digest.digest().joinToString("") { "%02x".format(it) } to out.toByteArray()
        }
        val file = File.createTempFile("helper-update-", ".apk", context.cacheDir)
        try {
            file.writeBytes(bytes)
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
                ?: return "that is not a valid APK"
            if (info.longVersionCode != versionCode) return "that APK is not the version the dialer named"
            val pm = context.packageManager
            val installed = runCatching { pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES) }.getOrNull()
            val family = runCatching { pm.getPackageInfo(DIALER_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES) }.getOrNull()
            val why = problem(
                expectedSha256 = sha256,
                actualSha256 = hash,
                packageName = info.packageName ?: "",
                ownPackage = context.packageName,
                incomingVersion = info.longVersionCode,
                installedVersion = installed?.longVersionCode,
                incomingSigners = signs(info),
                installedSigners = signs(installed),
                familySigners = signs(family),
            )
            if (why.isNotEmpty()) return why
            // The sound service does the install with the rights of the shell: the file travels as an
            // open pipe, so the shell needs no path of its own into the helper's private storage.
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pipe ->
                access.installUpdate(pipe)
            }
        } finally {
            file.delete()
        }
    }

    private fun signs(info: PackageInfo?): Set<String> {
        val signers = info?.signingInfo?.apkContentsSigners ?: return emptySet()
        return signers.map { it.toByteArray().joinToString("") { byte -> "%02x".format(byte) } }.toSet()
    }
}