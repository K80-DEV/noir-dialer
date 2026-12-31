package dev.k80.noir.dialer.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import android.telecom.Call
import dev.k80.noir.dialer.MainActivity
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Talk

class CallNotifier(private val context: Context, send: ((Int, Notification) -> Unit)? = null) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val send = send ?: { id, made -> manager.notify("call", id, made) }

    init {
        val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
        manager.createNotificationChannels(listOf(
            NotificationChannel(RINGING, context.getString(R.string.channel_ringing), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), sound)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 1000, 1000, 1000, 1000)
            },
            NotificationChannel(SILENT, context.getString(R.string.channel_silent), NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); enableVibration(false) },
            NotificationChannel(MESSAGE, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(ONGOING, context.getString(R.string.channel_ongoing), NotificationManager.IMPORTANCE_LOW),
        ))
    }

    fun changed(text: String) = manager.notify("changed", text.hashCode(), Notification.Builder(context, MESSAGE).setSmallIcon(R.drawable.ic_agent).setContentTitle(text).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())

    /** The line says that messages wait at its service. */
    fun voicemail(line: Long, name: String, count: Int, loud: Boolean) {
        if (count == 0) return manager.cancel("line", line.toInt())
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify("line", line.toInt(), Notification.Builder(context, MESSAGE).setSmallIcon(R.drawable.ic_messages).setContentTitle(name).setContentText(context.getString(R.string.sip_voicemails, count)).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(!loud).build())
    }

    fun show(call: LiveCall) {
        val open = PendingIntent.getActivity(context, 0, CallActivity.intent(context), PendingIntent.FLAG_IMMUTABLE)
        val title = call.name.ifEmpty { context.getString(R.string.hidden_number) }
        val waiting = call.ringing && Calls.all.value.any { it.id != call.id && it.state == Call.STATE_ACTIVE }
        val quiet = call.ringing && call.forAgent
        // During another call Android plays its own soft tone.
        val simLabel = runCatching { Dialer(context).labelFor(call.call.details?.accountHandle, onlyWhenMultiple = true) }.getOrNull()
        val stateText = context.getString(if (quiet) R.string.agent_prepares else if (call.ringing) R.string.incoming_call else R.string.ongoing_call)
        val contentText = if (simLabel.isNullOrBlank()) stateText else "$stateText · $simLabel"
        val notice = Notification.Builder(context, if (!call.ringing || waiting || quiet) ONGOING else if (call.silent || call.always) SILENT else RINGING)
            .setSmallIcon(R.drawable.ic_call).setContentTitle(title).setContentText(contentText)
            .setCategory(Notification.CATEGORY_CALL).setOngoing(true).setContentIntent(open).setVisibility(Notification.VISIBILITY_PUBLIC)
        // Android refuses its own look for calls without this, also for a call that goes on. The quiet channel keeps that one from opening by itself.
        if (!quiet) notice.setFullScreenIntent(open, call.ringing && !call.silent)
        if (!call.ringing || quiet) notice.setOnlyAlertOnce(true)
        val person = Person.Builder().setName(title).setImportant(true).build()
        // The look for calls would open by itself, so the agent's call gets a plain line with the same buttons.
        if (Build.VERSION.SDK_INT >= 31 && !quiet) {
            notice.style = if (call.ringing) Notification.CallStyle.forIncomingCall(person, act(call, DECLINE), PendingIntent.getActivity(context, call.id, CallActivity.intent(context, call.id), PendingIntent.FLAG_IMMUTABLE))
            else Notification.CallStyle.forOngoingCall(person, act(call, DECLINE))
        } else {
            if (call.ringing) notice.addAction(Notification.Action.Builder(null, context.getString(R.string.answer), PendingIntent.getActivity(context, call.id, CallActivity.intent(context, call.id), PendingIntent.FLAG_IMMUTABLE)).build())
            notice.addAction(Notification.Action.Builder(null, context.getString(R.string.hang_up), act(call, DECLINE)).build())
        }
        if (!call.ringing && call.since > 0) notice.setWhen(call.since).setUsesChronometer(true).setShowWhen(true)
        post(call, notice) {
            it.style = null
            // The look for calls has left its own buttons behind.
            it.setActions()
            if (call.ringing) it.addAction(Notification.Action.Builder(null, context.getString(R.string.answer), PendingIntent.getActivity(context, call.id, CallActivity.intent(context, call.id), PendingIntent.FLAG_IMMUTABLE)).build())
            it.addAction(Notification.Action.Builder(null, context.getString(R.string.hang_up), act(call, DECLINE)).build())
        }
    }

    /** A notification that Android refuses must never take the call with it. Then a [plain] one has to do. */
    private fun post(call: LiveCall, notice: Notification.Builder, plain: (Notification.Builder) -> Unit) {
        fun send() {
            val made = notice.build()
            // Rings until somebody answers, not only once.
            if (call.ringing && !call.silent && !call.always) made.flags = made.flags or Notification.FLAG_INSISTENT
            send(call.id, made)
        }
        try {
            send()
        } catch (refused: RuntimeException) {
            Log.w("CallNotifier", "Android refused the notification of a call", refused)
            runCatching { plain(notice); send() }
        }
    }

    /** The agent has found out who it is and asks the user to the phone. */
    fun agentAsks(call: LiveCall, waits: Boolean, who: String) {
        // A new one, because this has to be noticed.
        gone(call.id)
        val open = PendingIntent.getActivity(context, 0, CallActivity.intent(context), PendingIntent.FLAG_IMMUTABLE)
        val take = PendingIntent.getActivity(context, call.id + 1000, CallActivity.intent(context, call.id), PendingIntent.FLAG_IMMUTABLE)
        manager.notify("call", call.id, Notification.Builder(context, SILENT).setSmallIcon(R.drawable.ic_call).setContentTitle(context.getString(R.string.agent_asks, who.ifEmpty { call.name.ifEmpty { context.getString(R.string.hidden_number) } }))
            .setContentText(context.getString(if (waits) R.string.agent_waits_text else R.string.agent_asks_text)).setCategory(Notification.CATEGORY_CALL).setOngoing(true).setContentIntent(open).setFullScreenIntent(open, true)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.answer), take).build())
            .addAction(Notification.Action.Builder(null, context.getString(R.string.hang_up), act(call, DECLINE)).build())
            .build())
    }

    /** What a caller told the agent. The message itself is hidden on the lock screen. */
    fun message(talk: Talk) {
        val open = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java).setAction(MainActivity.MESSAGES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val text = talk.facts.message.ifBlank { talk.facts.reason }.ifBlank { context.getString(R.string.agent_no_words) }
        manager.notify("message", talk.id.toInt(), Notification.Builder(context, MESSAGE).setSmallIcon(R.drawable.ic_call).setContentTitle(context.getString(R.string.agent_message, talk.name.ifEmpty { context.getString(R.string.hidden_number) }))
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())
    }

    fun gone(id: Int) = manager.cancel("call", id)

    /** Posts a missed-call notification with Call back, Message, and Block actions. */
    fun missed(number: String, name: String) {
        if (number.isBlank()) return
        val title = name.ifBlank { number }.ifBlank { context.getString(R.string.hidden_number) }
        val key = if (number.isNotBlank()) number.hashCode() else (System.currentTimeMillis() and 0x7FFFFFFFL).toInt()
        val open = PendingIntent.getActivity(
            context, key,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(context, MESSAGE)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(context.getString(R.string.missed_call_notice_title))
            .setContentText(title)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        if (number.isNotBlank()) {
            val callback = PendingIntent.getActivity(
                context, key + 1,
                Intent(Intent.ACTION_DIAL, android.net.Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val text = PendingIntent.getActivity(
                context, key + 2,
                Intent(Intent.ACTION_SENDTO, android.net.Uri.fromParts("smsto", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val block = PendingIntent.getBroadcast(
                context, key + 3,
                Intent(context, CallReceiver::class.java).setAction(BLOCK_NUMBER).putExtra(EXTRA_NUMBER, number),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder
                .addAction(Notification.Action.Builder(null, context.getString(R.string.call_back), callback).build())
                .addAction(Notification.Action.Builder(null, context.getString(R.string.message), text).build())
                .addAction(Notification.Action.Builder(null, context.getString(R.string.block), block).build())
        }
        runCatching { manager.notify("missed", key, builder.build()) }
    }

    /** The user has looked at the list, so the notices of what is in it are done as well. [tag] is "missed" or "message". */
    fun seen(tag: String) = runCatching { manager.activeNotifications.filter { it.tag == tag }.forEach { manager.cancel(it.tag, it.id) } }

    private fun act(call: LiveCall, what: String) = PendingIntent.getBroadcast(
        context, call.id, Intent(context, CallReceiver::class.java).setAction(what).putExtra(CallActivity.CALL, call.id), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val DECLINE = "decline"
        const val BLOCK_NUMBER = "block_number"
        const val EXTRA_NUMBER = "number"
        private const val RINGING = "ringing"
        private const val SILENT = "silent"
        private const val MESSAGE = "messages"
        private const val ONGOING = "ongoing"
    }
}

/** The buttons in the notification. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == CallNotifier.BLOCK_NUMBER) {
            val number = intent.getStringExtra(CallNotifier.EXTRA_NUMBER).orEmpty()
            if (number.isNotBlank()) {
                context.getSystemService(NotificationManager::class.java)?.cancel("missed", number.hashCode())
                val pending = goAsync()
                val app = PhoneApp.of(context)
                kotlin.concurrent.thread(name = "block-missed") {
                    try {
                        app.data.block(dev.k80.noir.dialer.rules.BlockEntry(number, dev.k80.noir.dialer.rules.Match.EXACT))
                    } finally {
                        pending.finish()
                    }
                }
            }
            return
        }
        val call = Calls.all.value.firstOrNull { it.id == intent.getIntExtra(CallActivity.CALL, 0) } ?: return PhoneApp.of(context).notifier.gone(intent.getIntExtra(CallActivity.CALL, 0))
        if (intent.action == CallNotifier.DECLINE) Calls.hangUp(call)
    }
}
