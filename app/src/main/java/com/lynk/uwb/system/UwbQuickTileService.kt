package com.lynk.uwb.system

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.lynk.uwb.data.LynkRepository
import com.lynk.uwb.data.PauseTarget
import com.lynk.uwb.data.RootShell
import com.lynk.uwb.data.RuntimeMode
import com.lynk.uwb.data.SystemSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 下拉快捷磁贴：直接控制「总守护」（PauseTarget.ALL，即 /data/adb/lynk_key/paused）。
 * - 点击时采用极速文件翻转（<150ms），立刻更新磁贴状态与桌面小组件，不再被完整诊断脚本阻塞。
 * - 下拉展开时先做极速状态回显，再异步拉取完整快照补全副标题（外出护航 / 在家休眠等）。
 */
class UwbQuickTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clicking = AtomicBoolean(false)
    private val lastClickMs = AtomicLong(0L)

    override fun onStartListening() {
        super.onStartListening()
        scope.launch {
            // 1) 极速回显，避免下拉控制中心瞬间卡顿或状态滞后
            val quick = readQuickGuardState()
            if (quick != null) {
                withContext(Dispatchers.Main) {
                    applyQuickTile(quick.first, quick.second)
                }
            }
            // 2) 异步补全完整快照副标题
            refreshTileFull(forceFresh = false)
        }
    }

    override fun onClick() {
        super.onClick()
        val now = System.currentTimeMillis()
        if (now - lastClickMs.get() < 500L) return
        if (!clicking.compareAndSet(false, true)) return
        lastClickMs.set(now)

        scope.launch {
            try {
                val nowPaused = fastToggleAllPaused()
                if (nowPaused == null) {
                    refreshTileFull(forceFresh = true)
                    return@launch
                }

                // 立即更新磁贴 UI
                withContext(Dispatchers.Main) {
                    applyQuickTile(allPaused = nowPaused, moduleDisabled = false)
                }

                // 立即通知守护进程并同步桌面小组件
                LynkRepository.signalPauseWake(PauseTarget.ALL, nowPaused)
                val snap = LynkRepository.fetchSnapshot()
                withContext(Dispatchers.Main) {
                    applySnapshotTile(snap)
                }
                LynkWidgetUpdater.refreshAll(applicationContext, snap, forceRefresh = true)
            } finally {
                clicking.set(false)
            }
        }
    }

    /**
     * 极速读取总守护状态与模块是否被禁用，耗时 <100ms。
     * 返回 Pair(allPaused, moduleDisabled)，无 Root 返回 null。
     */
    private suspend fun readQuickGuardState(): Pair<Boolean, Boolean>? {
        val pausedPath = PauseTarget.ALL.filePath
        val script = """
            P='$pausedPath'
            D='/data/adb/modules/lynk08_uwb_universal/disable'
            [ -f "@@P" ] && A=1 || A=0
            [ -f "@@D" ] && M=1 || M=0
            echo "@@A @@M"
        """.trimIndent().replace("@@", "$")
        val res = RootShell.run(script, timeoutSec = 2L)
        if (!res.isSuccess) return null
        val parts = res.stdout.trim().split(' ')
        if (parts.size < 2) return null
        return (parts[0] == "1") to (parts[1] == "1")
    }

    /**
     * 极速翻转总守护暂停文件：rm/touch 真正落盘才返回新状态。
     */
    private suspend fun fastToggleAllPaused(): Boolean? {
        val pausedPath = PauseTarget.ALL.filePath
        val script = """
            F='$pausedPath'
            if [ -f '/data/adb/modules/lynk08_uwb_universal/disable' ]; then
              echo DISABLED
              exit 0
            fi
            if [ -f "@@F" ]; then
              rm -f "@@F" 2>/dev/null || exit 3
              [ -f "@@F" ] && exit 3
              echo 0
            else
              : > "@@F" 2>/dev/null || exit 4
              [ -f "@@F" ] || exit 4
              echo 1
            fi
        """.trimIndent().replace("@@", "$")
        val res = RootShell.run(script, timeoutSec = 3L)
        return when (res.stdout.trim()) {
            "1" -> true
            "0" -> false
            else -> null
        }
    }

    private fun applyQuickTile(allPaused: Boolean, moduleDisabled: Boolean) {
        val tile = qsTile ?: return
        when {
            moduleDisabled -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = "模块已禁用"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "请在 Root 管理器启用"
                }
            }
            allPaused -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "总守护已暂停"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "点此恢复总守护"
                }
            }
            else -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "领克总守护"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "运行中"
                }
            }
        }
        tile.updateTile()
    }

    private suspend fun refreshTileFull(forceFresh: Boolean) {
        val snap = if (forceFresh) {
            LynkRepository.fetchSnapshot()
        } else {
            LynkRepository.peekSnapshot(15_000L) ?: LynkRepository.fetchSnapshot()
        }
        withContext(Dispatchers.Main) {
            applySnapshotTile(snap)
        }
    }

    private fun applySnapshotTile(snap: SystemSnapshot) {
        val tile = qsTile ?: return
        val subtitle = subtitleFor(snap)
        when {
            !snap.hasRoot -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = "领克总守护"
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
                tile.state = Tile.STATE_ACTIVE
                tile.label = "领克总守护"
            }
            else -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "领克总守护"
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitle
        }
        tile.updateTile()
    }

    private fun subtitleFor(snap: SystemSnapshot): String = when (snap.runtimeMode) {
        RuntimeMode.NO_ROOT -> "无 Root"
        RuntimeMode.MODULE_DISABLED -> "请在 Root 管理器启用"
        RuntimeMode.TEMP_PAUSED -> "暂停剩余 ${snap.tempPauseText}"
        RuntimeMode.OBSERVE_ONLY -> "观察模式 · 仅记录"
        RuntimeMode.ALL_PAUSED -> "点此恢复总守护"
        RuntimeMode.HOME_SLEEP -> "在家休眠"
        RuntimeMode.OUTSIDE_ACTIVE -> snap.uwb.lastRssi?.let { "外出护航 · ${it} dBm" } ?: "外出护航"
        RuntimeMode.IDLE -> if (snap.isHealthy) "运行中" else "需检查"
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}
