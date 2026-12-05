package io.github.jaqlig.wiflight

import android.content.Context
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicBoolean

interface TransitionWakeLock {
    fun acquire(timeoutMs: Long): AutoCloseable
}

object NoWakeLock : TransitionWakeLock {
    override fun acquire(timeoutMs: Long): AutoCloseable = AutoCloseable {}
}

/** Short, bounded partial wake lock used only while a countdown or radio switch is in progress. */
class PowerManagerWakeLock(context: Context) : TransitionWakeLock {
    private val power = context.applicationContext.getSystemService(PowerManager::class.java)
    private val tag = "${context.applicationContext.packageName}:transition"

    override fun acquire(timeoutMs: Long): AutoCloseable {
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
            setReferenceCounted(false)
        }
        lock.acquire(timeoutMs.coerceAtLeast(1_000L))
        val released = AtomicBoolean(false)
        return AutoCloseable {
            if (released.compareAndSet(false, true) && lock.isHeld) {
                runCatching { lock.release() }
            }
        }
    }
}
