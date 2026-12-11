package io.github.jaqlig.wiflight

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper

/** All entry points use the foreground service for monitoring and assistant recovery. */
object AutomationRuntime {
    fun needsService(state: FlightState, controller: AirplaneModeController): Boolean =
        state.enabled || controller.needsRecovery()

    fun update(context: Context) {
        val app = context.applicationContext as FlightApplication
        if (needsService(app.store.state.value, app.controller)) {
            AutomationService.start(context)
        } else {
            context.stopService(Intent(context, AutomationService::class.java))
            app.store.status(context.getString(R.string.status_paused))
        }
        FlightTileService.requestUpdate(context)
    }

    fun setEnabled(context: Context, enabled: Boolean, source: String? = null): Throwable? {
        val app = context.applicationContext as FlightApplication
        val suffix = source?.let { " from $it" }.orEmpty()
        app.store.enabled(enabled)
        app.store.log(if (enabled) "Automation enabled$suffix" else "Automation paused$suffix")
        return runCatching { update(context) }.exceptionOrNull()?.also { error ->
            app.store.enabled(false)
            app.store.status(context.getString(R.string.status_unable_to_start))
            app.store.log("${source ?: "Monitoring"} start failed: ${error.message}")
        }
    }
}

internal fun observeSetting(context: Context, uri: Uri, onChange: () -> Unit): AutoCloseable {
    val resolver = context.applicationContext.contentResolver
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = onChange()
    }
    resolver.registerContentObserver(uri, false, observer)
    return AutoCloseable { resolver.unregisterContentObserver(observer) }
}
