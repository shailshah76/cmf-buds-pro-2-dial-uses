package com.reeldial.app

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** On/off button for the Quick Settings panel. */
class ToggleTile : TileService() {
    override fun onStartListening() = show()

    override fun onClick() {
        App.setOn(this, !App.isOn(this))
        show()
    }

    private fun show() {
        val tile = qsTile ?: return
        tile.state = if (App.isOn(this)) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
