package dev.k80.noir.dialer.rules

/** Recognises calls of apps that do not tell Android about them, by their notification. What the notification says is not kept, except for the name. */
object AppCallRules {
    /** [callType] is Android's own mark: 1 rings, 2 is running. 0 if the app does not use it. */
    data class Seen(val app: String, val category: String, val callType: Int, val ongoing: Boolean, val foreground: Boolean, val counts: Boolean)

    /** Apps whose notification during a call carries no mark at all. */
    private val KNOWN = setOf("com.discord", "com.whatsapp", "com.whatsapp.w4b", "org.thoughtcrime.securesms", "org.telegram.messenger", "com.facebook.orca", "com.viber.voip", "us.zoom.videomeetings",
        "com.microsoft.teams", "com.google.android.apps.tachyon", "com.skype.raider", "jp.naver.line.android", "im.vector.app", "io.element.android.x", "com.nextcloud.talk2", "ch.threema.app", "com.wire")

    /** Never looked at: the phone itself. */
    private val PHONES = setOf("com.android.server.telecom", "com.android.phone", "com.google.android.dialer", "com.android.dialer")

    private const val NOIR = "dev.k80.noir.android"

    /** Talking to the assistant is no phone call. */
    fun assistant(app: String) = app == NOIR || app.startsWith("$NOIR.")

    /** [talking] is whether some app uses the microphone and speaker for a talk right now. */
    fun runs(seen: Seen, talking: Boolean, own: String): Boolean = when {
        seen.app == own || seen.app.startsWith("$own.") || seen.app in PHONES || assistant(seen.app) || !talking -> false
        seen.callType != 0 -> seen.callType == 2
        seen.category == "call" -> seen.ongoing && (seen.counts || seen.foreground)
        else -> seen.app in KNOWN && seen.ongoing && seen.foreground
    }
}
