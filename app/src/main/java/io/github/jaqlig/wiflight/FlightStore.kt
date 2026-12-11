package io.github.jaqlig.wiflight

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class FlightState(
    val enabled: Boolean = false,
    val connectDelay: Int = 3,
    val disconnectDelay: Int = 3,
    val status: String = "Paused",
    val pauseOnManualChange: Boolean = false,
    val manualOverride: Boolean = false,
    val overrideWifiConnected: Boolean = false,
    val requireValidatedInternet: Boolean = true,
)

/** Compare only values that can change a scheduled radio decision, without allocating tuples. */
internal fun FlightState.hasSameAutomationSettings(other: FlightState): Boolean =
    enabled == other.enabled && connectDelay == other.connectDelay && disconnectDelay == other.disconnectDelay &&
        manualOverride == other.manualOverride && overrideWifiConnected == other.overrideWifiConnected &&
        requireValidatedInternet == other.requireValidatedInternet

interface FlightStateStore {
    val state: StateFlow<FlightState>
    fun enabled(value: Boolean)
    fun status(value: String)
    fun log(message: String)
    fun manualOverride(wifiConnected: Boolean)
    fun clearManualOverride()
}

class FlightStore(context: Context) : FlightStateStore {
    private val defaultPaused = context.applicationContext.getString(R.string.status_paused)
    // commit() is intentional: enabled state and assistant recovery must reach disk before a radio change.
    internal val prefs = context.getSharedPreferences("flight", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    override val state = mutable.asStateFlow()
    private val mutableLogs = MutableStateFlow(readLogs())
    val logs = mutableLogs.asStateFlow()
    private val logTimeFormat = DateTimeFormatter.ofPattern("dd MMM HH:mm:ss")

    private fun readLogs(): List<String> = runCatching {
        val array = JSONArray(prefs.getString("logs", "[]"))
        List(minOf(array.length(), LOG_LIMIT)) { array.getString(it) }
    }.getOrDefault(emptyList())

    private fun read(): FlightState = FlightState(
        enabled = prefs.getBoolean("enabled", false),
        connectDelay = prefs.getInt("connectDelay", 3).coerceIn(Timing.MIN_SECONDS, Timing.MAX_SECONDS),
        disconnectDelay = prefs.getInt("disconnectDelay", 3).coerceIn(Timing.MIN_SECONDS, Timing.MAX_SECONDS),
        status = prefs.getString("status", defaultPaused) ?: defaultPaused,
        pauseOnManualChange = prefs.getBoolean("pauseOnManualChange", false),
        manualOverride = prefs.getBoolean("manualOverride", false),
        overrideWifiConnected = prefs.getBoolean("overrideWifiConnected", false),
        requireValidatedInternet = prefs.getBoolean("requireValidatedInternet", true),
    )

    private inline fun update(
        commit: Boolean = false,
        pref: SharedPreferences.Editor.() -> Unit,
        transform: FlightState.() -> FlightState,
    ) {
        val next = mutable.value.transform()
        if (next == mutable.value) return
        val editor = prefs.edit().apply(pref)
        if (commit) check(editor.commit()) else editor.apply()
        mutable.value = next
    }

    override fun enabled(value: Boolean) {
        if (mutable.value.enabled == value) return
        update(true, { putBoolean("enabled", value).putBoolean("manualOverride", false) }) {
            copy(enabled = value, manualOverride = false)
        }
    }

    fun requireValidatedInternet(value: Boolean) =
        update(pref = { putBoolean("requireValidatedInternet", value) }) { copy(requireValidatedInternet = value) }

    fun delays(connect: Int, disconnect: Int) {
        val c = connect.coerceIn(Timing.MIN_SECONDS, Timing.MAX_SECONDS)
        val d = disconnect.coerceIn(Timing.MIN_SECONDS, Timing.MAX_SECONDS)
        update(pref = { putInt("connectDelay", c).putInt("disconnectDelay", d) }) { copy(connectDelay = c, disconnectDelay = d) }
    }

    override fun status(value: String) =
        update(pref = { putString("status", value) }) { copy(status = value) }

    override fun log(message: String) {
        val time = LocalDateTime.now().format(logTimeFormat)
        val previous = mutableLogs.value
        val logs = buildList(minOf(previous.size + 1, LOG_LIMIT)) {
            add("$time  $message")
            for (index in 0 until minOf(previous.size, LOG_LIMIT - 1)) add(previous[index])
        }
        prefs.edit().putString("logs", JSONArray(logs).toString()).apply()
        mutableLogs.value = logs
    }

    fun clearLog() {
        prefs.edit().remove("logs").apply()
        mutableLogs.value = emptyList()
    }

    fun pauseOnManualChange(value: Boolean) =
        update(pref = { putBoolean("pauseOnManualChange", value) }) { copy(pauseOnManualChange = value) }

    override fun manualOverride(wifiConnected: Boolean) =
        update(pref = { putBoolean("manualOverride", true).putBoolean("overrideWifiConnected", wifiConnected) }) {
            copy(manualOverride = true, overrideWifiConnected = wifiConnected)
        }

    override fun clearManualOverride() =
        update(pref = { putBoolean("manualOverride", false) }) { copy(manualOverride = false) }

    companion object { private const val LOG_LIMIT = 80 }
}
