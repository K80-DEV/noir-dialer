package dev.k80.noir.dialer.send

import org.json.JSONObject

/** One thing that has to be typed in for a place. */
enum class Field(val secret: Boolean = false, val optional: Boolean = false) {
    ADDRESS, USER, PASSWORD(secret = true), FOLDER(optional = true), TO, APP_ID, APP_SECRET(secret = true, optional = true), TOKEN(secret = true, optional = true)
}

enum class Kind(vararg val fields: Field, val cloud: Boolean = false) {
    FOLDER,
    WEBDAV(Field.ADDRESS, Field.USER, Field.PASSWORD),
    SFTP(Field.ADDRESS, Field.USER, Field.PASSWORD, Field.FOLDER),
    FTP(Field.ADDRESS, Field.USER, Field.PASSWORD, Field.FOLDER),
    EMAIL(Field.ADDRESS, Field.USER, Field.PASSWORD, Field.TO),
    WEBHOOK(Field.ADDRESS, Field.TOKEN),
    DROPBOX(Field.APP_ID, cloud = true),
    DRIVE(Field.APP_ID, Field.APP_SECRET, Field.FOLDER, cloud = true),
    ONEDRIVE(Field.APP_ID, cloud = true),
    BOX(Field.APP_ID, Field.APP_SECRET, Field.FOLDER, cloud = true),
}

/** A place that gets copies of recordings. [values] are the fields and what the place needs to remember, such as a sign-in. */
data class Target(val id: Long, val kind: Kind, val name: String, val values: Map<String, String>, val auto: Boolean) {
    operator fun get(field: Field) = values[field.name].orEmpty()

    fun json(): String = JSONObject(values).toString()

    companion object {
        const val TREE = "tree"
        const val HOST_KEY = "host_key"
        const val ACCESS = "access"
        const val REFRESH = "refresh"
        const val UNTIL = "until"

        fun values(json: String): Map<String, String> = JSONObject(json).let { all -> all.keys().asSequence().associateWith { all.getString(it) } }
    }
}

/** A file on its way out. [details] are for places that want to know more than the name. */
class Parcel(val file: java.io.File, val name: String, val type: String, val details: Map<String, String>)

/** Sends one file or throws. What it answers is remembered for the next time, such as a renewed sign-in. */
fun interface Sender {
    fun send(target: Target, parcel: Parcel): Map<String, String>
}

/** Trying again later will not help: the user has to change something. */
class Refused(message: String) : java.io.IOException(message)
