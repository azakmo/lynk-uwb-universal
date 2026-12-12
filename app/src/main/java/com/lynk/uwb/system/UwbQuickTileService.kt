package com.lynk.uwb.system

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.lynk.uwb.data.LynkRepository
import com.lynk.uwb.data.PauseTarget
import com.lynk.uwb.data.RuntimeMode
import com.lynk.uwb.data.SystemSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 快捷磁贴：与状态页 / 小组件共用 SystemSnapshot.runtimeMode + isHealthy（P1-25）。
 * 独立管理自己的 UWB 暂停，恢复总守护时不擅自清除子暂停。
 */
class UwbQuickTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val snap = LynkRepository.fetchSnapshot()
            if (!snap.hasRoot || snap.base.moduleDisabled) return@launch
            if (snap.base.allPaused) {
                // 只恢复总守护，保留 92 自己的暂停状态，不清零用户的独立设置
                LynkRepository.setPaused(PauseTarget.ALL, false)
            } else {
                LynkRepository.setPaused(PauseTarget.UWB, !snap.uwb.paused)
            }
            refreshTile()
            LynkWidgetUpdater.refreshAll(applicationContext)
        }
    }

    private fun refreshTile() {
        scope.launch {
            val snap = LynkRepository.fetchSnapshot()
            val tile = qsTile ?: return@launch
            val subtitle = subtitleFor(snap)
            when {
                !snap.hasRoot -> {
                    tile.state = Tile.STATE_UNAVAILABLE
                    tile.label = "领克伪UWB"
                }
                snap.base.moduleDisabled -> {
                    tile.state = Tile.STATE_UNAVAILABLE
                    tile.label = "模块已禁用"
                }
                snap.base.allPaused -> {
                    tile.state = Tile.STATE_INACTIVE
                    tile.label = "总守护已暂停"
                }
                snap.isTempPaused -> {
                    tile.state = Tile.STATE_INACTIVE
                    tile.label = "临时暂停中"
                }
                snap.config.observeOnlyMode -> {
                    tile.state = Tile.STATE_INACTIVE
                    tile.label = "观察模式"
                }
                snap.uwb.paused -> {
                    tile.state = Tile.STATE_INACTIVE
                    tile.label = "伪UWB已暂停"
                }
                else -> {
                    tile.state = Tile.STATE_ACTIVE
                    tile.label = "领克伪UWB"
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = subtitle
            }
            tile.updateTile()
        }
    }

    private fun subtitleFor(snap: SystemSnapshot): String = when (snap.runtimeMode) {
        RuntimeMode.NO_ROOT -> "无 Root"
        RuntimeMode.MODULE_DISABLED -> "请在 Root 管理器启用"
        RuntimeMode.TEMP_PAUSED -> "暂停剩余 ${snap.tempPauseText}"
        RuntimeMode.OBSERVE_ONLY -> "仅记录不控车"
        RuntimeMode.ALL_PAUSED -> "点此恢复总守护"
        RuntimeMode.HOME_SLEEP -> "在家休眠"
        RuntimeMode.OUTSIDE_ACTIVE -> snap.uwb.lastRssi?.let { "${it} dBm" } ?: "外出护航"
        RuntimeMode.IDLE -> if (snap.isHealthy) "运行中" else "需检查"
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}
