package dev.k80.noir.dialer.record

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** The way to another app of the same family. Whatever is wrong with that app, a call never waits for it for long. */
open class AppLink<T : Any>(private val context: Context, private val names: List<String>, private val service: String, private val open: (IBinder) -> T) {
    enum class Trouble { MISSING, FOREIGN }

    private val calls: ExecutorService = Executors.newCachedThreadPool { Thread(it, "link").apply { isDaemon = true } }
    private val lock = Any()
    private val generation = AtomicLong(0)
    private var link: ServiceConnection? = null

    private fun app(): String? = names.firstOrNull { runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess }

    /** An app that only has the right name must not get to hear calls. */
    fun trouble(): Trouble? {
        val name = app() ?: return Trouble.MISSING
        return if (context.packageManager.checkSignatures(context.packageName, name) == PackageManager.SIGNATURE_MATCH) null else Trouble.FOREIGN
    }

    suspend fun connect(millis: Long = 4_000): T? {
        if (trouble() != null) return null
        val name = app() ?: return null
        val myGen = generation.incrementAndGet()
        val connected = withTimeoutOrNull(millis) {
            suspendCancellableCoroutine<T?> { wait ->
                val made = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, service: IBinder) {
                        if (generation.get() == myGen && wait.isActive) wait.resume(open(service))
                        else if (generation.get() != myGen) runCatching { context.unbindService(this) }
                    }
                    override fun onServiceDisconnected(name: ComponentName) = Unit
                    override fun onNullBinding(name: ComponentName) { if (generation.get() == myGen && wait.isActive) wait.resume(null) }
                }
                synchronized(lock) {
                    releaseLocked()
                    link = made
                }
                val bound = runCatching { context.bindService(Intent().setClassName(name, service), made, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
                if (!bound && wait.isActive) wait.resume(null)
                wait.invokeOnCancellation {
                    if (generation.get() == myGen) release(myGen)
                }
            }
        }
        if (connected == null) release(myGen)
        return connected
    }

    /** Asks the other app, but gives up after [seconds]. The thread that hangs is not the one of the call. */
    fun <R> ask(seconds: Long, question: () -> R): R? = runCatching { calls.submit<R> { question() }.get(seconds, TimeUnit.SECONDS) }.getOrNull()

    /** The same without holding a thread. Cancelling only stops the waiting. */
    suspend fun <R> wait(question: () -> R): R = suspendCancellableCoroutine { wait ->
        calls.execute { val answer = runCatching(question); if (wait.isActive) wait.resumeWith(answer) }
    }

    private fun release(expectedGen: Long) {
        synchronized(lock) {
            if (generation.get() == expectedGen) {
                generation.incrementAndGet()
                releaseLocked()
            }
        }
    }

    fun release() {
        synchronized(lock) {
            generation.incrementAndGet()
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        link?.let { runCatching { context.unbindService(it) } }
        link = null
    }
}
