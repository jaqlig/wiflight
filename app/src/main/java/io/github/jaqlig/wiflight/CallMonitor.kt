package io.github.jaqlig.wiflight

import android.content.Context
import android.media.AudioManager
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface CallSource {
    val inCall: StateFlow<Boolean>
    fun acquire(): AutoCloseable
}

object NoCallSource : CallSource {
    override val inCall: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
    override fun acquire(): AutoCloseable = AutoCloseable {}
}

internal fun isCallAudioMode(mode: Int): Boolean =
    mode == AudioManager.MODE_IN_CALL ||
        mode == AudioManager.MODE_RINGTONE ||
        mode == AudioManager.MODE_IN_COMMUNICATION ||
        mode == AudioManager.MODE_CALL_SCREENING

/** Tracks active voice/VoIP calls via AudioManager without requiring READ_PHONE_STATE. */
class AudioCallMonitor(context: Context) : CallSource {
    private val appContext = context.applicationContext
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private val mutable = MutableStateFlow(false)
    override val inCall: StateFlow<Boolean> = mutable.asStateFlow()
    private var listener: AudioManager.OnModeChangedListener? = null
    private val registration = SharedRegistration(::start, ::stop)

    override fun acquire(): AutoCloseable {
        check(Looper.myLooper() == Looper.getMainLooper())
        return registration.acquire()
    }

    private fun start() {
        mutable.value = isCallAudioMode(audio.mode)
        val callback = AudioManager.OnModeChangedListener { mode ->
            mutable.value = isCallAudioMode(mode)
        }
        listener = callback
        try {
            audio.addOnModeChangedListener(appContext.mainExecutor, callback)
        } catch (e: Exception) {
            listener = null
            throw e
        }
    }

    private fun stop() {
        listener?.let { runCatching { audio.removeOnModeChangedListener(it) } }
        listener = null
        mutable.value = false
    }
}
