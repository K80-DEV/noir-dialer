package dev.k80.noir.dialer.helper

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import rikka.shizuku.Shizuku

/** The way to the sound of a call: Shizuku, or an app such as Shevery that speaks the same language. Never call connect on the main thread. */
class SoundAccess(context: Context, serviceName: String = "sound") {
    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, CallSoundService::class.java.name))
        .daemon(false).processNameSuffix(serviceName).tag(serviceName).version(BuildConfig.VERSION_CODE)
    private var link: ServiceConnection? = null
    private var open: ICallSound? = null

    /** The same numbers as in IPhoneHelper. */
    fun state(): Int = runCatching {
        when {
            !Shizuku.pingBinder() || Shizuku.isPreV11() -> 1
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> 2
            else -> 0
        }
    }.getOrDefault(1)

    fun ask() { if (state() == 2) runCatching { Shizuku.requestPermission(1) } }

    /** On a cold process start, the provider can deliver the binder after Telecom binds the helper. */
    fun awaitManager(): Int {
        repeat(6) {
            val status = state()
            if (status != 1) return status
            Thread.sleep(150)
        }
        return state()
    }

    @Synchronized
    fun connected(): ICallSound? = open?.takeIf { it.asBinder().pingBinder() }

    @Synchronized
    fun connect(): ICallSound? {
        connected()?.let { return it }
        if (state() != 0) return null
        release()
        val answer = CompletableFuture<ICallSound?>()
        val made = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { answer.complete(ICallSound.Stub.asInterface(service)) }
            override fun onServiceDisconnected(name: ComponentName) { answer.complete(null) }
        }
        link = made
        open = runCatching { Shizuku.bindUserService(args, made); answer.get(8, TimeUnit.SECONDS) }.getOrNull()
        if (open == null) release()
        return open
    }

    @Synchronized
    fun release() {
        link?.let { runCatching { Shizuku.unbindUserService(args, it, true) } }
        link = null
        open = null
    }
}
