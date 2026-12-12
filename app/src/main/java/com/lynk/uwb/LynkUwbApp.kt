package com.lynk.uwb

import android.app.Application
import com.lynk.uwb.data.CrashLog
import com.lynk.uwb.system.NotificationHelper

class LynkUwbApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        NotificationHelper.ensureChannels(this)
    }
}
