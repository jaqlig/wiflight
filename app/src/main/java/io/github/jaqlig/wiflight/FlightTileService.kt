package io.github.jaqlig.wiflight

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile to toggle WiFlight automation without opening the app. */
class FlightTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        renderTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as FlightApplication
        val state = app.store.state.value
        val canEnable = app.controller.hasPermission() && !app.controller.needsRecovery()
        if (!state.enabled && !canEnable) {
            val open = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(open)
            return
        }
        val target = !state.enabled
        app.store.enabled(target)
        app.store.log(if (target) "Automation enabled from Quick Settings" else "Automation paused from Quick Settings")
        runCatching { AutomationRuntime.update(this) }.onFailure {
            app.store.enabled(false)
            app.store.status(getString(R.string.status_unable_to_start))
            app.store.log("Quick Settings toggle failed: ${it.message}")
        }
        renderTile()
    }

    private fun renderTile() {
        val tile = qsTile ?: return
        val app = application as FlightApplication
        val state = app.store.state.value
        val hasPermission = app.controller.hasPermission()
        val needsRecovery = app.controller.needsRecovery()
        tile.label = getString(R.string.tile_label)
        when {
            state.enabled -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(R.string.tile_subtitle_active)
            }
            needsRecovery -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.tile_subtitle_recovery)
            }
            !hasPermission -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.tile_subtitle_setup)
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.tile_subtitle_paused)
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, FlightTileService::class.java))
            }
        }
    }
}
