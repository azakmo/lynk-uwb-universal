#!/system/bin/sh
# 领克 08 伪 UWB 通用 Root 模块 - 公共工具库 v2.1.0
# 兼容 Magisk / KernelSU / APatch，POSIX sh（Android mksh / Linux dash）
# 设计原则：
#   1. 配置只做白名单键值解析，绝不加载或执行用户文件内容；
#   2. 所有 Android 专属路径均做存在性探测，无 BusyBox 时平滑降级；
#   3. flock 不可用时使用带 PID + 启动时间 + 时间戳的目录锁，可安全回收僵尸锁。

PKG="${PKG:-com.lynkco.customer}"
SVC="${SVC:-com.lynkco.customer/com.geely.snc.digitalkey.base.service.DigitalKeyBgService}"
SVC_ACTION="${SVC_ACTION:-com.zeekr.snc.service.action.DK_START}"
BASE_DIR="${BASE_DIR:-/data/adb/lynk_key}"

# MODDIR 自动推断：
#   - Magisk/KSU/APatch 会导出 MODDIR
#   - 直接运行 core/90.sh 时由 $0 推断到模块根
#   - 被 service.sh 拉起时 $0 为 core/90.sh，同样可推断
if [ -z "${MODDIR:-}" ]; then
  _mod_self_dir=""
  case "${0:-}" in
    */*) _mod_self_dir=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd) ;;
    *) _mod_self_dir=$(pwd 2>/dev/null) ;;
  esac
  [ -z "$_mod_self_dir" ] && _mod_self_dir="/data/adb/modules/lynk08_uwb"
  case "$_mod_self_dir" in
    */core|*/lib|*/adapters) MODDIR="${_mod_self_dir%/*}" ;;
    *) MODDIR="$_mod_self_dir" ;;
  esac
  unset _mod_self_dir
fi
export MODDIR

CONF_FILE="${CONF_FILE:-$BASE_DIR/config.conf}"
SSID_FILE="${SSID_FILE:-$BASE_DIR/home_ssids.conf}"
PAUSE_FILE="${PAUSE_FILE:-$BASE_DIR/paused}"
STATE_FILE="${STATE_FILE:-$BASE_DIR/state}"
MANUAL_STATE_FILE="${MANUAL_STATE_FILE:-$BASE_DIR/.manual_state}"
OP_LOCK_FILE="${OP_LOCK_FILE:-$BASE_DIR/.op.flock}"
EVENTS_LOCK_FILE="${EVENTS_LOCK_FILE:-$BASE_DIR/.events.flock}"
PROBE_ENV_FILE="${PROBE_ENV_FILE:-$BASE_DIR/probe.env}"
PROBE_JSON_FILE="${PROBE_JSON_FILE:-$BASE_DIR/probe.json}"
CONFIG_SEQ_FILE="${CONFIG_SEQ_FILE:-$BASE_DIR/.config_seq}"
CONFIG_SIG_FILE="${CONFIG_SIG_FILE:-$BASE_DIR/.config_sig}"
GUARD_HEARTBEAT_FILE="${GUARD_HEARTBEAT_FILE:-$BASE_DIR/.guard_heartbeat}"
MANUAL_LOCK_GUARD_FILE="${MANUAL_LOCK_GUARD_FILE:-$BASE_DIR/.manual_lock_guard}"
CAR_RSSI_LIVE_FILE="${CAR_RSSI_LIVE_FILE:-$BASE_DIR/.car_rssi_live}"
# Hans dex 源位于模块私有目录，运行时托管到 /data/system/lynk08_uwb（root:system 0750/0440），
# 既允许 UID 1000 (system) 读取执行，又彻底隔绝普通 App 与 /data/local/tmp 篡改。
HANS_WAKE_SRC="${HANS_WAKE_SRC:-$MODDIR/assets/hans_wake.dex}"
HANS_WAKE_DEX="${HANS_WAKE_DEX:-/data/system/lynk08_uwb/hans_wake.dex}"

[ -d "$BASE_DIR" ] || mkdir -p "$BASE_DIR" 2>/dev/null

# 读取模块版本号（优先从 $MODDIR/module.prop 读取，纯 POSIX 兼容 mksh/dash）
module_version() {
  _mv_prop="${MODDIR:-}/module.prop"
  if [ -r "$_mv_prop" ]; then
    while IFS= read -r _mv_line || [ -n "$_mv_line" ]; do
      case "$_mv_line" in
        version=*)
          _mv_val="${_mv_line#version=}"
          _mv_val="${_mv_val%%[[:space:]]*}"
          if [ -n "$_mv_val" ]; then
            printf '%s' "$_mv_val"
            return 0
          fi
          ;;
      esac
    done < "$_mv_prop"
  fi
  printf '%s' "v2.2.0"
}

# ---------- BusyBox / 系统工具自动探测 ----------
detect_busybox() {
  _bb_cand=""
  for _bb_cand in \
    "${MODDIR:-}/bin/busybox" \
    "/data/adb/ksu/bin/busybox" \
    "/data/adb/ap/bin/busybox" \
    "/data/adb/magisk/busybox"; do
    if [ -n "$_bb_cand" ] && [ -x "$_bb_cand" ]; then
      printf '%s' "$_bb_cand"
      return 0
    fi
  done
  _bb_cand=$(command -v busybox 2>/dev/null)
  if [ -n "$_bb_cand" ] && [ -x "$_bb_cand" ]; then
    printf '%s' "$_bb_cand"
    return 0
  fi
  printf '%s' ""
  return 1
}

if [ -z "${BUSYBOX:-}" ]; then
  BUSYBOX=$(detect_busybox 2>/dev/null)
fi
export BUSYBOX

have_busybox() {
  [ -n "${BUSYBOX:-}" ] && [ -x "$BUSYBOX" ]
}

# 系统没有 awk，但 BusyBox 带 awk 时，用函数补齐，避免所有解析静默失败。
HAVE_AWK=0
if command -v awk >/dev/null 2>&1; then
  HAVE_AWK=1
elif have_busybox && "$BUSYBOX" awk --help >/dev/null 2>&1; then
  awk() { "$BUSYBOX" awk "$@"; }
  HAVE_AWK=1
fi

# 微秒级休眠：BusyBox usleep -> 系统 sleep 小数 -> 整数 sleep。
# 不依赖 awk，避免无 BusyBox / awk 设备上所有延时失效。
sleep_us() {
  _su_us="${1:-100000}"
  case "$_su_us" in
    ''|*[!0-9]*) _su_us=100000 ;;
  esac
  if have_busybox; then
    "$BUSYBOX" usleep "$_su_us" 2>/dev/null && return 0
  fi
  _su_sec=$(printf '%d.%03d' "$((_su_us / 1000000))" "$(((_su_us % 1000000) / 1000))" 2>/dev/null)
  [ -n "$_su_sec" ] || _su_sec=0.100
  sleep "$_su_sec" 2>/dev/null && return 0
  if [ "$((_su_us / 1000000))" -gt 0 ]; then
    sleep "$((_su_us / 1000000))" 2>/dev/null || sleep 1
  else
    sleep 1 2>/dev/null || true
  fi
}

# ---------- flock / 可回收目录锁 ----------
FLOCK_CMD=""
if have_busybox && ( "$BUSYBOX" flock -n 9 ) 9>/dev/null 2>&1; then
  FLOCK_CMD="$BUSYBOX flock"
elif command -v flock >/dev/null 2>&1 && ( flock -n 9 ) 9>/dev/null 2>&1; then
  FLOCK_CMD="flock"
fi

_proc_start_time_common() {
  [ -r "/proc/${1:-0}/stat" ] || return 1
  sed 's/^.*) //' "/proc/${1:-0}/stat" 2>/dev/null | tr -s ' ' | cut -d' ' -f20 | head -n 1
}

# 判断目录锁是否失效。返回 0 表示可回收。
_lock_dir_stale() {
  _lds_dir="$1"
  _lds_now=$(date +%s 2>/dev/null)
  [ -n "$_lds_now" ] || _lds_now=0
  _lds_pid=$(cat "$_lds_dir/pid" 2>/dev/null)
  _lds_start=$(cat "$_lds_dir/start" 2>/dev/null)
  _lds_ts=$(cat "$_lds_dir/ts" 2>/dev/null)
  case "$_lds_pid" in
    ''|*[!0-9]*) _lds_pid=0 ;;
  esac
  case "$_lds_ts" in
    ''|*[!0-9]*) _lds_ts=0 ;;
  esac
  if [ "$_lds_pid" -gt 0 ] && [ -d "/proc/$_lds_pid" ]; then
    if [ -n "$_lds_start" ] && [ "$_lds_start" != "0" ]; then
      _lds_cur=$( _proc_start_time_common "$_lds_pid")
      [ -n "$_lds_cur" ] && [ "$_lds_cur" != "$_lds_start" ] && return 0
    fi
  elif [ "$_lds_pid" -gt 0 ]; then
    return 0
  fi
  if [ "$_lds_ts" -gt 0 ] && [ "$_lds_now" -gt 0 ] \
    && [ $((_lds_now - _lds_ts)) -gt 30 ]; then
    return 0
  fi
  # 刚 mkdir 成功、owner 信息尚未写全的极短窗口不可回收。
  if [ "$_lds_pid" -eq 0 ]; then
    _lds_mtime=$(stat -c %Y "$_lds_dir" 2>/dev/null)
    case "$_lds_mtime" in
      ''|*[!0-9]*) return 1 ;;
    esac
    if [ "$_lds_now" -gt 0 ] && [ $((_lds_now - _lds_mtime)) -gt 2 ]; then
      return 0
    fi
  fi
  return 1
}

_run_with_dir_lock() {
  _rdl_lock="$1"
  _rdl_timeout="$2"
  shift 2
  _rdl_dir="${_rdl_lock}.d"
  _rdl_tries=0
  _rdl_max=$((_rdl_timeout * 20))
  [ "$_rdl_max" -lt 10 ] && _rdl_max=10
  while ! mkdir "$_rdl_dir" 2>/dev/null; do
    _rdl_tries=$((_rdl_tries + 1))
    if _lock_dir_stale "$_rdl_dir"; then
      _rdl_stale="${_rdl_dir}.stale.$$.$_rdl_tries"
      if mv "$_rdl_dir" "$_rdl_stale" 2>/dev/null; then
        rm -rf "$_rdl_stale" 2>/dev/null
        continue
      fi
    fi
    [ "$_rdl_tries" -ge "$_rdl_max" ] && return 99
    sleep_us 50000
  done
  _rdl_start=$(_proc_start_time_common "$$")
  [ -n "$_rdl_start" ] || _rdl_start=0
  {
    printf '%s\n' "$$" > "$_rdl_dir/pid" 2>/dev/null
    printf '%s\n' "$_rdl_start" > "$_rdl_dir/start" 2>/dev/null
    date +%s > "$_rdl_dir/ts" 2>/dev/null
  }
  "$@"
  _rdl_rc=$?
  _rdl_owner=$(cat "$_rdl_dir/pid" 2>/dev/null)
  _rdl_owner_start=$(cat "$_rdl_dir/start" 2>/dev/null)
  if [ "$_rdl_owner" = "$$" ] && { [ "$_rdl_owner_start" = "$_rdl_start" ] || [ -z "$_rdl_owner_start" ]; }; then
    rm -rf "$_rdl_dir" 2>/dev/null
  fi
  return "$_rdl_rc"
}

# run_with_lock <lockfile> <timeout_sec> <command...>
run_with_lock() {
  _lf="$1"
  _timeout="$2"
  shift 2
  if [ -n "${FLOCK_CMD:-}" ]; then
    (
      _tries=0
      _max=$((_timeout * 20))
      [ "$_max" -lt 10 ] && _max=10
      # shellcheck disable=SC2086
      while ! $FLOCK_CMD -xn 9 2>/dev/null; do
        _tries=$((_tries + 1))
        [ "$_tries" -ge "$_max" ] && exit 99
        sleep_us 50000
      done
      "$@"
    ) 9>"$_lf"
    return $?
  fi
  _run_with_dir_lock "$_lf" "$_timeout" "$@"
}

sleep_pid=""
sleep_interruptible() {
  sleep "${1:-1}" &
  sleep_pid=$!
  wait "$sleep_pid" 2>/dev/null
  if [ -n "$sleep_pid" ] && [ -d "/proc/$sleep_pid" ]; then
    kill "$sleep_pid" 2>/dev/null
    wait "$sleep_pid" 2>/dev/null
  fi
  sleep_pid=""
}

# ---------- 进程与 ps ----------
safe_ps_args() {
  if [ -x /system/bin/ps ] && /system/bin/ps -Aw -o PID,ARGS >/dev/null 2>&1; then
    printf '%s' "/system/bin/ps -Aw -o PID,ARGS"
    return 0
  fi
  if ps -eo pid,args >/dev/null 2>&1; then
    printf '%s' "ps -eo pid,args"
    return 0
  fi
  if /system/bin/ps -ef >/dev/null 2>&1; then
    printf '%s' "/system/bin/ps -ef"
    return 0
  fi
  if ps -ef >/dev/null 2>&1; then
    printf '%s' "ps -ef"
    return 0
  fi
  printf '%s' "ps"
}

safe_ps_list() {
  _ps_cmd=$(safe_ps_args)
  # shellcheck disable=SC2086
  case "$_ps_cmd" in
    *"ps -ef")
      if [ "$HAVE_AWK" = "1" ]; then
        $_ps_cmd 2>/dev/null | awk 'NR > 1 {
          pid = $2; args = "";
          for (i = 8; i <= NF; i++) args = args (i == 8 ? "" : " ") $i;
          if (pid ~ /^[0-9]+$/) print pid, args;
        }'
      else
        $_ps_cmd 2>/dev/null | sed -n '2,$p' | sed 's/^[[:space:]]*\([0-9][0-9]*\)[[:space:]][^[:space:]]*[[:space:]][^[:space:]]*[[:space:]][^[:space:]]*[[:space:]][^[:space:]]*[[:space:]][^[:space:]]*[[:space:]][^[:space:]]*[[:space:]]*/\1 /'
      fi
      ;;
    *)
      $_ps_cmd 2>/dev/null
      ;;
  esac
}

read_proc_cmdline() {
  [ -r "/proc/${1:-0}/cmdline" ] || return 1
  cat "/proc/${1:-0}/cmdline" 2>/dev/null | tr '\0' ' '
}

get_proc_start_time() {
  _proc_start_time_common "${1:-}"
}

get_proc_pgid() {
  [ -r "/proc/${1:-0}/stat" ] || return 1
  sed 's/^.*) //' "/proc/${1:-0}/stat" 2>/dev/null | tr -s ' ' | cut -d' ' -f3 | head -n 1
}

# 严格进程身份：PID 存活 + 启动时间一致 + 命令行包含完整脚本/路径 token。
proc_identity_ok() {
  _pio_pid="${1:-}"
  _pio_start="${2:-}"
  _pio_token="${3:-}"
  case "$_pio_pid" in
    ''|*[!0-9]*) return 1 ;;
  esac
  [ -d "/proc/$_pio_pid" ] || return 1
  [ "$_pio_pid" = "$$" ] && return 1
  _pio_cur_start=$(get_proc_start_time "$_pio_pid")
  case "$_pio_cur_start" in
    ''|*[!0-9]*) return 1 ;;
  esac
  if [ -n "$_pio_start" ] && [ "$_pio_start" != "0" ] && [ "$_pio_cur_start" != "$_pio_start" ]; then
    return 1
  fi
  if [ -n "$_pio_token" ]; then
    _pio_cmd=$(read_proc_cmdline "$_pio_pid" 2>/dev/null)
    case "$_pio_cmd" in
      *"$_pio_token"*) ;;
      *) return 1 ;;
    esac
  fi
  return 0
}

pid_matches() {
  _pm_pid="${1:-}"
  _pm_name="${2:-}"
  case "$_pm_pid" in
    ''|*[!0-9]*) return 1 ;;
  esac
  [ -d "/proc/$_pm_pid" ] || return 1
  [ -z "$_pm_name" ] && return 0
  read_proc_cmdline "$_pm_pid" 2>/dev/null | grep -qF "$_pm_name"
}

# ---------- UID / cgroup ----------
get_lynk_uid() {
  _uid=""
  if command -v pm >/dev/null 2>&1 && [ "$HAVE_AWK" = "1" ]; then
    _uid=$(pm list packages -U "$PKG" 2>/dev/null | awk -v want="package:$PKG" '
      $1 == want {
        for (i = 1; i <= NF; i++) {
          if ($i ~ /^uid:/) { sub(/^uid:/, "", $i); print $i; exit }
        }
      }
    ')
  fi
  case "$_uid" in
    ''|*[!0-9]*) _uid="" ;;
  esac
  if [ -z "$_uid" ]; then
    _uid=$(stat -c %u "/data/data/$PKG" 2>/dev/null)
  fi
  case "$_uid" in
    ''|*[!0-9]*) _uid="" ;;
  esac
  if [ -z "$_uid" ]; then
    _uid=$(dumpsys package "$PKG" 2>/dev/null | sed -n 's/.*appId=\([0-9][0-9]*\).*/\1/p' | head -n 1)
  fi
  case "$_uid" in
    ''|*[!0-9]*) _uid="" ;;
  esac
  printf '%s' "$_uid"
}

find_cgroup_freeze_path() {
  _fc_uid="${1:-}"
  [ -z "$_fc_uid" ] && return 1
  for _fc in \
    "/sys/fs/cgroup/apps/uid_${_fc_uid}/cgroup.freeze" \
    "/sys/fs/cgroup/uid_${_fc_uid}/cgroup.freeze" \
    "/sys/fs/cgroup/freezer/uid_${_fc_uid}/cgroup.freeze"; do
    if [ -e "$_fc" ]; then
      printf '%s' "$_fc"
      return 0
    fi
  done
  return 1
}

get_lynk_freeze() {
  _fz_uid=$(get_lynk_uid)
  [ -z "$_fz_uid" ] && return 1
  _fz_path=$(find_cgroup_freeze_path "$_fz_uid") || return 1
  cat "$_fz_path" 2>/dev/null
}

unfreeze_lynk_cgroup() {
  _uf_uid=$(get_lynk_uid)
  [ -z "$_uf_uid" ] && return 1
  _uf_path=$(find_cgroup_freeze_path "$_uf_uid") || return 1
  [ -w "$_uf_path" ] || return 1
  _uf_cur=$(cat "$_uf_path" 2>/dev/null)
  [ "$_uf_cur" = "1" ] || return 1
  echo 0 > "$_uf_path" 2>/dev/null
  return 0
}

protect_lynk_oom() {
  _oom_pids=$(pidof "$PKG:dkservice" 2>/dev/null)
  [ -z "$_oom_pids" ] && return 1
  for _p in $_oom_pids; do
    if [ -w "/proc/$_p/oom_score_adj" ]; then
      _cur_oom=$(cat "/proc/$_p/oom_score_adj" 2>/dev/null)
      if [ "$_cur_oom" != "-800" ]; then
        echo -800 > "/proc/$_p/oom_score_adj" 2>/dev/null
      fi
    fi
  done
  return 0
}

release_lynk_oom() {
  _oom_pids=$(pidof "$PKG:dkservice" 2>/dev/null)
  [ -z "$_oom_pids" ] && return 1
  for _p in $_oom_pids; do
    [ -w "/proc/$_p/oom_score_adj" ] && echo 200 > "/proc/$_p/oom_score_adj" 2>/dev/null
  done
  return 0
}

ensure_btm_acl_logtag() {
  command -v getprop >/dev/null 2>&1 || return 1
  command -v setprop >/dev/null 2>&1 || return 1
  if [ "$(getprop log.tag.btm_acl 2>/dev/null)" != "D" ]; then
    setprop log.tag.btm_acl D >/dev/null 2>&1 || return 1
  fi
  if [ "$(getprop persist.log.tag.btm_acl 2>/dev/null)" != "D" ]; then
    setprop persist.log.tag.btm_acl D >/dev/null 2>&1
  fi
  [ "$(getprop log.tag.btm_acl 2>/dev/null)" = "D" ]
}

# 安全托管 dex：拒绝 /data/local/tmp，仅允许 root 写、system(1000) 只读，防止普通 App/shell 篡改。
ensure_hans_dex() {
  [ -f "$HANS_WAKE_SRC" ] || return 1
  [ -r "$HANS_WAKE_SRC" ] || return 1
  case "$HANS_WAKE_DEX" in
    /data/local/tmp/*) return 1 ;;
  esac
  _ehd_dir=${HANS_WAKE_DEX%/*}
  [ -n "$_ehd_dir" ] || _ehd_dir="."
  [ -d "$_ehd_dir" ] || mkdir -p "$_ehd_dir" 2>/dev/null || return 1
  chown 0:1000 "$_ehd_dir" 2>/dev/null || true
  chmod 0750 "$_ehd_dir" 2>/dev/null || true
  if [ "$HANS_WAKE_SRC" != "$HANS_WAKE_DEX" ]; then
    if [ ! -r "$HANS_WAKE_DEX" ] || ! cmp -s "$HANS_WAKE_SRC" "$HANS_WAKE_DEX" 2>/dev/null; then
      _ehd_tmp="${HANS_WAKE_DEX}.tmp.$$"
      cp -f "$HANS_WAKE_SRC" "$_ehd_tmp" 2>/dev/null \
        && mv -f "$_ehd_tmp" "$HANS_WAKE_DEX" 2>/dev/null \
        || { rm -f "$_ehd_tmp" 2>/dev/null; return 1; }
    fi
  fi
  chown 0:1000 "$HANS_WAKE_DEX" 2>/dev/null || true
  chmod 0440 "$HANS_WAKE_DEX" 2>/dev/null || true
  if command -v chcon >/dev/null 2>&1; then
    chcon u:object_r:system_file:s0 "$HANS_WAKE_DEX" 2>/dev/null || true
  fi
  [ -r "$HANS_WAKE_DEX" ] && [ ! -x "$HANS_WAKE_DEX" ]
}

# ---------- 原子写 / 日志 / JSON ----------
atomic_write() {
  _aw_file="$1"
  _aw_data="$2"
  _aw_tmp="${_aw_file}.tmp.$$"
  if printf '%s\n' "$_aw_data" > "$_aw_tmp" 2>/dev/null && mv -f "$_aw_tmp" "$_aw_file" 2>/dev/null; then
    return 0
  fi
  rm -f "$_aw_tmp" 2>/dev/null
  return 1
}

json_escape() {
  printf '%s' "${1:-}" | tr -d '\r\n' | sed 's/\\/\\\\/g; s/"/\\"/g; s/	/ /g'
}

log() {
  [ -z "${LOG_FILE:-}" ] && return 0
  echo "$(date '+%F %T') $1" >> "$LOG_FILE" 2>/dev/null
  _log_lines=$(wc -l < "$LOG_FILE" 2>/dev/null)
  if [ -n "$_log_lines" ] && [ "$_log_lines" -gt 400 ]; then
    _log_tmp="${LOG_FILE}.tmp.$$"
    tail -n 200 "$LOG_FILE" > "$_log_tmp" 2>/dev/null && mv -f "$_log_tmp" "$LOG_FILE" 2>/dev/null
  fi
}

emit_health_alert() {
  _al_title="${1:-}"
  _al_msg="${2:-}"
  (
    am broadcast --user 0 -a "com.lynk.uwb.ACTION_HEALTH_ALERT" -p "com.lynk.uwb" \
      --es title "$_al_title" --es message "$_al_msg" >/dev/null 2>&1
  ) &
}

# home_ssids.conf 是否存在有效 SSID
has_home_ssids() {
  [ -f "$SSID_FILE" ] || return 1
  while IFS= read -r _hs_raw || [ -n "$_hs_raw" ]; do
    _hs_item=$(printf '%s' "$_hs_raw" | sed 's/\r$//; s/^[[:space:]]*//; s/[[:space:]]*$//')
    [ -z "$_hs_item" ] && continue
    case "$_hs_item" in
      \#*) continue ;;
    esac
    return 0
  done < "$SSID_FILE"
  return 1
}

# ---------- 统一安全配置解析（P1-04） ----------
load_common_defaults() {
  VOLKEY_ENABLED=0
  VOLKEY_HOLD_MS=700
  VOLKEY_COOLDOWN_SEC=2
  VIBRATE_UNLOCK_MS=75
  VIBRATE_LOCK_MS=70
  REQUIRE_CAR_NEARBY=1
  CAR_CLASSIC_MAC=""
  CAR_BLE_MAC=""
  HOME_WIFI_FENCE_ENABLED=1
  POLL_INTERVAL=20
  OUTSIDE_RECHECK_TICKS=6
  HOME_SLEEP_DELAY_SEC=180
  AUTO_BT_ON_OUTSIDE=1
  AUTO_BT_OFF_AT_HOME=1
  DK_CTRL_ACTION="com.snc.dk.rv.notification.ctrl"
  DK_CTRL_EXTRA_KEY="com.extra.cmd"
  DK_CMD_UNLOCK=1
  DK_CMD_LOCK=2
  AUTO_UNLOCK_ENABLE=1
  AUTO_LOCK_ENABLE=1
  UNLOCK_RSSI_INSTANT=-76
  UNLOCK_RSSI_HAND=-80
  UNLOCK_RSSI_POCKET=-82
  UNLOCK_CONSECUTIVE=2
  UNLOCK_CONSECUTIVE_SCREEN_OFF=1
  UNLOCK_EARLY_SLOPE_ENABLE=1
  UNLOCK_EARLY_RSSI=-86
  UNLOCK_EARLY_DELTA=6
  UNLOCK_COLD_CONN_RETRY_SEC=2
  LOCK_RSSI_THRESHOLD=-85
  LOCK_CONSECUTIVE=2
  LOCK_CONSECUTIVE_SCREEN_OFF=1
  UNLOCK_LOCK_GUARD_SEC=6
  AUTO_UNLOCK_COOLDOWN=20
  AUTO_LOCK_COOLDOWN=15
  LOCK_REBOUND_GUARD_SEC=8
  STRICT_CAR_BINDING=1
  OBSERVE_ONLY_MODE=0
  TEMP_PAUSE_UNTIL=0
  RSSI_FILTER_ENABLE=1
  WIRED_CHARGE_BLOCK_LOCK=1
  RELOCK_RECOVERY_ENABLE=1
}

_cfg_valid_num() {
  case "${1:-}" in
    ''|-) return 1 ;;
    -*) case "${1#-}" in ''|*[!0-9]*) return 1 ;; esac ;;
    *) case "$1" in *[!0-9]*) return 1 ;; esac ;;
  esac
  return 0
}

_cfg_valid_bool() {
  case "${1:-}" in
    0|1) return 0 ;;
  esac
  return 1
}

_cfg_valid_mac() {
  [ -z "${1:-}" ] && return 0
  printf '%s' "$1" | grep -Eiq '^[0-9a-f]{2}(:[0-9a-f]{2}){5}$'
}

_cfg_valid_action() {
  [ -n "${1:-}" ] || return 1
  case "$1" in
    *[!A-Za-z0-9_.:/-]*) return 1 ;;
  esac
  return 0
}

_cfg_assign() {
  case "$1" in
    HOME_WIFI_FENCE_ENABLED) HOME_WIFI_FENCE_ENABLED="$2" ;;
    POLL_INTERVAL) POLL_INTERVAL="$2" ;;
    OUTSIDE_RECHECK_TICKS) OUTSIDE_RECHECK_TICKS="$2" ;;
    HOME_SLEEP_DELAY_SEC) HOME_SLEEP_DELAY_SEC="$2" ;;
    AUTO_BT_ON_OUTSIDE) AUTO_BT_ON_OUTSIDE="$2" ;;
    AUTO_BT_OFF_AT_HOME) AUTO_BT_OFF_AT_HOME="$2" ;;
    VOLKEY_ENABLED) VOLKEY_ENABLED="$2" ;;
    VOLKEY_HOLD_MS) VOLKEY_HOLD_MS="$2" ;;
    VOLKEY_COOLDOWN_SEC) VOLKEY_COOLDOWN_SEC="$2" ;;
    VIBRATE_UNLOCK_MS) VIBRATE_UNLOCK_MS="$2" ;;
    VIBRATE_LOCK_MS) VIBRATE_LOCK_MS="$2" ;;
    REQUIRE_CAR_NEARBY) REQUIRE_CAR_NEARBY="$2" ;;
    CAR_CLASSIC_MAC) CAR_CLASSIC_MAC="$2" ;;
    CAR_BLE_MAC) CAR_BLE_MAC="$2" ;;
    DK_CTRL_ACTION) DK_CTRL_ACTION="$2" ;;
    DK_CTRL_EXTRA_KEY) DK_CTRL_EXTRA_KEY="$2" ;;
    DK_CMD_UNLOCK) DK_CMD_UNLOCK="$2" ;;
    DK_CMD_LOCK) DK_CMD_LOCK="$2" ;;
    AUTO_UNLOCK_ENABLE) AUTO_UNLOCK_ENABLE="$2" ;;
    AUTO_LOCK_ENABLE) AUTO_LOCK_ENABLE="$2" ;;
    UNLOCK_RSSI_INSTANT) UNLOCK_RSSI_INSTANT="$2" ;;
    UNLOCK_RSSI_HAND) UNLOCK_RSSI_HAND="$2" ;;
    UNLOCK_RSSI_POCKET) UNLOCK_RSSI_POCKET="$2" ;;
    UNLOCK_CONSECUTIVE) UNLOCK_CONSECUTIVE="$2" ;;
    UNLOCK_CONSECUTIVE_SCREEN_OFF) UNLOCK_CONSECUTIVE_SCREEN_OFF="$2" ;;
    UNLOCK_EARLY_SLOPE_ENABLE) UNLOCK_EARLY_SLOPE_ENABLE="$2" ;;
    UNLOCK_EARLY_RSSI) UNLOCK_EARLY_RSSI="$2" ;;
    UNLOCK_EARLY_DELTA) UNLOCK_EARLY_DELTA="$2" ;;
    UNLOCK_COLD_CONN_RETRY_SEC) UNLOCK_COLD_CONN_RETRY_SEC="$2" ;;
    LOCK_RSSI_THRESHOLD) LOCK_RSSI_THRESHOLD="$2" ;;
    LOCK_CONSECUTIVE) LOCK_CONSECUTIVE="$2" ;;
    LOCK_CONSECUTIVE_SCREEN_OFF) LOCK_CONSECUTIVE_SCREEN_OFF="$2" ;;
    UNLOCK_LOCK_GUARD_SEC) UNLOCK_LOCK_GUARD_SEC="$2" ;;
    AUTO_UNLOCK_COOLDOWN) AUTO_UNLOCK_COOLDOWN="$2" ;;
    AUTO_LOCK_COOLDOWN) AUTO_LOCK_COOLDOWN="$2" ;;
    LOCK_REBOUND_GUARD_SEC) LOCK_REBOUND_GUARD_SEC="$2" ;;
    STRICT_CAR_BINDING) STRICT_CAR_BINDING="$2" ;;
    OBSERVE_ONLY_MODE) OBSERVE_ONLY_MODE="$2" ;;
    TEMP_PAUSE_UNTIL) TEMP_PAUSE_UNTIL="$2" ;;
    RSSI_FILTER_ENABLE) RSSI_FILTER_ENABLE="$2" ;;
    WIRED_CHARGE_BLOCK_LOCK) WIRED_CHARGE_BLOCK_LOCK="$2" ;;
    RELOCK_RECOVERY_ENABLE) RELOCK_RECOVERY_ENABLE="$2" ;;
    *) return 2 ;;
  esac
  return 0
}

# load_config_safe [file]
# 逐行白名单解析 KEY=VALUE；未知键/非法值跳过，绝不执行命令替换或动态求值。
# 纯 POSIX 参数展开实现（0 外部进程 fork），避免守护周期重载造成 CPU 唤醒与耗电。
# 返回：0=至少解析到一个合法键；1=文件不存在；2=存在非法项但已安全忽略。
load_config_safe() {
  _lcs_file="${1:-$CONF_FILE}"
  CONFIG_SAFE_WARNINGS=0
  CONFIG_SAFE_KEYS=0
  [ -f "$_lcs_file" ] || return 1
  _lcs_cr=$(printf '\r')
  while IFS= read -r _lcs_raw || [ -n "$_lcs_raw" ]; do
    _lcs_line="${_lcs_raw%$_lcs_cr}"
    while case "$_lcs_line" in [[:space:]]*) true ;; *) false ;; esac; do _lcs_line="${_lcs_line#?}"; done
    while case "$_lcs_line" in *[[:space:]]) true ;; *) false ;; esac; do _lcs_line="${_lcs_line%?}"; done
    [ -z "$_lcs_line" ] && continue
    case "$_lcs_line" in
      \#*) continue ;;
    esac
    case "$_lcs_line" in
      *=*) ;;
      *) CONFIG_SAFE_WARNINGS=$((CONFIG_SAFE_WARNINGS + 1)); continue ;;
    esac
    _lcs_key=${_lcs_line%%=*}
    _lcs_val=${_lcs_line#*=}
    while case "$_lcs_key" in [[:space:]]*) true ;; *) false ;; esac; do _lcs_key="${_lcs_key#?}"; done
    while case "$_lcs_key" in *[[:space:]]) true ;; *) false ;; esac; do _lcs_key="${_lcs_key%?}"; done
    while case "$_lcs_val" in [[:space:]]*) true ;; *) false ;; esac; do _lcs_val="${_lcs_val#?}"; done
    while case "$_lcs_val" in *[[:space:]]) true ;; *) false ;; esac; do _lcs_val="${_lcs_val%?}"; done
    case "$_lcs_key" in
      ''|*[!A-Z0-9_]*) CONFIG_SAFE_WARNINGS=$((CONFIG_SAFE_WARNINGS + 1)); continue ;;
    esac
    # 只剥离成对引号，不做任何展开。
    case "$_lcs_val" in
      \"*\") _lcs_val=${_lcs_val#\"}; _lcs_val=${_lcs_val%\"} ;;
      \'*\') _lcs_val=${_lcs_val#\'}; _lcs_val=${_lcs_val%\'} ;;
    esac
    case "$_lcs_key" in
      CAR_CLASSIC_MAC|CAR_BLE_MAC)
        _cfg_valid_mac "$_lcs_val" || { CONFIG_SAFE_WARNINGS=$((CONFIG_SAFE_WARNINGS + 1)); continue; }
        ;;
      DK_CTRL_ACTION)
        _cfg_valid_action "$_lcs_val" || { CONFIG_SAFE_WARNINGS=$((CONFIG_SAFE_WARNINGS + 1)); continue; }
        ;;
      DK_CTRL_EXTRA_KEY)
        case "$_lcs_val" in ''|*[!A-Za-z0-9_.-]*) CONFIG_SAFE_WARNINGS=$((CONFIG_SAFE_WARNINGS + 1)); continue ;; esac
        ;;
      HOME_WIFI_FENCE_ENABLED|AUTO_BT_ON_OUTSIDE|AUTO_BT_OFF_AT_HOME|VOLKEY_ENABLED|\
      REQUIRE_CAR_NEARBY|AUTO_UNLOCK_ENABLE|AUTO_LOCK_ENABLE|UNLOCK_EARLY_SLOPE_ENABLE|\
      STRICT_CAR_BINDING|OBSERVE_ONLY_MODE|RSSI_FILTER_ENABLE|WIRED_CHARGE_BLOCK_LOCK|\
      RELOCK_RECOVERY_ENABLE)
        _cfg_valid_bool "$_lcs_val" || { CONFIG_SAFE_WARNINGS=$((CONFIG_SAFE_WARNINGS + 1)); continue; }
        ;;
      *)
        _cfg_valid_num "$_lcs_val" || { CONFIG_SAFE_WARNINGS=$((CONFIG_SAFE_WARNINGS + 1)); continue; }
        ;;
    esac
    if _cfg_assign "$_lcs_key" "$_lcs_val"; then
      CONFIG_SAFE_KEYS=$((CONFIG_SAFE_KEYS + 1))
    fi
  done < "$_lcs_file"
  [ "$CONFIG_SAFE_WARNINGS" -gt 0 ] && return 2
  [ "$CONFIG_SAFE_KEYS" -gt 0 ] && return 0
  return 2
}

# ---------- 配置代次（P0-06） ----------
config_seq_get() {
  _csq=0
  if [ -r "$CONFIG_SEQ_FILE" ]; then
    _csq=$(cat "$CONFIG_SEQ_FILE" 2>/dev/null)
  fi
  case "$_csq" in
    ''|*[!0-9]*) _csq=0 ;;
  esac
  printf '%s' "$_csq"
}

_config_seq_bump_locked() {
  _csb_cur=$(config_seq_get)
  _csb_next=$((_csb_cur + 1))
  atomic_write "$CONFIG_SEQ_FILE" "$_csb_next"
}

bump_config_seq() {
  run_with_lock "$BASE_DIR/.config.flock" 2 _config_seq_bump_locked
}

config_signature() {
  _csf_file="${1:-$CONF_FILE}"
  [ -f "$_csf_file" ] || { printf '%s' "missing"; return 0; }
  _csf_stat=$(stat -c '%s:%Y' "$_csf_file" 2>/dev/null)
  _csf_sum=$(cksum "$_csf_file" 2>/dev/null | awk '{print $1 ":" $2}' 2>/dev/null)
  [ -z "$_csf_sum" ] && _csf_sum=$(md5sum "$_csf_file" 2>/dev/null | sed 's/[[:space:]].*//')
  printf '%s:%s' "${_csf_stat:-x}" "${_csf_sum:-x}"
}

# 配置内容变化时自动递增代次。返回 0=已变化，1=未变化。
config_touch_generation() {
  _ctg_sig=$(config_signature "${1:-$CONF_FILE}")
  _ctg_old=$(cat "$CONFIG_SIG_FILE" 2>/dev/null)
  if [ "$_ctg_sig" = "$_ctg_old" ]; then
    return 1
  fi
  atomic_write "$CONFIG_SIG_FILE" "$_ctg_sig"
  bump_config_seq
  return 0
}

# ---------- 暂停 / 心跳 / 人工锁保护 ----------
temp_pause_active() {
  if command -v now_epoch >/dev/null 2>&1; then
    _tpa_now=$(now_epoch 2>/dev/null)
  else
    _tpa_now=$(date +%s 2>/dev/null)
  fi
  [ -n "$_tpa_now" ] || _tpa_now=0
  case "${TEMP_PAUSE_UNTIL:-0}" in
    ''|*[!0-9]*) return 1 ;;
  esac
  [ "$TEMP_PAUSE_UNTIL" -gt "$_tpa_now" ]
}

auto_control_paused() {
  [ -f "$PAUSE_FILE" ] && return 0
  [ -f "${PAUSE_AUTO:-$BASE_DIR/autokey.paused}" ] && return 0
  temp_pause_active && return 0
  return 1
}

# 0=心跳鲜活；1=缺失/过期。超过 120s 一律 fail-closed。
guard_heartbeat_fresh() {
  [ -r "$GUARD_HEARTBEAT_FILE" ] || return 1
  read -r _ghb_ts _ghb_pid _ghb_scene < "$GUARD_HEARTBEAT_FILE" 2>/dev/null
  case "$_ghb_ts" in
    ''|*[!0-9]*) return 1 ;;
  esac
  _ghb_now=$(date +%s 2>/dev/null)
  [ -n "$_ghb_now" ] || return 1
  if [ "$_ghb_now" -lt "$_ghb_ts" ]; then
    [ $((_ghb_ts - _ghb_now)) -gt 30 ] && return 1
  fi
  _ghb_age=$((_ghb_now - _ghb_ts))
  [ "$_ghb_age" -le 120 ] || return 1
  return 0
}

# ---------- 蓝牙地址 / RSSI 归属（P0-01） ----------
normalize_mac() {
  printf '%s' "${1:-}" | tr 'A-F' 'a-f' | tr '-' ':' | \
    sed -n 's/.*\([0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]\).*/\1/p' | head -n 1
}

_parse_handle() {
  printf '%s' "${1:-}" | tr 'A-F' 'a-f' | \
    sed -n 's/.*handle[=: ]*\(0x[0-9a-f][0-9a-f]*\).*/\1/p' | head -n 1
}

# 输出 mac:xx:... 或 handle:0x...，无法识别则空。
parse_btm_device_id() {
  _pbdi_raw="${1:-}"
  _pbdi_mac=$(normalize_mac "$_pbdi_raw")
  if [ -n "$_pbdi_mac" ]; then
    printf 'mac:%s' "$_pbdi_mac"
    return 0
  fi
  _pbdi_handle=$(_parse_handle "$_pbdi_raw")
  if [ -n "$_pbdi_handle" ]; then
    printf 'handle:%s' "$_pbdi_handle"
    return 0
  fi
  return 1
}

# resolve_lynk_car_ble_id [dumpsys_file]
# 优先 CAR_BLE_MAC；否则从 com.lynkco.customer GATT 区块提取 BDA 或 handle。
resolve_lynk_car_ble_id() {
  _rlcb_now=$(date +%s 2>/dev/null)
  [ -n "$_rlcb_now" ] || _rlcb_now=0
  if [ -n "${CAR_BLE_MAC:-}" ] && _cfg_valid_mac "$CAR_BLE_MAC"; then
    normalize_mac "$CAR_BLE_MAC"
    return 0
  fi
  _rlcb_max="${CAR_BID_CACHE_SEC:-10}"
  case "$_rlcb_max" in ''|*[!0-9]*) _rlcb_max=10 ;; esac
  if [ -n "${_CAR_BID_CACHE:-}" ] && [ "$_rlcb_max" -gt 0 ] \
    && [ $((_rlcb_now - ${_CAR_BID_TS:-0})) -le "$_rlcb_max" ]; then
    printf '%s' "$_CAR_BID_CACHE"
    return 0
  fi
  if [ -n "${1:-}" ] && [ -f "$1" ]; then
    _rlcb_out=$(cat "$1" 2>/dev/null)
  else
    _rlcb_out=$(dumpsys bluetooth_manager 2>/dev/null)
  fi
  _rlcb_id=$(printf '%s\n' "$_rlcb_out" | awk -v pkg="$PKG" '
    function find_mac(s,   t) {
      t = tolower(s)
      if (match(t, /[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]/))
        return substr(t, RSTART, RLENGTH)
      return ""
    }
    BEGIN {
      p = tolower(pkg)
      in_blk = 0
    }
    {
      line = tolower($0)
      if (line ~ ("^[[:space:]]*" p "([[:space:]]|$)")) { in_blk = 1; next }
      if (in_blk && line ~ /^[[:space:]]*[a-z0-9_]+([.][a-z0-9_]+)+([[:space:]]|$)/) {
        if (line !~ ("^[[:space:]]*" p "([[:space:]]|$)")) in_blk = 0
      }
      if (in_blk) {
        m = find_mac(line)
        if (m != "") { print "mac:" m; exit }
        if (match(line, /handle[=: ]*0x[0-9a-f]+/)) {
          h = substr(line, RSTART, RLENGTH)
          sub(/^.*handle[=: ]*/, "", h)
          print "handle:" h
          exit
        }
      }
    }
  ' | head -n 1)
  _CAR_BID_CACHE="$_rlcb_id"
  _CAR_BID_TS="$_rlcb_now"
  printf '%s' "$_rlcb_id"
  [ -n "$_rlcb_id" ]
}

# 估算当前活跃 BLE/ACL 连接数（只用于“无法确认归属时是否单连接”判定）。
count_active_bt_connections() {
  if [ -n "${1:-}" ] && [ -f "$1" ]; then
    _cab_out=$(cat "$1" 2>/dev/null)
  else
    _cab_now=$(date +%s 2>/dev/null)
    _cab_ttl="${CAR_CONN_CACHE_SEC:-3}"
    case "$_cab_ttl" in ''|*[!0-9]*) _cab_ttl=3 ;; esac
    if [ -n "${_CAB_CACHE:-}" ] && [ "$_cab_ttl" -gt 0 ] \
      && [ $((_cab_now - ${_CAB_TS:-0})) -le "$_cab_ttl" ]; then
      printf '%s' "$_CAB_CACHE"
      return 0
    fi
    _cab_out=$(dumpsys bluetooth_manager 2>/dev/null)
  fi
  _cab_val=$(printf '%s\n' "$_cab_out" | awk '
    function find_mac(s,   t) {
      t = tolower(s)
      if (match(t, /[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]:[0-9a-f][0-9a-f]/))
        return substr(t, RSTART, RLENGTH)
      return ""
    }
    BEGIN { conn_sum = 0; others = 0 }
    /Connections:[[:space:]]*[0-9]+/ {
      v = $0
      sub(/^.*Connections:[[:space:]]*/, "", v)
      sub(/[^0-9].*$/, "", v)
      if (v + 0 > 0) conn_sum += v + 0
    }
    {
      l = tolower($0)
      if (l ~ /connected/ && l !~ /notconnected|disconnected/) {
        m = find_mac(l)
        if (m != "") seen[m] = 1
        else others++
      }
    }
    END {
      n = 0
      for (k in seen) n++
      if (others > n) n = others
      if (conn_sum > n) n = conn_sum
      print n + 0
    }
  ')
  if [ -z "${1:-}" ]; then
    _CAB_CACHE="$_cab_val"
    _CAB_TS="$_cab_now"
  fi
  printf '%s' "$_cab_val"
}

# classify_rssi_owner <raw_line>
# 输出 matched / single_conn / filtered / unknown。
classify_rssi_owner() {
  _cro_line="${1:-}"
  _cro_id=$(parse_btm_device_id "$_cro_line" 2>/dev/null)
  _cro_car=$(resolve_lynk_car_ble_id 2>/dev/null)
  _cro_count=$(count_active_bt_connections 2>/dev/null)
  case "$_cro_count" in ''|*[!0-9]*) _cro_count=9 ;; esac
  if [ -n "$_cro_id" ] && [ -n "$_cro_car" ]; then
    case "$_cro_id" in
      mac:*)
        case "$_cro_car" in
          mac:*)
            [ "${_cro_id#mac:}" = "${_cro_car#mac:}" ] && { printf '%s' "matched"; return 0; }
            printf '%s' "filtered"; return 1
            ;;
        esac
        ;;
      handle:*)
        case "$_cro_car" in
          handle:*)
            [ "${_cro_id#handle:}" = "${_cro_car#handle:}" ] && { printf '%s' "matched"; return 0; }
            printf '%s' "filtered"; return 1
            ;;
        esac
        ;;
    esac
  fi
  if [ "$_cro_count" -le 1 ]; then
    printf '%s' "single_conn"
    return 0
  fi
  if [ "$STRICT_CAR_BINDING" = "1" ]; then
    printf '%s' "unknown"
    return 1
  fi
  printf '%s' "matched"
  return 0
}

write_car_rssi_live() {
  _wcrl_ts="${1:-0}"
  _wcrl_rssi="${2:-0}"
  _wcrl_src="${3:-unknown}"
  atomic_write "$CAR_RSSI_LIVE_FILE" "$_wcrl_ts $_wcrl_rssi $_wcrl_src"
}

# ---------- GATT 三态解析（P1-14） ----------
# 0=领克已连接；1=完整识别到领克未连接；2=未知/截断/非 dumpsys 结构。
check_lynk_gatt_state_common() {
  _cgs_pkg="${1:-$PKG}"
  dumpsys bluetooth_manager 2>/dev/null | awk -v pkg="$_cgs_pkg" '
    BEGIN {
      p = tolower(pkg)
      gsub(/\./, "\\.", p)
      pkg_re = "^[[:space:]]*" p "([[:space:]]|$)"
      header = 0; map_seen = 0; target_seen = 0; target_conn_seen = 0
      target_connected = 0; target_disconnected = 0
      any_conn_seen = 0
    }
    /BluetoothManagerService|GattService/ { header = 1 }
    /GATT Client Map|GATT Server Map|^GATT[[:space:]]*$/ { header = 1; map_seen = 1 }
    $0 ~ pkg_re {
      target_seen = 1
      in_blk = 1
      next
    }
    in_blk && (/^[[:space:]]*$/ || /^[^[:space:]]/ || /^[[:space:]]+[A-Za-z0-9_]+([.][A-Za-z0-9_]+)+([[:space:]]|$)/ || /^[[:space:]]+(Client|Server|Scanner|Advertise):/) {
      in_blk = 0
      next
    }
    in_blk && /Connections:[[:space:]]*/ {
      target_conn_seen = 1
      any_conn_seen = 1
      if ($0 ~ /Connections:[[:space:]]*[1-9]/) target_connected = 1
      if ($0 ~ /Connections:[[:space:]]*0([[:space:]]|$)/) target_disconnected = 1
    }
    END {
      if (!header) exit 2
      if (target_connected) exit 0
      if (target_seen && !target_conn_seen) exit 2
      if (target_disconnected) exit 1
      if (target_seen) exit 2
      # 只有确认看到完整 GATT Map 段，才允许把“无目标包名”判为未连接。
      if (!map_seen) exit 2
      if (any_conn_seen || map_seen) exit 1
      exit 2
    }
  '
}

# ---------- probe.json 运行态回写（P1-18） ----------
probe_json_set_runtime() {
  _pjsr_mode="${1:-aosp}"
  _pjsr_reason="${2:-}"
  [ -f "$PROBE_JSON_FILE" ] || return 1
  _pjsr_tmp="${PROBE_JSON_FILE}.tmp.$$"
  if awk -v mode="$_pjsr_mode" -v reason="$(_json_awk_escape "$_pjsr_reason")" '
    BEGIN { done = 0; saw_mode = 0 }
    /"adapter_mode"[[:space:]]*:/ {
      sub(/"adapter_mode"[[:space:]]*:[[:space:]]*"[^"]*"/, "\"adapter_mode\": \"" mode "\"")
      saw_mode = 1
      print
      next
    }
    /"adapter_fallback_reason"[[:space:]]*:/ { next }
    /"probed_at"[[:space:]]*:/ && !done {
      print "  \"adapter_fallback_reason\": \"" reason "\","
      done = 1
    }
    { print }
    END {
      if (!done) print "  \"adapter_fallback_reason\": \"" reason "\","
    }
  ' "$PROBE_JSON_FILE" > "$_pjsr_tmp" 2>/dev/null && [ -s "$_pjsr_tmp" ]; then
    mv -f "$_pjsr_tmp" "$PROBE_JSON_FILE" 2>/dev/null && return 0
  fi
  rm -f "$_pjsr_tmp" 2>/dev/null
  return 1
}

_json_awk_escape() {
  printf '%s' "${1:-}" | sed 's/\\/\\\\/g; s/"/\\"/g' | tr -d '\r\n'
}

# 输出当前版本信息，便于日志排查
common_version() {
  printf '%s' "common v2.1.0"
}
