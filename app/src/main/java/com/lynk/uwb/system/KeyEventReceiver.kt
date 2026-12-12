package com.lynk.uwb.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lynk.uwb.data.EventSource
import com.lynk.uwb.data.KeyAction
import com.lynk.uwb.data.LynkRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class KeyEventReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_KEY_EVENT = "com.lynk.uwb.ACTION_KEY_EVENT"
        const val ACTION_HEALTH_ALERT = "com.lynk.uwb.ACTION_HEALTH_ALERT"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            ACTION_KEY_EVENT -> {
                val source = EventSource.fromCode(intent.getStringExtra("source"))
                val keyAction = KeyAction.fromCode(intent.getStringExtra("action"))
                val rssi = if (intent.hasExtra("rssi")) intent.getIntExtra("rssi", Int.MIN_VALUE)
                    .takeIf { it != Int.MIN_VALUE } else null
                val posture = intent.getStringExtra("posture")
                val retry = intent.getIntExtra("retry", 0) == 1
                val tsSec = intent.getLongExtra("ts", System.currentTimeMillis() / 1000L)

                NotificationHelper.showKeyEventNotification(
                    context = context,
                    source = source,
                    action = keyAction,
                    rssi = rssi,
                    posture = posture,
                    retry = retry,
                    tsSec = tsSec
                )

                // P1-26：所有可能触发 Root 执行的工作都移出主线程，并在 finally 归还广播预算
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        LynkWidgetUpdater.refreshAll(
                            context.applicationContext,
                            LynkRepository.peekSnapshot(20_000L)
                        )
                    } finally {
                        pending.finish()
                    }
                }
            }

            ACTION_HEALTH_ALERT -> {
                val title = intent.getStringExtra("title") ?: "领克uwb 护航告警"
                val message = intent.getStringExtra("message") ?: "检测到蓝牙钥匙后台服务异常，已尝试自动恢复"
                NotificationHelper.showHealthAlert(context, title, message)
            }

            Intent.ACTION_BOOT_COMPLETED -> {
                NotificationHelper.ensureChannels(context)
            }
        }
    }
}
