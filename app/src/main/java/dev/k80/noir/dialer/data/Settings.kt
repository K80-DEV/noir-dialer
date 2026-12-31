package dev.k80.noir.dialer.data

import android.content.Context
import androidx.core.content.edit
import dev.k80.noir.dialer.rules.AnswerSettings
import dev.k80.noir.dialer.rules.BlockSettings
import dev.k80.noir.dialer.rules.RecordSettings
import dev.k80.noir.dialer.rules.RecordWhom
import dev.k80.noir.dialer.rules.Screens
import dev.k80.noir.dialer.rules.SuspectSettings
import org.json.JSONArray
import org.json.JSONObject

class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun on(key: String, usual: Boolean = false) = store.getBoolean(key, usual)
    fun set(key: String, value: Boolean) = store.edit { putBoolean(key, value) }
    fun text(key: String, usual: String = "") = store.getString(key, usual) ?: usual
    fun set(key: String, value: String) = store.edit { putString(key, value) }
    fun keys(start: String) = store.all.keys.filter { it.startsWith(start) }
    fun list(key: String) = store.getStringSet(key, null).orEmpty().toList().sorted()
    fun set(key: String, value: List<String>) = store.edit { putStringSet(key, value.toSet()) }

    /** Order-preserving string list (SharedPreferences string sets are unordered). */
    fun orderedList(key: String): List<String> = text(key).split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    fun setOrderedList(key: String, value: List<String>) = set(key, value.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n"))

    fun blocking(data: PhoneData) = BlockSettings(data.blocks().map { it.second }, data.allowed() + list(RING_ALWAYS), on(BLOCK_HIDDEN), on(BLOCK_UNKNOWN), on(BLOCK_SPAM))

    fun suspects() = SuspectSettings(on(NEIGHBOURS), on(WAVES), on(TWICE), list(OWN_NUMBERS))

    fun answering(): AnswerSettings {
        val base = Screens.entries.firstOrNull { it.name == text(AGENT_SCREENS) } ?: Screens.NOBODY
        val now = java.time.LocalTime.now()
        val minutes = now.hour * 60 + now.minute
        val quiet = on(AGENT_QUIET_ON) && dev.k80.noir.dialer.rules.AnswerRules.quietActive(
            minutes,
            text(AGENT_QUIET_FROM, "1320").toIntOrNull() ?: 1320,
            text(AGENT_QUIET_UNTIL, "420").toIntOrNull() ?: 420,
        )
        val effective = if (quiet && (base == Screens.NOBODY || base == Screens.SUSPECTS)) Screens.UNKNOWN else base
        return AnswerSettings(on(AGENT_ON), effective, on(AGENT_VOICEMAIL), list(AGENT_SIMS))
    }

    fun recording() = RecordSettings(
        RecordWhom.entries.firstOrNull { it.name == text(RECORD_WHOM) } ?: RecordWhom.NOBODY,
        on(RECORD_IN, true), on(RECORD_OUT, true), list(RECORD_ALWAYS), list(RECORD_NEVER),
    )

    fun dump(): JSONObject = JSONObject().apply { for ((key, value) in store.all) if (key !in OWN && !key.startsWith("carrier_")) put(key, if (value is Set<*>) JSONArray(value) else value) }

    /** The settings of a backup win. */
    fun merge(all: JSONObject) = store.edit {
        for (key in all.keys()) if (key !in OWN && !key.startsWith("carrier_")) when (val value = all.get(key)) {
            is Boolean -> putBoolean(key, value)
            is String -> putString(key, value)
            is JSONArray -> putStringSet(key, (0 until value.length()).mapTo(HashSet()) { value.getString(it) })
        }
    }

    companion object {
        /** What only means something on this phone and now, or what a file must not decide. */
        private val OWN = setOf("redial_number", "redial_tries", HOME_ON, HOME_ACT, "agent_agreed", AGENT_READS, DEFAULT_SIM, SIM_ORDER, ENCRYPT_FIELDS, ENCRYPT_RECORDINGS, PQ_SFTP_KEX, PRIVACY_LOCK, Seen.CALLS, Seen.MESSAGES)
        const val HOME_ON = "home_on"
        const val HOME_ACT = "home_act"
        const val BLOCK_HIDDEN = "block_hidden"
        const val BLOCK_UNKNOWN = "block_unknown"
        const val BLOCK_SPAM = "block_spam"
        const val NEIGHBOURS = "suspect_neighbours"
        const val WAVES = "suspect_waves"
        const val TWICE = "suspect_twice"
        const val OWN_NUMBERS = "own_numbers"
        const val SUSPECTS_BLOCK = "suspects_block"
        const val UPLOAD_AGENT = "upload_agent"
        const val AGENT_READS = "agent_reads"
        const val AGENT_ON = "agent_on"
        const val AGENT_SCREENS = "agent_screens"
        const val AGENT_VOICEMAIL = "agent_voicemail"
        const val AGENT_SECONDS = "agent_seconds"
        const val AGENT_SIMS = "agent_sims"
        const val AGENT_QUIET_ON = "agent_quiet_on"
        const val AGENT_QUIET_FROM = "agent_quiet_from"
        const val AGENT_QUIET_UNTIL = "agent_quiet_until"
        const val ENCRYPT_FIELDS = "encrypt_fields"
        const val PQ_SFTP_KEX = "pq_sftp_kex"
        const val PRIVACY_LOCK = "privacy_lock"
        const val ENCRYPT_RECORDINGS = "encrypt_recordings"
        /** Services on the internet that may get what callers say. */
        const val AGENT_AGREED = "agent_agreed"
        /** How long a caller may pause before the agent answers, in milliseconds. */
        const val AGENT_PAUSE = "agent_pause"
        /** How long the phone rings when the agent has a caller for the user, in seconds. */
        const val AGENT_RING = "agent_ring"
        /** Numbers that ring even if the phone is on silent. */
        const val RING_ALWAYS = "ring_always"
        const val AGENT_MUTE = "agent_mute"
        const val AGENT_TAPE = "agent_tape"
        const val AGENT_TELL_TAPE = "agent_tell_tape"
        const val AGENT_USER_NAMES = "agent_user_names"
        const val AGENT_NOT_ME = "agent_not_me"
        const val AGENT_NAME_ALL = "agent_name_all"
        const val AGENT_PROMPT = "agent_prompt"
        const val AGENT_CALL_BACK = "agent_call_back"
        const val AGENT_WHERE = "agent_where"
        /** What callers hear while the agent thinks. */
        const val AGENT_WAIT = "agent_wait"
        /** After how many seconds of silence. */
        const val AGENT_WAIT_AFTER = "agent_wait_after"
        const val AGENT_WAIT_NAME = "agent_wait_name"
        const val SAY_MOMENT = "say_moment"
        const val SAY_SCREEN = "say_screen"
        const val SAY_VOICEMAIL = "say_voicemail"
        const val SAY_HANDED = "say_handed"
        const val SAY_RECORDED = "say_recorded"
        const val SAY_NOT_ME = "say_not_me"
        const val ANNOUNCE = "announce"
        const val REDIAL = "redial"
        const val REDIAL_SECONDS = "redial_seconds"
        const val ASK_SIM = "ask_sim"
        const val DEFAULT_SIM = "default_sim"
        const val SIM_ORDER = "sim_order"
        const val SIM_LABEL_PREFIX = "sim_label_"
        const val SIM_RINGTONE_PREFIX = "sim_ringtone_"
        const val SIM_COLOR_PREFIX = "sim_color_"
        const val SYNC_GOOGLE_CONTACTS = "sync_google_contacts"
        const val LAST_CONTACTS_SYNC = "last_contacts_sync"
        const val HOLD_MUSIC_NAME = "hold_music_name"
        const val HOLD_OPEN = "hold_open"
        /** If the agent cannot speak, its callers wait with music while the phone rings. */
        const val AGENT_RESCUE = "agent_rescue"
        const val HOLD_MUSIC_ON_HOLD = "hold_music_on_hold"
        const val SPEED_DIAL_PREFIX = "speed_dial_"
        const val DECLINE_REPLIES = "decline_replies"
        const val SPAM_KEEP_DAYS = "spam_keep_days"
        const val UPLOAD_ANY_NET = "upload_any_net"
        const val CARRIER_VOICEMAIL = "carrier_voicemail"
        const val TRANSCRIBE = "transcribe"
        const val RECORD_WHOM = "record_whom"
        const val RECORD_IN = "record_in"
        const val RECORD_OUT = "record_out"
        const val RECORD_APPS = "record_apps"
        const val RECORD_ALWAYS = "record_always"
        const val RECORD_NEVER = "record_never"
    }
}
