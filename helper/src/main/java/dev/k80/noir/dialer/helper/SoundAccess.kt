package dev.k80.noir.dialer.helper

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import rikka.shizuku.Shizuku

/**
 * The way to the sound of a call: Shizuku, or an app such as Shevery that speaks the same language.
 * Never call [connect] or [awaitManager] on the main thread.
 *
 * Production call audio uses [persistent] = true so the user service stays alive across helper unbinds
 * and lock-screen restarts, avoiding cold-start delays when a real call arrives.
 */
class SoundAccess(
    context: Context,
    serviceName: String = "sound",
    private val persistent: Boolean = false,
) {
    private val appContext = context.applicationContext
    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, CallSoundService::class.java.name))
        .daemon(persistent)
        .processNameSuffix(serviceName)
        .tag(serviceName)
        .version(BuildConfig.VERSION_CODE)

    // Separate lock for binding so connected() (used for barge-in stopSpeaking/stopListening) never stalls.
    private val bindLock = Any()
    private val generation = AtomicLong(0)
    private val watching = AtomicBoolean(false)
    private val warmer = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "sound-warm").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }

    @Volatile private var link: ServiceConnection? = null
    @Volatile private var open: ICallSound? = null

    private val recoveryNotice by lazy { HelperRecoveryNotice(appContext) }
    private val watchdog = HelperWatchdog(
        isHealthy = { connected() != null },
        reconnect = { state() == 0 && connect() != null },
        onPersistentFailure = { recoveryNotice.show() },
        onRecovered = { recoveryNotice.clear() },
    )

    private val binderReceived = Shizuku.OnBinderReceivedListener {
        if (persistent) watchdog.onBinderUp()
    }

    private val binderDead = Shizuku.OnBinderDeadListener {
        generation.incrementAndGet()
        open = null
        link = null
        if (persistent) watchdog.onDisconnected()
    }

    /** Starts listening for Shizuku/Shevery restarts and starts the reconnect watchdog for persistent mode. */
    fun startWatching() {
        if (!watching.compareAndSet(false, true)) return
        runCatching { Shizuku.addBinderReceivedListenerSticky(binderReceived) }
        runCatching { Shizuku.addBinderDeadListener(binderDead) }
        if (persistent) watchdog.start()
    }

    fun stopWatching() {
        if (!watching.compareAndSet(true, false)) return
        watchdog.stop()
        runCatching { Shizuku.removeBinderReceivedListener(binderReceived) }
        runCatching { Shizuku.removeBinderDeadListener(binderDead) }
    }

    /** Non-blocking best-effort pre-warm so incoming calls do not wait on a cold user-service spawn. */
    fun warmAsync() {
        warmer.execute {
            runCatching {
                if (awaitManager() == 0) connect()
            }
        }
    }

    /** The same numbers as in IPhoneHelper: 0 ready, 1 manager unreachable, 2 permission denied. */
    fun state(): Int = runCatching {
        when {
            !Shizuku.pingBinder() || Shizuku.isPreV11() -> 1
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> 2
            else -> 0
        }
    }.getOrDefault(1)

    fun ask() { if (state() == 2) runCatching { Shizuku.requestPermission(1) } }
    /** Lets the shell put a checked APK in place. Answers "" or what went wrong. */
    fun installUpdate(apk: ParcelFileDescriptor): String {
        val service = connect() ?: return "the sound service is not running"
        return runCatching { service.installUpdate(apk) }.getOrElse { it.message ?: "the install call failed" }
    }

    /** On a cold process start, the provider can deliver the binder shortly after Telecom binds the helper. */
    fun awaitManager(attempts: Int = 9, sleepMs: Long = 100L): Int {
        repeat(attempts) {
            val status = state()
            if (status != 1) return status
            Thread.sleep(sleepMs)
        }
        return state()
    }

    /** Fast, lock-free check for an already-live user service (safe for barge-in and teardown). */
    fun connected(): ICallSound? {
        val current = open ?: return null
        return if (runCatching { current.asBinder().pingBinder() }.getOrDefault(false)) current else null
    }

    fun connect(): ICallSound? {
        connected()?.let { return it }
        synchronized(bindLock) {
            connected()?.let { return it }
            if (awaitManager(attempts = 4, sleepMs = 100L) != 0) return null
            val myGen = generation.incrementAndGet()
            releaseLocked()
            val answer = CompletableFuture<ICallSound?>()
            val made = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    val iface = ICallSound.Stub.asInterface(service)
                    if (generation.get() == myGen) {
                        open = iface
                        answer.complete(iface)
                    } else {
                        // A timeout or newer bind already superseded this callback; avoid leaking the binding.
                        runCatching { Shizuku.unbindUserService(args, this, !persistent) }
                        answer.complete(null)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    if (generation.get() == myGen) {
                        open = null
                        link = null
                    }
                    answer.complete(null)
                }
            }
            link = made
            val result = runCatching {
                Shizuku.bindUserService(args, made)
                answer.get(6, TimeUnit.SECONDS)
            }.getOrNull()
            if (result == null) {
                if (generation.get() == myGen) {
                    generation.incrementAndGet()
                    releaseLocked()
                }
                return null
            }
            return result
        }
    }

    fun release() {
        generation.incrementAndGet()
        synchronized(bindLock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        val previous = link
        open = null
        link = null
        previous?.let {
            // Keep daemon(true) services alive on routine unbinds; remove ephemeral test services.
            runCatching { Shizuku.unbindUserService(args, it, !persistent) }
        }
    }
}
