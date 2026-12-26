package com.sevtinge.hyperceiler.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/**
 * HyperTool: USB 调试快捷磁贴
 */
class UsbDebugTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val action = Runnable {
            val targetEnable = !AdbDebugHelper.isUsbDebugEnabled(this)
            AdbDebugHelper.toggleUsbDebugAsync(this, targetEnable) { ok ->
                refreshTile()
                if (!ok) {
                    Toast.makeText(
                        applicationContext,
                        "切换 USB 调试失败，请确认已为 HyperTool 授权 Root",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        if (isLocked && AdbDebugHelper.isLockGuardEnabled(this)) {
            unlockAndRun(action)
        } else {
            action.run()
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val enabled = AdbDebugHelper.isUsbDebugEnabled(this)
        tile.label = "USB 调试"
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (enabled) "已开启" else "已关闭"
        tile.updateTile()
    }
}
