package com.g4ls.prowler

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Guard on or off from the Quick Settings panel. On a locked phone it asks to unlock first. */
class GuardTile : TileService() {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var job: Job? = null

    override fun onStartListening() {
        Link.init(this)
        draw()
        job = scope.launch { Link.poll(); draw() }
    }

    override fun onStopListening() { job?.cancel() }

    override fun onClick() {
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        scope.launch {
            val on = Link.status?.armed ?: Link.poll()?.armed ?: return@launch draw()
            if (on) Link.command("disarm") else Link.command("arm", "delay" to 60)
            draw()
        }
    }

    private fun draw() {
        val tile = qsTile ?: return
        val s = Link.status
        tile.label = "Prowler"
        tile.state = when { s == null -> Tile.STATE_UNAVAILABLE; s.armed -> Tile.STATE_ACTIVE; else -> Tile.STATE_INACTIVE }
        // Nothing about the room on a locked screen
        tile.subtitle = when {
            isLocked -> t("Locked")
            s == null -> t("Out of reach")
            s.motion -> t("Movement")
            s.armed -> t("Guard on")
            else -> t("Guard off")
        }
        tile.updateTile()
    }

    companion object {
        fun refresh(c: Context) = runCatching { requestListeningState(c, ComponentName(c, GuardTile::class.java)) }
    }
}
