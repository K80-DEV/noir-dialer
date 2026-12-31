package dev.k80.noir.dialer

import android.app.Application
import android.content.Context
import dev.k80.noir.dialer.agent.CallAgent
import dev.k80.noir.dialer.call.Announcer
import dev.k80.noir.dialer.call.CallNotifier
import dev.k80.noir.dialer.call.Reminders
import dev.k80.noir.dialer.data.People
import dev.k80.noir.dialer.data.PhoneData
import dev.k80.noir.dialer.data.Pictures
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.data.SpamList
import dev.k80.noir.dialer.data.Vault
import dev.k80.noir.dialer.record.CallRecorder
import dev.k80.noir.dialer.record.Recordings
import dev.k80.noir.dialer.record.Transcriber
import dev.k80.noir.dialer.send.Uploads
import dev.k80.noir.dialer.sip.SipKeeper
import dev.k80.noir.dialer.sip.SipLines
import dev.k80.noir.dialer.voicemail.CarrierVoicemail
import javax.crypto.SecretKey
import kotlin.concurrent.thread

open class PhoneApp : Application() {
    val data by lazy { PhoneData(this, vault) { settings.on(Settings.ENCRYPT_FIELDS, true) } }
    val settings by lazy { Settings(this) }
    val people by lazy { People(this, data) }
    val recent by lazy { dev.k80.noir.dialer.data.Recent({ dev.k80.noir.dialer.data.CallLogs(this).all(data) }, people::label) }
    val spam by lazy { SpamList(this) }
    val recorder by lazy { CallRecorder(this) }
    val pictures by lazy { Pictures(this) }
    val announcer by lazy { Announcer(this) }
    val transcriber by lazy { Transcriber(this) }
    /** Key source for [vault]. Production uses the hardware-backed AndroidKeyStore; unit tests
     *  override this (TestPhoneApp) because Robolectric has no AndroidKeyStore provider. */
    open val vaultKeyProvider: () -> SecretKey = { Vault.phoneKey() }
    val vault by lazy { Vault(vaultKeyProvider) }
    val uploads by lazy { Uploads(this) }
    val carrier by lazy { CarrierVoicemail(this) }
    val agent by lazy { CallAgent(this) }
    val musicHold by lazy { dev.k80.noir.dialer.agent.MusicHold(this) }
    val notifier by lazy { CallNotifier(this) }

    override fun onCreate() {
        super.onCreate()
        // The process of SIP only talks to its services.
        if (getProcessName() != packageName) return
        dev.k80.noir.dialer.data.CrashLog.install(this)
        // Android may drop alarms and the app may not run for days, so both are looked after at every start.
        thread(name = "start") {
            runCatching { Reminders(this).plan() }
            runCatching { spam.plan() }
            runCatching { lines() }
            dev.k80.noir.dialer.send.Sftp.preferPqKex = settings.on(Settings.PQ_SFTP_KEX, true)
            if (settings.on(Settings.ENCRYPT_FIELDS, true)) runCatching { data.migrateSealedFields() }
            if (settings.on(Settings.ENCRYPT_RECORDINGS, false)) runCatching { dev.k80.noir.dialer.data.AudioVault.migrateFolder(recorder.folder, vault) }
            runCatching { dev.k80.noir.dialer.data.AudioVault.cleanCache(this) }
            runCatching { data.pruneSpamTalks(settings.text(Settings.SPAM_KEEP_DAYS, "30").toIntOrNull() ?: 30) }
            runCatching { Recordings(this).tidy() }
            runCatching { Recordings(this).sweep() }
        }
    }

    /** Tells Android and the process of SIP about the lines. */
    fun lines() = data.sips(vault).let { SipLines.register(this, it); SipKeeper.update(this, it) }

    fun reminders() = Reminders(this).plan()

    companion object {
        fun of(context: Context) = context.applicationContext as PhoneApp
    }
}
