#!/system/bin/sh
# 领克 08 伪 UWB 通用 Root 模块 - 卸载脚本
#
# 完整清理：
#   1. 停止 90/91/92 三守护及其子进程（getevent / logcat 流 / LynkHansWake hold）
#   2. 释放 :dkservice oom_score_adj、撤销 deviceidle 白名单
#   3. 删除 /data/local/tmp/lynk_hans_wake.dex 与运行时 dex 副本
#   4. 清理 pid / flock / fifo / 临时状态文件
#
# 保留：
#   /data/adb/lynk_key/config.conf、home_ssids.conf、日志与 events.jsonl
#   卸载/重装不会丢失用户配置；重新安装后可直接复用。
#   ColorOS Alarm 白名单的 bind mount 在重启后自动消失，无需手工改系统分区。

SELF_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd)
MODDIR="${MODDIR:-$SELF_DIR}"
BASE_DIR="${BASE_DIR:-/data/adb/lynk_key}"
PKG="${PKG:-com.lynkco.customer}"
export MODDIR BASE_DIR PKG

LOG_FILE="$BASE_DIR/uninstall.log"
mkdir -p "$BASE_DIR" 2>/dev/null

say() {
  echo "$1"
  echo "$(date '+%F %T') $1" >> "$LOG_FILE" 2>/dev/null
}

# shellcheck disable=SC1091
if [ -r "$MODDIR/lib/common.sh" ]; then
  . "$MODDIR/lib/common.sh" 2>/dev/null
fi

_proc_start_time() {
  [ -r "/proc/${1:-0}/stat" ] || return 1
  sed 's/^.*) //' "/proc/${1:-0}/stat" 2>/dev/null | tr -s ' ' | cut -d' ' -f20 | head -n 1
}

_proc_cmdline() {
  [ -r "/proc/${1:-0}/cmdline" ] || return 1
  cat "/proc/${1:-0}/cmdline" 2>/dev/null | tr '\0' ' '
}

# P1-01：PID + /proc/PID/stat starttime + cmdline 精确 token 三重校验。
# start 为空时先在当前时刻固化 starttime，后续 TERM/KILL 都用同一份身份复核。
_pid_identity_ok() {
  _pio_pid="${1:-}"
  _pio_start="${2:-}"
  _pio_token="${3:-}"
  case "$_pio_pid" in
    ''|*[!0-9]*) return 1 ;;
  esac
  [ -d "/proc/$_pio_pid" ] || return 1
  [ "$_pio_pid" = "$$" ] && return 1
  _pio_cur=$(_proc_start_time "$_pio_pid")
  case "$_pio_cur" in
    ''|*[!0-9]*) return 1 ;;
  esac
  if [ -n "$_pio_start" ] && [ "$_pio_start" != "0" ] && [ "$_pio_cur" != "$_pio_start" ]; then
    return 1
  fi
  if [ -n "$_pio_token" ]; then
    _pio_cmd=$(_proc_cmdline "$_pio_pid" 2>/dev/null)
    case "$_pio_cmd" in
      *"$_pio_token"*) ;;
      *) return 1 ;;
    esac
  fi
  return 0
}

_kill_pid_verified() {
  _kp_pid="${1:-}"
  _kp_token="${2:-}"
  _kp_start="${3:-}"
  [ -z "$_kp_start" ] && _kp_start=$(_proc_start_time "$_kp_pid" 2>/dev/null)
  _pid_identity_ok "$_kp_pid" "$_kp_start" "$_kp_token" || return 1
  kill -TERM "$_kp_pid" 2>/dev/null
  return 0
}

_kill_pid_hard_verified() {
  _kh_pid="${1:-}"
  _kh_token="${2:-}"
  _kh_start="${3:-}"
  [ -z "$_kh_start" ] && return 1
  _pid_identity_ok "$_kh_pid" "$_kh_start" "$_kh_token" || return 1
  kill -9 "$_kh_pid" 2>/dev/null
}

_stop_pid_file() {
  _spf_file="${1:-}"
  _spf_token="${2:-}"
  [ -f "$_spf_file" ] || return 0
  read -r _spf_pid _spf_start _spf_extra < "$_spf_file" 2>/dev/null
  if _kill_pid_verified "$_spf_pid" "$_spf_token" "$_spf_start"; then
    _spf_wait=0
    while [ -d "/proc/$_spf_pid" ] && [ "$_spf_wait" -lt 20 ]; do
      sleep_us 250000
      _spf_wait=$((_spf_wait + 1))
    done
    if [ -d "/proc/$_spf_pid" ]; then
      _kill_pid_hard_verified "$_spf_pid" "$_spf_token" "$_spf_start"
    fi
  fi
  rm -f "$_spf_file" 2>/dev/null
  return 0
}

_kill_matching_processes() {
  _kmp_token="${1:-}"
  [ -n "$_kmp_token" ] || return 0
  # 只匹配完整模块路径 token；每次杀进程前重新校验 starttime + cmdline。
  _kmp_pids=$(safe_ps_list 2>/dev/null | awk -v pat="$_kmp_token" '
    index($0, pat) > 0 && $1 ~ /^[0-9]+$/ { print $1 }
  ')
  for _kmp_pid in $_kmp_pids; do
    [ "$_kmp_pid" = "$$" ] && continue
    _kmp_start=$(_proc_start_time "$_kmp_pid" 2>/dev/null)
    _kill_pid_verified "$_kmp_pid" "$_kmp_token" "$_kmp_start" >/dev/null 2>&1 || continue
  done
  sleep 1 2>/dev/null || true
  for _kmp_pid in $_kmp_pids; do
    [ "$_kmp_pid" = "$$" ] && continue
    _kmp_start=$(_proc_start_time "$_kmp_pid" 2>/dev/null)
    _kill_pid_hard_verified "$_kmp_pid" "$_kmp_token" "$_kmp_start" >/dev/null 2>&1 || true
  done
  return 0
}

if [ "${LYNK_TEST_MODE:-0}" = "1" ]; then
  return 0 2>/dev/null || exit 0
fi

say "正在卸载 领克08 伪UWB 通用模块 v2.1.0 ..."

# ---------- 1. 停止三守护 ----------
_stop_pid_file "$BASE_DIR/guard.pid" "$MODDIR/core/90_lynk_key_guard.sh"
_stop_pid_file "$BASE_DIR/volkey.pid" "$MODDIR/core/91_lynk_volkey_guard.sh"
_stop_pid_file "$BASE_DIR/autokey.pid" "$MODDIR/core/92_lynk_autokey_guard.sh"

# 守护的所有子进程（watcher 子 shell、getevent、logcat 流）
_kill_matching_processes "$MODDIR/core/90_lynk_key_guard.sh"
_kill_matching_processes "$MODDIR/core/91_lynk_volkey_guard.sh"
_kill_matching_processes "$MODDIR/core/92_lynk_autokey_guard.sh"
for _ge_pid_file in "$BASE_DIR"/.volkey_ev_*.pid; do
  [ -f "$_ge_pid_file" ] || continue
  _ge_pid=$(cat "$_ge_pid_file" 2>/dev/null)
  _kill_pid_verified "$_ge_pid" "getevent" "$(_proc_start_time "$_ge_pid" 2>/dev/null)"
  rm -f "$_ge_pid_file" 2>/dev/null
done
if [ -f "$BASE_DIR/.stream.pid" ]; then
  read -r _st_pid _st_start _st_pgid < "$BASE_DIR/.stream.pid" 2>/dev/null
  _st_token="$BASE_DIR/.rssi.fifo"
  if _kill_pid_verified "$_st_pid" "$_st_token" "$_st_start"; then
    _st_wait=0
    while [ -d "/proc/$_st_pid" ] && [ "$_st_wait" -lt 10 ]; do
      sleep_us 200000
      _st_wait=$((_st_wait + 1))
    done
    if [ -d "/proc/$_st_pid" ]; then
      if [ "${_st_pgid:-0}" = "1" ]; then
        _st_cur_pg=$(sed 's/^.*) //' "/proc/$_st_pid/stat" 2>/dev/null | tr -s ' ' | cut -d' ' -f3)
        [ "$_st_cur_pg" = "$_st_pid" ] && _kill_pid_hard_verified "$_st_pid" "$_st_token" "$_st_start"
      else
        _kill_pid_hard_verified "$_st_pid" "$_st_token" "$_st_start"
      fi
    fi
  fi
  rm -f "$BASE_DIR/.stream.pid" 2>/dev/null
fi

# ---------- 2. 停止 ColorOS LynkHansWake hold ----------
_stop_pid_file "$BASE_DIR/hans_hold.pid" "LynkHansWake hold"
_kill_matching_processes "LynkHansWake hold"

# ---------- 3. 释放系统侧保护 ----------
if command -v release_lynk_oom >/dev/null 2>&1; then
  release_lynk_oom >/dev/null 2>&1
else
  for _oom_pid in $(pidof "$PKG:dkservice" 2>/dev/null); do
    [ -w "/proc/$_oom_pid/oom_score_adj" ] && echo 200 > "/proc/$_oom_pid/oom_score_adj" 2>/dev/null
  done
fi
dumpsys deviceidle whitelist -"$PKG" >/dev/null 2>&1
cmd appops set "$PKG" RUN_ANY_IN_BACKGROUND default >/dev/null 2>&1
am set-standby-bucket "$PKG" default >/dev/null 2>&1

# ---------- 4. 删除 dex 与运行时文件 ----------
rm -f /data/local/tmp/lynk_hans_wake.dex 2>/dev/null
rm -rf /data/system/lynk08_uwb 2>/dev/null
rm -f "$BASE_DIR/hans_wake.dex" 2>/dev/null
rm -f "$BASE_DIR"/guard.pid "$BASE_DIR"/volkey.pid "$BASE_DIR"/autokey.pid 2>/dev/null
rm -f "$BASE_DIR"/.guard.flock "$BASE_DIR"/.volkey.flock "$BASE_DIR"/.autokey.flock 2>/dev/null
rm -f "$BASE_DIR"/.op.flock "$BASE_DIR"/.events.flock "$BASE_DIR"/.config.flock 2>/dev/null
rm -rf "$BASE_DIR"/.guard.flock.d "$BASE_DIR"/.volkey.flock.d "$BASE_DIR"/.autokey.flock.d   "$BASE_DIR"/.op.flock.d "$BASE_DIR"/.events.flock.d "$BASE_DIR"/.config.flock.d 2>/dev/null
rm -f "$BASE_DIR"/.guard_heartbeat "$BASE_DIR"/.car_rssi_live "$BASE_DIR"/.manual_lock_guard   "$BASE_DIR"/.manual_snapshot.* "$BASE_DIR"/.adapter_runtime "$BASE_DIR"/.alarm_wl_mounted 2>/dev/null
rm -f "$BASE_DIR"/.volkey_ev_up.pid "$BASE_DIR"/.volkey_ev_dn.pid "$BASE_DIR"/.volkey_ev_both.pid 2>/dev/null
rm -f "$BASE_DIR"/.rssi.fifo "$BASE_DIR"/.btlog.fifo "$BASE_DIR"/.volkey_*.fifo 2>/dev/null
rm -f "$BASE_DIR"/.volup_down "$BASE_DIR"/.voldown_down 2>/dev/null
rm -f "$BASE_DIR"/.volkey_last_ts "$BASE_DIR"/.vk_seq.* 2>/dev/null
rm -f "$BASE_DIR"/state "$BASE_DIR"/.manual_state 2>/dev/null
rm -f "$BASE_DIR"/paused "$BASE_DIR"/volkey.paused "$BASE_DIR"/autokey.paused 2>/dev/null
rm -f "$BASE_DIR"/probe.env "$BASE_DIR"/probe.json 2>/dev/null
rm -f "$BASE_DIR"/alarm_filterpackages_list.xml 2>/dev/null

say "已停止守护进程并清理运行时文件。"
say "用户配置已保留：$BASE_DIR/config.conf"
say "家庭 Wi-Fi 列表已保留：$BASE_DIR/home_ssids.conf"
say "历史日志/事件已保留：$BASE_DIR/*.log、$BASE_DIR/events.jsonl"
say "ColorOS Alarm 白名单 bind mount 将在重启后自动回滚。"
say "卸载完成，感谢使用。"

exit 0
