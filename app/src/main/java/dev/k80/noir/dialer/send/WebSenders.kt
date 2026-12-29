package dev.k80.noir.dialer.send

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Everything over http. A redirect is never followed, because it could take the password somewhere else. */
class Web {
    val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).writeTimeout(90, TimeUnit.SECONDS).build()

    fun address(typed: String): HttpUrl {
        val text = typed.trim()
        val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: throw Refused("$typed ?")
        if (!url.isHttps) Addresses.needOwn(url.host)
        return url
    }

    fun <T> call(request: Request, good: (Int) -> Boolean = { it in 200..299 }, read: (Response) -> T): T = client.newCall(request).execute().use { answer ->
        if (good(answer.code)) return read(answer)
        val text = "HTTP ${answer.code} " + runCatching { answer.peekBody(300).string().replace(Regex("\\s+"), " ").take(200) }.getOrDefault("")
        // Too many requests, a conflict or a broken server can be over soon. A wrong password is not.
        if (answer.code in setOf(400, 401, 403, 404, 405, 413) || answer.code in 300..399) throw Refused(text) else throw IOException(text)
    }
}

class WebDav(private val web: Web) : Sender {
    override fun send(target: Target, parcel: Parcel): Map<String, String> {
        val folder = web.address(target[Field.ADDRESS])
        val pass = Credentials.basic(target[Field.USER], target[Field.PASSWORD], Charsets.UTF_8)
        fun put() = web.call(Request.Builder().url(folder.newBuilder().addPathSegment("").build().newBuilder().addPathSegment(parcel.name).build().tidy()).header("Authorization", pass)
            .put(parcel.file.asRequestBody(parcel.type.toMediaType())).build(), { it in 200..299 || it == 404 || it == 409 }) { it.code }
        if (put() in 200..299) return emptyMap()
        // The folder is missing. Only the last part of the address is made.
        web.call(Request.Builder().url(folder).header("Authorization", pass).method("MKCOL", null).build(), { it in 200..299 || it == 405 }) { }
        val code = put()
        if (code !in 200..299) throw Refused("HTTP $code")
        return emptyMap()
    }

    /** No empty parts in the middle, whether the typed address ended with a slash or not. */
    private fun HttpUrl.tidy(): HttpUrl {
        val parts = pathSegments.filter { it.isNotEmpty() }
        return newBuilder().encodedPath("/").apply { parts.forEach(::addPathSegment) }.build()
    }
}

class Webhook(private val web: Web) : Sender {
    override fun send(target: Target, parcel: Parcel): Map<String, String> {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        for ((key, value) in parcel.details) body.addFormDataPart(key, value)
        body.addFormDataPart("file", parcel.name, parcel.file.asRequestBody(parcel.type.toMediaType()))
        val request = Request.Builder().url(web.address(target[Field.ADDRESS])).post(body.build())
        if (target[Field.TOKEN].isNotEmpty()) request.header("Authorization", "Bearer " + target[Field.TOKEN])
        return web.call(request.build()) { emptyMap() }
    }
}

internal val JSON = "application/json; charset=utf-8".toMediaType()
internal fun org.json.JSONObject.body() = toString().toRequestBody(JSON)
