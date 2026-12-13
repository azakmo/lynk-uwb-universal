package com.lynk.uwb.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.content.ContextCompat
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object WidgetActions {
    const val REFRESH = "com.lynk.uwb.WIDGET_ACTION_REFRESH"
    const val UNLOCK = "com.lynk.uwb.WIDGET_ACTION_UNLOCK"
    const val LOCK = "com.lynk.uwb.WIDGET_ACTION_LOCK"
    const val TOGGLE_UWB = "com.lynk.uwb.WIDGET_ACTION_TOGGLE_UWB"
    const val TOGGLE_ALL = "com.lynk.uwb.WIDGET_ACTION_TOGGLE_ALL"
}

private enum class PillLevel { OK, WARN, ERR }

object LynkWidgetUpdater {
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    /**
     * 刷新全部 2×2 / 4×2 桌面小组件。
     * @param forceRefresh 主动点击（刷新 / 解闭锁 / 切换总守护 / 磁贴联动）时必须为 true，
     *                     跳过 20s 快照缓存，避免旧缓存覆盖刚操作的新状态。
     */
    suspend fun refreshAll(
        context: Context,
        snapshot: SystemSnapshot? = null,
        forceRefresh: Boolean = false,
    ) {
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx)
        val ids4x2 = mgr.getAppWidgetIds(ComponentName(appCtx, LynkWidget4x2Provider::class.java))
        val ids2x2 = mgr.getAppWidgetIds(ComponentName(appCtx, LynkWidget2x2Provider::class.java))
        if (ids4x2.isEmpty() && ids2x2.isEmpty()) return

        val snap = snapshot
            ?: (if (forceRefresh) null else LynkRepository.peekSnapshot(20_000L))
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
     * 极速刷新：翻转 paused 后 <100ms 立即更新整组按钮与状态胶囊（附带全部点击 PendingIntent），
     * 避免 ColorOS 桌面使用 partiallyUpdateAppWidget 时丢背景或丢点击响应。
     */
    fun applyFastToggleUi(context: Context, target: PauseTarget, nowPaused: Boolean) {
        if (target != PauseTarget.ALL) return
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx)
        val ids4x2 = mgr.getAppWidgetIds(ComponentName(appCtx, LynkWidget4x2Provider::class.java))
        val ids2x2 = mgr.getAppWidgetIds(ComponentName(appCtx, LynkWidget2x2Provider::class.java))
        val nowTime = "${timeFmt.format(Date())} 更新"

        if (ids2x2.isNotEmpty()) {
            val rv = RemoteViews(appCtx.packageName, R.layout.widget_lynk_2x2)
            applyPill(
                appCtx,
                rv,
                text = if (nowPaused) "已暂停" else "守护中",
                level = if (nowPaused) PillLevel.WARN else PillLevel.OK,
            )
            rv.setTextViewText(
                R.id.widget_subtitle,
                if (nowPaused) "总守护已暂停 · 仅保留手动控车" else "总守护已恢复 · 同步中...",
            )
            apply2x2GuardButton(appCtx, rv, nowPaused)
            bind2x2Clicks(appCtx, rv)
            ids2x2.forEach { mgr.updateAppWidget(it, rv) }
        }

        if (ids4x2.isNotEmpty()) {
            val rv = RemoteViews(appCtx.packageName, R.layout.widget_lynk_4x2)
            applyPill(
                appCtx,
                rv,
                text = if (nowPaused) "已暂停" else "守护中",
                level = if (nowPaused) PillLevel.WARN else PillLevel.OK,
            )
            rv.setTextViewText(
                R.id.widget_guards_line,
                if (nowPaused) "总守护已暂停 · 自动解闭锁与音量键已停用" else "总守护已恢复 · 正在同步后台状态...",
            )
            apply4x2GuardButton(appCtx, rv, nowPaused)
            rv.setTextViewText(R.id.widget_updated_at, nowTime)
            bind4x2Clicks(appCtx, rv)
            ids4x2.forEach { mgr.updateAppWidget(it, rv) }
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

    private fun applyPill(context: Context, rv: RemoteViews, text: String, level: PillLevel) {
        val (pillBg, dotRes, textColorRes) = when (level) {
            PillLevel.OK -> Triple(R.drawable.widget_pill_ok, R.drawable.widget_dot_ok, R.color.widget_ok)
            PillLevel.WARN -> Triple(R.drawable.widget_pill_warn, R.drawable.widget_dot_warn, R.color.widget_warn)
            PillLevel.ERR -> Triple(R.drawable.widget_pill_err, R.drawable.widget_dot_err, R.color.widget_err)
        }
        rv.setInt(R.id.widget_mode_pill, "setBackgroundResource", pillBg)
        rv.setImageViewResource(R.id.widget_mode_dot, dotRes)
        rv.setTextViewText(R.id.widget_mode_badge, text)
        rv.setTextColor(R.id.widget_mode_badge, ContextCompat.getColor(context, textColorRes))
    }

    private fun apply2x2GuardButton(context: Context, rv: RemoteViews, allPaused: Boolean) {
        if (allPaused) {
            rv.setTextViewText(R.id.widget_btn_toggle_all, "守护已暂停 · 点此恢复")
            rv.setTextColor(R.id.widget_btn_toggle_all, ContextCompat.getColor(context, R.color.widget_warn))
            rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_off)
        } else {
            rv.setTextViewText(R.id.widget_btn_toggle_all, "守护运行中 · 点此暂停")
            rv.setTextColor(R.id.widget_btn_toggle_all, ContextCompat.getColor(context, R.color.widget_ok))
            rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_on)
        }
    }

    private fun apply4x2GuardButton(context: Context, rv: RemoteViews, allPaused: Boolean) {
        if (allPaused) {
            rv.setTextViewText(R.id.widget_btn_toggle_all, "恢复守护")
            rv.setTextColor(R.id.widget_btn_toggle_all, ContextCompat.getColor(context, R.color.widget_warn))
            rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_off)
        } else {
            rv.setTextViewText(R.id.widget_btn_toggle_all, "暂停守护")
            rv.setTextColor(R.id.widget_btn_toggle_all, ContextCompat.getColor(context, R.color.widget_ok))
            rv.setInt(R.id.widget_btn_toggle_all, "setBackgroundResource", R.drawable.widget_btn_guard_on)
        }
    }

    private fun resolvePill(snap: SystemSnapshot): Pair<String, PillLevel> {
        val mode = snap.runtimeMode
        return when (mode) {
            RuntimeMode.NO_ROOT -> "无 Root" to PillLevel.ERR
            RuntimeMode.MODULE_DISABLED -> "模块禁用" to PillLevel.ERR
            RuntimeMode.TEMP_PAUSED -> "临时暂停" to PillLevel.WARN
            RuntimeMode.OBSERVE_ONLY -> "观察模式" to PillLevel.WARN
            RuntimeMode.ALL_PAUSED -> "已暂停" to PillLevel.WARN
            RuntimeMode.HOME_SLEEP -> "在家休眠" to PillLevel.OK
            RuntimeMode.OUTSIDE_ACTIVE -> if (snap.isHealthy) "守护中" to PillLevel.OK else "需修复" to PillLevel.ERR
            RuntimeMode.IDLE -> if (snap.isHealthy) "守护中" to PillLevel.OK else "需检查" to PillLevel.WARN
        }
    }

    private fun bind2x2Clicks(context: Context, rv: RemoteViews) {
        rv.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context))
        rv.setOnClickPendingIntent(R.id.widget_btn_refresh, actionPendingIntent(context, WidgetActions.REFRESH, 21))
        rv.setOnClickPendingIntent(R.id.widget_btn_unlock, actionPendingIntent(context, WidgetActions.UNLOCK, 22))
        rv.setOnClickPendingIntent(R.id.widget_btn_lock, actionPendingIntent(context, WidgetActions.LOCK, 23))
        rv.setOnClickPendingIntent(R.id.widget_btn_toggle_all, actionPendingIntent(context, WidgetActions.TOGGLE_ALL, 24))
    }

    private fun bind4x2Clicks(context: Context, rv: RemoteViews) {
        rv.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context))
        rv.setOnClickPendingIntent(R.id.widget_btn_refresh, actionPendingIntent(context, WidgetActions.REFRESH, 11))
        rv.setOnClickPendingIntent(R.id.widget_btn_unlock, actionPendingIntent(context, WidgetActions.UNLOCK, 12))
        rv.setOnClickPendingIntent(R.id.widget_btn_lock, actionPendingIntent(context, WidgetActions.LOCK, 13))
        rv.setOnClickPendingIntent(R.id.widget_btn_toggle_all, actionPendingIntent(context, WidgetActions.TOGGLE_ALL, 15))
    }

    private fun build4x2Views(context: Context, snap: SystemSnapshot): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_lynk_4x2)
        val (pillText, pillLevel) = resolvePill(snap)
        applyPill(context, rv, pillText, pillLevel)

        val sceneStr = when (snap.runtimeMode) {
            RuntimeMode.NO_ROOT -> "未获得 Root 权限"
            RuntimeMode.MODULE_DISABLED -> "请在 Root 管理器启用模块"
            RuntimeMode.TEMP_PAUSED -> "临时暂停剩余 ${snap.tempPauseText}"
            RuntimeMode.OBSERVE_ONLY -> "观察模式 · 仅记录不控车"
            RuntimeMode.ALL_PAUSED -> "总守护已暂停 · 仅保留手动控车"
            RuntimeMode.HOME_SLEEP -> "在家休眠 · 0 耗电待机中"
            RuntimeMode.OUTSIDE_ACTIVE -> {
                val rssiPart = snap.uwb.lastRssi?.let { " · ${it} dBm" } ?: ""
                val uwbPart = if (snap.uwb.daemonAlive && !snap.uwb.paused) "UWB 守护正常" else "UWB 停用"
                "外出巡航$rssiPart · $uwbPart"
            }
            RuntimeMode.IDLE -> if (snap.isHealthy) "守护就绪 · 蓝牙已就绪" else "请打开 App 检查守护状态"
        }
        rv.setTextViewText(R.id.widget_guards_line, sceneStr)

        val lastEvt = snap.events.firstOrNull()
        val lastEvtStr = if (lastEvt != null) {
            val hhmm = lastEvt.timeText.takeLast(8).take(5)
            val rssiPart = lastEvt.rssi?.let { " (${it} dBm)" } ?: ""
            "$hhmm · ${lastEvt.source.label}${lastEvt.action.label}$rssiPart"
        } else {
            "暂无自动或手动控车记录"
        }
        rv.setTextViewText(R.id.widget_last_event, lastEvtStr)
        rv.setTextViewText(R.id.widget_updated_at, "${timeFmt.format(Date())} 更新")

        apply4x2GuardButton(context, rv, snap.base.allPaused)
        bind4x2Clicks(context, rv)
        return rv
    }

    private fun build2x2Views(context: Context, snap: SystemSnapshot): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_lynk_2x2)
        val (pillText, pillLevel) = resolvePill(snap)
        applyPill(context, rv, pillText, pillLevel)

        val subtitleStr = when (snap.runtimeMode) {
            RuntimeMode.NO_ROOT -> "请授予 Root 权限"
            RuntimeMode.MODULE_DISABLED -> "模块已禁用"
            RuntimeMode.TEMP_PAUSED -> "暂停剩余 ${snap.tempPauseText}"
            RuntimeMode.OBSERVE_ONLY -> "观察模式 · 仅记录"
            RuntimeMode.ALL_PAUSED -> "总守护已暂停"
            RuntimeMode.HOME_SLEEP -> "在家休眠 · 省电中"
            RuntimeMode.OUTSIDE_ACTIVE -> snap.uwb.lastRssi?.let { "外出巡航 · ${it} dBm" } ?: "外出巡航 · 已开启守护"
            RuntimeMode.IDLE -> if (snap.isHealthy) "守护就绪 · 正常运行" else "请检查守护状态"
        }
        rv.setTextViewText(R.id.widget_subtitle, subtitleStr)

        val lastEvt = snap.events.firstOrNull()
        val lastStr = if (lastEvt != null) {
            val hhmm = lastEvt.timeText.takeLast(8).take(5)
            "$hhmm · ${lastEvt.source.label}${lastEvt.action.label}"
        } else {
            "暂无控车记录"
        }
        rv.setTextViewText(R.id.widget_last_event, lastStr)

        apply2x2GuardButton(context, rv, snap.base.allPaused)
        bind2x2Clicks(context, rv)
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
                LynkWidgetUpdater.refreshAll(context.applicationContext, forceRefresh = false)
            } finally {
                pending.finish()
            }
        }
    }
}

class LynkWidgetActionReceiver : BroadcastReceiver() {
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun showToast(context: Context, text: String) {
        mainHandler.post {
            Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestTileSync(context: Context) {
        runCatching {
            TileService.requestListeningState(
                context.applicationContext,
                ComponentName(context.applicationContext, UwbQuickTileService::class.java),
            )
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in setOf(WidgetActions.REFRESH, WidgetActions.UNLOCK, WidgetActions.LOCK, WidgetActions.TOGGLE_UWB, WidgetActions.TOGGLE_ALL)) {
            return
        }

        val now = System.currentTimeMillis()
        if (action == WidgetActions.TOGGLE_ALL || action == WidgetActions.TOGGLE_UWB) {
            if (now - WidgetActionGate.lastToggleMs.get() < 500L) return
        }
        if (!WidgetActionGate.busy.compareAndSet(false, true)) return
        if (action == WidgetActions.TOGGLE_ALL || action == WidgetActions.TOGGLE_UWB) {
            WidgetActionGate.lastToggleMs.set(now)
        }

        val appCtx = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    WidgetActions.UNLOCK -> {
                        val res = LynkRepository.sendManualControl(unlock = true)
                        showToast(appCtx, if (res.isSuccess) "已发送解锁指令" else "解锁失败：${res.exceptionOrNull()?.message ?: "请检查守护"}")
                        WidgetActionGate.busy.set(false)
                        LynkWidgetUpdater.refreshAll(appCtx, forceRefresh = true)
                    }
                    WidgetActions.LOCK -> {
                        val res = LynkRepository.sendManualControl(unlock = false)
                        showToast(appCtx, if (res.isSuccess) "已发送闭锁指令" else "闭锁失败：${res.exceptionOrNull()?.message ?: "请检查守护"}")
                        WidgetActionGate.busy.set(false)
                        LynkWidgetUpdater.refreshAll(appCtx, forceRefresh = true)
                    }
                    WidgetActions.TOGGLE_UWB -> {
                        val nowPaused = fastTogglePauseFile(PauseTarget.UWB)
                        if (nowPaused != null) {
                            LynkRepository.signalPauseWake(PauseTarget.UWB, nowPaused)
                            showToast(appCtx, if (nowPaused) "已暂停伪 UWB" else "已恢复伪 UWB")
                        }
                        WidgetActionGate.busy.set(false)
                        LynkWidgetUpdater.refreshAll(appCtx, forceRefresh = true)
                    }
                    WidgetActions.TOGGLE_ALL -> {
                        val nowPaused = fastTogglePauseFile(PauseTarget.ALL)
                        if (nowPaused != null) {
                            LynkWidgetUpdater.applyFastToggleUi(appCtx, PauseTarget.ALL, nowPaused)
                            LynkRepository.signalPauseWake(PauseTarget.ALL, nowPaused)
                            requestTileSync(appCtx)
                            showToast(appCtx, if (nowPaused) "已暂停总守护" else "已恢复总守护")
                        } else {
                            showToast(appCtx, "切换失败，请检查 Root 权限")
                        }
                        WidgetActionGate.busy.set(false)
                        LynkWidgetUpdater.refreshAll(appCtx, forceRefresh = true)
                    }
                    WidgetActions.REFRESH -> {
                        LynkWidgetUpdater.refreshAll(appCtx, forceRefresh = true)
                        requestTileSync(appCtx)
                        showToast(appCtx, "已刷新状态")
                    }
                }
            } finally {
                WidgetActionGate.busy.set(false)
                pending.finish()
            }
        }
    }

    /**
     * 暂停文件翻转：rm/touch 必须真的成功才回报状态，否则返回 null 交给刷新兜底。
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
