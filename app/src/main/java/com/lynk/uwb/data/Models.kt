package com.lynk.uwb.data

enum class EventSource(val code: String, val label: String) {
    UWB("uwb", "伪UWB"),
    VOLKEY("volkey", "音量键"),
    MANUAL("manual", "App手动"),
    UNKNOWN("unknown", "未知");

    companion object {
        fun fromCode(code: String?): EventSource =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: UNKNOWN
    }
}

enum class KeyAction(val code: String, val label: String) {
    UNLOCK("unlock", "纯解锁"),
    LOCK("lock", "纯闭锁");

    companion object {
        fun fromCode(code: String?): KeyAction =
            if (code.equals("lock", ignoreCase = true)) LOCK else UNLOCK
    }
}

enum class GuardScene(val code: String, val label: String) {
    OUTSIDE_ACTIVE("OUTSIDE_ACTIVE", "外出护航"),
    HOME_SLEEP("HOME_SLEEP", "在家休眠"),
    PAUSED("PAUSED", "已暂停"),
    UNKNOWN("UNKNOWN", "未知状态")
}

/**
 * 统一运行态：状态页、小组件、快捷磁贴全部消费同一份判定，避免各自写一套旧逻辑（P1-25）。
 */
enum class RuntimeMode(val code: String, val label: String) {
    NO_ROOT("no_root", "无 Root"),
    MODULE_DISABLED("module_disabled", "模块已禁用"),
    TEMP_PAUSED("temp_paused", "临时暂停"),
    OBSERVE_ONLY("observe_only", "观察模式"),
    ALL_PAUSED("all_paused", "总守护暂停"),
    HOME_SLEEP("home_sleep", "在家休眠"),
    OUTSIDE_ACTIVE("outside_active", "外出护航"),
    IDLE("idle", "待同步")
}

data class KeyEventRecord(
    val id: String,
    val timestampMs: Long,
    val timeText: String,
    val source: EventSource,
    val action: KeyAction,
    val rssi: Int? = null,
    val posture: String? = null,
    val hansWoke: Boolean = false,
    val coldRetry: Boolean = false,
    val note: String? = null
)

data class PseudoUwbStatus(
    val daemonAlive: Boolean = false,
    val pid: String = "",
    val paused: Boolean = false,
    val autoUnlockEnabled: Boolean = true,
    val autoLockEnabled: Boolean = true,
    val logTagBtmAcl: String = "",
    val persistLogTagBtmAcl: String = "",
    val streamAlive: Boolean = false,
    val lastRssi: Int? = null,
    val lastRssiAgeSec: Long? = null,
    val lastRssiIntervalSec: Double? = null,
    val lastEventSummary: String = ""
)

data class VolKeyStatus(
    val daemonAlive: Boolean = false,
    val pid: String = "",
    val paused: Boolean = false,
    val volUpEventAlive: Boolean = false,
    val volDownEventAlive: Boolean = false,
    val holdMs: Int = 700,
    val requireCarNearby: Boolean = true,
    val gattConnectedCount: Int = 0,
    val carBleConnected: Boolean = false,
    val lastEventSummary: String = ""
)

data class BaseGuardStatus(
    val guardAlive: Boolean = false,
    val guardPid: String = "",
    val allPaused: Boolean = false,
    val scene: GuardScene = GuardScene.UNKNOWN,
    val wifiSsid: String = "",
    val bluetoothOn: Boolean = false,
    val dkServicePid: String = "",
    val dkOomScoreAdj: Int? = null,
    val cgroupFrozen: Int? = null,
    val hansHoldAlive: Boolean = false,
    val hansCheckText: String = "",
    val stageProtectActive: Boolean = false,
    val lynkUid: String = "",
    /** 手机是否已安装官方领克 App（com.lynkco.customer） */
    val lynkInstalled: Boolean = true,
    /** 90 守护心跳时间戳是否在有效期内（模块侧同时用于 fail-closed） */
    val guardHeartbeatFresh: Boolean = true,
    /** Root 管理器中存在 disable / remove 标记，App 不得强行拉起守护 */
    val moduleDisabled: Boolean = false
)

/**
 * 模块探针快照，字段与 module/lib/probe.sh 生成的 /data/adb/lynk_key/probe.json 严格对齐。
 * 默认值面向 AOSP 通用设备，未刷模块时也不会产生空指针/误导性状态。
 */
data class DeviceProbeInfo(
    val romFamily: String = "aosp",          // coloros / hyperos / originos / oneui / aosp
    val romDisplay: String = "",
    val deviceModel: String = "",
    val androidVersion: String = "",
    val rootType: String = "unknown",        // ksu / apatch / magisk / unknown
    val busyboxPath: String = "",
    val lynkUid: String = "",
    val cgroupFreezePath: String = "",
    val volUpDev: String = "",
    val volDownDev: String = "",
    val volKeySameDev: Boolean = false,
    val btmAclTag: String = "",
    val adapterMode: String = "aosp",        // coloros / aosp
    val probedAt: String = "",
    val moduleInstalled: Boolean = false,
    /** 当前已刷入 Root 模块的 version（来自 /data/adb/modules/lynk08_uwb/module.prop） */
    val moduleVersion: String = "",
    val moduleVersionCode: Int = 0,
    /** active / tag_set_no_samples / unsupported，见 probe.json btm_acl_status */
    val btmAclStatus: String = "unsupported",
    /** Athena 免杀白名单是否已挂载 */
    val alarmWlMounted: Boolean = false,
    /** ColorOS 降级到 AOSP 时的原因（adapter_mode=aosp_fallback） */
    val adapterFallbackReason: String = ""
) {
    /**
     * 只有 adapter_mode 明确为 coloros 才按 ColorOS 满血要求（Hans Hold）。
     * aosp_fallback 表示已降级到 AOSP，不再要求 hansHoldAlive（P1-25）。
     */
    val isColorOsAdapter: Boolean get() = adapterMode.equals("coloros", ignoreCase = true)

    val btmAclActive: Boolean get() = btmAclStatus.equals("active", ignoreCase = true)

    val adapterFallback: Boolean get() =
        adapterMode.equals("aosp_fallback", ignoreCase = true) || adapterFallbackReason.isNotBlank()

    fun matchesAppVersion(appVersionName: String): Boolean {
        val m = moduleVersion.trim().removePrefix("v").removePrefix("V")
        val a = appVersionName.trim().removePrefix("v").removePrefix("V")
        if (m.isEmpty() || a.isEmpty()) return false
        if (m.equals(a, ignoreCase = true)) return true
        // 同主次版本（如 2.2.x）视为模块协议兼容，仅客户端小版本修复不误报版本错配
        val mParts = m.split('.')
        val aParts = a.split('.')
        return mParts.size >= 2 && aParts.size >= 2 &&
            mParts[0] == aParts[0] && mParts[1] == aParts[1]
    }
}

data class LynkConfig(
    val homeSleepDelaySec: Int = 180,
    val autoBtOnOutside: Boolean = true,
    val autoBtOffAtHome: Boolean = true,
    val volKeyHoldMs: Int = 700,
    val requireCarNearby: Boolean = true,
    val volKeyEnabled: Boolean = false,
    val homeWifiFenceEnabled: Boolean = true,
    val autoUnlockEnable: Boolean = true,
    val autoLockEnable: Boolean = true,
    val unlockRssiInstant: Int = -76,
    val unlockRssiHand: Int = -80,
    val unlockRssiPocket: Int = -82,
    val unlockConsecutive: Int = 2,
    val unlockConsecutiveScreenOff: Int = 1,
    val unlockEarlySlopeEnable: Boolean = true,
    val unlockEarlyRssi: Int = -86,
    val unlockEarlyDelta: Int = 6,
    val unlockColdConnRetrySec: Int = 2,
    val lockRssiThreshold: Int = -85,
    val lockConsecutive: Int = 2,
    val lockConsecutiveScreenOff: Int = 1,
    val unlockLockGuardSec: Int = 6,
    val autoUnlockCooldown: Int = 20,
    val autoLockCooldown: Int = 15,
    // ---- v2.1.0 新增运行契约 ----
    /** STRICT_CAR_BINDING：严格车辆 RSSI 绑定，无法确认唯一车辆时 fail-closed */
    val strictCarBinding: Boolean = true,
    /** OBSERVE_ONLY_MODE：新装默认观察模式，只记录不控车 */
    val observeOnlyMode: Boolean = false,
    /** TEMP_PAUSE_UNTIL：临时暂停截止 Unix 秒，0 表示未暂停 */
    val tempPauseUntil: Long = 0L,
    /** LOCK_REBOUND_GUARD_SEC：闭锁防回弹硬保护秒数 */
    val lockReboundGuardSec: Int = 8,
    /** CAR_BLE_MAC：可选车辆 BLE MAC 绑定 */
    val carBleMac: String = ""
)

data class RssiSample(
    val timestampMs: Long,
    val rssi: Int,
    val rawTime: String
)

enum class LogSource(val fileName: String, val label: String) {
    AUTOKEY("autokey.log", "伪UWB"),
    VOLKEY("volkey.log", "音量键"),
    GUARD("guard.log", "围栏护航"),
    HANS("hans_hold.log", "免冻防杀")
}

data class SystemSnapshot(
    val hasRoot: Boolean = false,
    val fetchedAtMs: Long = 0L,
    val uwb: PseudoUwbStatus = PseudoUwbStatus(),
    val volKey: VolKeyStatus = VolKeyStatus(),
    val base: BaseGuardStatus = BaseGuardStatus(),
    val config: LynkConfig = LynkConfig(),
    val probe: DeviceProbeInfo = DeviceProbeInfo(),
    val homeSsids: List<String> = emptyList(),
    val events: List<KeyEventRecord> = emptyList(),
    val errorMessage: String? = null
) {
    private val nowSec: Long get() = System.currentTimeMillis() / 1000L

    /** 临时暂停剩余秒数，<= 0 表示已过期或未启用。 */
    val tempPauseRemainSec: Long
        get() {
            val until = config.tempPauseUntil
            if (until <= 0L) return 0L
            val left = until - nowSec
            return if (left > 0L) left else 0L
        }

    val isTempPaused: Boolean get() = tempPauseRemainSec > 0L

    /** 临时暂停展示文案：如「2小时5分」。 */
    val tempPauseText: String
        get() {
            val left = tempPauseRemainSec
            if (left <= 0L) return ""
            val h = left / 3600
            val m = (left % 3600) / 60
            val sec = left % 60
            return when {
                h > 0 -> "${h}小时${m}分"
                m > 0 -> "${m}分${sec}秒"
                else -> "${sec}秒"
            }
        }

    /** 所有入口（状态页 / 小组件 / 磁贴）统一的运行态。 */
    val runtimeMode: RuntimeMode
        get() = when {
            !hasRoot -> RuntimeMode.NO_ROOT
            base.moduleDisabled -> RuntimeMode.MODULE_DISABLED
            isTempPaused -> RuntimeMode.TEMP_PAUSED
            config.observeOnlyMode -> RuntimeMode.OBSERVE_ONLY
            base.allPaused -> RuntimeMode.ALL_PAUSED
            base.scene == GuardScene.HOME_SLEEP -> RuntimeMode.HOME_SLEEP
            base.scene == GuardScene.OUTSIDE_ACTIVE -> RuntimeMode.OUTSIDE_ACTIVE
            else -> RuntimeMode.IDLE
        }

    /** 自动控车是否真正生效（含观察模式 / 临时暂停 / 总暂停 / 场景休眠）。 */
    val autoControlEffective: Boolean
        get() = hasRoot && !base.moduleDisabled && !base.allPaused && !isTempPaused &&
            !config.observeOnlyMode && base.scene != GuardScene.HOME_SLEEP

    /**
     * 唯一健康判定：小组件 / 快捷磁贴 / 状态页共用。
     * 模块被禁用、心跳过期、90 假存活、92 掉线、ColorOS 未 Hans Hold 均不算健康。
     */
    val isHealthy: Boolean
        get() {
            if (!hasRoot) return false
            if (errorMessage != null) return false
            if (base.moduleDisabled) return false

            val guardOk = base.guardAlive && base.guardHeartbeatFresh
            if (base.allPaused) return guardOk
            if (base.scene == GuardScene.HOME_SLEEP) return guardOk

            // 核心必检：90 守护 + 心跳鲜活 + 92 守护 + 钥匙服务 + 未被 cgroup 冻结
            val coreOk = guardOk &&
                uwb.daemonAlive &&
                base.dkServicePid.isNotBlank() &&
                base.cgroupFrozen != 1
            if (!coreOk) return false

            // 条件必检：音量键开启时才要求 91；ColorOS 满血适配（非降级）才要求 Hans Hold
            if (config.volKeyEnabled && !volKey.daemonAlive) return false
            if (probe.isColorOsAdapter && !base.hansHoldAlive) return false
            return true
        }
}
