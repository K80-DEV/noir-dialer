package dev.k80.noir.dialer.agent

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.Settings

/** Quick Settings tile to toggle agent auto-screening from the notification shade. */
class ScreeningTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        val settings = PhoneApp.of(this).settings
        val next = !settings.on(Settings.AGENT_ON)
        settings.set(Settings.AGENT_ON, next)
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val on = PhoneApp.of(this).settings.on(Settings.AGENT_ON)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (on) "On" else "Off"
        tile.updateTile()
    }
}
