#!/system/bin/sh
# 领克 08 息屏长按音量键盲操纯解/闭锁守护脚本 v11.0（通用 Root 模块版）
#
# 由真我 GT8 专机版 v10.4 通用化：
#   - 完整保留 flock、四段 .manual_state、直接流式 GATT 统计、媒体出声防误触
#   - 音量键节点全部来自 probe.env，兼容“同节点”与“双节点”两种硬件
#   - VOLKEY_ENABLED=0（默认）时待机休眠不启 getevent，0 耗电
#   - 收到 USR1 或配置热重载变为 1 时动态拉起监听
#
# 配置：/data/adb/lynk_key/config.conf
# 暂停：touch /data/adb/lynk_key/volkey.paused（或 paused）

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
PAUSE_ALL="$BASE_DIR/paused"
PAUSE_VK="$BASE_DIR/volkey.paused"
STATE_FILE="$BASE_DIR/state"
MANUAL_STATE_FILE="$BASE_DIR/.manual_state"
OP_LOCK_FILE="$BASE_DIR/.op.flock"
EVENTS_LOCK_FILE="$BASE_DIR/.events.flock"
PID_FILE="$BASE_DIR/volkey.pid"
SINGLETON_LOCK="$BASE_DIR/.volkey.flock"
EV_UP_PID_FILE="$BASE_DIR/.volkey_ev_up.pid"
EV_DN_PID_FILE="$BASE_DIR/.volkey_ev_dn.pid"
EV_BOTH_PID_FILE="$BASE_DIR/.volkey_ev_both.pid"
LOG_FILE="$BASE_DIR/volkey.log"
PROBE_ENV_FILE="$BASE_DIR/probe.env"
HOLD_UP_FLAG="$BASE_DIR/.volup_down"
HOLD_DN_FLAG="$BASE_DIR/.voldown_down"
LAST_TS_FILE="$BASE_DIR/.volkey_last_ts"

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

VOLUP_DEV="${VOLUP_DEV:-}"
VOLDN_DEV="${VOLDN_DEV:-}"

log() {
  echo "$(date '+%F %T') $1" >> "$LOG_FILE" 2>/dev/null
  lines=$(wc -l < "$LOG_FILE" 2>/dev/null)
  if [ -n "$lines" ] && [ "$lines" -gt 300 ]; then
    _ltmp=$(mktemp "$LOG_FILE.tmp.XXXXXX" 2>/dev/null || printf '%s' "$LOG_FILE.tmp.$$")
    tail -n 150 "$LOG_FILE" > "$_ltmp" 2>/dev/null && mv -f "$_ltmp" "$LOG_FILE" 2>/dev/null
  fi
}

_claim_singleton() {
  if [ -f "$PID_FILE" ]; then
    old_pid=$(cat "$PID_FILE" 2>/dev/null)
    if pid_matches "$old_pid" "91_lynk_volkey_guard.sh" && [ "$old_pid" != "$MY_PID" ]; then
      return 1
    fi
  fi
  atomic_write "$PID_FILE" "$MY_PID"
}

cfg_reload_requested=0
trap 'cfg_reload_requested=1; [ -n "$sleep_pid" ] && kill "$sleep_pid" 2>/dev/null' USR1

MY_PID="$$"
run_with_lock "$SINGLETON_LOCK" 3 _claim_singleton || exit 0

until [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ]; do
  sleep 5
done

uptime_sec=$(awk '{print int($1)}' /proc/uptime 2>/dev/null)
if [ -n "$uptime_sec" ] && [ "$uptime_sec" -lt 90 ]; then
  sleep 20
fi

_append_volkey_event() {
  ev_file="$BASE_DIR/events.jsonl"
  echo "{\"ts\":${1},\"time\":\"${2}\",\"source\":\"volkey\",\"action\":\"${3}\",\"woke\":${4}}" >> "$ev_file"
  ev_lines=$(wc -l < "$ev_file" 2>/dev/null)
  if [ -n "$ev_lines" ] && [ "$ev_lines" -gt 600 ]; then
    _etmp=$(mktemp "$ev_file.tmp.XXXXXX" 2>/dev/null || printf '%s' "$ev_file.tmp.$$")
    tail -n 500 "$ev_file" > "$_etmp" && mv -f "$_etmp" "$ev_file" 2>/dev/null
  fi
}

emit_volkey_event() {
  ev_action="$1"
  ev_woke="$2"
  (
    ev_ts=$(date +%s)
    ev_time=$(date '+%F %T')
    run_with_lock "$EVENTS_LOCK_FILE" 3 _append_volkey_event "$ev_ts" "$ev_time" "$ev_action" "$ev_woke"
    am broadcast --user 0 -a "com.lynk.uwb.ACTION_KEY_EVENT" -p "com.lynk.uwb" \
      --es source "volkey" --es action "$ev_action" --ei woke "$ev_woke" --el ts "$ev_ts" >/dev/null 2>&1
  ) &
}

load_conf() {
  load_common_defaults
  if [ -f "$CONF_FILE" ]; then
    load_config_safe "$CONF_FILE" >/dev/null 2>&1 || true
  fi
  case "$VOLKEY_ENABLED" in
    1|true|on|yes) VOLKEY_ENABLED=1 ;;
    *) VOLKEY_ENABLED=0 ;;
  esac
}

volkey_scene_allowed() {
  [ "$(cat "$STATE_FILE" 2>/dev/null)" = "OUTSIDE_ACTIVE" ]
}

wake_lynk_if_frozen() {
  adapter_wake_if_frozen "$PKG" "$(get_lynk_uid)"
}

is_screen_off_or_locked() {
  wake=$(dumpsys power 2>/dev/null | grep "mWakefulness=" | head -n 1)
  case "$wake" in
    *Awake*)
      if dumpsys window policy 2>/dev/null | grep -q "showing=true"; then
        return 0
      fi
      return 1
      ;;
    *)
      return 0
      ;;
  esac
}

is_media_or_call_active() {
  if dumpsys telephony.registry 2>/dev/null | grep -qE "mCallState=[12]"; then
    return 0
  fi
  if dumpsys audio 2>/dev/null | grep "AudioPlaybackConfiguration" | grep "state:started" | grep -q "mutedState:none"; then
    return 0
  fi
  return 1
}

is_car_ble_connected() {
  [ "$(settings get global bluetooth_on 2>/dev/null)" = "1" ] || return 1
  pidof "$PKG:dkservice" >/dev/null 2>&1 || return 1

  # 单次流式管道同时核验领克 GATT 连接与经典蓝牙 MAC，避免 E2BIG
  dumpsys bluetooth_manager 2>/dev/null | awk -v mac="$CAR_CLASSIC_MAC" -v pkg="$PKG" '
    BEGIN {
      mac_l = tolower(mac)
      p = pkg
      gsub(/\./, "\\.", p)
      pkg_re = "^  " p "([[:space:]]|$)"
      header = 0
    }
    /BluetoothManagerService|GattService|GATT Client Map|GATT Server Map|^GATT[[:space:]]*$/ { header = 1 }
    $0 ~ pkg_re { in_blk = 1; target_seen = 1; next }
    in_blk && (/^[[:space:]]*$/ || /^[^[:space:]]/ || /^  [a-zA-Z0-9_]+\.[a-zA-Z0-9_.]+([[:space:]]|$)/ || /^  (Client|Server|Scanner|Advertise):/) {
      in_blk = 0
      next
    }
    in_blk && /^  Connections:[[:space:]]*[1-9]/ { found = 1; exit 0 }
    in_blk && /^  Connections:[[:space:]]*0([[:space:]]|$)/ { in_blk = 0; next }
    mac_l != "" && index(tolower($0), mac_l) > 0 {
      if ($0 ~ /Connected/ && $0 !~ /NotConnected/) { classic_ok = 1 }
      if ($0 ~ /NotConnected/) { classic_not = 1 }
    }
    END { exit((header && (found || (classic_ok && !classic_not))) ? 0 : 1) }
  '
}

vib_unlock() {
  ms="$1"
  [ -z "$ms" ] && ms=75
  [ "$ms" -le 0 ] 2>/dev/null && return
  cmd vibrator_manager synced oneshot "$ms" >/dev/null 2>&1
}

vib_lock() {
  ms="$1"
  [ -z "$ms" ] && ms=70
  [ "$ms" -le 0 ] 2>/dev/null && return
  cmd vibrator_manager synced oneshot "$ms" >/dev/null 2>&1
  sleep_us 140000
  cmd vibrator_manager synced oneshot "$ms" >/dev/null 2>&1
}

_write_manual_atomic() {
  _mtmp=$(mktemp "$MANUAL_STATE_FILE.tmp.XXXXXX" 2>/dev/null || printf '%s' "$MANUAL_STATE_FILE.tmp.$$")
  if printf '%s %s %s volkey\n' "$1" "$2" "$3" > "$_mtmp" 2>/dev/null && mv -f "$_mtmp" "$MANUAL_STATE_FILE" 2>/dev/null; then
    return 0
  fi
  rm -f "$_mtmp" 2>/dev/null
  return 1
}

_do_volkey_op_locked() {
  _mode="$1"
  _cmd_val="$2"
  _state_word="$3"
  _seq_out="$4"

  if [ -f "$PAUSE_ALL" ] || [ -f "$PAUSE_VK" ] || temp_pause_active; then
    return 10
  fi
  load_conf
  [ "$VOLKEY_ENABLED" = "1" ] || return 18
  volkey_scene_allowed || return 10

  _now_ts=$(date +%s)
  _last_ts=$(cat "$LAST_TS_FILE" 2>/dev/null)
  [ -z "$_last_ts" ] && _last_ts=0
  if [ $((_now_ts - _last_ts)) -ge 0 ] && [ $((_now_ts - _last_ts)) -lt "$VOLKEY_COOLDOWN_SEC" ]; then
    return 11
  fi

  _cur_seq=0
  if [ -f "$MANUAL_STATE_FILE" ]; then
    read -r _ms _mt _mq _msrc < "$MANUAL_STATE_FILE" 2>/dev/null
    case "$_mq" in
      ''|*[!0-9]*) _cur_seq=0 ;;
      *) _cur_seq="$_mq" ;;
    esac
  fi
  _next=$((_cur_seq + 1))

  # 先落盘 PENDING 代次以立即作废任何旧补发，写盘失败绝不广播
  if ! _write_manual_atomic "PENDING_${_state_word}" "$_now_ts" "$_next"; then
    return 12
  fi

  if am broadcast --user 0 -a "$DK_CTRL_ACTION" -f 0x10000010 --ei "$DK_CTRL_EXTRA_KEY" "$_cmd_val" >/dev/null 2>&1; then
    echo "$_now_ts" > "$LAST_TS_FILE"
    if _write_manual_atomic "$_state_word" "$_now_ts" "$_next"; then
      printf '%s\n' "$_next" > "$_seq_out"
      return 0
    fi
    return 13
  else
    _write_manual_atomic "FAILED_${_state_word}" "$_now_ts" "$_next" >/dev/null 2>&1
    return 14
  fi
}

trigger_dk_ctrl() {
  mode="$1"
  load_conf

  if [ "$VOLKEY_ENABLED" != "1" ]; then
    rm -f "$HOLD_UP_FLAG" "$HOLD_DN_FLAG"
    log "skip($mode): VOLKEY_ENABLED=0 (pending key task cancelled)"
    return
  fi
  if [ -f "$PAUSE_ALL" ] || [ -f "$PAUSE_VK" ] || temp_pause_active; then
    return
  fi

  if ! volkey_scene_allowed; then
    log "skip($mode): scene=$(cat "$STATE_FILE" 2>/dev/null) not OUTSIDE_ACTIVE"
    return
  fi

  if ! is_screen_off_or_locked; then
    return
  fi

  if is_media_or_call_active; then
    log "skip($mode): media or call active"
    return
  fi

  if [ "$REQUIRE_CAR_NEARBY" = "1" ]; then
    if ! is_car_ble_connected; then
      if [ "$(settings get global bluetooth_on 2>/dev/null)" = "1" ]; then
        wake_lynk_if_frozen >/dev/null 2>&1
        am start-foreground-service -n "$SVC" -a "$SVC_ACTION" >/dev/null 2>&1 &
        log "blocked($mode): car BLE not connected (kicked DK_START scan)"
      else
        log "blocked($mode): car BLE not connected (BT off)"
      fi
      return
    fi
  elif ! pidof "$PKG:dkservice" >/dev/null 2>&1; then
    log "blocked($mode): dkservice not running"
    return
  fi

  woke=0
  if wake_lynk_if_frozen; then
    woke=1
  fi

  if [ "$mode" = "unlock" ]; then
    cmd_val="$DK_CMD_UNLOCK"
    state_word="UNLOCKED"
  else
    cmd_val="$DK_CMD_LOCK"
    state_word="LOCKED"
  fi

  _seq_tmp=$(mktemp "$BASE_DIR/.vk_seq.XXXXXX" 2>/dev/null || printf '%s' "$BASE_DIR/.vk_seq.$$")
  run_with_lock "$OP_LOCK_FILE" 3 _do_volkey_op_locked "$mode" "$cmd_val" "$state_word" "$_seq_tmp"
  _rc=$?
  _final_seq=$(cat "$_seq_tmp" 2>/dev/null)
  rm -f "$_seq_tmp" 2>/dev/null

  if [ "$_rc" -eq 0 ]; then
    if [ "$mode" = "unlock" ]; then
      vib_unlock "$VIBRATE_UNLOCK_MS" &
    else
      vib_lock "$VIBRATE_LOCK_MS" &
    fi
    log "TRIGGERED($mode): $DK_CTRL_ACTION ($DK_CTRL_EXTRA_KEY=$cmd_val, seq=$_final_seq, hans_woke=$woke)"
    emit_volkey_event "$mode" "$woke"
  elif [ "$_rc" -eq 11 ]; then
    log "skip($mode): cooldown"
  elif [ "$_rc" -ne 10 ]; then
    log "WARN($mode): op failed (rc=$_rc, $DK_CTRL_EXTRA_KEY=$cmd_val)"
  fi
}

# 单个按键按下后的长按判定
_on_key_down() {
  _kd_mode="$1"
  _kd_hold="$2"
  _kd_other="$3"
  if [ -f "$_kd_other" ]; then
    rm -f "$_kd_hold" "$_kd_other"
    return
  fi
  _key_gen=$((_key_gen + 1))
  _kd_token="${_kd_mode}_${_key_gen}_$(date +%s)"
  printf '%s\n' "$_kd_token" > "$_kd_hold"
  (
    load_conf
    sleep_us $((VOLKEY_HOLD_MS * 1000))
    load_conf
    if [ "$VOLKEY_ENABLED" != "1" ] || [ -f "$PAUSE_ALL" ] || [ -f "$PAUSE_VK" ] \
      || temp_pause_active || ! volkey_scene_allowed; then
      rm -f "$_kd_hold" "$_kd_other"
      exit 0
    fi
    if [ -f "$_kd_hold" ] && [ "$(cat "$_kd_hold" 2>/dev/null)" = "$_kd_token" ] && [ ! -f "$_kd_other" ]; then
      rm -f "$_kd_hold"
      trigger_dk_ctrl "$_kd_mode"
    fi
  ) &
}

kill_tracked_getevents() {
  for _pf in "$EV_UP_PID_FILE" "$EV_DN_PID_FILE" "$EV_BOTH_PID_FILE"; do
    if [ -f "$_pf" ]; then
      _ep=$(cat "$_pf" 2>/dev/null)
      if pid_matches "$_ep" "getevent"; then
        kill -9 "$_ep" 2>/dev/null
      fi
      rm -f "$_pf" 2>/dev/null
    fi
  done
  rm -f "$BASE_DIR/.volkey_unlock.fifo" "$BASE_DIR/.volkey_lock.fifo" "$BASE_DIR/.volkey_both.fifo" 2>/dev/null
}

# 同节点：单个 getevent 进程同时分发上/下键
watch_both() {
  _wb_dev="$1"
  _wb_fifo="$BASE_DIR/.volkey_both.fifo"
  _key_gen=0
  while true; do
    rm -f "$_wb_fifo"
    if ! mkfifo "$_wb_fifo" 2>/dev/null || [ ! -p "$_wb_fifo" ]; then
      log "WARN: mkfifo failed for $_wb_fifo, retry in 3s"
      sleep 3
      continue
    fi
    getevent -lt "$_wb_dev" > "$_wb_fifo" 2>/dev/null &
    _wb_ge=$!
    printf '%s\n' "$_wb_ge" > "$EV_BOTH_PID_FILE"
    while IFS= read -r line; do
      case "$line" in
        *KEY_VOLUMEUP*DOWN*) _on_key_down unlock "$HOLD_UP_FLAG" "$HOLD_DN_FLAG" ;;
        *KEY_VOLUMEUP*UP*) rm -f "$HOLD_UP_FLAG" ;;
        *KEY_VOLUMEDOWN*DOWN*) _on_key_down lock "$HOLD_DN_FLAG" "$HOLD_UP_FLAG" ;;
        *KEY_VOLUMEDOWN*UP*) rm -f "$HOLD_DN_FLAG" ;;
      esac
    done < "$_wb_fifo"
    kill -9 "$_wb_ge" 2>/dev/null
    wait "$_wb_ge" 2>/dev/null
    rm -f "$EV_BOTH_PID_FILE" "$_wb_fifo"
    sleep 2
  done
}

# 分节点：每个节点一个 getevent 进程
watch_one() {
  _wo_key="$1"
  _wo_dev="$2"
  _wo_hold="$3"
  _wo_other="$4"
  _wo_mode="$5"
  _wo_pid_file="$6"
  _wo_fifo="$BASE_DIR/.volkey_${_wo_mode}.fifo"
  _key_gen=0
  while true; do
    rm -f "$_wo_fifo"
    if ! mkfifo "$_wo_fifo" 2>/dev/null || [ ! -p "$_wo_fifo" ]; then
      log "WARN($_wo_mode): mkfifo failed for $_wo_fifo, retry in 3s"
      sleep 3
      continue
    fi
    getevent -lt "$_wo_dev" > "$_wo_fifo" 2>/dev/null &
    _wo_ge=$!
    printf '%s\n' "$_wo_ge" > "$_wo_pid_file"
    while IFS= read -r line; do
      case "$line" in
        *"$_wo_key"*"DOWN"*) _on_key_down "$_wo_mode" "$_wo_hold" "$_wo_other" ;;
        *"$_wo_key"*"UP"*) rm -f "$_wo_hold" ;;
      esac
    done < "$_wo_fifo"
    kill -9 "$_wo_ge" 2>/dev/null
    wait "$_wo_ge" 2>/dev/null
    rm -f "$_wo_pid_file" "$_wo_fifo"
    sleep 2
  done
}

WATCH_UP_PID=""
WATCH_DN_PID=""
WATCH_BOTH_PID=""
ACTIVE_MODE=""
ACTIVE_UP_DEV=""
ACTIVE_DN_DEV=""

refresh_volkeys() {
  if [ -r "$PROBE_ENV_FILE" ]; then
    # shellcheck disable=SC1090
    . "$PROBE_ENV_FILE"
  fi
  VOLUP_DEV="${VOLUP_DEV:-}"
  VOLDN_DEV="${VOLDN_DEV:-}"
  if { [ -z "$VOLUP_DEV" ] || [ -z "$VOLDN_DEV" ]; } && [ -r "$MODDIR/lib/probe.sh" ]; then
    _rk_now=$(date +%s)
    if [ $((_rk_now - ${VOLKEY_LAST_PROBE_TS:-0})) -ge 60 ]; then
      VOLKEY_LAST_PROBE_TS="$_rk_now"
      sh "$MODDIR/lib/probe.sh" >/dev/null 2>&1
      [ -r "$PROBE_ENV_FILE" ] && . "$PROBE_ENV_FILE"
      VOLUP_DEV="${VOLUP_DEV:-}"
      VOLDN_DEV="${VOLDN_DEV:-}"
    fi
  fi
  if [ -n "$VOLUP_DEV" ] && [ "$VOLUP_DEV" = "$VOLDN_DEV" ]; then
    VOLKEY_SAME_DEV=1
  else
    VOLKEY_SAME_DEV=0
  fi
}

watchers_alive() {
  case "$ACTIVE_MODE" in
    both)
      [ -n "$WATCH_BOTH_PID" ] && [ -d "/proc/$WATCH_BOTH_PID" ] && return 0
      ;;
    split)
      [ -n "$WATCH_UP_PID" ] && [ -d "/proc/$WATCH_UP_PID" ] \
        && [ -n "$WATCH_DN_PID" ] && [ -d "/proc/$WATCH_DN_PID" ] && return 0
      ;;
  esac
  return 1
}

stop_watchers() {
  [ -n "$WATCH_BOTH_PID" ] && kill "$WATCH_BOTH_PID" 2>/dev/null
  [ -n "$WATCH_UP_PID" ] && kill "$WATCH_UP_PID" 2>/dev/null
  [ -n "$WATCH_DN_PID" ] && kill "$WATCH_DN_PID" 2>/dev/null
  wait "$WATCH_BOTH_PID" 2>/dev/null
  wait "$WATCH_UP_PID" 2>/dev/null
  wait "$WATCH_DN_PID" 2>/dev/null
  kill_tracked_getevents
  rm -f "$HOLD_UP_FLAG" "$HOLD_DN_FLAG" "$BASE_DIR/.volkey_unlock.fifo" "$BASE_DIR/.volkey_lock.fifo" "$BASE_DIR/.volkey_both.fifo"
  WATCH_UP_PID=""
  WATCH_DN_PID=""
  WATCH_BOTH_PID=""
  ACTIVE_MODE=""
  ACTIVE_UP_DEV=""
  ACTIVE_DN_DEV=""
}

start_watchers() {
  refresh_volkeys
  if [ -z "$VOLUP_DEV" ] || [ -z "$VOLDN_DEV" ]; then
    log "WARN: volume key device not resolved (up='$VOLUP_DEV' down='$VOLDN_DEV'), waiting"
    return 1
  fi

  if [ "$VOLUP_DEV" = "$VOLDN_DEV" ]; then
    watch_both "$VOLUP_DEV" &
    WATCH_BOTH_PID=$!
    ACTIVE_MODE="both"
    ACTIVE_UP_DEV="$VOLUP_DEV"
    ACTIVE_DN_DEV="$VOLDN_DEV"
    log "watchers started: combined $VOLUP_DEV (up+down)"
  else
    watch_one "KEY_VOLUMEUP" "$VOLUP_DEV" "$HOLD_UP_FLAG" "$HOLD_DN_FLAG" "unlock" "$EV_UP_PID_FILE" &
    WATCH_UP_PID=$!
    watch_one "KEY_VOLUMEDOWN" "$VOLDN_DEV" "$HOLD_DN_FLAG" "$HOLD_UP_FLAG" "lock" "$EV_DN_PID_FILE" &
    WATCH_DN_PID=$!
    ACTIVE_MODE="split"
    ACTIVE_UP_DEV="$VOLUP_DEV"
    ACTIVE_DN_DEV="$VOLDN_DEV"
    log "watchers started: up=$VOLUP_DEV down=$VOLDN_DEV (split)"
  fi
  return 0
}

usr1_flag=0
trap 'stop_watchers; exit 0' INT TERM

load_conf
kill_tracked_getevents
rm -f "$HOLD_UP_FLAG" "$HOLD_DN_FLAG"
log "volkey guard $(module_version) started (pid=$$, rom=$ROM_FAMILY, enabled=$VOLKEY_ENABLED, up='${VOLUP_DEV}', down='${VOLDN_DEV}', hold=${VOLKEY_HOLD_MS}ms)"

while true; do
  if [ "$cfg_reload_requested" = "1" ]; then
    cfg_reload_requested=0
    bump_config_seq >/dev/null 2>&1 || true
    load_conf
    log "config reloaded by USR1 (enabled=$VOLKEY_ENABLED, cfg_seq=$(config_seq_get))"
  fi
  load_conf

  if [ -f "$PAUSE_ALL" ] || [ -f "$PAUSE_VK" ]; then
    if [ -n "$ACTIVE_MODE" ]; then
      stop_watchers
      log "watchers stopped: paused"
    fi
    sleep_interruptible 60
    continue
  fi

  if [ "$VOLKEY_ENABLED" != "1" ]; then
    rm -f "$HOLD_UP_FLAG" "$HOLD_DN_FLAG"
    if [ -n "$ACTIVE_MODE" ]; then
      stop_watchers
      log "watchers stopped: VOLKEY_ENABLED=0 (pending key tasks cancelled, 0 power standby)"
    fi
    sleep_interruptible 60
    continue
  fi

  refresh_volkeys
  if [ -n "$ACTIVE_MODE" ]; then
    if ! watchers_alive; then
      stop_watchers
    elif [ "$ACTIVE_UP_DEV" != "$VOLUP_DEV" ] || [ "$ACTIVE_DN_DEV" != "$VOLDN_DEV" ]; then
      log "volume key device changed, restart watchers"
      stop_watchers
    fi
  fi

  if [ -z "$ACTIVE_MODE" ]; then
    start_watchers || sleep 10
  fi

  sleep_interruptible 8
done
