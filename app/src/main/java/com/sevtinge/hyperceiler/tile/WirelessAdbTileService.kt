package com.sevtinge.hyperceiler.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/**
 * HyperTool: 固定端口无线调试快捷磁贴
 */
class WirelessAdbTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val action = Runnable {
            val targetEnable = !AdbDebugHelper.isWirelessTcpActive()
            AdbDebugHelper.toggleWirelessAdbAsync(this, targetEnable) { ok ->
                refreshTile()
                if (!ok) {
                    Toast.makeText(
                        applicationContext,
                        "切换无线调试失败，请确认已为 HyperTool 授权 Root",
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
        val active = AdbDebugHelper.isWirelessTcpActive()
        val configuredPort = AdbDebugHelper.getFixedPort(this)
        val activePort = AdbDebugHelper.getActiveTcpPort().takeIf { it > 0 } ?: configuredPort
        tile.label = "无线调试"
        if (active) {
            tile.state = Tile.STATE_ACTIVE
            val fastIp = AdbDebugHelper.getWifiIpv4Fast(this)
            if (fastIp != null) {
                tile.subtitle = "$fastIp:$activePort"
                tile.updateTile()
            } else {
                tile.subtitle = ":$activePort"
                tile.updateTile()
                AdbDebugHelper.getBestLocalIpv4Async(this) { ip ->
                    val latest = qsTile ?: return@getBestLocalIpv4Async
                    if (AdbDebugHelper.isWirelessTcpActive()) {
                        latest.subtitle = if (ip != null) "$ip:$activePort" else ":$activePort"
                        latest.updateTile()
                    }
                }
            }
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = "端口 $configuredPort"
            tile.updateTile()
        }
    }
}
