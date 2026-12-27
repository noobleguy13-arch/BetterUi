package app.betterui.island

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * BetterUI's own torch tile for the quick settings panel. The phone's own torch tile switches the
 * torch inside the system before any app hears of it: on comes at full strength for a moment,
 * and off is instant. Apps can't change that. This tile asks BetterUI Core to do it instead, so
 * on rises from the lowest strength and off falls back to it, both faded.
 *
 * Without the accessibility service running it still works, as a plain on/off switch.
 */
class TorchTileService : TileService() {
    private val camera by lazy { getSystemService(CameraManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private var on = false
    private val torchId: String? by lazy {
        runCatching {
            camera.cameraIdList.firstOrNull {
                camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
    }

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != torchId) return
            on = enabled
            refresh()
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId != torchId) return
            qsTile?.let { it.state = Tile.STATE_UNAVAILABLE; it.updateTile() }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        runCatching { camera.registerTorchCallback(callback, handler) }
        refresh()
    }

    override fun onStopListening() {
        runCatching { camera.unregisterTorchCallback(callback) }
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val light = IslandAccessibilityService.instance?.flashlight
        if (light != null) {
            light.toggle()
        } else {
            val id = torchId ?: return
            runCatching { camera.setTorchMode(id, !on) }
        }
    }

    private fun refresh() {
        val t = qsTile ?: return
        t.state = if (torchId == null) Tile.STATE_UNAVAILABLE else if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = tr(R.string.torch)
        if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle = if (on) tr(R.string.fades_off) else tr(R.string.fades_on)
        t.updateTile()
    }
}
