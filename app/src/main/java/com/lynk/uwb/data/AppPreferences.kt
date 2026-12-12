package com.lynk.uwb.data

import android.content.Context

enum class NotifyStyle(val code: String, val label: String, val desc: String) {
    BANNER_SILENT("banner_silent", "横幅静默", "解锁/闭锁时顶部弹出横幅，无声音不二次震动（推荐）"),
    STATUS_BAR_ONLY("status_bar", "仅状态栏", "不弹横幅，仅在通知栏留存触发来源与时间记录"),
    OFF("off", "关闭通知", "仅在 App 历史页查看，不发送系统通知");

    companion object {
        fun fromCode(code: String?): NotifyStyle =
            entries.firstOrNull { it.code == code } ?: BANNER_SILENT
    }
}

enum class ThemeMode(val code: String, val label: String, val desc: String) {
    SYSTEM("system", "跟随系统", "系统切换深浅色时自动跟随"),
    LIGHT("light", "白天", "分组灰底 + 纯白卡片，强光下更清晰"),
    DARK("dark", "夜间", "纯黑底，夜间看车不刺眼且更省电");

    companion object {
        fun fromCode(code: String?): ThemeMode =
            entries.firstOrNull { it.code == code } ?: SYSTEM
    }
}

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lynk_uwb_prefs", Context.MODE_PRIVATE)

    var themeMode: ThemeMode
        get() = ThemeMode.fromCode(prefs.getString("theme_mode", ThemeMode.SYSTEM.code))
        set(value) {
            prefs.edit().putString("theme_mode", value.code).apply()
        }

    var notifyStyle: NotifyStyle
        get() = NotifyStyle.fromCode(prefs.getString("notify_style", NotifyStyle.BANNER_SILENT.code))
        set(value) {
            prefs.edit().putString("notify_style", value.code).apply()
        }

    var healthAlertEnabled: Boolean
        get() = prefs.getBoolean("health_alert_enabled", true)
        set(value) {
            prefs.edit().putBoolean("health_alert_enabled", value).apply()
        }

    var notifyOnManual: Boolean
        get() = prefs.getBoolean("notify_on_manual", true)
        set(value) {
            prefs.edit().putBoolean("notify_on_manual", value).apply()
        }

    var guideDismissed: Boolean
        get() = prefs.getBoolean("guide_dismissed", false)
        set(value) {
            prefs.edit().putBoolean("guide_dismissed", value).apply()
        }
}
