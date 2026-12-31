package dev.k80.noir.dialer.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup

data class Person(val id: Long, val key: String, val name: String, val number: String, val photo: String?, val starred: Boolean)

/** The phone's contacts, only read. Without the permission, everybody is unknown. */
class People(private val context: Context, private val data: PhoneData) {
    private fun may() = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** The name in the contacts, or null. */
    fun name(number: String): String? {
        if (number.isEmpty() || !may()) return null
        val place = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            context.contentResolver.query(place, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    }

    /** The name in the contacts, or the user's own label for the number. */
    fun label(number: String): String? = name(number) ?: number.takeIf { it.isNotEmpty() }?.let(data::tag)

    /** Where the small picture of a contact is, or null. */
    fun photo(number: String): String? {
        if (number.isEmpty() || !may()) return null
        val place = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching { context.contentResolver.query(place, arrayOf(PhoneLookup.PHOTO_THUMBNAIL_URI), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
    }

    /** Null if the contacts cannot be asked. That is something else than not being in them. */
    fun has(number: String): Boolean? {
        if (!may()) return null
        val place = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching { context.contentResolver.query(place, arrayOf(PhoneLookup._ID), null, null, null)?.use { it.moveToFirst() } }.getOrNull()
    }

    fun all(): List<Person> {
        if (!may()) return emptyList()
        val rows = arrayOf(Phone.CONTACT_ID, Phone.LOOKUP_KEY, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.PHOTO_THUMBNAIL_URI, Phone.STARRED)
        return runCatching {
            context.contentResolver.query(Phone.CONTENT_URI, rows, null, null, "${Phone.SORT_KEY_PRIMARY} ASC")?.use {
                buildList {
                    while (it.moveToNext()) add(Person(it.getLong(0), it.getString(1).orEmpty(), it.getString(2).orEmpty(), it.getString(3).orEmpty(), it.getString(4), it.getInt(5) != 0))
                }
            }
        }.getOrNull().orEmpty().distinctBy { it.id to dev.k80.noir.dialer.rules.Numbers.clean(it.number) }
    }
}
