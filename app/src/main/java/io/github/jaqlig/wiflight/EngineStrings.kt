package io.github.jaqlig.wiflight

import android.content.Context

interface EngineStrings {
    val paused: String
    val pausedAfterManualChange: String
    val pausedActionFailed: String
    val pausedRecoverAssistant: String
    val recoveryFailed: String
    val respectingManual: String
    val wifiNoInternetKeepingManual: String
    val wifiNoInternetCellular: String
    val wifiAirplaneOn: String
    val wifiKeepingAirplane: String
    val waitingWifiKeepingManual: String
    val waitingWifiCellular: String
    val callInProgress: String
    val switchingAirplaneMode: String
    fun wifiValidatedSwitchingIn(seconds: Int): String
    fun wifiConnectedSwitchingIn(seconds: Int): String
    fun restoringCellularIn(seconds: Int): String
}

object DefaultEngineStrings : EngineStrings {
    override val paused = "Paused"
    override val pausedAfterManualChange = "Paused after manual change"
    override val pausedActionFailed = "Paused · action failed"
    override val pausedRecoverAssistant = "Paused · open app to recover assistant"
    override val recoveryFailed = "Assistant recovery failed · open app"
    override val respectingManual = "Active · respecting manual mode until Wi-Fi changes"
    override val wifiNoInternetKeepingManual = "Wi-Fi has no validated internet · keeping manual airplane mode"
    override val wifiNoInternetCellular = "Wi-Fi has no validated internet · cellular available"
    override val wifiAirplaneOn = "On Wi-Fi · airplane mode on"
    override val wifiKeepingAirplane = "On Wi-Fi · keeping existing airplane mode"
    override val waitingWifiKeepingManual = "Waiting for Wi-Fi · keeping manual airplane mode"
    override val waitingWifiCellular = "Waiting for Wi-Fi · cellular available"
    override val callInProgress = "Call in progress · waiting to enable airplane mode"
    override val switchingAirplaneMode = "Switching airplane mode…"
    override fun wifiValidatedSwitchingIn(seconds: Int) = "Wi-Fi internet validated · switching in ${seconds}s"
    override fun wifiConnectedSwitchingIn(seconds: Int) = "Wi-Fi connected · switching in ${seconds}s"
    override fun restoringCellularIn(seconds: Int) = "Restoring cellular in ${seconds}s"
}

class AndroidEngineStrings(context: Context) : EngineStrings {
    private val appContext = context.applicationContext
    override val paused get() = appContext.getString(R.string.status_paused)
    override val pausedAfterManualChange get() = appContext.getString(R.string.status_paused_manual)
    override val pausedActionFailed get() = appContext.getString(R.string.status_paused_action_failed)
    override val pausedRecoverAssistant get() = appContext.getString(R.string.status_paused_recover_assistant)
    override val recoveryFailed get() = appContext.getString(R.string.status_recovery_failed)
    override val respectingManual get() = appContext.getString(R.string.status_respecting_manual)
    override val wifiNoInternetKeepingManual get() = appContext.getString(R.string.status_wifi_no_internet_keeping_manual)
    override val wifiNoInternetCellular get() = appContext.getString(R.string.status_wifi_no_internet_cellular)
    override val wifiAirplaneOn get() = appContext.getString(R.string.status_wifi_airplane_on)
    override val wifiKeepingAirplane get() = appContext.getString(R.string.status_wifi_keeping_airplane)
    override val waitingWifiKeepingManual get() = appContext.getString(R.string.status_waiting_wifi_keeping_manual)
    override val waitingWifiCellular get() = appContext.getString(R.string.status_waiting_wifi_cellular)
    override val callInProgress get() = appContext.getString(R.string.status_call_in_progress)
    override val switchingAirplaneMode get() = appContext.getString(R.string.status_switching_airplane_mode)
    override fun wifiValidatedSwitchingIn(seconds: Int) =
        appContext.getString(R.string.status_wifi_validated_switching_in, seconds)
    override fun wifiConnectedSwitchingIn(seconds: Int) =
        appContext.getString(R.string.status_wifi_connected_switching_in, seconds)
    override fun restoringCellularIn(seconds: Int) =
        appContext.getString(R.string.status_restoring_cellular_in, seconds)
}
