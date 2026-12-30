package dev.k80.noir.dialer.agent

import dev.k80.noir.dialer.data.Talk
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The calls as a table, for example for a complaint about a company that does not stop. */
object TalkExport {
    fun csv(talks: List<Talk>, zone: ZoneId = ZoneId.systemDefault(), notesByNumber: Map<String, String> = emptyMap()): String = buildString {
        append("time,number,caller,company,asked_for,reason,message,result,words,notes\r\n")
        for (talk in talks) append(listOf(
            DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(talk.at).atZone(zone).withNano(0)), talk.number, talk.facts.name, talk.facts.company, talk.facts.asksFor, talk.facts.reason, talk.facts.message,
            talk.ending.name.lowercase(), talk.text, notesByNumber[talk.number].orEmpty(),
        ).joinToString(",", transform = ::cell)).append("\r\n")
    }

    /** A caller could say something that a spreadsheet would run as a formula. */
    private fun cell(text: String): String {
        val number = Regex("\\+[0-9]+").matches(text)
        val safe = if (!number && text.firstOrNull() in setOf('=', '+', '-', '@', '\t', '\r')) "'$text" else text
        return if (safe.any { it in ",\"\r\n" }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }
}
