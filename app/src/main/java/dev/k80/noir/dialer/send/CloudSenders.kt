package dev.k80.noir.dialer.send

import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okio.BufferedSink
import org.json.JSONObject

/** Where to sign in. Every service only gives access to what this app puts there, as far as it offers that. */
enum class Cloud(val ask: String, val token: String, val scope: String, val more: Map<String, String> = emptyMap()) {
    DROPBOX("https://www.dropbox.com/oauth2/authorize", "https://api.dropboxapi.com/oauth2/token", "files.content.write", mapOf("token_access_type" to "offline")),
    DRIVE("https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token", "https://www.googleapis.com/auth/drive.file", mapOf("access_type" to "offline", "prompt" to "consent")),
    ONEDRIVE("https://login.microsoftonline.com/common/oauth2/v2.0/authorize", "https://login.microsoftonline.com/common/oauth2/v2.0/token", "Files.ReadWrite.AppFolder offline_access"),
    BOX("https://account.box.com/api/oauth2/authorize", "https://api.box.com/oauth2/token", "");

    companion object { fun of(kind: Kind) = valueOf(kind.name) }
}

class CloudSender(private val web: Web, private val now: () -> Long = System::currentTimeMillis, private val at: (String) -> String = { it }) : Sender {
    override fun send(target: Target, parcel: Parcel): Map<String, String> {
        val fresh = if ((target.values[Target.UNTIL]?.toLongOrNull() ?: 0) > now() + 60_000) emptyMap() else renew(target)
        val access = "Bearer " + (fresh[Target.ACCESS] ?: target.values[Target.ACCESS].orEmpty())
        try {
            when (target.kind) {
                Kind.DROPBOX -> dropbox(access, parcel)
                Kind.DRIVE -> drive(access, target[Field.FOLDER], parcel)
                Kind.ONEDRIVE -> oneDrive(access, parcel)
                Kind.BOX -> box(access, target[Field.FOLDER], parcel)
                else -> error(target.kind)
            }
        } catch (wrong: Exception) {
            // Box gives every sign-in only once: the new one must be kept even if sending fails.
            throw if (fresh.isEmpty()) wrong else Renewed(fresh, wrong)
        }
        return fresh
    }

    class Renewed(val values: Map<String, String>, override val cause: Exception) : java.io.IOException(cause.message, cause)

    private fun renew(target: Target): Map<String, String> {
        val refresh = target.values[Target.REFRESH].orEmpty().ifEmpty { throw Refused("Sign in again") }
        return token(target, mapOf("grant_type" to "refresh_token", "refresh_token" to refresh))
    }

    /** Exchanges the word of the browser or an older sign-in for a new one. */
    fun token(target: Target, extra: Map<String, String>): Map<String, String> {
        val form = FormBody.Builder().add("client_id", target[Field.APP_ID])
        if (target[Field.APP_SECRET].isNotEmpty()) form.add("client_secret", target[Field.APP_SECRET])
        for ((key, value) in extra) form.add(key, value)
        return web.call(Request.Builder().url(at(Cloud.of(target.kind).token)).post(form.build()).build()) { answer ->
            val made = JSONObject(answer.body.string())
            buildMap {
                put(Target.ACCESS, made.getString("access_token"))
                made.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { put(Target.REFRESH, it) }
                put(Target.UNTIL, "${now() + made.optLong("expires_in", 3600) * 1000}")
            }
        }
    }

    private fun request(url: String, access: String) = Request.Builder().url(at(url)).header("Authorization", access)

    private fun dropbox(access: String, parcel: Parcel) {
        // Headers can only carry plain letters.
        val where = JSONObject().put("path", "/" + parcel.name).put("mode", "overwrite").put("mute", true).toString().map { if (it.code in 32..126) "$it" else "\\u%04x".format(it.code) }.joinToString("")
        web.call(request("https://content.dropboxapi.com/2/files/upload", access).header("Dropbox-API-Arg", where).post(parcel.file.asRequestBody("application/octet-stream".toMediaType())).build()) { }
    }

    private fun drive(access: String, folder: String, parcel: Parcel) {
        val about = JSONObject().put("name", parcel.name)
        if (folder.isNotEmpty()) {
            val kind = "application/vnd.google-apps.folder"
            val quoted = folder.replace("\\", "\\\\").replace("'", "\\'")
            val find = at("https://www.googleapis.com/drive/v3/files").toHttpUrl().newBuilder().addQueryParameter("q", "name='$quoted' and mimeType='$kind' and trashed=false").addQueryParameter("fields", "files(id)").build()
            val found = web.call(Request.Builder().url(find).header("Authorization", access).build()) { JSONObject(it.body.string()).optJSONArray("files")?.optJSONObject(0)?.optString("id") }
            val id = found ?: web.call(request("https://www.googleapis.com/drive/v3/files", access).post(JSONObject().put("name", folder).put("mimeType", kind).body()).build()) { JSONObject(it.body.string()).getString("id") }
            about.put("parents", org.json.JSONArray().put(id))
        }
        val place = web.call(request("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable", access).header("X-Upload-Content-Type", parcel.type).post(about.body()).build()) { it.header("Location") } ?: throw java.io.IOException("Location ?")
        web.call(Request.Builder().url(place).put(parcel.file.asRequestBody(parcel.type.toMediaType())).build()) { }
    }

    private fun oneDrive(access: String, parcel: Parcel) {
        val url = at("https://graph.microsoft.com/v1.0/me/drive/special").toHttpUrl().newBuilder().addPathSegment("approot:").addPathSegment(parcel.name + ":").addPathSegment("createUploadSession").build()
        val place = web.call(Request.Builder().url(url).header("Authorization", access).post(JSONObject().put("item", JSONObject().put("@microsoft.graph.conflictBehavior", "replace")).body()).build()) { JSONObject(it.body.string()).getString("uploadUrl") }
        val size = parcel.file.length()
        var from = 0L
        while (from < size) {
            val count = minOf(PART, size - from)
            // This address is a secret of its own. It must not get the sign-in as well.
            web.call(Request.Builder().url(place).header("Content-Range", "bytes $from-${from + count - 1}/$size").put(Part(parcel.file, from, count)).build()) { }
            from += count
        }
    }

    private fun box(access: String, folder: String, parcel: Parcel) {
        if (parcel.file.length() > 50_000_000) throw Refused("> 50 MB")
        val parent = if (folder.isEmpty()) "0" else web.call(request("https://api.box.com/2.0/folders", access).post(JSONObject().put("name", folder).put("parent", JSONObject().put("id", "0")).body()).build(), { it in 200..299 || it == 409 }) { answer ->
            val made = JSONObject(answer.body.string())
            if (answer.code == 409) made.getJSONObject("context_info").getJSONArray("conflicts").getJSONObject(0).getString("id") else made.getString("id")
        }
        val about = JSONObject().put("name", parcel.name).put("parent", JSONObject().put("id", parent)).toString()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("attributes", about).addFormDataPart("file", parcel.name, parcel.file.asRequestBody(parcel.type.toMediaType())).build()
        // 409: the file is there already, from a try whose answer got lost.
        web.call(request("https://upload.box.com/api/2.0/files/content", access).post(body).build(), { it in 200..299 || it == 409 }) { }
    }

    private class Part(private val file: java.io.File, private val from: Long, private val count: Long) : RequestBody() {
        override fun contentType(): MediaType? = null
        override fun contentLength() = count
        override fun writeTo(sink: BufferedSink) = java.io.RandomAccessFile(file, "r").use { input ->
            input.seek(from)
            val part = ByteArray(65_536)
            var left = count
            while (left > 0) {
                val got = input.read(part, 0, minOf(left, part.size.toLong()).toInt())
                if (got < 0) throw java.io.EOFException()
                sink.write(part, 0, got)
                left -= got
            }
        }
    }

    /** Microsoft wants multiples of 320 KiB. */
    private companion object { const val PART = 320L * 1024 * 32 }
}
