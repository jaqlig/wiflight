package io.github.jaqlig.wiflight

import android.content.Context

data class EngineStrings(
    val paused: String = "Paused",
    val pausedAfterManualChange: String = "Paused after manual change",
    val pausedActionFailed: String = "Paused · action failed",
    val pausedRecoverAssistant: String = "Paused · open app to recover assistant",
    val recoveryFailed: String = "Assistant recovery failed · open app",
    val respectingManual: String = "Active · respecting manual mode until Wi-Fi changes",
    val wifiNoInternetCellular: String = "Wi-Fi has no validated internet · cellular available",
    val wifiAirplaneOn: String = "On Wi-Fi · airplane mode on",
    val waitingWifiCellular: String = "Waiting for Wi-Fi · cellular available",
    val callInProgress: String = "Call in progress · waiting to enable airplane mode",
    val switchingAirplaneMode: String = "Switching airplane mode…",
    val wifiValidatedSwitchingIn: (Int) -> String = { "Wi-Fi internet validated · switching in ${it}s" },
    val wifiConnectedSwitchingIn: (Int) -> String = { "Wi-Fi connected · switching in ${it}s" },
    val restoringCellularIn: (Int) -> String = { "Restoring cellular in ${it}s" },
) {
    companion object {
        val Default = EngineStrings()

        fun from(context: Context): EngineStrings {
            val app = context.applicationContext
            return EngineStrings(
                paused = app.getString(R.string.status_paused),
                pausedAfterManualChange = app.getString(R.string.status_paused_manual),
                pausedActionFailed = app.getString(R.string.status_paused_action_failed),
                pausedRecoverAssistant = app.getString(R.string.status_paused_recover_assistant),
                recoveryFailed = app.getString(R.string.status_recovery_failed),
                respectingManual = app.getString(R.string.status_respecting_manual),
                wifiNoInternetCellular = app.getString(R.string.status_wifi_no_internet_cellular),
                wifiAirplaneOn = app.getString(R.string.status_wifi_airplane_on),
                waitingWifiCellular = app.getString(R.string.status_waiting_wifi_cellular),
                callInProgress = app.getString(R.string.status_call_in_progress),
                switchingAirplaneMode = app.getString(R.string.status_switching_airplane_mode),
                wifiValidatedSwitchingIn = { app.getString(R.string.status_wifi_validated_switching_in, it) },
                wifiConnectedSwitchingIn = { app.getString(R.string.status_wifi_connected_switching_in, it) },
                restoringCellularIn = { app.getString(R.string.status_restoring_cellular_in, it) },
            )
        }
    }
}
