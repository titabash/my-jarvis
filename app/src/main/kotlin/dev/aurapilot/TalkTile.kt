package dev.aurapilot

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import dev.aurapilot.link.LinkState
import kotlin.concurrent.thread

/** Talking to the agent from Quick Settings: the system's own way to reach an app's action from anywhere. */
class TalkTile : TileService() {
    private val refresh: () -> Unit = { mainExecutor.execute(::show) }

    override fun onStartListening() { Muse.get(this).watchers += refresh; show() }
    override fun onStopListening() { Muse.get(this).watchers -= refresh }
    override fun onDestroy() { Muse.get(this).watchers -= refresh; super.onDestroy() }

    override fun onClick() = if (isLocked) unlockAndRun(::press) else press()

    private fun press() {
        val muse = Muse.get(this)
        Log.i("AuraPilot", "talk tile")
        muse.pinched()
        // Out of the way again, unless it has to say why nothing started.
        if (muse.voice.state != Voice.State.IDLE) thread(name = "close shade") { PilotService.current?.key("close_shade") }
    }

    private fun show() {
        val tile = qsTile ?: return
        val muse = Muse.get(this)
        val state = muse.voice.state
        tile.label = getString(R.string.tile, muse.agentName)
        tile.state = if (state == Voice.State.IDLE) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.subtitle = when {
            state == Voice.State.LISTENING -> getString(R.string.listening)
            state != Voice.State.IDLE -> getString(R.string.tile_stop)
            muse.state != LinkState.ONLINE -> getString(R.string.tile_off)
            else -> getString(R.string.tile_talk)
        }
        tile.updateTile()
    }

    companion object {
        /** Android asks the user whether to add the tile. */
        fun offer(context: Context, done: (String) -> Unit) = context.getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(context, TalkTile::class.java), context.getString(R.string.tile, Muse.get(context).agentName), Icon.createWithResource(context, R.drawable.ic_agent), context.mainExecutor) {
            done(when (it) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> context.getString(R.string.tile_added)
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> context.getString(R.string.tile_there)
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> context.getString(R.string.tile_not_added)
                else -> context.getString(R.string.tile_failed, it)
            })
        }
    }
}
