package dev.k80.noir.dialer.helper

import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight exponential-backoff watchdog that keeps the persistent Shevery/Shizuku
 * user service bound and immediately retries after a binder drop or cold start.
 *
 * Note: Android does not let an unprivileged app start Shizuku/Shevery's privileged daemon
 * if the manager itself was stopped, so this watchdog reconnects as soon as the manager is reachable
 * and notifies [onPersistentFailure] after repeated failed attempts.
 */
class HelperWatchdog(
    private val isHealthy: () -> Boolean,
    private val reconnect: () -> Boolean,
    private val onPersistentFailure: () -> Unit = {},
    private val onRecovered: () -> Unit = {},
    private val delaysSeconds: LongArray = longArrayOf(5L, 15L, 30L, 60L, 120L),
    private val failureNoticeAfter: Int = 3,
) {
    /** Every start of the service makes a new one of these, so its thread has to end by itself. */
    private val executor = ScheduledThreadPoolExecutor(1) { Thread(it, "helper-watchdog").apply { isDaemon = true } }.apply {
        setKeepAliveTime(10, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
        removeOnCancelPolicy = true
    }
    private val running = AtomicBoolean(false)
    private val attempt = AtomicInteger(0)
    private val notified = AtomicBoolean(false)
    @Volatile private var pending: ScheduledFuture<*>? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        schedule(delaySeconds = 0L)
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        cancelPending()
    }

    /** Called when Shizuku/Shevery reports its binder is up again. */
    fun onBinderUp() {
        attempt.set(0)
        if (notified.compareAndSet(true, false)) runCatching(onRecovered)
        if (running.get()) schedule(delaySeconds = 0L)
    }

    /** Called when the binder drops or a bind attempt fails. */
    fun onDisconnected() {
        if (running.get()) scheduleNext()
    }

    private fun scheduleNext() {
        val current = attempt.getAndIncrement()
        if (current + 1 >= failureNoticeAfter && notified.compareAndSet(false, true)) {
            runCatching(onPersistentFailure)
        }
        val idx = current.coerceAtMost(delaysSeconds.lastIndex)
        schedule(delaysSeconds[idx])
    }

    @Synchronized
    private fun schedule(delaySeconds: Long) {
        if (!running.get()) return
        cancelPending()
        pending = runCatching {
            executor.schedule(::tick, delaySeconds, TimeUnit.SECONDS)
        }.getOrNull()
    }

    private fun cancelPending() {
        pending?.cancel(false)
        pending = null
    }

    private fun tick() {
        if (!running.get()) return
        val ok = runCatching {
            if (isHealthy()) true else reconnect()
        }.getOrDefault(false)
        if (ok) {
            attempt.set(0)
            if (notified.compareAndSet(true, false)) runCatching(onRecovered)
            // Keep a gentle heartbeat check so a silently dropped service is caught promptly.
            schedule(delaysSeconds.last())
        } else {
            scheduleNext()
        }
    }
}
