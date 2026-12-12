package com.lynk.uwb.system

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.lynk.uwb.MainActivity
import com.lynk.uwb.R
import com.lynk.uwb.data.AppPreferences
import com.lynk.uwb.data.EventSource
import com.lynk.uwb.data.KeyAction
import com.lynk.uwb.data.NotifyStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object NotificationHelper {
    const val CHANNEL_EVENT_BANNER = "lynk_key_event_banner"
    const val CHANNEL_EVENT_SILENT = "lynk_key_event_silent"
    const val CHANNEL_HEALTH_ALERT = "lynk_health_alert"

    private const val NOTIF_ID_EVENT = 1001
    private const val NOTIF_ID_HEALTH = 2001

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        val bannerChannel = NotificationChannel(
            CHANNEL_EVENT_BANNER,
            "解闭锁通知（横幅静默）",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "触发伪UWB或音量键解闭锁时顶部弹出横幅，无声音不二次震动"
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }

        val silentChannel = NotificationChannel(
            CHANNEL_EVENT_SILENT,
            "解闭锁记录（仅状态栏）",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "不弹横幅，仅在通知栏静默留存解闭锁来源与时间"
            setSound(null, null)
            enableVibration(false)
        }

        val alertChannel = NotificationChannel(
            CHANNEL_HEALTH_ALERT,
            "守护与防杀异常告警",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "外出护航期间检测到 :dkservice 异常退出、被冻结或保护失效时告警"
        }

        nm.createNotificationChannels(listOf(bannerChannel, silentChannel, alertChannel))
    }

    fun showKeyEventNotification(
        context: Context,
        source: EventSource,
        action: KeyAction,
        rssi: Int?,
        posture: String?,
        retry: Boolean,
        tsSec: Long
    ) {
        val prefs = AppPreferences(context)
        if (prefs.notifyStyle == NotifyStyle.OFF) return
        if (source == EventSource.MANUAL && !prefs.notifyOnManual) return

        ensureChannels(context)
        val channelId = when (prefs.notifyStyle) {
            NotifyStyle.BANNER_SILENT -> CHANNEL_EVENT_BANNER
            NotifyStyle.STATUS_BAR_ONLY -> CHANNEL_EVENT_SILENT
            NotifyStyle.OFF -> return
        }

        val title = when (source) {
            EventSource.UWB -> "伪UWB · ${action.label}"
            EventSource.VOLKEY -> "音量键盲操 · ${action.label}"
            EventSource.MANUAL -> "App手动 · ${action.label}"
            EventSource.UNKNOWN -> "蓝牙钥匙 · ${action.label}"
        }

        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(
            Date(if (tsSec > 0) tsSec * 1000L else System.currentTimeMillis())
        )
        val details = buildList {
            add(timeStr)
            if (rssi != null) add("${rssi} dBm")
            if (!posture.isNullOrBlank()) {
                val pLabel = when (posture) {
                    "screenoff", "screen_off" -> "熄屏秒开"
                    "early_approach" -> "逼近预判秒开"
                    "cold_near" -> "冷连近距秒开"
                    "instant" -> "贴门秒开"
                    "hand", "close" -> "亮屏靠近"
                    "pocket" -> "口袋"
                    "leave_screenoff" -> "熄屏离车秒锁"
                    "leave" -> "离车闭锁"
                    else -> posture
                }
                add(pLabel)
            }
            if (retry) add("含冷连车补发")
        }.joinToString(" · ")

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_tab", 1) // 直接跳到历史页
        }
        val pi = PendingIntent.getActivity(
            context,
            101,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_qs_uwb)
            .setContentTitle(title)
            .setContentText(details)
            .setSubText("领克 08")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setSilent(true)
            .setShowWhen(true)
            .setWhen(if (tsSec > 0) tsSec * 1000L else System.currentTimeMillis())
            .build()

        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID_EVENT, notification)
        }
    }

    fun showHealthAlert(context: Context, title: String, message: String) {
        val prefs = AppPreferences(context)
        if (!prefs.healthAlertEnabled) return
        ensureChannels(context)

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_tab", 0)
        }
        val pi = PendingIntent.getActivity(
            context,
            202,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_HEALTH_ALERT)
            .setSmallIcon(R.drawable.ic_qs_uwb)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID_HEALTH, notification)
        }
    }
}
