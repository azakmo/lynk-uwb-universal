package com.lynk.uwb.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.lynk.uwb.MainActivity
import com.lynk.uwb.R
import com.lynk.uwb.data.LynkRepository
import com.lynk.uwb.data.PauseTarget
import com.lynk.uwb.data.RootShell
import com.lynk.uwb.data.RuntimeMode
import com.lynk.uwb.data.SystemSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object WidgetActions {
    const val REFRESH = "com.lynk.uwb.WIDGET_ACTION_REFRESH"
    const val UNLOCK = "com.lynk.uwb.WIDGET_ACTION_UNLOCK"
    const val LOCK = "com.lynk.uwb.WIDGET_ACTION_LOCK"
    const val TOGGLE_UWB = "com.lynk.uwb.WIDGET_ACTION_TOGGLE_UWB"
    const val TOGGLE_ALL = "com.lynk.uwb.WIDGET_ACTION_TOGGLE_ALL"
}

object LynkWidgetUpdater {
    suspend fun refreshAll(context: Context, snapshot: SystemSnapshot? = null) {
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx)
        val ids4x2 = mgr.getAppWidgetIds(ComponentName(appCtx, LynkWidget4x2Provider::class.java))
        val ids2x2 = mgr.getAppWidgetIds(ComponentName(appCtx, LynkWidget2x2Provider::class.java))
        if (ids4x2.isEmpty() && ids2x2.isEmpty()) return

        // 广播入口优先复用最近一次有效快照，避免 onReceive 里再跑 14s 重脚本（P1-26）
        val snap = snapshot
            ?: LynkRepository.peekSnapshot(20_000L)
            ?: LynkRepository.fetchSnapshot()
        if (ids4x2.isNotEmpty()) {
            val rv = build4x2Views(appCtx, snap)
            ids4x2.forEach { mgr.updateAppWidget(it, rv) }
        }
        if (ids2x2.isNotEmpty()) {
            val rv = build2x2Views(appCtx, snap)
            ids2x2.forEach { mgr.updateAppWidget(it, rv) }
        }
    }

    /**
     * 极速局部刷新：翻转 paused 后 <100ms 立即变更按钮文字与底色，不等完整诊断脚本
     */
    fun applyFastToggleUi(context: Context, target: PauseTarget, nowPaused: Boolean) {
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx)
        val ids4x2 = mgr.getAppWidgetIds(ComponentName(appCtx, LynkWidget4x2Provider::class.java))
        val ids2x2 = mgr.getAppWidgetIds(ComponentName(appCtx, LynkWidget2x2Provider::class.java))

        if (target == PauseTarget.ALL) {
            if (ids4x2.isNotEmpty()) {
                val rv = RemoteViews(appCtx.packageName, R.layout.widget_lynk_4x2)
                if (nowPaused) {
                    rv.setTextViewText(R.id.widget_mode_badge, "已暂停")
                    rv.setTextColor(R.id.widget_mode_badge, Color.parseColor("#FFF59E0B"))
                    rv.setTextViewText(R.id.widget_btn_toggle_all, "总守护:关")
                    rv.setTextColor(R.id.widget_btn_toggle_all, Color.parseColor("#FFFBBF24"))
                    rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_off)
                } else {
                    rv.setTextViewText(R.id.widget_mode_badge, "同步中")
                    rv.setTextColor(R.id.widget_mode_badge, Color.parseColor("#FF2DD4BF"))
                    rv.setTextViewText(R.id.widget_btn_toggle_all, "总守护:开")
                    rv.setTextColor(R.id.widget_btn_toggle_all, Color.parseColor("#FF5EEAD4"))
                    rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_on)
                }
                ids4x2.forEach { mgr.partiallyUpdateAppWidget(it, rv) }
            }
            if (ids2x2.isNotEmpty()) {
                val rv = RemoteViews(appCtx.packageName, R.layout.widget_lynk_2x2)
                if (nowPaused) {
                    rv.setTextViewText(R.id.widget_mode_badge, "总守护已暂停")
                    rv.setTextColor(R.id.widget_mode_badge, Color.parseColor("#FFFBBF24"))
                    rv.setTextViewText(R.id.widget_btn_toggle_all, "总守护：已暂停")
                    rv.setTextColor(R.id.widget_btn_toggle_all, Color.parseColor("#FFFBBF24"))
                    rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_off)
                } else {
                    rv.setTextViewText(R.id.widget_mode_badge, "守护已恢复")
                    rv.setTextColor(R.id.widget_mode_badge, Color.parseColor("#FF2DD4BF"))
                    rv.setTextViewText(R.id.widget_btn_toggle_all, "总守护：运行中")
                    rv.setTextColor(R.id.widget_btn_toggle_all, Color.parseColor("#FF5EEAD4"))
                    rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_on)
                }
                ids2x2.forEach { mgr.partiallyUpdateAppWidget(it, rv) }
            }
        } else if (target == PauseTarget.UWB && ids4x2.isNotEmpty()) {
            val rv = RemoteViews(appCtx.packageName, R.layout.widget_lynk_4x2)
            rv.setTextViewText(R.id.widget_btn_toggle_uwb, if (nowPaused) "UWB:关" else "UWB:开")
            ids4x2.forEach { mgr.partiallyUpdateAppWidget(it, rv) }
        }
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun actionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, LynkWidgetActionReceiver::class.java).apply { this.action = action }
        return PendingIntent.getBroadcast(
            context, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun build4x2Views(context: Context, snap: SystemSnapshot): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_lynk_4x2)
        val mode = snap.runtimeMode
        val modeText = when (mode) {
            RuntimeMode.NO_ROOT -> "无Root"
            RuntimeMode.MODULE_DISABLED -> "模块已禁用"
            RuntimeMode.TEMP_PAUSED -> "临时暂停"
            RuntimeMode.OBSERVE_ONLY -> "观察模式"
            RuntimeMode.ALL_PAUSED -> "已暂停"
            RuntimeMode.HOME_SLEEP -> "在家休眠"
            RuntimeMode.OUTSIDE_ACTIVE -> if (snap.isHealthy) "外出护航" else "需修复"
            RuntimeMode.IDLE -> if (snap.isHealthy) "运行中" else "检查中"
        }
        val modeColor = when {
            mode == RuntimeMode.NO_ROOT || mode == RuntimeMode.MODULE_DISABLED -> Color.parseColor("#FFF43F5E")
            mode == RuntimeMode.TEMP_PAUSED || mode == RuntimeMode.OBSERVE_ONLY -> Color.parseColor("#FFF59E0B")
            mode == RuntimeMode.ALL_PAUSED || mode == RuntimeMode.HOME_SLEEP -> Color.parseColor("#FFF59E0B")
            snap.isHealthy -> Color.parseColor("#FF2DD4BF")
            else -> Color.parseColor("#FFF43F5E")
        }
        rv.setTextViewText(R.id.widget_mode_badge, modeText)
        rv.setTextColor(R.id.widget_mode_badge, modeColor)

        val rssiText = snap.uwb.lastRssi?.let { "${it} dBm" } ?: "-- dBm"
        rv.setTextViewText(R.id.widget_rssi, rssiText)

        val uwbStr = when {
            snap.base.moduleDisabled -> "禁用"
            snap.isTempPaused -> "暂停"
            snap.config.observeOnlyMode -> "观察"
            snap.uwb.paused -> "暂停"
            snap.uwb.daemonAlive && snap.uwb.streamAlive -> "就绪"
            snap.uwb.daemonAlive -> "待流"
            else -> "离线"
        }
        val vkStr = when {
            snap.base.moduleDisabled -> "禁用"
            !snap.config.volKeyEnabled -> "关闭"
            snap.base.allPaused || snap.volKey.paused -> "暂停"
            snap.volKey.daemonAlive -> "就绪"
            else -> "离线"
        }
        val guardStr = when {
            snap.base.moduleDisabled -> "禁用"
            snap.base.allPaused -> "总暂停"
            snap.isTempPaused -> "临时暂停"
            snap.config.observeOnlyMode -> "观察模式"
            snap.runtimeMode == RuntimeMode.HOME_SLEEP -> "在家省电"
            !snap.base.guardHeartbeatFresh -> "心跳过期"
            snap.base.stageProtectActive -> "防杀OK"
            snap.base.guardAlive -> "运行"
            else -> "离线"
        }
        rv.setTextViewText(R.id.widget_guards_line, "伪UWB $uwbStr · 按键 $vkStr · 护航 $guardStr")

        val lastEvt = snap.events.firstOrNull()
        val lastEvtStr = if (lastEvt != null) {
            val t = lastEvt.timeText.takeLast(8)
            val rssiPart = lastEvt.rssi?.let { " (${it}dBm)" } ?: ""
            "最近：$t [${lastEvt.source.label}] ${lastEvt.action.label}$rssiPart"
        } else {
            "最近记录：暂无"
        }
        rv.setTextViewText(R.id.widget_last_event, lastEvtStr)

        if (snap.base.allPaused) {
            rv.setTextViewText(R.id.widget_btn_toggle_all, "总守护:关")
            rv.setTextColor(R.id.widget_btn_toggle_all, Color.parseColor("#FFFBBF24"))
            rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_off)
        } else {
            rv.setTextViewText(R.id.widget_btn_toggle_all, "总守护:开")
            rv.setTextColor(R.id.widget_btn_toggle_all, Color.parseColor("#FF5EEAD4"))
            rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_on)
        }

        rv.setTextViewText(R.id.widget_btn_toggle_uwb, if (snap.uwb.paused) "UWB:关" else "UWB:开")

        rv.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context))
        rv.setOnClickPendingIntent(R.id.widget_btn_refresh, actionPendingIntent(context, WidgetActions.REFRESH, 11))
        rv.setOnClickPendingIntent(R.id.widget_btn_unlock, actionPendingIntent(context, WidgetActions.UNLOCK, 12))
        rv.setOnClickPendingIntent(R.id.widget_btn_lock, actionPendingIntent(context, WidgetActions.LOCK, 13))
        rv.setOnClickPendingIntent(R.id.widget_btn_toggle_uwb, actionPendingIntent(context, WidgetActions.TOGGLE_UWB, 14))
        rv.setOnClickPendingIntent(R.id.widget_btn_toggle_all, actionPendingIntent(context, WidgetActions.TOGGLE_ALL, 15))
        return rv
    }

    private fun build2x2Views(context: Context, snap: SystemSnapshot): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_lynk_2x2)
        val modeText = when (snap.runtimeMode) {
            RuntimeMode.NO_ROOT -> "无 Root"
            RuntimeMode.MODULE_DISABLED -> "模块已禁用"
            RuntimeMode.TEMP_PAUSED -> "临时暂停中"
            RuntimeMode.OBSERVE_ONLY -> "观察模式"
            RuntimeMode.ALL_PAUSED -> "总守护已暂停"
            RuntimeMode.OUTSIDE_ACTIVE -> if (snap.isHealthy) "外出护航中" else "需修复"
            RuntimeMode.HOME_SLEEP -> "在家休眠"
            RuntimeMode.IDLE -> if (snap.isHealthy) "守护就绪" else "检查中"
        }
        rv.setTextViewText(R.id.widget_mode_badge, modeText)
        rv.setTextColor(
            R.id.widget_mode_badge,
            when {
                !snap.isHealthy -> Color.parseColor("#FFF43F5E")
                snap.runtimeMode == RuntimeMode.TEMP_PAUSED ||
                    snap.runtimeMode == RuntimeMode.OBSERVE_ONLY ||
                    snap.runtimeMode == RuntimeMode.ALL_PAUSED -> Color.parseColor("#FFFBBF24")
                else -> Color.parseColor("#FF2DD4BF")
            }
        )

        val lastEvt = snap.events.firstOrNull()
        val lastStr = if (lastEvt != null) {
            val hhmm = lastEvt.timeText.takeLast(8).take(5)
            "$hhmm ${lastEvt.source.label}${lastEvt.action.label}"
        } else {
            "伪UWB ${if (snap.uwb.daemonAlive && !snap.uwb.paused) "就绪" else "停用"}"
        }
        rv.setTextViewText(R.id.widget_last_event, lastStr)

        if (snap.base.allPaused) {
            rv.setTextViewText(R.id.widget_btn_toggle_all, "总守护：已暂停")
            rv.setTextColor(R.id.widget_btn_toggle_all, Color.parseColor("#FFFBBF24"))
            rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_off)
        } else {
            rv.setTextViewText(R.id.widget_btn_toggle_all, "总守护：运行中")
            rv.setTextColor(R.id.widget_btn_toggle_all, Color.parseColor("#FF5EEAD4"))
            rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_on)
        }

        rv.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context))
        rv.setOnClickPendingIntent(R.id.widget_btn_refresh, actionPendingIntent(context, WidgetActions.REFRESH, 21))
        rv.setOnClickPendingIntent(R.id.widget_btn_unlock, actionPendingIntent(context, WidgetActions.UNLOCK, 22))
        rv.setOnClickPendingIntent(R.id.widget_btn_lock, actionPendingIntent(context, WidgetActions.LOCK, 23))
        rv.setOnClickPendingIntent(R.id.widget_btn_toggle_all, actionPendingIntent(context, WidgetActions.TOGGLE_ALL, 24))
        return rv
    }
}

private object WidgetActionGate {
    val busy = AtomicBoolean(false)
    val lastToggleMs = AtomicLong(0L)
}

abstract class BaseLynkWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                LynkWidgetUpdater.refreshAll(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}

class LynkWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in setOf(WidgetActions.REFRESH, WidgetActions.UNLOCK, WidgetActions.LOCK, WidgetActions.TOGGLE_UWB, WidgetActions.TOGGLE_ALL)) {
            return
        }

        // 严格互斥 + 700ms 防连点：杜绝连续点击导致来回开关鬼畜
        val now = System.currentTimeMillis()
        if (action == WidgetActions.TOGGLE_ALL || action == WidgetActions.TOGGLE_UWB) {
            if (now - WidgetActionGate.lastToggleMs.get() < 700L) return
        }
        if (!WidgetActionGate.busy.compareAndSet(false, true)) return
        if (action == WidgetActions.TOGGLE_ALL || action == WidgetActions.TOGGLE_UWB) {
            WidgetActionGate.lastToggleMs.set(now)
        }

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    WidgetActions.UNLOCK -> {
                        LynkRepository.sendManualControl(unlock = true)
                        LynkWidgetUpdater.refreshAll(context.applicationContext)
                    }
                    WidgetActions.LOCK -> {
                        LynkRepository.sendManualControl(unlock = false)
                        LynkWidgetUpdater.refreshAll(context.applicationContext)
                    }
                    WidgetActions.TOGGLE_UWB -> {
                        val nowPaused = fastTogglePauseFile(PauseTarget.UWB)
                        if (nowPaused != null) {
                            LynkWidgetUpdater.applyFastToggleUi(context.applicationContext, PauseTarget.UWB, nowPaused)
                            LynkRepository.signalPauseWake(PauseTarget.UWB, nowPaused)
                        }
                        LynkWidgetUpdater.refreshAll(context.applicationContext)
                    }
                    WidgetActions.TOGGLE_ALL -> {
                        val nowPaused = fastTogglePauseFile(PauseTarget.ALL)
                        if (nowPaused != null) {
                            LynkWidgetUpdater.applyFastToggleUi(context.applicationContext, PauseTarget.ALL, nowPaused)
                            LynkRepository.signalPauseWake(PauseTarget.ALL, nowPaused)
                        }
                        LynkWidgetUpdater.refreshAll(context.applicationContext)
                    }
                    WidgetActions.REFRESH -> {
                        LynkWidgetUpdater.refreshAll(context.applicationContext)
                    }
                }
            } finally {
                WidgetActionGate.busy.set(false)
                pending.finish()
            }
        }
    }

    /**
     * 暂停文件翻转：rm/touch 必须真的成功才回报状态，否则返回 null 交给刷新兜底（P1-25）。
     */
    private suspend fun fastTogglePauseFile(target: PauseTarget): Boolean? {
        val f = target.filePath
        val script = """
            F='$f'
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
}

class LynkWidget4x2Provider : BaseLynkWidgetProvider()
class LynkWidget2x2Provider : BaseLynkWidgetProvider()
