package dev.k80.noir.dialer.agent

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Instances
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.Busy
import dev.k80.noir.dialer.rules.DayText
import dev.k80.noir.dialer.rules.Topic
import dev.k80.noir.dialer.rules.Trust
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** The few things that the agent may pass on, as plain text. Titles and places of appointments are not even read. */
class OwnFacts(private val context: Context) {
    private val settings get() = PhoneApp.of(context).settings

    fun texts(trust: Trust, topics: Set<Topic>): Map<Topic, String> = buildMap {
        for (topic in topics) {
            val text = when (topic) {
                Topic.FREE_OR_BUSY -> busy(LocalDate.now())?.let { all -> LocalTime.now().let { it.hour * 60 + it.minute }.let { now -> if (all.any { now in it.from until it.until }) "busy" else "nothing in the calendar" } }
                Topic.CALL_BACK_TIME -> settings.text(Settings.AGENT_CALL_BACK)
                Topic.CALENDAR_TIMES -> (0L..6L).mapNotNull { day ->
                    val date = LocalDate.now().plusDays(day)
                    busy(date)?.let { DayText.day("${date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} $date", it) }
                }.joinToString("; ")
                Topic.WHERE -> settings.text(Settings.AGENT_WHERE)
                Topic.OWN_TEXT -> trust.text
            }
            if (!text.isNullOrBlank()) put(topic, text)
        }
    }

    private fun busy(day: LocalDate): List<Busy>? {
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
        val zone = ZoneId.systemDefault()
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        val place = Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, start); ContentUris.appendId(it, end) }.build()
        fun minute(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
        return runCatching {
            context.contentResolver.query(place, arrayOf(Instances.BEGIN, Instances.END), "${Instances.AVAILABILITY}!=${Instances.AVAILABILITY_FREE} AND ${Instances.ALL_DAY}=0 AND ${Instances.VISIBLE}=1", null, null)?.use {
                buildList { while (it.moveToNext()) add(Busy(if (it.getLong(0) <= start) 0 else minute(it.getLong(0)), if (it.getLong(1) >= end) 24 * 60 else minute(it.getLong(1)))) }
            }
        }.getOrNull()
    }
}
