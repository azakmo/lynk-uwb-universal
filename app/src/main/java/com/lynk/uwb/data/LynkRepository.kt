package com.lynk.uwb.data

import android.util.Base64
import com.lynk.uwb.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class PauseTarget(val filePath: String, val label: String) {
    ALL("/data/adb/lynk_key/paused", "全部守护"),
    UWB("/data/adb/lynk_key/autokey.paused", "伪UWB"),
    VOLKEY("/data/adb/lynk_key/volkey.paused", "音量键盲操")
}

/**
 * 实车两步 RSSI 标定计算器（纯函数，便于单测 / UI 预览）。
 *
 * 安全契约（P0-05）：
 * - 只更新 5 项 RSSI 阈值，绝不改写 [LynkConfig.autoUnlockEnable] / [LynkConfig.autoLockEnable]；
 * - 输入严格限制到合理范围（P2-02）；
 * - 输出严格单调且相邻迟滞 >= 3 dBm（P2-01），不会生成互相冲突的阈值。
 *
 * @param base 当前配置，只读取与距离无关的字段
 * @param nearRssi 贴门采样中位数（dBm，-85..-45）
 * @param farRssi 目标闭锁距离采样中位数（dBm，-105..-65）
 */
fun calculateCalibratedConfig(base: LynkConfig, nearRssi: Int, farRssi: Int): LynkConfig {
    // 1. 输入范围校验：超界一律夹紧，不再任由滑块 / 采样导出离谱值
    val near = nearRssi.coerceIn(-85, -45)
    val far = farRssi.coerceIn(-105, -65)

    // 2. 由贴门值推导三档解锁阈值，相邻固定 3 dBm 迟滞
    val instant = near
    val hand = (near - 3).coerceIn(-88, -48)
    val pocket = (hand - 3).coerceIn(-91, -51)

    // 3. 闭锁阈值必须严格低于 pocket 至少 3 dBm，且仍落在合法区间
    val lock = far.coerceAtMost(pocket - 3).coerceIn(-105, -65)

    // 4. 逼近预判值保持在闭锁线与 pocket 之间（留 1 dBm 内边距）
    val earlyFloor = (lock + 1).coerceAtMost(pocket - 1)
    val earlyCeil = (pocket - 1).coerceAtLeast(earlyFloor)
    val early = (pocket - 4).coerceIn(earlyFloor, earlyCeil)

    return base.copy(
        unlockRssiInstant = instant,
        unlockRssiHand = hand,
        unlockRssiPocket = pocket,
        lockRssiThreshold = lock,
        unlockEarlyRssi = early
    )
}

data class ThresholdNormalization(
    val config: LynkConfig,
    val adjusted: Boolean
)

/**
 * 设置页滑块的统一约束（P2-01 / P2-04）：
 * instant >= hand >= pocket > lock，且每档至少 3 dBm 迟滞；
 * 自动把违反顺序的值向更负方向夹紧，并回报是否发生过调整。
 */
fun normalizeThresholds(base: LynkConfig): ThresholdNormalization {
    val instant = base.unlockRssiInstant.coerceIn(-85, -45)
    val hand = base.unlockRssiHand.coerceIn(-88, -48).coerceAtMost(instant - 3)
    val pocket = base.unlockRssiPocket.coerceIn(-91, -51).coerceAtMost(hand - 3)
    val lock = base.lockRssiThreshold.coerceIn(-105, -65).coerceAtMost(pocket - 3)

    val earlyFloor = (lock + 1).coerceAtMost(pocket - 1)
    val earlyCeil = (pocket - 1).coerceAtLeast(earlyFloor)
    val early = base.unlockEarlyRssi.coerceIn(-104, -48).coerceIn(earlyFloor, earlyCeil)

    val fixed = base.copy(
        unlockRssiInstant = instant,
        unlockRssiHand = hand,
        unlockRssiPocket = pocket,
        lockRssiThreshold = lock,
        unlockEarlyRssi = early
    )
    return ThresholdNormalization(fixed, fixed != base)
}

object LynkRepository {
    private const val BASE_DIR = "/data/adb/lynk_key"
    private const val DOWNLOAD_DIR = "/sdcard/Download"
    private const val PKG = "com.lynkco.customer"
    private const val DK_SVC = "com.lynkco.customer/com.geely.snc.digitalkey.base.service.DigitalKeyBgService"
    private const val DK_ACTION_START = "com.zeekr.snc.service.action.DK_START"
    private const val DK_CTRL_ACTION = "com.snc.dk.rv.notification.ctrl"
    private const val DK_CTRL_EXTRA = "com.extra.cmd"

    private const val MODULE_DIR = "/data/adb/modules/lynk08_uwb"
    private const val END_MARKER = "===SNAPSHOT_OK==="

    private val fullDateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

    /** 写操作串行化：避免白名单/配置并发下的「旧写入覆盖新写入」（P1-24）。 */
    private val writeMutex = Mutex()

    /**
     * 最近一次完整有效快照（P1-23）。
     * 超时 / 被截断的输出绝不覆盖它，UI 也不会把默认值当成真实配置。
     */
    @Volatile
    private var lastGoodSnapshot: SystemSnapshot? = null

    /** 轻量读取最近一次有效快照，供广播接收器避免再次执行重脚本（P1-26）。 */
    fun peekSnapshot(maxAgeMs: Long = 60_000L): SystemSnapshot? {
        val snap = lastGoodSnapshot ?: return null
        val age = System.currentTimeMillis() - snap.fetchedAtMs
        return if (age in 0..maxAgeMs) snap else null
    }

    /**
     * 通用 Shell 底座：
     * - BusyBox 按 ksu -> ap -> magisk -> PATH 探测，缺失时用系统命令
     * - ps 统一 /system/bin/ps -Aw -o ARGS，回退 ps -ef 并归一化输出
     * - cgroup.freeze 多布局探测（probe 路径优先）
     * - 守护脚本优先模块 core/，回退 service.d/（兼容老部署）
     *
     * 注意：本字符串内的 Shell 变量统一用 @@ 标记，由 shell() 替换为 $，
     * 避免与 Kotlin 字符串模板冲突。
     */
    private const val SHELL_LIB = """
pick_bb() {
  for b in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    if [ -x "@@b" ]; then printf '%s' "@@b"; return 0; fi
  done
  b=@@(command -v busybox 2>/dev/null)
  if [ -n "@@b" ] && [ -x "@@b" ]; then printf '%s' "@@b"; return 0; fi
  printf '%s' ""
  return 1
}
BB=@@(pick_bb 2>/dev/null)

ps_cmd() {
  if [ -x /system/bin/ps ] && /system/bin/ps -Aw -o ARGS >/dev/null 2>&1; then
    printf '%s' "/system/bin/ps -Aw -o ARGS"
  elif [ -x /system/bin/ps ] && /system/bin/ps -ef >/dev/null 2>&1; then
    printf '%s' "/system/bin/ps -ef"
  elif ps -ef >/dev/null 2>&1; then
    printf '%s' "ps -ef"
  else
    printf '%s' "ps -Aw -o ARGS"
  fi
}
PS_CMD=@@(ps_cmd)
ps_list() {
  case "@@PS_CMD" in
    *-ef)
      @@PS_CMD 2>/dev/null | awk 'NR > 1 {
        pid = @@2; args = "";
        for (i = 8; i <= NF; i++) args = args (i == 8 ? "" : " ") @@i;
        if (pid ~ /^[0-9]+@@/) print pid, args;
      }'
      ;;
    *)
      @@PS_CMD 2>/dev/null
      ;;
  esac
}
find_pid() {
  for _d in /proc/[0-9]*; do
    [ -d "@@_d" ] || continue
    _p="@@{_d##*/}"
    _cl=@@(tr '\0' ' ' < "@@_d/cmdline" 2>/dev/null)
    case "@@_cl" in
      *"@@1"*) printf '%s' "@@_p"; return 0 ;;
    esac
  done
  printf '%s' ""
}
find_freeze() {
  _uid="@@1"; _probe="@@2"
  if [ -n "@@_probe" ] && [ -e "@@_probe" ]; then printf '%s' "@@_probe"; return 0; fi
  if [ -n "@@_uid" ]; then
    for _f in "/sys/fs/cgroup/apps/uid_@@{_uid}/cgroup.freeze" "/sys/fs/cgroup/uid_@@{_uid}/cgroup.freeze" "/sys/fs/cgroup/freezer/uid_@@{_uid}/cgroup.freeze"; do
      if [ -e "@@_f" ]; then printf '%s' "@@_f"; return 0; fi
    done
  fi
  return 1
}
module_script() {
  for _p in "/data/adb/modules/lynk08_uwb/core/@@1" "/data/adb/service.d/@@1"; do
    if [ -f "@@_p" ]; then printf '%s' "@@_p"; return 0; fi
  done
  printf '%s' ""
}
load_probe_env() {
  PROBE_FREEZE=""; PROBE_UID=""; PROBE_VOLUP=""; PROBE_VOLDN=""; PROBE_SAME="0"; PROBE_ADAPTER="aosp"
  if [ -r "@@1/probe.env" ]; then
    . "@@1/probe.env" >/dev/null 2>&1
    PROBE_FREEZE="@@{CGROUP_FREEZE_PATH:-}"
    PROBE_UID="@@{LYNK_UID:-}"
    PROBE_VOLUP="@@{VOLUP_DEV:-}"
    PROBE_VOLDN="@@{VOLDN_DEV:-}"
    PROBE_SAME="@@{VOLKEY_SAME_DEV:-0}"
    PROBE_ADAPTER="@@{ADAPTER_MODE:-aosp}"
  fi
}
"""

    private fun shell(body: String): String = (SHELL_LIB + "\n" + body).replace("@@", "$")

    /**
     * 桌面小组件专用极速快照（跳过 dumpsys wifi/package/bluetooth_manager 与 logcat，GT8 实测 ~68ms）。
     */
    data class WidgetQuickState(
        val rootOk: Boolean,
        val moduleDisabled: Boolean,
        val allPaused: Boolean,
        val uwbPaused: Boolean,
        val guardAlive: Boolean,
        val uwbAlive: Boolean,
        val sceneState: String,
        val observeOnly: Boolean,
        val tempPauseUntil: Long,
        val lastEvent: KeyEventRecord?,
    ) {
        val nowSec: Long get() = System.currentTimeMillis() / 1000L
        val tempPaused: Boolean get() = tempPauseUntil > nowSec
        val tempPauseText: String get() {
            val rem = (tempPauseUntil - nowSec).coerceAtLeast(0L)
            return when {
                rem <= 0L -> ""
                rem < 60L -> "${rem}秒"
                rem < 3600L -> "${(rem + 59) / 60}分钟"
                else -> "${rem / 3600}小时${((rem % 3600) + 59) / 60}分"
            }
        }
        val runtimeMode: RuntimeMode get() = when {
            !rootOk -> RuntimeMode.NO_ROOT
            moduleDisabled -> RuntimeMode.MODULE_DISABLED
            allPaused -> RuntimeMode.ALL_PAUSED
            tempPaused -> RuntimeMode.TEMP_PAUSED
            observeOnly -> RuntimeMode.OBSERVE_ONLY
            sceneState == "HOME_SLEEP" -> RuntimeMode.HOME_SLEEP
            sceneState == "OUTSIDE_ACTIVE" -> RuntimeMode.OUTSIDE_ACTIVE
            else -> RuntimeMode.IDLE
        }
        val isHealthy: Boolean get() = rootOk && !moduleDisabled && guardAlive && (allPaused || uwbPaused || uwbAlive)
    }

    suspend fun fetchWidgetQuickState(): WidgetQuickState = withContext(Dispatchers.IO) {
        val script = """
            BASE="$BASE_DIR"
            MODDIR="$MODULE_DIR"
            echo "ROOT_UID=@@(id -u 2>/dev/null)"
            MOD_FLAG=0
            [ -f "@@MODDIR/disable" ] && MOD_FLAG=1
            [ -f "@@MODDIR/remove" ] && MOD_FLAG=1
            echo "MODULE_DISABLED=@@MOD_FLAG"
            [ -f "@@BASE/paused" ] && echo "ALL_PAUSED=1" || echo "ALL_PAUSED=0"
            [ -f "@@BASE/autokey.paused" ] && echo "UWB_PAUSED=1" || echo "UWB_PAUSED=0"
            echo "STATE=@@(cat "@@BASE/state" 2>/dev/null | tr -d '\r\n')"

            check_p() {
              f="@@1"; pat="@@2"
              if [ -r "@@f" ]; then
                p=@@(cat "@@f" 2>/dev/null | tr -d '\r\n')
                if [ -n "@@p" ] && [ -d "/proc/@@p" ] && tr '\0' ' ' < "/proc/@@p/cmdline" 2>/dev/null | grep -q "@@pat"; then
                  echo "1"; return
                fi
              fi
              /system/bin/ps -ef 2>/dev/null | grep -F "@@pat" | grep -v grep | head -n1 | grep -q . && echo "1" || echo "0"
            }
            echo "GUARD_ALIVE=@@(check_p "@@BASE/guard.pid" "90_lynk_key_guard.sh")"
            echo "UWB_ALIVE=@@(check_p "@@BASE/autokey.pid" "92_lynk_autokey_guard.sh")"

            OBS=0; TPU=0
            if [ -r "@@BASE/config.conf" ]; then
              _o=@@(sed -n 's/^OBSERVE_ONLY_MODE=//p' "@@BASE/config.conf" 2>/dev/null | tail -n1 | tr -d '\r\n ')
              _t=@@(sed -n 's/^TEMP_PAUSE_UNTIL=//p' "@@BASE/config.conf" 2>/dev/null | tail -n1 | tr -d '\r\n ')
              [ -n "@@_o" ] && OBS="@@_o"
              [ -n "@@_t" ] && TPU="@@_t"
            fi
            echo "OBSERVE_ONLY=@@OBS"
            echo "TEMP_PAUSE_UNTIL=@@TPU"
            echo "LAST_EVT=@@(tail -n 1 "@@BASE/events.jsonl" 2>/dev/null | tr -d '\r\n')"
        """.trimIndent().replace("@@", "$")

        val res = RootShell.run(script, timeoutSec = 4L)
        if (!res.isSuccess && res.stdout.isBlank()) {
            return@withContext WidgetQuickState(
                rootOk = false,
                moduleDisabled = false,
                allPaused = false,
                uwbPaused = false,
                guardAlive = false,
                uwbAlive = false,
                sceneState = "",
                observeOnly = false,
                tempPauseUntil = 0L,
                lastEvent = null,
            )
        }
        val kv = mutableMapOf<String, String>()
        res.stdout.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) kv[line.substring(0, idx)] = line.substring(idx + 1)
        }
        val lastEvtRaw = kv["LAST_EVT"].orEmpty()
        val lastEvt = if (lastEvtRaw.isNotBlank()) {
            buildMergedEvents(listOf(lastEvtRaw), emptyList(), emptyList()).firstOrNull()
        } else null
        WidgetQuickState(
            rootOk = kv["ROOT_UID"] == "0",
            moduleDisabled = kv["MODULE_DISABLED"] == "1",
            allPaused = kv["ALL_PAUSED"] == "1",
            uwbPaused = kv["UWB_PAUSED"] == "1",
            guardAlive = kv["GUARD_ALIVE"] == "1",
            uwbAlive = kv["UWB_ALIVE"] == "1",
            sceneState = kv["STATE"].orEmpty(),
            observeOnly = kv["OBSERVE_ONLY"] == "1",
            tempPauseUntil = kv["TEMP_PAUSE_UNTIL"]?.toLongOrNull() ?: 0L,
            lastEvent = lastEvt,
        )
    }

    suspend fun fetchSnapshot(): SystemSnapshot = withContext(Dispatchers.IO) {
        val script = shell("""
            BASE="$BASE_DIR"
            PKG="$PKG"
            MODDIR="$MODULE_DIR"
            load_probe_env "@@BASE"

            echo "ROOT_UID=@@(id -u)"

            MOD_FLAG=0
            [ -f "@@MODDIR/disable" ] && MOD_FLAG=1
            [ -f "@@MODDIR/remove" ] && MOD_FLAG=1
            echo "MODULE_DISABLED=@@MOD_FLAG"

            HB_FRESH=0
            if [ -r "@@BASE/.guard_heartbeat" ]; then
              read -r _hb _hp _hs < "@@BASE/.guard_heartbeat" 2>/dev/null
              NOW_HB=@@(date +%s 2>/dev/null)
              case "@@_hb" in
                ''|*[!0-9]*) HB_FRESH=0 ;;
                *)
                  case "@@NOW_HB" in ''|*[!0-9]*) NOW_HB=0 ;; esac
                  _hb_age=@@((NOW_HB - _hb))
                  if [ "@@NOW_HB" -gt 0 ] && [ "@@_hb_age" -le 120 ] && [ "@@_hb_age" -ge -30 ]; then
                    HB_FRESH=1
                  fi
                  ;;
              esac
            fi
            echo "GUARD_HEARTBEAT_FRESH=@@HB_FRESH"

            check_pid() {
              f="@@1"
              pat="@@2"
              if [ -f "@@f" ]; then
                p=@@(cat "@@f" 2>/dev/null)
                if [ -n "@@p" ] && [ -d "/proc/@@p" ]; then
                  cl=@@(tr '\0' ' ' < "/proc/@@p/cmdline" 2>/dev/null)
                  case "@@cl" in
                    *"@@pat"*) echo "1|@@p"; return ;;
                  esac
                fi
              fi
              fp=@@(find_pid "@@pat")
              if [ -n "@@fp" ]; then echo "1|@@fp"; else echo "0|"; fi
            }

            echo "GUARD_PROC=@@(check_pid "@@BASE/guard.pid" "90_lynk_key_guard.sh")"
            echo "VOLKEY_PROC=@@(check_pid "@@BASE/volkey.pid" "91_lynk_volkey_guard.sh")"
            echo "AUTOKEY_PROC=@@(check_pid "@@BASE/autokey.pid" "92_lynk_autokey_guard.sh")"
            if [ "@@PROBE_ADAPTER" = "coloros" ]; then
              echo "HANS_HOLD_PROC=@@(check_pid "@@BASE/hans_hold.pid" "LynkHansWake")"
            else
              echo "HANS_HOLD_PROC=0|"
            fi

            [ -f "@@BASE/paused" ] && echo "PAUSE_ALL=1" || echo "PAUSE_ALL=0"
            [ -f "@@BASE/autokey.paused" ] && echo "PAUSE_AK=1" || echo "PAUSE_AK=0"
            [ -f "@@BASE/volkey.paused" ] && echo "PAUSE_VK=1" || echo "PAUSE_VK=0"
            echo "STATE=@@(cat "@@BASE/state" 2>/dev/null)"
            echo "BT_ON=@@(settings get global bluetooth_on 2>/dev/null)"
            echo "LOGTAG_CUR=@@(getprop log.tag.btm_acl 2>/dev/null)"
            echo "LOGTAG_PERSIST=@@(getprop persist.log.tag.btm_acl 2>/dev/null)"

            SSID=@@(cmd wifi status 2>/dev/null | grep -m1 'WifiInfo:' | sed -n 's/.*SSID: "\([^"]*\)".*/\1/p')
            if [ -z "@@SSID" ] || [ "@@SSID" = "<unknown ssid>" ]; then
              SSID=""
              WLINE=@@(dumpsys wifi 2>/dev/null | grep -m1 'mWifiInfo SSID:')
              case "@@WLINE" in
                *"Supplicant state: COMPLETED"*)
                  WSSID=@@(printf '%s\n' "@@WLINE" | sed -n 's/.*mWifiInfo SSID: "\([^"]*\)".*/\1/p')
                  if [ -n "@@WSSID" ] && [ "@@WSSID" != "<unknown ssid>" ]; then
                    SSID="@@WSSID"
                  fi
                  ;;
              esac
            fi
            echo "WIFI_SSID=@@SSID"

            if pm path "@@PKG" >/dev/null 2>&1; then
              echo "LYNK_INSTALLED=1"
            else
              echo "LYNK_INSTALLED=0"
            fi
            UID_VAL=@@(dumpsys package "@@PKG" 2>/dev/null | grep -oE 'appId=[0-9]+' | head -n1 | cut -d= -f2)
            [ -z "@@UID_VAL" ] && UID_VAL="@@PROBE_UID"
            echo "LYNK_UID=@@UID_VAL"
            FREEZE_PATH=@@(find_freeze "@@UID_VAL" "@@PROBE_FREEZE" 2>/dev/null)
            echo "FREEZE_PATH=@@FREEZE_PATH"
            if [ -n "@@FREEZE_PATH" ] && [ -r "@@FREEZE_PATH" ]; then
              echo "CGROUP_FREEZE=@@(cat "@@FREEZE_PATH" 2>/dev/null)"
            else
              echo "CGROUP_FREEZE="
            fi

            DK_PID=@@(pidof "@@PKG:dkservice" 2>/dev/null | awk '{print @@1}')
            echo "DK_PID=@@DK_PID"
            if [ -n "@@DK_PID" ] && [ -r "/proc/@@DK_PID/oom_score_adj" ]; then
              echo "DK_OOM=@@(cat "/proc/@@DK_PID/oom_score_adj" 2>/dev/null)"
            else
              echo "DK_OOM="
            fi

            # Hans dex 安全托管于 /data/system/lynk08_uwb（root:system 0750/0440），允许 UID 1000 读取并防篡改
            HANS_SRC="@@MODDIR/assets/hans_wake.dex"
            HANS_DEX="/data/system/lynk08_uwb/hans_wake.dex"
            if [ "@@PROBE_ADAPTER" = "coloros" ] && [ -r "@@HANS_SRC" ]; then
              if [ ! -r "@@HANS_DEX" ] || ! cmp -s "@@HANS_SRC" "@@HANS_DEX" 2>/dev/null; then
                mkdir -p /data/system/lynk08_uwb 2>/dev/null
                chown 0:1000 /data/system/lynk08_uwb 2>/dev/null
                chmod 0750 /data/system/lynk08_uwb 2>/dev/null
                cp -f "@@HANS_SRC" "@@HANS_DEX.tmp.@@@@" 2>/dev/null && mv -f "@@HANS_DEX.tmp.@@@@" "@@HANS_DEX" 2>/dev/null
                chown 0:1000 "@@HANS_DEX" 2>/dev/null
                chmod 0440 "@@HANS_DEX" 2>/dev/null
                chcon u:object_r:system_file:s0 "@@HANS_DEX" 2>/dev/null || true
              fi
            fi
            HC=""
            if [ "@@PROBE_ADAPTER" = "coloros" ] && [ -r "@@HANS_DEX" ] && [ -n "@@UID_VAL" ]; then
              HC=@@(su 1000 -c "CLASSPATH=@@HANS_DEX app_process /system/bin LynkHansWake check @@PKG @@UID_VAL" 2>/dev/null | tr '\n' ' ')
            fi
            echo "HANS_CHECK=@@HC"

            STREAM_OK=0
            if [ -f "@@BASE/.stream.pid" ]; then
              read -r SP SST SPG < "@@BASE/.stream.pid" 2>/dev/null
              if [ -n "@@SP" ] && [ -d "/proc/@@SP" ]; then
                CUR_ST=@@(awk '{print @@22}' "/proc/@@SP/stat" 2>/dev/null)
                if [ -z "@@SST" ] || [ "@@SST" = "0" ] || [ "@@CUR_ST" = "@@SST" ]; then
                  SCMD=@@(cat "/proc/@@SP/cmdline" 2>/dev/null | tr '\0' ' ')
                  case "@@SCMD" in
                    *"btm_read_rssi_complete"*|*".rssi.fifo"*) STREAM_OK=1 ;;
                  esac
                fi
              fi
            fi
            if [ "@@STREAM_OK" = "0" ] && ps_list | grep -v grep | grep -q '\.rssi\.fifo'; then
              STREAM_OK=1
            fi
            echo "STREAM_ALIVE=@@STREAM_OK"

            ev_pid_alive() {
              p=@@(cat "@@1" 2>/dev/null)
              [ -n "@@p" ] && [ -d "/proc/@@p" ] || return 1
              cl=@@(tr '\0' ' ' < "/proc/@@p/cmdline" 2>/dev/null)
              case "@@cl" in *getevent*) return 0 ;; esac
              return 1
            }
            EV_UP=0
            EV_DN=0
            ev_pid_alive "@@BASE/.volkey_ev_up.pid" && EV_UP=1
            ev_pid_alive "@@BASE/.volkey_ev_dn.pid" && EV_DN=1
            if ev_pid_alive "@@BASE/.volkey_ev_both.pid"; then EV_UP=1; EV_DN=1; fi
            GE_LINES=@@(ps_list | grep -v grep | grep 'getevent -lt /dev/input/event')
            if [ -n "@@PROBE_VOLUP" ] && printf '%s\n' "@@GE_LINES" | grep -q "@@PROBE_VOLUP"; then
              EV_UP=1
              [ "@@PROBE_SAME" = "1" ] && EV_DN=1
            fi
            if [ "@@EV_DN" = "0" ] && [ -n "@@PROBE_VOLDN" ] && printf '%s\n' "@@GE_LINES" | grep -q "@@PROBE_VOLDN"; then
              EV_DN=1
            fi
            GE_COUNT=@@(printf '%s\n' "@@GE_LINES" | grep -c . 2>/dev/null)
            case "@@GE_COUNT" in ''|*[!0-9]*) GE_COUNT=0 ;; esac
            if [ "@@EV_UP" = "0" ] && [ "@@EV_DN" = "0" ]; then
              [ "@@GE_COUNT" -ge 1 ] && EV_UP=1
              [ "@@GE_COUNT" -ge 2 ] && EV_DN=1
            fi
            echo "VOL_UP_ALIVE=@@EV_UP"
            echo "VOL_DN_ALIVE=@@EV_DN"
            echo "GETEVENT_COUNT=@@GE_COUNT"

            GATT_CNT=@@(dumpsys bluetooth_manager 2>/dev/null | awk '
              /^  com\.lynkco\.customer([[:space:]]|@@)/ { in_blk=1; next }
              in_blk && (/^[[:space:]]*@@/ || /^[^[:space:]]/ || /^  [a-zA-Z0-9_]+\.[a-zA-Z0-9_.]+([[:space:]]|@@)/ || /^  (Client|Server|Scanner|Advertise):/) { in_blk=0; next }
              in_blk && /^  Connections:[[:space:]]*[0-9]+/ { n=@@2+0; if (n>0) sum+=n; in_blk=0; next }
              END { print sum+0 }
            ')
            echo "GATT_CNT=@@GATT_CNT"

            echo "MODULE_INSTALLED=0"
            echo "MODULE_VERSION="
            echo "MODULE_VERSION_CODE=0"
            if [ -f "@@MODDIR/module.prop" ] && [ ! -f "@@MODDIR/remove" ]; then
              echo "MODULE_INSTALLED=1"
              _mv=@@(sed -n 's/^version=//p' "@@MODDIR/module.prop" 2>/dev/null | tr -d '\r' | head -n 1)
              _mvc=@@(sed -n 's/^versionCode=//p' "@@MODDIR/module.prop" 2>/dev/null | tr -d '\r' | head -n 1)
              echo "MODULE_VERSION=@@_mv"
              echo "MODULE_VERSION_CODE=@@{_mvc:-0}"
            fi

            echo "===RSSI_RECENT==="
            logcat -d -t 25 -v epoch -s btm_acl:D 2>/dev/null | grep 'btm_read_rssi_complete' | tail -n 5
            echo "===PROBE_BEGIN==="
            cat "@@BASE/probe.json" 2>/dev/null
            echo ""
            echo "===PROBE_END==="
            echo "===CONFIG_BEGIN==="
            cat "@@BASE/config.conf" 2>/dev/null
            echo "===SSIDS_BEGIN==="
            cat "@@BASE/home_ssids.conf" 2>/dev/null
            echo "===EVENTS_BEGIN==="
            tail -n 120 "@@BASE/events.jsonl" 2>/dev/null
            echo "===AUTOKEY_TAIL==="
            tail -n 60 "@@BASE/autokey.log" 2>/dev/null
            echo "===VOLKEY_TAIL==="
            tail -n 60 "@@BASE/volkey.log" 2>/dev/null
            echo "===END==="
            echo "$END_MARKER"
        """.trimIndent())

        val res = RootShell.run(script, timeoutSec = 14L)

        // P1-23：退出码非 0 或缺少结束标记 => 数据不完整，绝不把残缺输出当正常
        val complete = res.exitCode == 0 && res.stdout.contains(END_MARKER)
        if (!complete) {
            val reason = when {
                res.exitCode == -1 -> "状态采集超时（脚本未返回），已保留上次有效状态"
                res.exitCode == -2 -> "状态采集进程异常：${res.stderr.ifBlank { "请确认已授予 Root 权限" }}"
                res.exitCode != 0 -> "状态采集失败（退出码 ${res.exitCode}）${res.stderr.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()}"
                else -> "状态输出不完整（可能被截断），已保留上次有效状态"
            }
            val prev = lastGoodSnapshot
            if (prev != null) {
                return@withContext prev.copy(
                    fetchedAtMs = System.currentTimeMillis(),
                    errorMessage = reason
                )
            }
            val rootLikely = Regex("(?m)^ROOT_UID=0\\s*$").containsMatchIn(res.stdout)
            return@withContext SystemSnapshot(
                hasRoot = rootLikely,
                fetchedAtMs = System.currentTimeMillis(),
                errorMessage = if (rootLikely) {
                    "$reason：请下拉刷新重试；在恢复完整状态前，设置页不会用默认值覆盖 config.conf"
                } else {
                    "未获取 Root 权限：${res.stderr.ifBlank { "请在 KernelSU / APatch / Magisk 中授予「领克uwb」Root 权限" }}"
                }
            )
        }

        val parsed = parseSnapshot(res.stdout)
        lastGoodSnapshot = parsed
        parsed
    }

    private fun parseSnapshot(raw: String): SystemSnapshot {
        val kv = mutableMapOf<String, String>()
        val rssiLines = mutableListOf<String>()
        val probeLines = mutableListOf<String>()
        val configLines = mutableListOf<String>()
        val ssidLines = mutableListOf<String>()
        val eventLines = mutableListOf<String>()
        val autokeyTail = mutableListOf<String>()
        val volkeyTail = mutableListOf<String>()

        var section = "KV"
        for (line in raw.lineSequence()) {
            when (line.trim()) {
                "===RSSI_RECENT===" -> { section = "RSSI"; continue }
                "===PROBE_BEGIN===" -> { section = "PROBE"; continue }
                "===PROBE_END===" -> { section = "KV"; continue }
                "===CONFIG_BEGIN===" -> { section = "CONFIG"; continue }
                "===SSIDS_BEGIN===" -> { section = "SSIDS"; continue }
                "===EVENTS_BEGIN===" -> { section = "EVENTS"; continue }
                "===AUTOKEY_TAIL===" -> { section = "AUTOKEY"; continue }
                "===VOLKEY_TAIL===" -> { section = "VOLKEY"; continue }
                "===END===" -> { section = "END"; continue }
            }
            when (section) {
                "KV" -> {
                    val idx = line.indexOf('=')
                    if (idx > 0) {
                        kv[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                    }
                }
                "RSSI" -> if (line.isNotBlank()) rssiLines.add(line)
                "PROBE" -> if (line.isNotBlank()) probeLines.add(line)
                "CONFIG" -> configLines.add(line)
                "SSIDS" -> {
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                        ssidLines.add(trimmed)
                    }
                }
                "EVENTS" -> if (line.isNotBlank()) eventLines.add(line)
                "AUTOKEY" -> if (line.isNotBlank()) autokeyTail.add(line)
                "VOLKEY" -> if (line.isNotBlank()) volkeyTail.add(line)
            }
        }

        val hasRoot = kv["ROOT_UID"] == "0"
        val (guardAlive, guardPid) = parseProc(kv["GUARD_PROC"])
        val (vkAlive, vkPid) = parseProc(kv["VOLKEY_PROC"])
        val (akAlive, akPid) = parseProc(kv["AUTOKEY_PROC"])
        val (hansAlive, _) = parseProc(kv["HANS_HOLD_PROC"])

        val pauseAll = kv["PAUSE_ALL"] == "1"
        val pauseAk = kv["PAUSE_AK"] == "1"
        val pauseVk = kv["PAUSE_VK"] == "1"

        val scene = when {
            pauseAll -> GuardScene.PAUSED
            kv["STATE"] == "OUTSIDE_ACTIVE" -> GuardScene.OUTSIDE_ACTIVE
            kv["STATE"] == "HOME_SLEEP" -> GuardScene.HOME_SLEEP
            else -> GuardScene.UNKNOWN
        }

        val config = parseConfig(configLines)
        val moduleInstalled = kv["MODULE_INSTALLED"] == "1"
        val moduleVersion = kv["MODULE_VERSION"].orEmpty()
        val moduleVersionCode = kv["MODULE_VERSION_CODE"]?.toIntOrNull() ?: 0
        val probe = parseProbeInfo(
            probeLines.joinToString("\n"),
            moduleInstalled,
            moduleVersion,
            moduleVersionCode
        )

        // 解析最近 RSSI 与采样间隔
        val rssiPoints = rssiLines.mapNotNull { parseEpochRssi(it) }
        val lastPoint = rssiPoints.lastOrNull()
        val nowSec = System.currentTimeMillis() / 1000.0
        val lastAgeSec = lastPoint?.let { ((nowSec - it.first).coerceAtLeast(0.0)).toLong() }
        val lastIntervalSec = if (rssiPoints.size >= 2) {
            val prev = rssiPoints[rssiPoints.size - 2].first
            val curr = rssiPoints.last().first
            val diff = curr - prev
            if (diff in 0.2..30.0) diff else null
        } else null

        val gattCnt = kv["GATT_CNT"]?.toIntOrNull() ?: 0
        val carBleConnected = (lastAgeSec != null && lastAgeSec <= 15L) || gattCnt > 0
        val geteventCnt = kv["GETEVENT_COUNT"]?.toIntOrNull() ?: 0

        val hansCheckText = kv["HANS_CHECK"].orEmpty()
        val stageProtect = hansCheckText.contains("STAGE_PROTECT=YES", ignoreCase = true)

        val events = buildMergedEvents(eventLines, autokeyTail, volkeyTail)
        val lastUwbEvt = events.firstOrNull { it.source == EventSource.UWB }
        val lastVkEvt = events.firstOrNull { it.source == EventSource.VOLKEY }

        val uwbStatus = PseudoUwbStatus(
            daemonAlive = akAlive,
            pid = akPid,
            paused = pauseAk || pauseAll,
            autoUnlockEnabled = config.autoUnlockEnable,
            autoLockEnabled = config.autoLockEnable,
            logTagBtmAcl = kv["LOGTAG_CUR"].orEmpty(),
            persistLogTagBtmAcl = kv["LOGTAG_PERSIST"].orEmpty(),
            streamAlive = kv["STREAM_ALIVE"] == "1",
            lastRssi = lastPoint?.second,
            lastRssiAgeSec = lastAgeSec,
            lastRssiIntervalSec = lastIntervalSec,
            lastEventSummary = lastUwbEvt?.let { "${it.timeText.takeLast(8)} ${it.action.label}" } ?: "暂无记录"
        )

        val volUpAlive = when (kv["VOL_UP_ALIVE"]) {
            "1" -> vkAlive
            "0" -> false
            else -> vkAlive && geteventCnt >= 1
        }
        val volDownAlive = when (kv["VOL_DN_ALIVE"]) {
            "1" -> vkAlive
            "0" -> false
            else -> vkAlive && geteventCnt >= 2
        }

        val volKeyStatus = VolKeyStatus(
            daemonAlive = vkAlive,
            pid = vkPid,
            paused = pauseVk || pauseAll,
            volUpEventAlive = volUpAlive,
            volDownEventAlive = volDownAlive,
            holdMs = config.volKeyHoldMs,
            requireCarNearby = config.requireCarNearby,
            gattConnectedCount = gattCnt,
            carBleConnected = carBleConnected,
            lastEventSummary = lastVkEvt?.let { "${it.timeText.takeLast(8)} ${it.action.label}" } ?: "暂无记录"
        )

        val baseStatus = BaseGuardStatus(
            guardAlive = guardAlive,
            guardPid = guardPid,
            allPaused = pauseAll,
            scene = scene,
            wifiSsid = kv["WIFI_SSID"].orEmpty(),
            bluetoothOn = kv["BT_ON"] == "1",
            dkServicePid = kv["DK_PID"].orEmpty(),
            dkOomScoreAdj = kv["DK_OOM"]?.toIntOrNull(),
            cgroupFrozen = kv["CGROUP_FREEZE"]?.toIntOrNull(),
            hansHoldAlive = hansAlive,
            hansCheckText = hansCheckText,
            stageProtectActive = stageProtect,
            lynkUid = kv["LYNK_UID"].orEmpty(),
            lynkInstalled = kv["LYNK_INSTALLED"] != "0",
            guardHeartbeatFresh = kv["GUARD_HEARTBEAT_FRESH"] == "1",
            moduleDisabled = kv["MODULE_DISABLED"] == "1"
        )

        return SystemSnapshot(
            hasRoot = hasRoot,
            fetchedAtMs = System.currentTimeMillis(),
            uwb = uwbStatus,
            volKey = volKeyStatus,
            base = baseStatus,
            config = config,
            probe = probe,
            homeSsids = ssidLines,
            events = events,
            errorMessage = null
        )
    }

    private fun parseProbeInfo(
        raw: String,
        moduleInstalled: Boolean,
        moduleVersion: String = "",
        moduleVersionCode: Int = 0
    ): DeviceProbeInfo {
        if (raw.isBlank()) {
            return DeviceProbeInfo(
                moduleInstalled = moduleInstalled,
                moduleVersion = moduleVersion,
                moduleVersionCode = moduleVersionCode
            )
        }
        return runCatching {
            val obj = JSONObject(raw)
            DeviceProbeInfo(
                romFamily = obj.optString("rom_family", "aosp").ifBlank { "aosp" },
                romDisplay = obj.optString("rom_display", ""),
                deviceModel = obj.optString("device_model", ""),
                androidVersion = obj.optString("android_version", ""),
                rootType = obj.optString("root_type", "unknown").ifBlank { "unknown" },
                busyboxPath = obj.optString("busybox_path", ""),
                lynkUid = obj.opt("lynk_uid")?.toString().orEmpty(),
                cgroupFreezePath = obj.optString("cgroup_freeze_path", ""),
                volUpDev = obj.optString("volup_dev", ""),
                volDownDev = obj.optString("voldn_dev", ""),
                volKeySameDev = obj.optInt("volkey_same_dev", 0) == 1 ||
                    obj.optBoolean("volkey_same_dev", false),
                btmAclTag = obj.optString("btm_acl_tag", ""),
                adapterMode = obj.optString("adapter_mode", "aosp").ifBlank { "aosp" },
                probedAt = obj.opt("probed_at")?.toString().orEmpty(),
                moduleInstalled = moduleInstalled,
                moduleVersion = moduleVersion,
                moduleVersionCode = moduleVersionCode,
                btmAclStatus = obj.optString("btm_acl_status", "unsupported").ifBlank { "unsupported" },
                alarmWlMounted = obj.optInt("alarm_wl_mounted", 0) == 1 ||
                    obj.optBoolean("alarm_wl_mounted", false),
                adapterFallbackReason = obj.optString("adapter_fallback_reason", "")
            )
        }.getOrElse {
            DeviceProbeInfo(
                moduleInstalled = moduleInstalled,
                moduleVersion = moduleVersion,
                moduleVersionCode = moduleVersionCode
            )
        }
    }

    private fun parseProc(raw: String?): Pair<Boolean, String> {
        if (raw.isNullOrBlank()) return false to ""
        val parts = raw.split('|')
        return (parts.getOrNull(0) == "1") to (parts.getOrNull(1) ?: "")
    }

    private fun parseEpochRssi(line: String): Pair<Double, Int>? {
        val epochMatch = Regex("^\\s*(\\d+\\.\\d+)").find(line)
        val rssiMatch = Regex("rssi:\\s*(-?\\d+)").find(line)
        val epoch = epochMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        val rssi = rssiMatch?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return epoch to rssi
    }

    private fun parseBool(raw: String?, default: Boolean): Boolean =
        when (raw?.trim()?.lowercase()) {
            null, "" -> default
            "1", "true", "on", "yes" -> true
            "0", "false", "off", "no" -> false
            else -> default
        }

    private fun parseConfig(lines: List<String>): LynkConfig {
        val map = mutableMapOf<String, String>()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val idx = trimmed.indexOf('=')
            if (idx > 0) {
                val key = trimmed.substring(0, idx).trim()
                val value = trimmed.substring(idx + 1).trim().trim('"')
                map[key] = value
            }
        }
        return LynkConfig(
            homeSleepDelaySec = map["HOME_SLEEP_DELAY_SEC"]?.toIntOrNull() ?: 180,
            autoBtOnOutside = parseBool(map["AUTO_BT_ON_OUTSIDE"], true),
            autoBtOffAtHome = parseBool(map["AUTO_BT_OFF_AT_HOME"], true),
            volKeyHoldMs = map["VOLKEY_HOLD_MS"]?.toIntOrNull() ?: 700,
            requireCarNearby = parseBool(map["REQUIRE_CAR_NEARBY"], true),
            volKeyEnabled = parseBool(map["VOLKEY_ENABLED"], false),
            homeWifiFenceEnabled = parseBool(map["HOME_WIFI_FENCE_ENABLED"], true),
            autoUnlockEnable = parseBool(map["AUTO_UNLOCK_ENABLE"], true),
            autoLockEnable = parseBool(map["AUTO_LOCK_ENABLE"], true),
            unlockRssiInstant = map["UNLOCK_RSSI_INSTANT"]?.toIntOrNull() ?: -76,
            unlockRssiHand = map["UNLOCK_RSSI_HAND"]?.toIntOrNull() ?: -80,
            unlockRssiPocket = map["UNLOCK_RSSI_POCKET"]?.toIntOrNull() ?: -82,
            unlockConsecutive = map["UNLOCK_CONSECUTIVE"]?.toIntOrNull() ?: 2,
            unlockConsecutiveScreenOff = map["UNLOCK_CONSECUTIVE_SCREEN_OFF"]?.toIntOrNull() ?: 1,
            unlockEarlySlopeEnable = parseBool(map["UNLOCK_EARLY_SLOPE_ENABLE"], true),
            unlockEarlyRssi = map["UNLOCK_EARLY_RSSI"]?.toIntOrNull() ?: -86,
            unlockEarlyDelta = map["UNLOCK_EARLY_DELTA"]?.toIntOrNull() ?: 6,
            unlockColdConnRetrySec = map["UNLOCK_COLD_CONN_RETRY_SEC"]?.toIntOrNull() ?: 2,
            lockRssiThreshold = map["LOCK_RSSI_THRESHOLD"]?.toIntOrNull() ?: -85,
            lockConsecutive = map["LOCK_CONSECUTIVE"]?.toIntOrNull() ?: 2,
            lockConsecutiveScreenOff = map["LOCK_CONSECUTIVE_SCREEN_OFF"]?.toIntOrNull() ?: 1,
            unlockLockGuardSec = map["UNLOCK_LOCK_GUARD_SEC"]?.toIntOrNull() ?: 6,
            autoUnlockCooldown = map["AUTO_UNLOCK_COOLDOWN"]?.toIntOrNull() ?: 20,
            autoLockCooldown = map["AUTO_LOCK_COOLDOWN"]?.toIntOrNull() ?: 15,
            // v2.1.0：老配置缺失时按默认值迁移，不把空串当 false
            strictCarBinding = parseBool(map["STRICT_CAR_BINDING"], true),
            observeOnlyMode = parseBool(map["OBSERVE_ONLY_MODE"], false),
            tempPauseUntil = map["TEMP_PAUSE_UNTIL"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            lockReboundGuardSec = map["LOCK_REBOUND_GUARD_SEC"]?.toIntOrNull()?.coerceIn(0, 60) ?: 8,
            carBleMac = map["CAR_BLE_MAC"].orEmpty()
        )
    }

    private fun buildMergedEvents(
        jsonLines: List<String>,
        autokeyTail: List<String>,
        volkeyTail: List<String>
    ): List<KeyEventRecord> {
        val result = mutableListOf<KeyEventRecord>()
        val dedupKeys = mutableSetOf<String>()

        // 1. 优先解析结构化 events.jsonl
        for (line in jsonLines) {
            runCatching {
                val obj = JSONObject(line)
                val ts = obj.optLong("ts", 0L) * 1000L
                val timeText = obj.optString("time").ifBlank {
                    if (ts > 0L) fullDateFmt.format(Date(ts)) else ""
                }
                val source = EventSource.fromCode(obj.optString("source"))
                val action = KeyAction.fromCode(obj.optString("action"))
                val rssi = if (obj.has("rssi") && !obj.isNull("rssi")) obj.optInt("rssi") else null
                val posture = obj.optString("posture").takeIf { it.isNotBlank() }
                val woke = obj.optInt("woke", 0) == 1
                val retry = obj.optInt("retry", 0) == 1
                val note = obj.optString("note").takeIf { it.isNotBlank() }
                val key = "${timeText}_${source.code}_${action.code}"
                if (dedupKeys.add(key)) {
                    result.add(
                        KeyEventRecord(
                            id = key,
                            timestampMs = if (ts > 0) ts else parseTimeToMs(timeText),
                            timeText = timeText,
                            source = source,
                            action = action,
                            rssi = rssi,
                            posture = posture,
                            hansWoke = woke,
                            coldRetry = retry,
                            note = note
                        )
                    )
                }
            }
        }

        // 2. 兼容解析旧版 autokey.log，确保升级前记录立即可见
        val autoRegex = Regex("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}) AUTO_(UNLOCK|LOCK) sent! \\((.*)\\)")
        for (line in autokeyTail) {
            val m = autoRegex.find(line) ?: continue
            val timeText = m.groupValues[1]
            val action = if (m.groupValues[2] == "UNLOCK") KeyAction.UNLOCK else KeyAction.LOCK
            val body = m.groupValues[3]
            val rssi = Regex("rssi=(-?\\d+)dBm").find(body)?.groupValues?.get(1)?.toIntOrNull()
            val posture = Regex("posture=([a-zA-Z0-9_-]+)").find(body)?.groupValues?.get(1)
            val woke = Regex("woke=(\\d)").find(body)?.groupValues?.get(1) == "1"
            val retry = Regex("retry=(\\d)").find(body)?.groupValues?.get(1) == "1"
            val key = "${timeText}_uwb_${action.code}"
            if (dedupKeys.add(key)) {
                result.add(
                    KeyEventRecord(
                        id = key,
                        timestampMs = parseTimeToMs(timeText),
                        timeText = timeText,
                        source = EventSource.UWB,
                        action = action,
                        rssi = rssi,
                        posture = posture,
                        hansWoke = woke,
                        coldRetry = retry
                    )
                )
            }
        }

        // 3. 兼容解析旧版 volkey.log
        val vkRegex = Regex("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}) TRIGGERED\\((unlock|lock)\\):.*hans_woke=(\\d)")
        for (line in volkeyTail) {
            val m = vkRegex.find(line) ?: continue
            val timeText = m.groupValues[1]
            val action = if (m.groupValues[2] == "unlock") KeyAction.UNLOCK else KeyAction.LOCK
            val woke = m.groupValues[3] == "1"
            val key = "${timeText}_volkey_${action.code}"
            if (dedupKeys.add(key)) {
                result.add(
                    KeyEventRecord(
                        id = key,
                        timestampMs = parseTimeToMs(timeText),
                        timeText = timeText,
                        source = EventSource.VOLKEY,
                        action = action,
                        hansWoke = woke
                    )
                )
            }
        }

        return result.sortedByDescending { it.timestampMs }
    }

    private fun parseTimeToMs(text: String): Long =
        runCatching { fullDateFmt.parse(text)?.time ?: 0L }.getOrDefault(0L)

    /**
     * App 手动控车（P1-19 / P1-20）：
     * - 仅 ColorOS 满血且 cgroup.freeze==1 时才用模块私有 hans_wake.dex 唤醒，绝不再引用共享临时目录；
     * - 走 OP_LOCK + PENDING_LOCKED/PENDING_UNLOCKED -> 广播 -> 终态落盘，失败写 FAILED 并释放；
     * - 广播返回码必须为 0 且输出含 Broadcast completed，否则不算成功；
     * - 即便广播被系统接受，也只承诺「已发送」，不谎称车辆已确认。
     */
    suspend fun sendManualControl(unlock: Boolean): Result<String> = withContext(Dispatchers.IO) {
        val cmdVal = if (unlock) 1 else 2
        val actionCode = if (unlock) "unlock" else "lock"
        val manualState = if (unlock) "UNLOCKED" else "LOCKED"
        val nowSec = System.currentTimeMillis() / 1000L
        val timeText = fullDateFmt.format(Date(nowSec * 1000L))

        val script = shell("""
            BASE="$BASE_DIR"
            PKG="$PKG"
            MODDIR="$MODULE_DIR"
            HANS_SRC="@@MODDIR/assets/hans_wake.dex"
            HANS_DEX="/data/system/lynk08_uwb/hans_wake.dex"
            if [ -r "@@HANS_SRC" ] && { [ ! -r "@@HANS_DEX" ] || ! cmp -s "@@HANS_SRC" "@@HANS_DEX" 2>/dev/null; }; then
              mkdir -p /data/system/lynk08_uwb 2>/dev/null
              chown 0:1000 /data/system/lynk08_uwb 2>/dev/null
              chmod 0750 /data/system/lynk08_uwb 2>/dev/null
              cp -f "@@HANS_SRC" "@@HANS_DEX.tmp.@@@@" 2>/dev/null && mv -f "@@HANS_DEX.tmp.@@@@" "@@HANS_DEX" 2>/dev/null
              chown 0:1000 "@@HANS_DEX" 2>/dev/null
              chmod 0440 "@@HANS_DEX" 2>/dev/null
              chcon u:object_r:system_file:s0 "@@HANS_DEX" 2>/dev/null || true
            fi
            OP_LOCK="@@BASE/.op.flock"
            EV_LOCK="@@BASE/.events.flock"
            MFILE="@@BASE/.manual_state"
            load_probe_env "@@BASE"
            FLOCK_CMD=""
            if [ -n "@@BB" ] && "@@BB" flock --help >/dev/null 2>&1; then
              FLOCK_CMD="@@BB flock"
            elif command -v flock >/dev/null 2>&1; then
              FLOCK_CMD="flock"
            fi
            run_lock() {
              _lf="@@1"; _to="@@2"; shift 2
              if [ -n "@@FLOCK_CMD" ]; then
                (
                  _tr=0; _mx=@@((_to * 20)); [ "@@_mx" -lt 10 ] && _mx=10
                  while ! @@FLOCK_CMD -xn 9 2>/dev/null; do
                    _tr=@@((_tr + 1))
                    [ "@@_tr" -ge "@@_mx" ] && exit 99
                    if [ -n "@@BB" ]; then "@@BB" usleep 50000 2>/dev/null || sleep 0.05 2>/dev/null || sleep 1; else sleep 0.05 2>/dev/null || sleep 1; fi
                  done
                  "@@@"
                ) 9>"@@_lf"
                return @@?
              fi
              _ld="@@{_lf}.d"; _lt=0
              while ! mkdir "@@_ld" 2>/dev/null; do
                _lt=@@((_lt + 1))
                [ "@@_lt" -ge 30 ] && return 99
                sleep 0.05 2>/dev/null || sleep 1
              done
              "@@@"
              _rc=@@?
              rmdir "@@_ld" 2>/dev/null
              return "@@_rc"
            }
            write_manual() {
              _mtmp=@@(mktemp "@@MFILE.tmp.XXXXXX" 2>/dev/null || printf '%s' "@@MFILE.tmp.@@@@")
              if printf '%s %s %s manual\n' "@@1" "@@2" "@@3" > "@@_mtmp" 2>/dev/null && mv -f "@@_mtmp" "@@MFILE" 2>/dev/null; then
                return 0
              fi
              rm -f "@@_mtmp" 2>/dev/null
              return 1
            }
            UID_VAL=@@(dumpsys package "@@PKG" 2>/dev/null | grep -oE 'appId=[0-9]+' | head -n1 | cut -d= -f2)
            [ -z "@@UID_VAL" ] && UID_VAL="@@PROBE_UID"
            FREEZE=@@(find_freeze "@@UID_VAL" "@@PROBE_FREEZE" 2>/dev/null)
            WOKE=0
            if [ -n "@@FREEZE" ] && [ "@@(cat "@@FREEZE" 2>/dev/null)" = "1" ]; then
              echo 0 > "@@FREEZE" 2>/dev/null
              # 只有 ColorOS 满血适配才走 Hans 唤醒；AOSP 通用机型不加载 dex
              if [ "@@PROBE_ADAPTER" = "coloros" ] && [ -r "@@HANS_DEX" ] && [ -n "@@UID_VAL" ]; then
                su 1000 -c "CLASSPATH=@@HANS_DEX app_process /system/bin LynkHansWake wake @@PKG @@UID_VAL 100" >/dev/null 2>&1
              fi
              WOKE=1
            fi
            do_op() {
              CUR_SEQ=0
              if [ -f "@@MFILE" ]; then
                read -r _ms _mt _mq _msrc < "@@MFILE" 2>/dev/null
                case "@@_mq" in
                  ''|*[!0-9]*) CUR_SEQ=0 ;;
                  *) CUR_SEQ="@@_mq" ;;
                esac
              fi
              NEXT_SEQ=@@((CUR_SEQ + 1))
              write_manual "PENDING_$manualState" "$nowSec" "@@NEXT_SEQ" || return 12
              BC_OUT=@@(am broadcast --user 0 -a "$DK_CTRL_ACTION" -f 0x10000010 --ei "$DK_CTRL_EXTRA" $cmdVal 2>&1)
              BC_RC=@@?
              case "@@BC_OUT" in
                *"Broadcast completed"*) BC_DONE=1 ;;
                *) BC_DONE=0 ;;
              esac
              if [ "@@BC_RC" = "0" ] && [ "@@BC_DONE" = "1" ]; then
                write_manual "$manualState" "$nowSec" "@@NEXT_SEQ" || return 13
                return 0
              fi
              write_manual "FAILED_$manualState" "$nowSec" "@@NEXT_SEQ" >/dev/null 2>&1
              return 14
            }
            do_ev() {
              echo '{"ts":$nowSec,"time":"$timeText","source":"manual","action":"$actionCode","woke":'@@WOKE',"note":"已发送指令，未获车辆回执"}' >> "@@BASE/events.jsonl"
              LINES=@@(wc -l < "@@BASE/events.jsonl" 2>/dev/null)
              if [ -n "@@LINES" ] && [ "@@LINES" -gt 600 ]; then
                ETMP=@@(mktemp "@@BASE/events.jsonl.tmp.XXXXXX" 2>/dev/null || printf '%s' "@@BASE/events.jsonl.tmp.@@@@")
                tail -n 500 "@@BASE/events.jsonl" > "@@ETMP" && mv -f "@@ETMP" "@@BASE/events.jsonl"
              fi
            }
            run_lock "@@OP_LOCK" 3 do_op
            RC=@@?
            if [ "@@RC" -eq 0 ]; then
              run_lock "@@EV_LOCK" 2 do_ev >/dev/null 2>&1
              am broadcast --user 0 -a "com.lynk.uwb.ACTION_KEY_EVENT" -p "com.lynk.uwb" \
                --es source "manual" --es action "$actionCode" --el ts "$nowSec" --ei woke "@@WOKE" >/dev/null 2>&1
              echo "OK"
            else
              echo "OP_FAIL_@@RC"
            fi
        """.trimIndent())

        val res = RootShell.run(script, timeoutSec = 10L)
        if (res.isSuccess && res.stdout.contains("OK")) {
            val verb = if (unlock) "解锁" else "闭锁"
            Result.success("已发送纯${verb}广播，未获车辆回执（车辆确认前请留意）")
        } else {
            Result.failure(RuntimeException(res.stderr.ifBlank { "执行失败 (${res.stdout.trim().ifBlank { "code=${res.exitCode}" }})" }))
        }
    }

    suspend fun ensureDaemonsAlive(): Result<Unit> = withContext(Dispatchers.IO) {
        val script = shell("""
            BASE="$BASE_DIR"
            MODDIR="$MODULE_DIR"
            # P1-10：已被 Root 管理器禁用 / 待移除时，绝不强行拉起守护
            if [ -f "@@MODDIR/remove" ]; then echo "MODULE_BLOCKED:remove"; exit 0; fi
            if [ -f "@@MODDIR/disable" ]; then echo "MODULE_BLOCKED:disable"; exit 0; fi
            check_and_start() {
              pidf="@@1"; shf="@@2"; pat="@@3"
              [ -f "@@shf" ] || return
              p=@@(cat "@@pidf" 2>/dev/null)
              alive=0
              if [ -n "@@p" ] && [ -d "/proc/@@p" ]; then
                cl=@@(tr '\0' ' ' < "/proc/@@p/cmdline" 2>/dev/null)
                case "@@cl" in *"@@pat"*) alive=1 ;; esac
              fi
              if [ "@@alive" = "0" ]; then
                nohup sh "@@shf" </dev/null >/dev/null 2>&1 &
              fi
            }
            S90=@@(module_script 90_lynk_key_guard.sh)
            S91=@@(module_script 91_lynk_volkey_guard.sh)
            S92=@@(module_script 92_lynk_autokey_guard.sh)
            [ -n "@@S90" ] && check_and_start "@@BASE/guard.pid" "@@S90" "90_lynk_key_guard.sh"
            [ -n "@@S91" ] && check_and_start "@@BASE/volkey.pid" "@@S91" "91_lynk_volkey_guard.sh"
            [ -n "@@S92" ] && check_and_start "@@BASE/autokey.pid" "@@S92" "92_lynk_autokey_guard.sh"
            echo "OK"
        """.trimIndent())
        val res = RootShell.run(script, timeoutSec = 8L)
        when {
            res.stdout.contains("MODULE_BLOCKED:disable") -> Result.failure(
                RuntimeException("模块已在 Root 管理器中被禁用，请先启用 lynk08_uwb 再修复")
            )
            res.stdout.contains("MODULE_BLOCKED:remove") -> Result.failure(
                RuntimeException("模块处于待移除状态，请重启完成卸载后再重新安装")
            )
            res.isSuccess -> Result.success(Unit)
            else -> Result.failure(RuntimeException(res.stderr.ifBlank { "拉起守护失败" }))
        }
    }

    suspend fun signalPauseWake(target: PauseTarget, paused: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (!paused && target == PauseTarget.ALL) {
            // 恢复总守护时才尝试拉起；模块被禁用 / 待移除时必须把原因带回 UI
            ensureDaemonsAlive().onFailure { return@withContext Result.failure(it) }
        }
        if (target == PauseTarget.ALL || target == PauseTarget.UWB) {
            val wakeScript = """
                BASE="$BASE_DIR"
                signal_if_match() {
                  pidf="@@1"; pat="@@2"
                  p=@@(cat "@@pidf" 2>/dev/null)
                  if [ -n "@@p" ] && [ -d "/proc/@@p" ] && tr '\0' ' ' < "/proc/@@p/cmdline" 2>/dev/null | grep -q "@@pat"; then
                    kill -USR1 "@@p" 2>/dev/null || true
                  fi
                }
                ${if (target == PauseTarget.ALL) """signal_if_match "$BASE_DIR/guard.pid" "90_lynk_key_guard.sh"""" else ""}
                signal_if_match "$BASE_DIR/autokey.pid" "92_lynk_autokey_guard.sh"
            """.trimIndent().replace("@@", "$")
            RootShell.run(wakeScript, timeoutSec = 5L)
        }
        Result.success(Unit)
    }

    suspend fun setPaused(target: PauseTarget, paused: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val cmd = if (paused) "touch '${target.filePath}'" else "rm -f '${target.filePath}'"
        val res = RootShell.run(cmd, timeoutSec = 5L)
        if (!res.isSuccess) return@withContext Result.failure(RuntimeException(res.stderr))
        signalPauseWake(target, paused)
    }

    suspend fun repairServices(): Result<String> = withContext(Dispatchers.IO) {
        val script = shell("""
            BASE="$BASE_DIR"
            PKG="$PKG"
            MODDIR="$MODULE_DIR"
            # P1-10：模块被禁用 / 待移除时不做任何通道重建，也不拉起守护
            if [ -f "@@MODDIR/remove" ]; then echo "MODULE_BLOCKED:remove"; exit 0; fi
            if [ -f "@@MODDIR/disable" ]; then echo "MODULE_BLOCKED:disable"; exit 0; fi
            load_probe_env "@@BASE"
            setprop log.tag.btm_acl D >/dev/null 2>&1
            setprop persist.log.tag.btm_acl D >/dev/null 2>&1

            UID_VAL=@@(dumpsys package "@@PKG" 2>/dev/null | grep -oE 'appId=[0-9]+' | head -n1 | cut -d= -f2)
            [ -z "@@UID_VAL" ] && UID_VAL="@@PROBE_UID"
            FREEZE=@@(find_freeze "@@UID_VAL" "@@PROBE_FREEZE" 2>/dev/null)
            if [ -n "@@FREEZE" ]; then
              echo 0 > "@@FREEZE" 2>/dev/null
            fi

            am start-foreground-service -n "$DK_SVC" -a "$DK_ACTION_START" >/dev/null 2>&1 || \
              am startservice -n "$DK_SVC" -a "$DK_ACTION_START" >/dev/null 2>&1

            check_and_start() {
              pidf="@@1"
              shf="@@2"
              pat="@@3"
              if [ -f "@@shf" ]; then
                p=@@(cat "@@pidf" 2>/dev/null)
                alive=0
                if [ -n "@@p" ] && [ -d "/proc/@@p" ]; then
                  cl=@@(tr '\0' ' ' < "/proc/@@p/cmdline" 2>/dev/null)
                  case "@@cl" in *"@@pat"*) alive=1 ;; esac
                fi
                if [ "@@alive" = "0" ]; then
                  nohup sh "@@shf" </dev/null >/dev/null 2>&1 &
                fi
              fi
            }
            S90=@@(module_script 90_lynk_key_guard.sh)
            S91=@@(module_script 91_lynk_volkey_guard.sh)
            S92=@@(module_script 92_lynk_autokey_guard.sh)
            [ -n "@@S90" ] && check_and_start "@@BASE/guard.pid" "@@S90" "90_lynk_key_guard.sh"
            [ -n "@@S91" ] && check_and_start "@@BASE/volkey.pid" "@@S91" "91_lynk_volkey_guard.sh"
            [ -n "@@S92" ] && check_and_start "@@BASE/autokey.pid" "@@S92" "92_lynk_autokey_guard.sh"
            sleep 1
            verify_pid() {
              p=@@(cat "@@1" 2>/dev/null)
              [ -n "@@p" ] && [ -d "/proc/@@p" ] && tr '\0' ' ' < "/proc/@@p/cmdline" 2>/dev/null | grep -q "@@2"
            }
            ALIVE=0
            verify_pid "@@BASE/guard.pid" "90_lynk_key_guard.sh" && ALIVE=@@((ALIVE + 1))
            verify_pid "@@BASE/volkey.pid" "91_lynk_volkey_guard.sh" && ALIVE=@@((ALIVE + 1))
            verify_pid "@@BASE/autokey.pid" "92_lynk_autokey_guard.sh" && ALIVE=@@((ALIVE + 1))
            echo "REPAIR_ALIVE=@@ALIVE"
        """.trimIndent())
        val res = RootShell.run(script, timeoutSec = 12L)
        if (res.stdout.contains("MODULE_BLOCKED:disable")) {
            return@withContext Result.failure(
                RuntimeException("模块已在 Root 管理器中被禁用，请先在 KernelSU / APatch / Magisk 中启用")
            )
        }
        if (res.stdout.contains("MODULE_BLOCKED:remove")) {
            return@withContext Result.failure(
                RuntimeException("模块处于待移除状态，请重启完成卸载后重新安装")
            )
        }
        val alive = Regex("REPAIR_ALIVE=(\\d+)").find(res.stdout)?.groupValues?.get(1)?.toIntOrNull()
        if (res.isSuccess && alive != null) {
            if (alive == 3) {
                Result.success("已完成通道重建与三守护校验（3/3 在线）")
            } else {
                Result.success("已触发通道重建，当前守护在线 $alive/3（请刷新状态确认）")
            }
        } else {
            Result.failure(RuntimeException(res.stderr.ifBlank { "修复执行失败" }))
        }
    }

    /**
     * 安全事务保存（P1-02 / P1-28）：
     * 1) 复制失败立即中止，绝不退化成空文件；
     * 2) 就地合并：只改已知键，未知键（如 CAR_CLASSIC_MAC / 自定义协议）和注释完整保留；
     * 3) 逐键回读校验 -> chmod 600 -> 同目录 mv 原子替换；
     * 4) 原子递增 .config_seq，让旧冷连补发立即作废；失败则回滚 config；
     * 5) 只有 /proc/<pid>/cmdline 确实包含守护脚本名才发 USR1。
     */
    suspend fun saveConfig(config: LynkConfig): Result<Unit> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val carBleMac = config.carBleMac
                .filter { it.isDigit() || it in "ABCDEFabcdef:-" }
                .take(32)
            val updates = linkedMapOf(
                "HOME_SLEEP_DELAY_SEC" to config.homeSleepDelaySec.toString(),
                "AUTO_BT_ON_OUTSIDE" to if (config.autoBtOnOutside) "1" else "0",
                "AUTO_BT_OFF_AT_HOME" to if (config.autoBtOffAtHome) "1" else "0",
                "VOLKEY_HOLD_MS" to config.volKeyHoldMs.toString(),
                "REQUIRE_CAR_NEARBY" to if (config.requireCarNearby) "1" else "0",
                "VOLKEY_ENABLED" to if (config.volKeyEnabled) "1" else "0",
                "HOME_WIFI_FENCE_ENABLED" to if (config.homeWifiFenceEnabled) "1" else "0",
                "AUTO_UNLOCK_ENABLE" to if (config.autoUnlockEnable) "1" else "0",
                "AUTO_LOCK_ENABLE" to if (config.autoLockEnable) "1" else "0",
                "UNLOCK_RSSI_INSTANT" to config.unlockRssiInstant.toString(),
                "UNLOCK_RSSI_HAND" to config.unlockRssiHand.toString(),
                "UNLOCK_RSSI_POCKET" to config.unlockRssiPocket.toString(),
                "UNLOCK_CONSECUTIVE" to config.unlockConsecutive.toString(),
                "UNLOCK_CONSECUTIVE_SCREEN_OFF" to config.unlockConsecutiveScreenOff.toString(),
                "UNLOCK_EARLY_SLOPE_ENABLE" to if (config.unlockEarlySlopeEnable) "1" else "0",
                "UNLOCK_EARLY_RSSI" to config.unlockEarlyRssi.toString(),
                "UNLOCK_EARLY_DELTA" to config.unlockEarlyDelta.toString(),
                "UNLOCK_COLD_CONN_RETRY_SEC" to config.unlockColdConnRetrySec.toString(),
                "LOCK_RSSI_THRESHOLD" to config.lockRssiThreshold.toString(),
                "LOCK_CONSECUTIVE" to config.lockConsecutive.toString(),
                "LOCK_CONSECUTIVE_SCREEN_OFF" to config.lockConsecutiveScreenOff.toString(),
                "UNLOCK_LOCK_GUARD_SEC" to config.unlockLockGuardSec.toString(),
                "AUTO_UNLOCK_COOLDOWN" to config.autoUnlockCooldown.toString(),
                "AUTO_LOCK_COOLDOWN" to config.autoLockCooldown.toString(),
                // ---- v2.1.0 ----
                "STRICT_CAR_BINDING" to if (config.strictCarBinding) "1" else "0",
                "OBSERVE_ONLY_MODE" to if (config.observeOnlyMode) "1" else "0",
                "TEMP_PAUSE_UNTIL" to config.tempPauseUntil.coerceAtLeast(0L).toString(),
                "LOCK_REBOUND_GUARD_SEC" to config.lockReboundGuardSec.coerceIn(0, 60).toString(),
                "CAR_BLE_MAC" to carBleMac
            )

            writeConfigKeys(updates)
        }
    }

    /**
     * 单次事务写入多个已知键：保留未知键与注释，回读校验，原子替换，
     * 递增 .config_seq，并且只向身份核验通过的守护进程发送 USR1。
     */
    private suspend fun writeConfigKeys(updates: Map<String, String>): Result<Unit> {
        val updateLines = updates.entries.joinToString("\n") { (k, v) ->
            "set_key '$k' '$v' || { rm -f \"@@TMP\"; echo FAIL_KEY; exit 0; }"
        }
        val verifyLines = updates.keys.joinToString("\n") { k ->
            "verify_key '$k' || { rm -f \"@@TMP\"; echo FAIL_VERIFY; exit 0; }"
        }

        val script = shell("""
            BASE="$BASE_DIR"
            CONF="@@BASE/config.conf"
            TMP="@@CONF.tmp.@@@@"
            BAK="@@TMP.orig"

            if [ -f "@@CONF" ]; then
              cp -f "@@CONF" "@@TMP" 2>/dev/null || { rm -f "@@TMP" "@@BAK"; echo FAIL_COPY; exit 0; }
              cp -f "@@CONF" "@@BAK" 2>/dev/null || { rm -f "@@TMP" "@@BAK"; echo FAIL_BAK; exit 0; }
            else
              : > "@@TMP" 2>/dev/null || { echo FAIL_TMP; exit 0; }
            fi

            set_key() {
              _k="@@1"; _v="@@2"
              if grep -q "^@@_k=" "@@TMP" 2>/dev/null; then
                sed -i "s|^@@_k=.*|@@_k=@@_v|" "@@TMP" 2>/dev/null || return 1
              else
                printf '%s=%s\n' "@@_k" "@@_v" >> "@@TMP" 2>/dev/null || return 1
              fi
              grep -q "^@@_k=" "@@TMP" 2>/dev/null
            }
            verify_key() {
              grep -q "^@@1=" "@@TMP" 2>/dev/null
            }

$updateLines

$verifyLines

            [ -s "@@TMP" ] || { rm -f "@@TMP" "@@BAK"; echo FAIL_EMPTY; exit 0; }
            chmod 600 "@@TMP" 2>/dev/null
            if ! mv -f "@@TMP" "@@CONF" 2>/dev/null; then
              rm -f "@@TMP" "@@BAK"
              echo FAIL_MV
              exit 0
            fi
            chmod 600 "@@CONF" 2>/dev/null

            # 原子递增配置代次（P0-06：旧冷连补发立即作废）
            SEQ=0
            [ -r "@@BASE/.config_seq" ] && SEQ=@@(cat "@@BASE/.config_seq" 2>/dev/null)
            case "@@SEQ" in ''|*[!0-9]*) SEQ=0 ;; esac
            NEXT=@@((SEQ + 1))
            SEQTMP="@@BASE/.config_seq.tmp.@@@@"
            if printf '%s\n' "@@NEXT" > "@@SEQTMP" 2>/dev/null && mv -f "@@SEQTMP" "@@BASE/.config_seq" 2>/dev/null; then
              chmod 600 "@@BASE/.config_seq" 2>/dev/null
              rm -f "@@BAK" 2>/dev/null
            else
              rm -f "@@SEQTMP" 2>/dev/null
              [ -n "@@BAK" ] && [ -f "@@BAK" ] && mv -f "@@BAK" "@@CONF" 2>/dev/null
              rm -f "@@BAK" 2>/dev/null
              echo FAIL_SEQ
              exit 0
            fi

            signal_verified() {
              _f="@@1"; _pat="@@2"
              [ -f "@@_f" ] || return 0
              _p=@@(cat "@@_f" 2>/dev/null)
              case "@@_p" in ''|*[!0-9]*) return 0 ;; esac
              [ -d "/proc/@@_p" ] || return 0
              _cl=@@(tr '\0' ' ' < "/proc/@@_p/cmdline" 2>/dev/null)
              case "@@_cl" in
                *"@@_pat"*) kill -USR1 "@@_p" 2>/dev/null || true ;;
              esac
              return 0
            }
            signal_verified "@@BASE/guard.pid" "90_lynk_key_guard.sh"
            signal_verified "@@BASE/volkey.pid" "91_lynk_volkey_guard.sh"
            signal_verified "@@BASE/autokey.pid" "92_lynk_autokey_guard.sh"
            echo OK
        """.trimIndent())

        val res = RootShell.run(script, timeoutSec = 10L)
        val fail = when {
            res.stdout.contains("FAIL_COPY") -> "复制现有 config.conf 失败，已中止（原文件未改动）"
            res.stdout.contains("FAIL_BAK") -> "创建回滚备份失败，已中止（原文件未改动）"
            res.stdout.contains("FAIL_TMP") -> "创建临时配置失败，请检查 /data/adb/lynk_key 权限"
            res.stdout.contains("FAIL_KEY") -> "写入配置项失败，已中止（原文件未改动）"
            res.stdout.contains("FAIL_VERIFY") -> "写入后回读校验失败，已中止（原文件未改动）"
            res.stdout.contains("FAIL_EMPTY") -> "合并结果为空白，已中止（原文件未改动）"
            res.stdout.contains("FAIL_MV") -> "原子替换 config.conf 失败，原文件未改动"
            res.stdout.contains("FAIL_SEQ") -> "配置已回滚：.config_seq 递增失败，拒绝留下无代次配置"
            else -> null
        }
        if (fail != null) {
            return Result.failure(RuntimeException(fail))
        }
        return if (res.isSuccess && res.stdout.contains("OK")) {
            Result.success(Unit)
        } else {
            Result.failure(
                RuntimeException(
                    res.stderr.ifBlank {
                        "保存配置失败（exit=${res.exitCode} ${res.stdout.trim().take(80)}）"
                    }
                )
            )
        }
    }

    /**
     * 临时暂停自动控车（洗车 / 装行李 / 车旁聊天）。
     * minutes == 0 表示立即解除；写入 TEMP_PAUSE_UNTIL 后递增配置代次并热重载。
     */
    suspend fun setTempPause(minutes: Int): Result<Unit> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val until = if (minutes <= 0) 0L else {
                System.currentTimeMillis() / 1000L + minutes.coerceIn(1, 24 * 60) * 60L
            }
            writeConfigKeys(mapOf("TEMP_PAUSE_UNTIL" to until.toString()))
        }
    }

    /** 观察模式（仅记录不控车）：切换后热重载生效。 */
    suspend fun setObserveOnlyMode(enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            writeConfigKeys(mapOf("OBSERVE_ONLY_MODE" to if (enabled) "1" else "0"))
        }
    }

    suspend fun saveHomeSsids(ssids: List<String>): Result<Unit> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
        val cleaned = ssids.map { it.replace("\r", "").replace("\n", "").trim() }.filter { it.isNotEmpty() }.distinct()
        val body = buildString {
            append("# 在家 Wi-Fi 白名单（命中满 HOME_SLEEP_DELAY_SEC 秒进入 HOME_SLEEP）\n")
            cleaned.forEach { append(it).append('\n') }
        }
        val b64 = Base64.encodeToString(body.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val script = shell("""
            BASE="$BASE_DIR"
            TMP="@@BASE/home_ssids.conf.tmp.@@@@"
            if command -v base64 >/dev/null 2>&1; then
              printf '%s' '$b64' | base64 -d > "@@TMP" 2>/dev/null
            elif [ -n "@@BB" ]; then
              printf '%s' '$b64' | "@@BB" base64 -d > "@@TMP" 2>/dev/null
            else
              false
            fi
            if [ "@@?" = "0" ] && mv -f "@@TMP" "@@BASE/home_ssids.conf" 2>/dev/null; then
              echo OK
            else
              rm -f "@@TMP" 2>/dev/null
              echo FAIL
            fi
        """.trimIndent())
        val res = RootShell.run(script, timeoutSec = 5L)
        if (res.isSuccess && res.stdout.contains("OK")) Result.success(Unit)
        else Result.failure(RuntimeException(res.stderr.ifBlank { "保存白名单失败" }))
        }
    }

    suspend fun readLog(source: LogSource, tailLines: Int = 120): String = withContext(Dispatchers.IO) {
        val res = RootShell.run("tail -n $tailLines '$BASE_DIR/${source.fileName}' 2>/dev/null", timeoutSec = 5L)
        if (res.stdout.isBlank()) "（暂无日志内容）" else res.stdout
    }

    /**
     * 重新执行模块 probe.sh，然后回读 probe.json。
     * probe.sh 不存在（老部署 / 未刷模块）时直接回读现有 probe.json，仍缺失则返回失败提示。
     */
    suspend fun refreshDeviceProbe(): Result<DeviceProbeInfo> = withContext(Dispatchers.IO) {
        val script = shell("""
            MOD="/data/adb/modules/lynk08_uwb"
            BASE="$BASE_DIR"
            if [ -f "@@MOD/lib/probe.sh" ]; then
              MODDIR="@@MOD" BASE_DIR="@@BASE" PKG="$PKG" sh "@@MOD/lib/probe.sh" >/dev/null 2>&1
            fi
            echo "===PROBE_BEGIN==="
            cat "@@BASE/probe.json" 2>/dev/null
            echo ""
            echo "===PROBE_END==="
            echo "===MODULE_BEGIN==="
            if [ -f "@@MOD/module.prop" ]; then echo "1"; else echo "0"; fi
            echo "===MODULE_END==="
        """.trimIndent())

        val res = RootShell.run(script, timeoutSec = 20L)
        if (!res.isSuccess && res.stdout.isBlank()) {
            return@withContext Result.failure(
                RuntimeException(res.stderr.ifBlank { "执行 probe.sh 失败，请确认已授予 Root 权限" })
            )
        }
        val probeText = extractSection(res.stdout, "PROBE")
        val moduleInstalled = extractSection(res.stdout, "MODULE").trim() == "1"
        if (probeText.isBlank()) {
            Result.failure(
                RuntimeException("未找到 probe.json，请确认通用模块已刷入 /data/adb/modules/lynk08_uwb 并重启")
            )
        } else {
            Result.success(parseProbeInfo(probeText, moduleInstalled))
        }
    }

    /**
     * 一键导出脱敏诊断报告：写入 /sdcard/Download，返回「保存路径 to 报告文本」。
     * 不输出明文 Wi-Fi 名称，config.conf 中敏感键值统一替换为 ***。
     */
    suspend fun exportDiagnosticReport(): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val script = shell("""
            BASE="$BASE_DIR"
            echo "===PROBE_BEGIN==="
            cat "@@BASE/probe.json" 2>/dev/null
            echo ""
            echo "===PROBE_END==="
            echo "===CONFIG_BEGIN==="
            cat "@@BASE/config.conf" 2>/dev/null
            echo ""
            echo "===CONFIG_END==="
            echo "===SSIDS_BEGIN==="
            cat "@@BASE/home_ssids.conf" 2>/dev/null
            echo ""
            echo "===SSIDS_END==="
            echo "===MODULE_BEGIN==="
            if [ -f "/data/adb/modules/lynk08_uwb/module.prop" ]; then echo "1"; else echo "0"; fi
            echo "===MODULE_END==="
            echo "===LOG_GUARD_BEGIN==="
            tail -n 40 "@@BASE/guard.log" 2>/dev/null
            echo "===LOG_GUARD_END==="
            echo "===LOG_AUTOKEY_BEGIN==="
            tail -n 40 "@@BASE/autokey.log" 2>/dev/null
            echo "===LOG_AUTOKEY_END==="
            echo "===LOG_VOLKEY_BEGIN==="
            tail -n 40 "@@BASE/volkey.log" 2>/dev/null
            echo "===LOG_VOLKEY_END==="
        """.trimIndent())

        val collected = RootShell.run(script, timeoutSec = 15L)
        if (!collected.isSuccess && collected.stdout.isBlank()) {
            return@withContext Result.failure(
                RuntimeException(collected.stderr.ifBlank { "读取设备信息失败，请确认 Root 权限" })
            )
        }

        val probeRaw = extractSection(collected.stdout, "PROBE")
        val configRaw = extractSection(collected.stdout, "CONFIG")
        val ssidRaw = extractSection(collected.stdout, "SSIDS")
        val moduleInstalled = extractSection(collected.stdout, "MODULE").trim() == "1"
        val logGuard = extractSection(collected.stdout, "LOG_GUARD")
        val logAutokey = extractSection(collected.stdout, "LOG_AUTOKEY")
        val logVolkey = extractSection(collected.stdout, "LOG_VOLKEY")

        val ssidNames = ssidRaw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()

        // 报告内以当前会话快照为准；probe 以磁盘内容优先，缺失时回退到快照
        val snap = fetchSnapshot()
        val probe = if (probeRaw.isBlank()) snap.probe else parseProbeInfo(probeRaw, moduleInstalled)

        val now = Date()
        val timeText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(now)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        val path = "$DOWNLOAD_DIR/lynk08_uwb_diag_$stamp.txt"

        val sb = StringBuilder()
        sb.appendLine("=== 领克uwb 通用版 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) 脱敏诊断报告 ===")
        sb.appendLine("生成时间: $timeText")
        sb.appendLine("设备: ${probe.romDisplay.ifBlank { "Android" }} | 型号 ${probe.deviceModel.ifBlank { "-" }} | Android ${probe.androidVersion.ifBlank { "-" }}")
        sb.appendLine("ROM 阵营: ${probe.romFamily} | 适配模式: ${if (probe.isColorOsAdapter) "ColorOS 满血" else "AOSP 通用"}${if (probe.adapterFallbackReason.isNotBlank()) "（降级：${sanitizeLog(probe.adapterFallbackReason)}）" else ""}")
        sb.appendLine("Root 类型: ${probe.rootType} | BusyBox: ${probe.busyboxPath.ifBlank { "系统命令" }}")
        sb.appendLine("模块安装: ${if (moduleInstalled) "是" else "否"} | 探针时间: ${probe.probedAt.ifBlank { "-" }}")
        sb.appendLine("LYNK UID: ${probe.lynkUid.ifBlank { "-" }} | cgroup.freeze: ${probe.cgroupFreezePath.ifBlank { "未探测到" }}")
        sb.appendLine("音量键节点: up=${probe.volUpDev.ifBlank { "-" }} down=${probe.volDownDev.ifBlank { "-" }} same=${probe.volKeySameDev}")
        sb.appendLine()
        sb.appendLine("--- probe.json ---")
        sb.appendLine(sanitizeLog(probeRaw).ifBlank { "(缺失)" })
        sb.appendLine()
        sb.appendLine("--- config.conf（已脱敏）---")
        sb.appendLine(redactConfig(configRaw).ifBlank { "(缺失)" })
        sb.appendLine()
        sb.appendLine("--- 在家 Wi-Fi 白名单: ${ssidNames.size} 个（名称已省略）---")
        sb.appendLine()
        sb.appendLine("--- 三守护状态 ---")
        sb.appendLine("90 围栏守护: alive=${snap.base.guardAlive} pid=${snap.base.guardPid.ifBlank { "-" }} scene=${snap.base.scene.code}")
        sb.appendLine("91 音量键守护: alive=${snap.volKey.daemonAlive} pid=${snap.volKey.pid.ifBlank { "-" }} paused=${snap.volKey.paused} enabled=${snap.config.volKeyEnabled}")
        sb.appendLine("92 伪UWB守护: alive=${snap.uwb.daemonAlive} pid=${snap.uwb.pid.ifBlank { "-" }} paused=${snap.uwb.paused} stream=${snap.uwb.streamAlive}")
        sb.appendLine("钥匙服务: pid=${snap.base.dkServicePid.ifBlank { "-" }} oom=${snap.base.dkOomScoreAdj ?: "?"} cgroupFrozen=${snap.base.cgroupFrozen ?: "?"} hansHold=${snap.base.hansHoldAlive}")
        sb.appendLine()
        sb.appendLine("--- guard.log 最近 40 行 ---")
        sb.appendLine(sanitizeLog(logGuard).ifBlank { "(空)" })
        sb.appendLine()
        sb.appendLine("--- autokey.log 最近 40 行 ---")
        sb.appendLine(sanitizeLog(logAutokey).ifBlank { "(空)" })
        sb.appendLine()
        sb.appendLine("--- volkey.log 最近 40 行 ---")
        sb.appendLine(sanitizeLog(logVolkey).ifBlank { "(空)" })

        // 二次脱敏：MAC 只留末 2 段、SSID/手机号/IP 统一抹除，白名单名称绝不外泄
        var report = sanitizeLog(sb.toString())
        (ssidNames + snap.base.wifiSsid)
            .filter { it.isNotBlank() }
            .distinct()
            .forEach { name ->
                // 单字符 SSID 只在带引号时替换，避免把普通正文打成马赛克
                report = report.replace("\"$name\"", "\"***\"")
                if (name.length >= 3) report = report.replace(name, "***")
            }

        val b64 = Base64.encodeToString(report.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val writeScript = shell("""
            TARGET="$path"
            mkdir -p "$DOWNLOAD_DIR" 2>/dev/null
            TMP="@@TARGET.tmp.@@@@"
            if command -v base64 >/dev/null 2>&1; then
              printf '%s' '$b64' | base64 -d > "@@TMP" 2>/dev/null
            elif [ -n "@@BB" ]; then
              printf '%s' '$b64' | "@@BB" base64 -d > "@@TMP" 2>/dev/null
            else
              false
            fi
            if [ "@@?" = "0" ] && mv -f "@@TMP" "@@TARGET" 2>/dev/null; then
              chmod 644 "@@TARGET" 2>/dev/null
              echo "OK"
            else
              rm -f "@@TMP" 2>/dev/null
              echo "FAIL"
            fi
        """.trimIndent())

        val writeRes = RootShell.run(writeScript, timeoutSec = 12L)
        if (writeRes.isSuccess && writeRes.stdout.contains("OK")) {
            Result.success(path to report)
        } else {
            Result.failure(
                RuntimeException(writeRes.stderr.ifBlank { "写入 $path 失败，请检查 Download 目录与 Root 权限" })
            )
        }
    }

    suspend fun buildDiagnosticReport(): String = withContext(Dispatchers.IO) {
        val snap = fetchSnapshot()
        val sb = StringBuilder()
        sb.appendLine("=== 领克uwb 诊断报告 ===")
        sb.appendLine("时间: ${fullDateFmt.format(Date())}")
        sb.appendLine("版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        sb.appendLine("Root: ${snap.hasRoot}")
        sb.appendLine("探针: rom=${snap.probe.romFamily} adapter=${snap.probe.adapterMode} root=${snap.probe.rootType} module=${snap.probe.moduleInstalled}")
        sb.appendLine("场景: ${snap.base.scene.label} (${snap.base.scene.code}) | Wi-Fi: ${if (snap.base.wifiSsid.isBlank()) "未连接" else "已连接（名称已省略）"} | BT: ${snap.base.bluetoothOn}")
        sb.appendLine("底座: guard=${snap.base.guardAlive}(${snap.base.guardPid}) dk=${snap.base.dkServicePid} oom=${snap.base.dkOomScoreAdj} freeze=${snap.base.cgroupFrozen} hansHold=${snap.base.hansHoldAlive} stageProtect=${snap.base.stageProtectActive}")
        sb.appendLine("伪UWB: alive=${snap.uwb.daemonAlive}(${snap.uwb.pid}) paused=${snap.uwb.paused} stream=${snap.uwb.streamAlive} tag=${snap.uwb.logTagBtmAcl}/${snap.uwb.persistLogTagBtmAcl} lastRssi=${snap.uwb.lastRssi} age=${snap.uwb.lastRssiAgeSec}s interval=${snap.uwb.lastRssiIntervalSec}s")
        sb.appendLine("音量键: alive=${snap.volKey.daemonAlive}(${snap.volKey.pid}) paused=${snap.volKey.paused} enabled=${snap.config.volKeyEnabled} up=${snap.volKey.volUpEventAlive} down=${snap.volKey.volDownEventAlive} gatt=${snap.volKey.gattConnectedCount} carBle=${snap.volKey.carBleConnected}")
        sb.appendLine("阈值: instant=${snap.config.unlockRssiInstant} hand=${snap.config.unlockRssiHand} pocket=${snap.config.unlockRssiPocket}x${snap.config.unlockConsecutiveScreenOff} early=${snap.config.unlockEarlySlopeEnable}(${snap.config.unlockEarlyRssi}/+${snap.config.unlockEarlyDelta}) lock=${snap.config.lockRssiThreshold}x${snap.config.lockConsecutive}/off_x${snap.config.lockConsecutiveScreenOff} guard=${snap.config.unlockLockGuardSec}s")
        sb.appendLine("最近 5 条事件:")
        snap.events.take(5).forEach { e ->
            sb.appendLine("  ${e.timeText} [${e.source.label}] ${e.action.label} rssi=${e.rssi ?: "-"} posture=${e.posture ?: "-"} retry=${e.coldRetry}")
        }
        sb.toString()
    }

    /**
     * 实时 RSSI 流（P1-21）：
     * 1) 优先轮询 92 过滤后的车辆专属 `.car_rssi_live`，避免雷达/标定混入手表、耳机等非车辆信号（P0-01）；
     * 2) 2 秒内仍无任何车辆专属样本（例如 92 未运行、从未成功写入）才回退 logcat；
     * 3) 子进程首行 `echo $$` 捕获真实 PID，取消时精准清理该 PID、其子进程与 su 包装，零孤儿。
     */
    fun observeLiveRssi(): Flow<RssiSample> = callbackFlow {
        var process: Process? = null
        var rootPid: String = ""
        val worker = launch(Dispatchers.IO) {
            try {
                val body = """
                    echo "PID=$$"
                    LIVE="$BASE_DIR/.car_rssi_live"
                    LAST_TS=""
                    CAR_OK=0
                    i=0
                    while : ; do
                      if [ -r "@@LIVE" ]; then
                        read -r _ts _rssi _src < "@@LIVE" 2>/dev/null
                        NOW=@@(date +%%s 2>/dev/null)
                        case "@@_ts" in
                          ''|*[!0-9]*) ;;
                          *)
                            case "@@_rssi" in
                              -*) ;;
                              *) _rssi="" ;;
                            esac
                            case "@@NOW" in ''|*[!0-9]*) NOW=0 ;; esac
                            if [ -n "@@_rssi" ] && [ "@@NOW" -gt 0 ]; then
                              AGE=@@((NOW - _ts))
                              if [ "@@AGE" -ge -30 ] && [ "@@AGE" -le 180 ] && [ "@@_ts" != "@@LAST_TS" ]; then
                                LAST_TS="@@_ts"
                                CAR_OK=1
                                printf 'CAR %s %s %s\n' "@@_ts" "@@_rssi" "@@_src"
                              fi
                            fi
                            ;;
                        esac
                      fi
                      if [ "@@CAR_OK" = "0" ] && [ "@@i" -ge 2 ]; then
                        echo "FALLBACK"
                        setprop log.tag.btm_acl D >/dev/null 2>&1
                        exec logcat -T 1 -v time -s btm_acl:D
                      fi
                      i=@@((i + 1))
                      sleep 1
                    done
                """.replace("%%s", "%s").replace("@@", "$").trimIndent()

                val proc = ProcessBuilder("su", "-c", body).redirectErrorStream(false).start()
                process = proc
                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                val carRegex = Regex("^CAR\\s+(\\d+)\\s+(-?\\d+)\\s+(\\S*)\\s*$")
                val pidRegex = Regex("^PID=(\\d+)\\s*$")
                val logTimeRegex = Regex("^(\\d{2}-\\d{2})\\s+(\\d{2}:\\d{2}:\\d{2}\\.\\d{3})")
                val rssiRegex = Regex("rssi:\\s*(-?\\d+)")
                while (isActive) {
                    val cur = reader.readLine() ?: break

                    val pidMatch = pidRegex.find(cur)
                    if (pidMatch != null) {
                        rootPid = pidMatch.groupValues[1]
                        continue
                    }

                    val carMatch = carRegex.find(cur)
                    if (carMatch != null) {
                        val tsSec = carMatch.groupValues[1].toLongOrNull() ?: continue
                        val rssi = carMatch.groupValues[2].toIntOrNull() ?: continue
                        val hhmmss = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                            .format(Date(tsSec * 1000L))
                        if (trySend(RssiSample(tsSec * 1000L, rssi, hhmmss)).isFailure) return@launch
                        continue
                    }

                    if (cur == "FALLBACK") continue
                    if (!cur.contains("btm_read_rssi_complete")) continue
                    val rssi = rssiRegex.find(cur)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                    val t = logTimeRegex.find(cur)
                    val rawTime = t?.groupValues?.let { it[2] } ?: ""
                    if (trySend(RssiSample(System.currentTimeMillis(), rssi, rawTime)).isFailure) return@launch
                }
            } catch (_: Throwable) {
                // 进程被主动销毁 / 读取中断：正常退出路径
            } finally {
                runCatching { process?.destroyForcibly() }
            }
        }

        awaitClose {
            worker.cancel()
            runCatching { process?.destroyForcibly() }
            killRootPid(rootPid)
            rootPid = ""
        }
    }.flowOn(Dispatchers.IO)

    /** 采集固定时长的车辆专属 RSSI 样本（无车时返回空列表，绝不混入手表/耳机）。 */
    suspend fun sampleRssiWindow(durationMs: Long = 3000L): Result<List<Int>> = withContext(Dispatchers.IO) {
        val samples = mutableListOf<Int>()
        try {
            withTimeoutOrNull(durationMs.coerceAtLeast(500L)) {
                observeLiveRssi().collect { sample ->
                    samples.add(sample.rssi)
                    if (samples.size >= 120) return@collect
                }
            }
            Result.success(samples.toList())
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /** 取消实时流时，按真实 PID 清理整个 Root 读取进程树。 */
    private fun killRootPid(pid: String) {
        if (pid.isEmpty() || pid.any { !it.isDigit() }) return
        runCatching {
            RootShell.runBlockingDirect(
                "for c in \$(cat /proc/$pid/task/$pid/children 2>/dev/null); do kill -KILL \$c 2>/dev/null; done\n" +
                    "kill -TERM $pid 2>/dev/null\n" +
                    "kill -KILL $pid 2>/dev/null\n" +
                    "true",
                timeoutSec = 2L
            )
        }
    }

    /** 从带 ===NAME_BEGIN=== / ===NAME_END=== 标记的输出中提取区块。 */
    private fun extractSection(raw: String, name: String): String {
        val begin = "===${name}_BEGIN==="
        val end = "===${name}_END==="
        val b = raw.indexOf(begin)
        if (b < 0) return ""
        var s = raw.indexOf('\n', b)
        if (s < 0) return ""
        s += 1
        val e = raw.indexOf(end, s)
        if (e < 0) return ""
        return raw.substring(s, e).trim('\n', '\r')
    }

    /** config.conf 脱敏：敏感键值统一输出 ***，其余保留便于排障。 */
    /** config.conf 脱敏：敏感键值统一输出 ***，MAC 类只保留末 2 段。 */
    private fun redactConfig(raw: String): String {
        if (raw.isBlank()) return ""
        val sensitiveExact = setOf(
            "KEY", "PASSWORD", "PASS", "PWD", "TOKEN", "SECRET", "SSID", "BSSID",
            "MAC", "IMEI", "SERIAL", "ACCOUNT", "PHONE"
        )
        val sensitiveSuffix = listOf(
            "_KEY", "_PASSWORD", "_PASS", "_PWD", "_TOKEN", "_SECRET", "_SSID",
            "_BSSID", "_MAC", "_IMEI", "_SERIAL", "_ACCOUNT", "_PHONE"
        )
        return raw.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                ""
            } else {
                val idx = trimmed.indexOf('=')
                if (idx <= 0) {
                    sanitizeLog(line)
                } else {
                    val key = trimmed.substring(0, idx).trim()
                    val upper = key.uppercase(Locale.US)
                    val value = trimmed.substring(idx + 1).trim()
                    val sensitive = upper in sensitiveExact ||
                        sensitiveSuffix.any { upper.endsWith(it) } ||
                        upper.contains("WIFI_PASS")
                    when {
                        upper.contains("SSID") -> "$key=***"
                        upper.contains("MAC") -> "$key=${maskMacValue(value)}"
                        sensitive -> "$key=***"
                        else -> sanitizeLog("$key=$value")
                    }
                }
            }
        }
    }

    private val macColonRegex = Regex("(?i)\\b[0-9a-f]{2}(?::[0-9a-f]{2}){5}\\b")
    private val macDashRegex = Regex("(?i)\\b[0-9a-f]{2}(?:-[0-9a-f]{2}){5}\\b")
    private val ipv4Regex = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")
    private val phoneRegex = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val ssidValueRegex = Regex("(?i)\\bssid\\s*[:=]\\s*\\\"?[^\\s\\\",;]+\\\"?")
    private val wifiNameRegex = Regex("(?i)\\b(?:wifi|wlan)[_\\s-]*(?:name|ssid)\\s*[:=]\\s*\\\"?[^\\s\\\",;]+\\\"?")

    /** MAC 仅保留末 2 段，例如 **:**:**:**:**:AA:BB 。 */
    private fun maskMacValue(value: String): String {
        val sep = if (value.contains('-')) "-" else ":"
        val parts = value.split(':', '-').filter { it.isNotBlank() }
        if (parts.size < 6) return "***"
        val masked = List(parts.size - 2) { "**" } + parts.takeLast(2)
        return masked.joinToString(sep)
    }

    /** 历史日志的 MAC / BSSID 保留末 2 段，其余位抹除。 */
    private fun maskMacs(text: String): String {
        var out = macColonRegex.replace(text) { maskMacValue(it.value) }
        out = macDashRegex.replace(out) { maskMacValue(it.value) }
        return out
    }

    /**
     * 结构化日志脱敏（P1-27）：
     * - MAC/BSSID 仅保留末 2 段；
     * - SSID / Wi-Fi 名称统一 ***，不输出明文；
     * - IPv4 / 手机号替换为占位符。
     */
    private fun sanitizeLog(raw: String): String {
        if (raw.isBlank()) return ""
        var out = maskMacs(raw)
        out = ssidValueRegex.replace(out, "SSID=\"***\"")
        out = wifiNameRegex.replace(out, "WIFI_SSID=\"***\"")
        out = ipv4Regex.replace(out, "[IP]")
        out = phoneRegex.replace(out, "1**********")
        return out
    }
}
