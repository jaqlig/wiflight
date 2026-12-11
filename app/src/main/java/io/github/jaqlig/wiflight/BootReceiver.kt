package io.github.jaqlig.wiflight

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val app = context.applicationContext as FlightApplication
        if (AutomationRuntime.needsService(app.store.state.value, app.controller)) {
            runCatching { AutomationRuntime.update(context) }.onFailure {
                app.store.log("Automatic restart unavailable: ${it.message}. Open the app to resume.")
                app.store.status(context.getString(R.string.status_open_app_to_resume))
            }
        }
    }
}
