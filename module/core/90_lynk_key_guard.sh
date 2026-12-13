#!/system/bin/sh
# 领克 08 蓝牙钥匙 Wi-Fi 围栏守护脚本 v12.0（通用 Root 模块版）
#
# 由真我 GT8 / ColorOS 专机版 v11.8 通用化而来，完整保留：
#   - flock 单例与操作临界区
#   - 绝不手写 cgroup.freeze=1，仅启动时一次性解冻迁移
#   - USR1 秒唤醒
#   - dumpsys bluetooth_manager 直接流式管道解析，规避 E2BIG
#   - 外出态 25s 冷却 BROADCAST_TRIGGER 心跳兜底
#   - 仅锁 :dkservice oom_score_adj=-800
# 新增：
#   - common.sh / probe.env / ROM 适配器动态加载
#   - 动态 UID 与动态 cgroup.freeze 路径
#   - home_ssids.conf 为空时默认 OUTSIDE_ACTIVE，不卡死
#   - Magisk / KernelSU / APatch 通用
#
# 配置：/data/adb/lynk_key/config.conf & home_ssids.conf
# 一键暂停：touch /data/adb/lynk_key/paused

SELF_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd)
if [ -z "${MODDIR:-}" ]; then
  case "$SELF_DIR" in
    */core) MODDIR="${SELF_DIR%/core}" ;;
    *) MODDIR="$SELF_DIR" ;;
  esac
fi
export MODDIR

# shellcheck disable=SC1091
. "$MODDIR/lib/common.sh" 2>/dev/null || {
  echo "FATAL: common.sh not found under $MODDIR/lib" >&2
  exit 1
}

BASE_DIR="${BASE_DIR:-/data/adb/lynk_key}"
CONF_FILE="$BASE_DIR/config.conf"
SSID_FILE="$BASE_DIR/home_ssids.conf"
PAUSE_FILE="$BASE_DIR/paused"
PID_FILE="$BASE_DIR/guard.pid"
SINGLETON_LOCK="$BASE_DIR/.guard.flock"
OP_LOCK_FILE="$BASE_DIR/.op.flock"
MANUAL_STATE_FILE="$BASE_DIR/.manual_state"
HOLD_PID_FILE="$BASE_DIR/hans_hold.pid"
HOLD_LOG_FILE="$BASE_DIR/hans_hold.log"
LOG_FILE="$BASE_DIR/guard.log"
STATE_FILE="$BASE_DIR/state"
PROBE_ENV_FILE="$BASE_DIR/probe.env"
GUARD_HEARTBEAT_FILE="$BASE_DIR/.guard_heartbeat"

mkdir -p "$BASE_DIR" 2>/dev/null

if [ ! -r "$PROBE_ENV_FILE" ] && [ -r "$MODDIR/lib/probe.sh" ]; then
  sh "$MODDIR/lib/probe.sh" >/dev/null 2>&1
fi
if [ -r "$PROBE_ENV_FILE" ]; then
  # shellcheck disable=SC1090
  . "$PROBE_ENV_FILE"
fi
ROM_FAMILY="${ROM_FAMILY:-aosp}"
if [ -r "$MODDIR/adapters/rom_${ROM_FAMILY}.sh" ]; then
  # shellcheck disable=SC1090
  . "$MODDIR/adapters/rom_${ROM_FAMILY}.sh"
else
  # shellcheck disable=SC1091
  . "$MODDIR/adapters/rom_aosp.sh"
fi

trap ':' USR1

log() {
  echo "$(date '+%F %T') $1" >> "$LOG_FILE" 2>/dev/null
  lines=$(wc -l < "$LOG_FILE" 2>/dev/null)
  if [ -n "$lines" ] && [ "$lines" -gt 350 ]; then
    _ltmp=$(mktemp "$LOG_FILE.tmp.XXXXXX" 2>/dev/null || printf '%s' "$LOG_FILE.tmp.$$")
    tail -n 200 "$LOG_FILE" > "$_ltmp" 2>/dev/null && mv -f "$_ltmp" "$LOG_FILE" 2>/dev/null
  fi
}

_claim_singleton() {
  if [ -f "$PID_FILE" ]; then
    old_pid=$(cat "$PID_FILE" 2>/dev/null)
    if pid_matches "$old_pid" "90_lynk_key_guard.sh" && [ "$old_pid" != "$MY_PID" ]; then
      return 1
    fi
  fi
  atomic_write "$PID_FILE" "$MY_PID"
}

MY_PID="$$"
run_with_lock "$SINGLETON_LOCK" 3 _claim_singleton || exit 0

# 取得单例后立即重置为 INIT，避免 92 读到重启前残留的 OUTSIDE_ACTIVE
atomic_write "$STATE_FILE" "INIT"

until [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ]; do
  sleep 5
done

uptime_sec=$(awk '{print int($1)}' /proc/uptime 2>/dev/null)
if [ -n "$uptime_sec" ] && [ "$uptime_sec" -lt 90 ]; then
  sleep 25
fi

# 开机早期若 probe.sh 因 logd 未就绪把 btm_acl 标为 unsupported，此处静默补探测一次（零常驻开销）
if [ -r "$MODDIR/lib/probe.sh" ]; then
  _cur_btm_st=""
  if [ -r "$PROBE_ENV_FILE" ]; then
    _cur_btm_st=$(sed -n "s/^BTM_ACL_STATUS='*\([^']*\)'*$/\1/p" "$PROBE_ENV_FILE" 2>/dev/null | head -n 1)
  fi
  if [ -z "$_cur_btm_st" ] || [ "$_cur_btm_st" = "unsupported" ]; then
    ensure_btm_acl_logtag >/dev/null 2>&1 || true
    sh "$MODDIR/lib/probe.sh" >/dev/null 2>&1 && log "deferred probe refreshed after boot settle"
  fi
fi

# 在同一 op.flock 临界区内同步更新 state 与 .manual_state 新代次
_publish_scene_and_invalidate() {
  _new_scene="$1"
  _tag="$2"
  _now_t=$(date +%s)
  _cur_seq=0
  if [ -f "$MANUAL_STATE_FILE" ]; then
    read -r _ms _mt _mq _msrc < "$MANUAL_STATE_FILE" 2>/dev/null
    case "$_mq" in
      ''|*[!0-9]*) _cur_seq=0 ;;
      *) _cur_seq="$_mq" ;;
    esac
  fi
  _next=$((_cur_seq + 1))
  _mtmp=$(mktemp "$MANUAL_STATE_FILE.tmp.XXXXXX" 2>/dev/null || printf '%s' "$MANUAL_STATE_FILE.tmp.$$")
  _stmp=$(mktemp "$STATE_FILE.tmp.XXXXXX" 2>/dev/null || printf '%s' "$STATE_FILE.tmp.$$")
  if printf '%s %s %s guard\n' "$_tag" "$_now_t" "$_next" > "$_mtmp" 2>/dev/null \
    && mv -f "$_mtmp" "$MANUAL_STATE_FILE" 2>/dev/null \
    && printf '%s\n' "$_new_scene" > "$_stmp" 2>/dev/null \
    && mv -f "$_stmp" "$STATE_FILE" 2>/dev/null; then
    return 0
  fi
  rm -f "$_mtmp" "$_stmp" 2>/dev/null
  return 1
}

publish_scene_locked() {
  run_with_lock "$OP_LOCK_FILE" 3 _publish_scene_and_invalidate "$1" "$2"
}

load_conf() {
  load_common_defaults
  if [ -f "$CONF_FILE" ]; then
    load_config_safe "$CONF_FILE" >/dev/null 2>&1 || true
  fi
  case "$HOME_WIFI_FENCE_ENABLED" in
    1|true|on|yes) HOME_WIFI_FENCE_ENABLED=1 ;;
    *) HOME_WIFI_FENCE_ENABLED=0 ;;
  esac
}

home_fence_active() {
  [ "$HOME_WIFI_FENCE_ENABLED" = "1" ] || return 1
  has_home_ssids
}

# ---------- Hans hold / wake 适配层 ----------
start_hans_hold() {
  adapter_hold_start "$PKG" "$(get_lynk_uid)"
}

stop_hans_hold() {
  adapter_hold_stop "$PKG" "$(get_lynk_uid)" "${1:-}"
}

is_hans_hold_alive() {
  adapter_hold_is_alive "$PKG" "$(get_lynk_uid)"
}

wake_lynk_if_frozen() {
  adapter_wake_if_frozen "$PKG" "$(get_lynk_uid)"
}

# ---------- 蓝牙状态解析（全部直接流式管道，防 E2BIG） ----------
# 0=领克已连接；1=见到完整 GATT 区块且领克未连接；2=dumpsys失败/截断/未知
check_lynk_gatt_state() {
  check_lynk_gatt_state_common "$PKG"
}

is_car_ble_recently_active() {
  check_lynk_gatt_state
  _gs=$?
  if [ "$_gs" -eq 0 ]; then
    return 0
  fi
  if [ "$_gs" -eq 2 ]; then
    _now_ep=$(date +%s)
    _last_ep=$(logcat -d -t 20 -v epoch -s btm_acl:D 2>/dev/null | grep "btm_read_rssi_complete" | tail -n 1 | awk '{print int($1)}')
    if [ -n "$_last_ep" ]; then
      _diff=$((_now_ep - _last_ep))
      if [ "$_diff" -ge -2 ] && [ "$_diff" -le 15 ]; then
        return 0
      fi
    fi
  fi
  return 1
}

has_active_lynk_scanner() {
  _scan_pkg="$PKG"
  dumpsys bluetooth_manager 2>/dev/null | awk -v pkg="$_scan_pkg" '
    /^Registered App/ { in_reg = 1; next }
    in_reg && /^  Scanner:/ { in_scan = 1; next }
    in_scan && /^  (Client|Server):/ { in_scan = 0; in_reg = 0; next }
    in_scan && index($0, pkg) > 0 { found = 1; exit 0 }
    END { exit(found ? 0 : 1) }
  '
}

is_scan_alarm_healthy() {
  dumpsys alarm 2>/dev/null | awk '
    /ELAPSED_WAKEUP #/ && /geely\.snc\.ka\.BROADCAST_TRIGGER/ {
      found = 1; in_blk = 1; lines = 0; next
    }
    in_blk {
      lines++
      if ($0 ~ /adjustment=/ && $0 !~ /adjustment=--/) { delayed = 1 }
      if ($0 ~ /whenElapsed=\+[0-9]+[mh]/) { delayed = 1 }
      if (lines >= 6) { in_blk = 0 }
    }
    END { exit((found && !delayed) ? 0 : 1) }
  '
}

wake_ble_scan() {
  start_hans_hold
  if [ "$(get_lynk_freeze 2>/dev/null)" = "1" ]; then
    wake_lynk_if_frozen
  fi
  am broadcast --user 0 -a "geely.snc.ka.BROADCAST_TRIGGER" -p "$PKG" -f 0x01000010 >/dev/null 2>&1
  sleep 2
  if has_active_lynk_scanner; then
    protect_lynk_oom
    return 0
  fi
  kick_dk_start
  return 0
}

kick_dk_start() {
  start_hans_hold
  if [ "$(get_lynk_freeze 2>/dev/null)" = "1" ]; then
    wake_lynk_if_frozen
  fi
  am start-foreground-service -n "$SVC" -a "$SVC_ACTION" >/dev/null 2>&1 \
    || am startservice -n "$SVC" -a "$SVC_ACTION" >/dev/null 2>&1
  sleep 1
  protect_lynk_oom
}

get_wifi_ssid() {
  ssid=$(cmd wifi status 2>/dev/null | grep -m 1 'WifiInfo:' | sed -n 's/.*SSID: "\([^"]*\)".*/\1/p')
  if [ -n "$ssid" ] && [ "$ssid" != "<unknown ssid>" ]; then
    printf '%s' "$ssid"
    return
  fi
  line=$(dumpsys wifi 2>/dev/null | grep "mWifiInfo SSID:" | head -n 1)
  case "$line" in
    *"Supplicant state: COMPLETED"*)
      ssid=$(printf '%s\n' "$line" | sed -n 's/.*mWifiInfo SSID: "\([^"]*\)".*/\1/p')
      if [ -n "$ssid" ] && [ "$ssid" != "<unknown ssid>" ]; then
        printf '%s' "$ssid"
      fi
      ;;
  esac
}

is_home_ssid() {
  target="$1"
  [ -z "$target" ] && return 1
  [ ! -f "$SSID_FILE" ] && return 1
  while IFS= read -r raw || [ -n "$raw" ]; do
    item=$(printf '%s' "$raw" | sed 's/\r$//; s/^[[:space:]]*//; s/[[:space:]]*$//')
    [ -z "$item" ] && continue
    case "$item" in
      \#*) continue ;;
    esac
    if [ "$item" = "$target" ]; then
      return 0
    fi
  done < "$SSID_FILE"
  return 1
}

is_lynk_foreground() {
  dumpsys activity activities 2>/dev/null | grep -E "mResumedActivity|topResumedActivity" | grep -q "$PKG"
}

is_bt_enabled() {
  [ "$(settings get global bluetooth_on 2>/dev/null)" = "1" ]
}

has_other_bt_connected() {
  dumpsys bluetooth_manager 2>/dev/null | grep -qE "ConnectionState: STATE_CONNECTED|mConnectionState: 2|State: Connected|mActiveDevice: [0-9A-Fa-f]{2}:"
}

harden_perms() {
  _hp_uid=$(get_lynk_uid)
  ensure_btm_acl_logtag
  adapter_harden_perms "$PKG" "$_hp_uid"
  pm grant "$PKG" android.permission.ACCESS_BACKGROUND_LOCATION >/dev/null 2>&1
  pm grant "$PKG" android.permission.BLUETOOTH_SCAN >/dev/null 2>&1
  pm grant "$PKG" android.permission.BLUETOOTH_CONNECT >/dev/null 2>&1
  cmd appops set "$PKG" FINE_LOCATION allow >/dev/null 2>&1
  cmd appops set "$PKG" COARSE_LOCATION allow >/dev/null 2>&1
  cmd appops set "$PKG" BLUETOOTH_SCAN allow >/dev/null 2>&1
  cmd appops set "$PKG" BLUETOOTH_CONNECT allow >/dev/null 2>&1
  cmd appops set "$PKG" BLUETOOTH_ADVERTISE allow >/dev/null 2>&1
}

signal_autokey_usr1() {
  _akp=$(cat "$BASE_DIR/autokey.pid" 2>/dev/null)
  if pid_matches "$_akp" "92_lynk_autokey_guard.sh"; then
    kill -USR1 "$_akp" 2>/dev/null || true
  fi
}

enter_outside_mode() {
  reason="$1"
  unfreeze_lynk_cgroup >/dev/null 2>&1
  ensure_btm_acl_logtag
  start_hans_hold

  if [ "$AUTO_BT_ON_OUTSIDE" = "1" ] && ! is_bt_enabled; then
    cmd bluetooth_manager enable >/dev/null 2>&1
    sleep 2
    log "auto enabled Bluetooth (reason=$reason)"
  fi

  kick_dk_start
  protect_lynk_oom
  last_kick_ts=$(date +%s)

  log "OUTSIDE_ACTIVE ($reason)"
  atomic_write "$STATE_FILE" "OUTSIDE_ACTIVE"
  signal_autokey_usr1
  harden_perms &
}

enter_home_sleep() {
  ssid="$1"
  if is_lynk_foreground; then
    log "skip HOME_SLEEP: Lynk App is in foreground (ssid=$ssid)"
    return 1
  fi

  if ! publish_scene_locked "HOME_SLEEP" "HOME"; then
    log "WARN: failed to atomically publish HOME_SLEEP under op lock"
    return 1
  fi
  signal_autokey_usr1

  release_lynk_oom
  stop_hans_hold
  dumpsys deviceidle whitelist -"$PKG" >/dev/null 2>&1

  if [ "$AUTO_BT_OFF_AT_HOME" = "1" ] && is_bt_enabled; then
    if has_other_bt_connected; then
      log "HOME_SLEEP (ssid=$ssid): released OOM & hold (system auto-freeze), kept Bluetooth ON (device connected)"
    else
      cmd bluetooth_manager disable >/dev/null 2>&1
      log "HOME_SLEEP (ssid=$ssid): released OOM & hold (system auto-freeze), auto disabled Bluetooth"
    fi
  else
    log "HOME_SLEEP (ssid=$ssid): released OOM & hold (system auto-freeze)"
  fi
  return 0
}

trap '[ -n "$sleep_pid" ] && kill "$sleep_pid" 2>/dev/null; release_lynk_oom; stop_hans_hold; exit 0' INT TERM

state="INIT"
was_paused=0
home_since_ts=0
outside_ticks=0
last_kick_ts=0
idle_sweep_ticks=0

load_conf
ensure_btm_acl_logtag
if [ "$(get_lynk_freeze 2>/dev/null)" = "1" ]; then
  unfreeze_lynk_cgroup >/dev/null 2>&1
  wake_lynk_if_frozen >/dev/null 2>&1
  log "startup migration: cleared legacy manual cgroup.freeze=1"
fi
log "guard $(module_version) started (pid=$$, rom=$ROM_FAMILY, adapter=$(adapter_name), fence=$HOME_WIFI_FENCE_ENABLED, uid=$(get_lynk_uid))"

while true; do
  load_conf
  now_hb=$(date +%s)
  atomic_write "$GUARD_HEARTBEAT_FILE" "$now_hb $state $$"

  if [ -f "$PAUSE_FILE" ] || ! pm path "$PKG" >/dev/null 2>&1; then
    if [ "$was_paused" != "1" ]; then
      if publish_scene_locked "PAUSED" "PAUSED"; then
        signal_autokey_usr1
        release_lynk_oom
        stop_hans_hold force
        dumpsys deviceidle whitelist -"$PKG" >/dev/null 2>&1
        was_paused=1
        state="PAUSED"
        idle_sweep_ticks=0
        log "guard paused (released OOM & stopped hold; system auto-freeze)"
      else
        log "WARN: failed to atomically publish PAUSED under op lock"
      fi
    elif [ -f "$HOLD_PID_FILE" ]; then
      stop_hans_hold
      idle_sweep_ticks=0
    else
      idle_sweep_ticks=$((idle_sweep_ticks + 1))
      if [ "$idle_sweep_ticks" -ge 15 ]; then
        idle_sweep_ticks=0
        _orphans=$(adapter_hold_find_pids "$PKG" 2>/dev/null)
        if [ -n "$_orphans" ]; then
          stop_hans_hold force
        fi
      fi
    fi
    if [ ! -f "$PAUSE_FILE" ]; then
      # 目标领克 App 未安装时放慢轮询至 60s（仍小于 120s 心跳过期阈值），减少 Binder IPC 唤醒
      sleep_interruptible 60
    else
      sleep_interruptible "$POLL_INTERVAL"
    fi
    continue
  fi

  if [ "$was_paused" = "1" ]; then
    was_paused=0
    state="INIT"
    home_since_ts=0
    idle_sweep_ticks=0
    unfreeze_lynk_cgroup >/dev/null 2>&1
    log "guard resumed from pause -> re-evaluating scene immediately"
  fi

  cur_ssid=$(get_wifi_ssid)
  now_ts=$(date +%s)

  if home_fence_active && is_home_ssid "$cur_ssid"; then
    outside_ticks=0
    if [ "$state" != "HOME_SLEEP" ]; then
      if [ "$state" = "INIT" ]; then
        if enter_home_sleep "$cur_ssid"; then
          state="HOME_SLEEP"
          home_since_ts=0
          idle_sweep_ticks=0
        fi
      else
        if [ "$home_since_ts" -eq 0 ]; then
          home_since_ts="$now_ts"
        fi
        if [ $((now_ts - home_since_ts)) -ge "$HOME_SLEEP_DELAY_SEC" ]; then
          if enter_home_sleep "$cur_ssid"; then
            state="HOME_SLEEP"
            home_since_ts=0
            idle_sweep_ticks=0
          fi
        fi
      fi
    else
      if [ -f "$HOLD_PID_FILE" ] && ! is_lynk_foreground; then
        stop_hans_hold
        idle_sweep_ticks=0
      elif ! is_lynk_foreground; then
        idle_sweep_ticks=$((idle_sweep_ticks + 1))
        if [ "$idle_sweep_ticks" -ge 15 ]; then
          idle_sweep_ticks=0
          _orphans=$(adapter_hold_find_pids "$PKG" 2>/dev/null)
          if [ -n "$_orphans" ]; then
            stop_hans_hold force
          fi
        fi
      fi
    fi
  else
    home_since_ts=0
    idle_sweep_ticks=0
    if [ "$state" != "OUTSIDE_ACTIVE" ]; then
      if ! home_fence_active; then
        reason="wifi_fence_disabled_or_empty"
      else
        reason="mobile_or_no_wifi"
        [ -n "$cur_ssid" ] && reason="wifi=$cur_ssid"
      fi
      enter_outside_mode "$reason"
      state="OUTSIDE_ACTIVE"
      outside_ticks=0
    else
      is_hans_hold_alive
      if [ $? -eq 1 ]; then
        start_hans_hold
      fi
      protect_lynk_oom

      if [ "$(get_lynk_freeze 2>/dev/null)" = "1" ]; then
        wake_lynk_if_frozen
        log "unfroze Lynk via adapter wake fallback"
        emit_health_alert "领克uwb 护航告警" "外出态检测到领克进程被系统冻结，已自动兜底解冻"
      fi

      if is_bt_enabled; then
        if ! pidof "$PKG:dkservice" >/dev/null 2>&1; then
          if [ $((now_ts - last_kick_ts)) -ge 10 ]; then
            kick_dk_start
            last_kick_ts="$now_ts"
            log "restarted dead :dkservice via DK_START"
            emit_health_alert "领克uwb 护航告警" "外出态检测到 :dkservice 意外退出，已自动拉起复活"
          fi
        elif [ $((now_ts - last_kick_ts)) -ge 25 ]; then
          if ! is_car_ble_recently_active && ! has_active_lynk_scanner && ! is_scan_alarm_healthy; then
            wake_ble_scan
            last_kick_ts="$now_ts"
            log "recovered delayed/missing BLE scan via BROADCAST_TRIGGER"
          fi
        fi
      fi

      outside_ticks=$((outside_ticks + 1))
      if [ "$outside_ticks" -ge "$OUTSIDE_RECHECK_TICKS" ]; then
        harden_perms
        outside_ticks=0
      fi
    fi
  fi

  sleep_interruptible "$POLL_INTERVAL"
done
