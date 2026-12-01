package io.github.jaqlig.wiflight

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        val app = application as FlightApplication
        val state = app.store.state.value
        // Reopening after force-stop must resume active monitoring, owned cleanup, or assistant recovery.
        if (monitoringMode(state.enabled, state.owned, app.controller.needsRecovery()) == MonitoringMode.FOREGROUND) {
            runCatching { AutomationRuntime.update(this) }.onFailure {
                app.store.enabled(false)
                app.store.status(getString(R.string.status_unable_to_resume))
                app.store.log("Service restart failed: ${it.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as FlightApplication
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)) {
                Surface(Modifier.fillMaxSize()) { FlightScreen(app, this) }
            }
        }
    }
}

@Composable
private fun FlightScreen(app: FlightApplication, activity: MainActivity) {
    val state by app.store.state.collectAsStateWithLifecycle()
    val busy by app.controller.busy.collectAsStateWithLifecycle()
    var permission by remember { mutableStateOf(app.controller.hasPermission()) }
    val permissionSetup = remember(permission) { if (permission) null else app.shizuku }
    val idleSetupState = remember { MutableStateFlow(ShizukuGrantState()) }
    val shizuku by (permissionSetup?.state ?: idleSetupState).collectAsStateWithLifecycle()
    val wifiMonitor = app.wifi
    val wifi by wifiMonitor.state.collectAsStateWithLifecycle()
    var airplane by remember { mutableStateOf(app.controller.isEnabled()) }
    var recovery by remember { mutableStateOf(app.controller.needsRecovery()) }
    var batteryUnrestricted by remember { mutableStateOf(BatterySettings.unrestricted(activity)) }
    val statusBarIcons = remember(activity) { StatusBarIconSettings(activity) }
    var airplaneIconHidden by remember { mutableStateOf<Boolean?>(null) }
    var iconSettingError by remember { mutableStateOf<String?>(null) }
    var iconActionError by remember { mutableStateOf<String?>(null) }
    var iconChangeGeneration by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var logsExpanded by rememberSaveable { mutableStateOf(false) }
    // Closed logs do not subscribe the whole screen to log updates.
    val visibleLogs = if (logsExpanded) app.store.logs.collectAsStateWithLifecycle().value else emptyList()
    var connectSeconds by remember(state.connectDelay) { mutableFloatStateOf(state.connectDelay.toFloat()) }
    var disconnectSeconds by remember(state.disconnectDelay) { mutableFloatStateOf(state.disconnectDelay.toFloat()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()

    fun refreshIconSetting() {
        runCatching { statusBarIcons.isAirplaneIconHidden() }
            .onSuccess { airplaneIconHidden = it; iconSettingError = null }
            .onFailure {
                airplaneIconHidden = null
                iconSettingError = it.message ?: activity.getString(R.string.error_icon_read)
            }
    }

    fun refresh() {
        val hadPermission = permission
        val neededRecovery = recovery
        permission = app.controller.hasPermission()
        airplane = app.controller.isEnabled()
        recovery = app.controller.needsRecovery()
        if (hadPermission != permission || neededRecovery != recovery) {
            FlightTileService.requestUpdate(activity)
        }
        batteryUnrestricted = BatterySettings.unrestricted(activity)
        permissionSetup?.refresh()
        refreshIconSetting()
    }

    DisposableEffect(lifecycle, permissionSetup, statusBarIcons) {
        var wifiLease: AutoCloseable? = null
        var setupObservation: AutoCloseable? = null
        var observingAirplane = false
        var observingIcon = false
        val airplaneObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                airplane = app.controller.isEnabled()
            }
        }
        val iconObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { refreshIconSetting() }
        }
        fun startObserving() {
            if (wifiLease == null) wifiLease = wifiMonitor.acquire()
            if (setupObservation == null) setupObservation = permissionSetup?.observeAvailability()
            if (!observingAirplane) {
                activity.contentResolver.registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON), false, airplaneObserver,
                )
                observingAirplane = true
            }
            if (!observingIcon) {
                runCatching {
                    activity.contentResolver.registerContentObserver(statusBarIcons.settingUri, false, iconObserver)
                }.onSuccess { observingIcon = true }.onFailure {
                    app.store.log("Status-bar icon observation unavailable: ${it.message}")
                }
            }
            refresh()
        }
        fun stopObserving() {
            setupObservation?.close()
            setupObservation = null
            wifiLease?.close()
            wifiLease = null
            if (observingAirplane) {
                activity.contentResolver.unregisterContentObserver(airplaneObserver)
                observingAirplane = false
            }
            if (observingIcon) {
                activity.contentResolver.unregisterContentObserver(iconObserver)
                observingIcon = false
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) startObserving()
            if (event == Lifecycle.Event.ON_PAUSE) stopObserving()
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) startObserving()
        onDispose { lifecycle.removeObserver(observer); stopObserving() }
    }
    LaunchedEffect(busy, shizuku.granting, state.owned) { refresh() }

    fun command(enabled: Boolean) {
        error = null
        // Application scope lets the recovery finally block finish when the activity is recreated.
        app.scope.launch {
            runCatching { app.controller.setEnabled(enabled) }
                .onFailure {
                    error = it.message ?: activity.getString(R.string.error_airplane_command)
                    app.store.log("Manual test failed: $error")
                }
            refresh()
        }
    }

    fun applySettings() {
        if (!app.store.state.value.enabled) return
        runCatching { AutomationRuntime.update(activity) }.onFailure {
            error = it.message
            app.store.log("Monitoring update failed: ${it.message}")
        }
    }

    Scaffold { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item("header") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.tagline), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
            item("automation") {
                Section {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.section_automation), style = MaterialTheme.typography.titleLarge)
                            Text(if (busy) stringResource(R.string.status_applying) else state.status, style = MaterialTheme.typography.bodyMedium)
                        }
                        Switch(checked = state.enabled, enabled = !busy && !shizuku.granting && (state.enabled ||
                            (permission && !recovery)), onCheckedChange = { enabled ->
                            error = null
                            app.store.enabled(enabled)
                            app.store.log(if (enabled) "Automation enabled" else "Automation paused")
                            runCatching { AutomationRuntime.update(activity) }.onFailure {
                                app.store.enabled(false)
                                app.store.status(activity.getString(R.string.status_unable_to_start))
                                app.store.log("Monitoring start failed: ${it.message}")
                                error = it.message
                            }
                        })
                    }
                    HorizontalDivider()
                    Text(stringResource(if (wifi.connected) R.string.label_wifi_connected else R.string.label_wifi_disconnected))
                    if (wifi.connected) Text(stringResource(if (wifi.validated) R.string.label_internet_validated else R.string.label_internet_not_validated))
                    Text(stringResource(if (airplane) R.string.label_airplane_on else R.string.label_airplane_off))
                    Text(
                        stringResource(
                            when {
                                state.owned && state.enabled && state.requireValidatedInternet -> R.string.ownership_restore_validated
                                state.owned && state.enabled -> R.string.ownership_restore_disconnect
                                state.owned -> R.string.ownership_paused_owned
                                else -> R.string.ownership_manual
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            error?.let { message -> item("error") { Text(message, color = MaterialTheme.colorScheme.error) } }
            if (recovery) item("recovery") {
                Section {
                    Text(stringResource(R.string.section_recovery), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.recovery_description))
                    Button(enabled = permission && !busy, onClick = {
                        scope.launch {
                            runCatching { app.controller.recover() }.onFailure { error = it.message }
                            refresh()
                        }
                    }) { Text(stringResource(R.string.action_recover_assistant)) }
                }
            }
            item("permission") {
                Section {
                    Text(stringResource(R.string.section_permission), style = MaterialTheme.typography.titleLarge)
                    if (permission) {
                        Text(stringResource(R.string.permission_granted))
                    } else {
                        Text(stringResource(R.string.permission_shizuku_intro))
                        Text(
                            stringResource(if (shizuku.available) R.string.permission_shizuku_running else R.string.permission_shizuku_missing),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(enabled = !busy && !shizuku.granting, onClick = { permissionSetup?.request() }) {
                            Text(stringResource(if (shizuku.granting) R.string.action_granting else R.string.action_grant_shizuku))
                        }
                        TextButton(enabled = !shizuku.granting, onClick = {
                            val intent = activity.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/guide/setup/"))
                            runCatching { activity.startActivity(intent) }.onFailure {
                                error = activity.getString(R.string.error_open_shizuku)
                            }
                        }) { Text(stringResource(R.string.action_open_shizuku)) }
                        Text(stringResource(R.string.permission_adb_intro), style = MaterialTheme.typography.bodySmall)
                        SelectionContainer {
                            Text(ADB_COMMAND, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                activity.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.clipboard_adb_label), ADB_COMMAND))
                            }) { Text(stringResource(R.string.action_copy)) }
                            TextButton(onClick = { refresh() }) { Text(stringResource(R.string.action_check_permission)) }
                        }
                    }
                    shizuku.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text(stringResource(R.string.permission_assistant_note), style = MaterialTheme.typography.bodySmall)
                }
            }
            item("test") {
                Section {
                    Text(stringResource(R.string.section_test), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.test_description))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = permission && !busy && !shizuku.granting && !state.enabled && !recovery && !airplane,
                            onClick = { command(true) }) { Text(stringResource(R.string.action_enable)) }
                        OutlinedButton(enabled = permission && !busy && !shizuku.granting && !state.enabled && !recovery && airplane,
                            onClick = { command(false) }) { Text(stringResource(R.string.action_disable)) }
                    }
                }
            }
            if (!batteryUnrestricted) item("battery") {
                Section {
                    Text(stringResource(R.string.section_battery), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.battery_description))
                    Text(stringResource(R.string.battery_hint), style = MaterialTheme.typography.bodySmall)
                    Button(onClick = {
                        runCatching { BatterySettings.request(activity) }.onFailure {
                            error = activity.getString(R.string.error_open_battery_settings)
                        }
                    }) { Text(stringResource(R.string.action_remove_battery_restrictions)) }
                }
            }
            item("internet") {
                Section {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.section_internet), style = MaterialTheme.typography.titleLarge)
                            Text(stringResource(R.string.section_internet_subtitle), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = state.requireValidatedInternet, enabled = !busy,
                            onCheckedChange = { app.store.requireValidatedInternet(it); applySettings() })
                    }
                    Text(
                        stringResource(if (state.requireValidatedInternet) R.string.internet_required_description else R.string.internet_optional_description),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(stringResource(R.string.internet_wificalling_note), style = MaterialTheme.typography.bodySmall)
                }
            }
            item("manual-changes") {
                Section {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.section_manual_changes), style = MaterialTheme.typography.titleLarge)
                            Text(stringResource(R.string.section_manual_changes_subtitle), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = state.pauseOnManualChange, enabled = !busy,
                            onCheckedChange = { app.store.pauseOnManualChange(it); applySettings() })
                    }
                    Text(
                        stringResource(if (state.pauseOnManualChange) R.string.manual_changes_pause_description else R.string.manual_changes_respect_description),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            item("status-bar-icon") {
                Section {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.section_status_bar_icon), style = MaterialTheme.typography.titleLarge)
                            Text(stringResource(R.string.section_status_bar_icon_subtitle), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = airplaneIconHidden == true,
                            enabled = permission && !busy && !shizuku.granting && airplaneIconHidden != null,
                            onCheckedChange = { hidden ->
                                iconActionError = null
                                val generation = ++iconChangeGeneration
                                runCatching { statusBarIcons.setAirplaneIconHidden(hidden) }
                                    .onSuccess { diagnostic ->
                                        app.store.log(diagnostic)
                                        scope.launch {
                                            // A single delayed read catches a tuner restoring its persistent value.
                                            delay(1_000)
                                            if (generation == iconChangeGeneration) {
                                                refreshIconSetting()
                                                if (airplaneIconHidden != null && airplaneIconHidden != hidden) {
                                                    iconActionError = activity.getString(R.string.error_icon_reverted)
                                                    app.store.log(iconActionError!!)
                                                }
                                            }
                                        }
                                    }
                                    .onFailure {
                                        iconActionError = it.message ?: activity.getString(R.string.error_icon_change)
                                        app.store.log("Status-bar icon change failed: $iconActionError")
                                    }
                                refreshIconSetting()
                            })
                    }
                    Text(stringResource(R.string.status_bar_icon_description), style = MaterialTheme.typography.bodyMedium)
                    if (!permission) Text(stringResource(R.string.status_bar_icon_permission_note), style = MaterialTheme.typography.bodySmall)
                    iconSettingError?.let { Text(it, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall) }
                    iconActionError?.let { Text(it, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall) }
                }
            }
            item("timing") {
                Section {
                    Text(stringResource(R.string.section_timing), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.timing_enable_after, connectSeconds.roundToInt()))
                    Slider(value = connectSeconds, valueRange = Timing.MIN_SECONDS.toFloat()..Timing.MAX_SECONDS.toFloat(),
                        steps = Timing.SLIDER_STEPS, enabled = !busy,
                        onValueChange = { connectSeconds = it },
                        onValueChangeFinished = { app.store.delays(connectSeconds.roundToInt(), disconnectSeconds.roundToInt()); applySettings() })
                    Text(stringResource(R.string.timing_restore_after, disconnectSeconds.roundToInt()))
                    Slider(value = disconnectSeconds, valueRange = Timing.MIN_SECONDS.toFloat()..Timing.MAX_SECONDS.toFloat(),
                        steps = Timing.SLIDER_STEPS, enabled = !busy,
                        onValueChange = { disconnectSeconds = it },
                        onValueChangeFinished = { app.store.delays(connectSeconds.roundToInt(), disconnectSeconds.roundToInt()); applySettings() })
                    Text(
                        stringResource(if (state.requireValidatedInternet) R.string.timing_note_validated else R.string.timing_note_basic),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            item("activity") {
                ActivityLogHeader(app.store, logsExpanded, onExpandedChange = { logsExpanded = it })
            }
            if (logsExpanded) items(visibleLogs, contentType = { "log" }) { log ->
                SelectionContainer {
                    Text(log, modifier = Modifier.padding(horizontal = 8.dp), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            item("settings") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        runCatching {
                            activity.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
                        }.onFailure {
                            error = activity.getString(R.string.error_open_airplane_settings)
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_open_airplane_settings)) }
                    OutlinedButton(onClick = {
                        runCatching { BatterySettings.openAppSettings(activity) }.onFailure {
                            error = activity.getString(R.string.error_open_app_settings)
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_open_battery_settings)) }
                    OutlinedButton(onClick = {
                        runCatching {
                            activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
                        }.onFailure {
                            error = activity.getString(R.string.error_open_notification_settings)
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_open_notification_settings)) }
                    Text(stringResource(R.string.notification_settings_note), style = MaterialTheme.typography.bodySmall)
                }
            }
            item("bottom") { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
internal fun Section(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

private val ADB_COMMAND = "adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS"
