package dev.k80.noir.dialer.rules

import java.time.DayOfWeek
import java.time.LocalDateTime

/** When a rule counts. Minutes of the day; an end before the start runs past midnight. */
data class Schedule(val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(), val from: Int = 0, val until: Int = 0) {
    fun covers(time: LocalDateTime): Boolean {
        val minute = time.hour * 60 + time.minute
        return when {
            from == until -> time.dayOfWeek in days
            from < until -> time.dayOfWeek in days && minute in from until until
            // After midnight, the night still belongs to the day on which it began.
            else -> minute >= from && time.dayOfWeek in days || minute < until && time.dayOfWeek.minus(1) in days
        }
    }
}
