package dev.k80.noir.dialer.data

import android.provider.CallLog

/** What the numbers at the tabs still count. They go away once the user has looked at the page, whether or not everything was opened. */
class Seen(private val settings: Settings) {
    /** Missed calls of the last day that came in after the user has last looked. */
    fun missed(calls: List<LoggedCall>, now: Long = System.currentTimeMillis()): Int {
        val since = maxOf(settings.text(CALLS).toLongOrNull() ?: 0, now - DAY)
        return calls.count { it.type == CallLog.Calls.MISSED_TYPE && it.agentEnding == null && it.at > since }
    }

    /** Only what was in the list counts as seen, because a call may come in at just that moment. */
    fun sawCalls(calls: List<LoggedCall>) {
        if (calls.isNotEmpty()) settings.set(CALLS, "${calls.maxOf { it.at }}")
    }

    /** A message bears the time at which its call began, so one that ended after the last look is only known by its number. Numbers of deleted ones are used again, so the time counts too. */
    fun messages(unread: List<Pair<Long, Long>>): Int {
        val (id, at) = settings.text(MESSAGES).split(' ').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 } ?: listOf(0L, 0L)
        return unread.count { it.first > id || it.second > at }
    }

    fun sawMessages(unread: List<Pair<Long, Long>>) {
        if (unread.isNotEmpty()) settings.set(MESSAGES, "${unread.maxOf { it.first }} ${unread.maxOf { it.second }}")
    }

    companion object {
        const val CALLS = "seen_calls"
        const val MESSAGES = "seen_messages"
        private const val DAY = 86_400_000L
    }
}
