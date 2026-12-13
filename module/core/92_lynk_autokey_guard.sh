#!/system/bin/sh
# 领克 08「伪 UWB」靠近自动纯解锁 + 离开自动纯闭锁守护脚本 v11.0（通用 Root 模块版）
#
# 通用化说明：状态机与全部防回归细节完整继承专机版 v10.10；
# 仅将 UID / cgroup / Hans wake / BusyBox 等专机硬编码替换为 common.sh + ROM 适配器。
# v10.10 实机排错修复（2026-12-09）：
#   - 修复车端主动踢断（reason=19）时底层 btm_acl_removed 比 Java GattService 回调 close_cb
#     早 42~55ms 导致的重上膛竞态：handle_acl_event 先等待 200ms 再查 GATT，若仍返 0 则隔 250ms 二次复核。
# v10.9 实机排错修复（2026-12-04）：
#   - 根治冷连握手未完成即被 :dkservice 主动断连（reason=22）重连后，被 AUTO_UNLOCK_COOLDOWN=20s 锁死 12~20s 不解锁问题：
#     真断连（GATT=0）重上膛时将剩余解锁冷却压缩至最多 3s 防抖，重连后 0 延迟恢复秒开；同时为冷却拦截补齐限流诊断日志。
# v10.8 实机排错修复：
#   - check_lynk_gatt_state 改回直接管道 dumpsys bluetooth_manager | awk，根治 Android mksh 外置 printf
#     遇到 ~350KB 蓝牙 dump 触发 Argument list too long (E2BIG) 导致恒返 2(未知) 丢弃全部 RSSI 样本的致命 bug。
# v10.7 终审收敛加固（关闭第二轮复审全部 6 项）：
#   1. 互斥锁统一升级为内核级 flock（进程退出自动释放，无子 Shell $$ 碰撞与残留锁），
#      取消补发改为纯操作序号协作取消，彻底移除对可能持锁子进程的 kill -9；
#   2. 首发自动命令在锁内复核决策起点序号（decision_seq），并采用“先落盘 PENDING_xxx -> 广播 -> 落盘终态”，
#      写盘失败绝不推进状态机或返回成功；
#   3. 严格收紧 check_lynk_gatt_state() 区块边界：截断输出返回 2（未知），遇下一包名/节标题/Connections: 0 立即退出块；
#   4. 流进程清理记录 PID + /proc/PID/stat 启动时间 + PGID，核验完整身份后清理，移除全局 /proc 子串扫描误杀风险；
#   5. 活动流内按时间间隔同时在“读到日志”与“读超时”两条路径检查 :dkservice 存活，服务退出立即停流复位。
# 暂停：touch /data/adb/lynk_key/autokey.paused (或 paused)
# 日志：/data/adb/lynk_key/autokey.log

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

PKG="${PKG:-com.lynkco.customer}"
BUSYBOX="${BUSYBOX:-}"
ACL_SETTLE_US1="${ACL_SETTLE_US1:-200000}"
ACL_SETTLE_US2="${ACL_SETTLE_US2:-250000}"

BASE_DIR="${BASE_DIR:-/data/adb/lynk_key}"
CONF_FILE="$BASE_DIR/config.conf"
PAUSE_ALL="$BASE_DIR/paused"
PAUSE_AK="$BASE_DIR/autokey.paused"
STATE_FILE="$BASE_DIR/state"
MANUAL_STATE_FILE="$BASE_DIR/.manual_state"
OP_LOCK_FILE="$BASE_DIR/.op.flock"
EVENTS_LOCK_FILE="$BASE_DIR/.events.flock"
PID_FILE="$BASE_DIR/autokey.pid"
SINGLETON_LOCK="$BASE_DIR/.autokey.flock"
STREAM_PID_FILE="$BASE_DIR/.stream.pid"
LOG_FILE="$BASE_DIR/autokey.log"
FIFO_FILE="$BASE_DIR/.rssi.fifo"
HANS_WAKE_SRC="${HANS_WAKE_SRC:-$MODDIR/assets/hans_wake.dex}"
HANS_WAKE_DEX="${HANS_WAKE_DEX:-/data/system/lynk08_uwb/hans_wake.dex}"
PROBE_ENV_FILE="$BASE_DIR/probe.env"
CONFIG_SEQ_FILE="$BASE_DIR/.config_seq"
GUARD_HEARTBEAT_FILE="$BASE_DIR/.guard_heartbeat"
MANUAL_LOCK_GUARD_FILE="$BASE_DIR/.manual_lock_guard"
CAR_RSSI_LIVE_FILE="$BASE_DIR/.car_rssi_live"

mkdir -p "$BASE_DIR"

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

# 统一使用 common.sh 的 flock / 可回收目录锁 / sleep_us，避免 92 与公共库两套语义。
cfg_reload_requested=0
if [ "${LYNK_TEST_MODE:-0}" != "1" ]; then
  trap 'cfg_reload_requested=1; [ -n "$sleep_pid" ] && kill "$sleep_pid" 2>/dev/null' USR1

  _claim_singleton() {
    if [ -f "$PID_FILE" ]; then
      old_pid=$(cat "$PID_FILE" 2>/dev/null)
      if [ -n "$old_pid" ] && [ "$old_pid" != "$MY_PID" ] && [ -d "/proc/$old_pid" ]; then
        if cat "/proc/$old_pid/cmdline" 2>/dev/null | tr '\0' ' ' | grep -q "92_lynk_autokey_guard.sh"; then
          return 1
        fi
      fi
    fi
    printf '%s\n' "$MY_PID" > "$PID_FILE.tmp.$MY_PID" && mv -f "$PID_FILE.tmp.$MY_PID" "$PID_FILE"
  }

  MY_PID="$$"
  run_with_lock "$SINGLETON_LOCK" 3 _claim_singleton || exit 0

  until [ "$(getprop sys.boot_completed)" = "1" ]; do
    sleep 5
  done

  uptime_sec=$(awk '{print int($1)}' /proc/uptime 2>/dev/null)
  if [ -n "$uptime_sec" ] && [ "$uptime_sec" -lt 90 ]; then
    sleep 25
  fi
fi

now_epoch() {
  date +%s
}

log() {
  echo "$(date '+%F %T') $1" >> "$LOG_FILE"
  lines=$(wc -l < "$LOG_FILE" 2>/dev/null)
  if [ -n "$lines" ] && [ "$lines" -gt 400 ]; then
    _ltmp=$(mktemp "$LOG_FILE.tmp.XXXXXX" 2>/dev/null || printf '%s' "$LOG_FILE.tmp.$$")
    tail -n 200 "$LOG_FILE" > "$_ltmp" && mv -f "$_ltmp" "$LOG_FILE"
  fi
}

read_manual_seq() {
  _seq=0
  if [ -f "$MANUAL_STATE_FILE" ]; then
    read -r _s _t _q _src < "$MANUAL_STATE_FILE" 2>/dev/null
    case "$_q" in
      ''|*[!0-9]*) _seq=0 ;;
      *) _seq="$_q" ;;
    esac
  fi
  printf '%s' "$_seq"
}

_write_manual_atomic() {
  _mtmp=$(mktemp "$MANUAL_STATE_FILE.tmp.XXXXXX" 2>/dev/null || printf '%s' "$MANUAL_STATE_FILE.tmp.$$")
  if printf '%s %s %s %s\n' "$1" "$2" "$3" "$4" > "$_mtmp" 2>/dev/null && mv -f "$_mtmp" "$MANUAL_STATE_FILE" 2>/dev/null; then
    return 0
  fi
  rm -f "$_mtmp" 2>/dev/null
  return 1
}

# ---------- 人工闭锁持久保护（P0-02） ----------
_manual_source_is_user() {
  case "${1:-}" in
    auto|guard) return 1 ;;
  esac
  return 0
}

_set_manual_lock_guard() {
  _smlg_ts="${1:-0}"
  _smlg_seq="${2:-0}"
  _smlg_src="${3:-manual}"
  manual_lock_guard=1
  manual_lock_ts="$_smlg_ts"
  manual_lock_seq="$_smlg_seq"
  manual_lock_src="$_smlg_src"
  atomic_write "$MANUAL_LOCK_GUARD_FILE" "1 $_smlg_ts $_smlg_seq $_smlg_src"
}

clear_manual_lock_guard() {
  manual_departure_cnt=0
  manual_lock_guard=0
  manual_lock_ts=0
  manual_lock_seq=0
  manual_lock_src=""
  atomic_write "$MANUAL_LOCK_GUARD_FILE" "0 0 0 none"
}

load_manual_lock_guard() {
  manual_lock_guard=0
  manual_lock_ts=0
  manual_lock_seq=0
  manual_lock_src=""
  [ -r "$MANUAL_LOCK_GUARD_FILE" ] || return 1
  read -r _lmlg_on _lmlg_ts _lmlg_seq _lmlg_src < "$MANUAL_LOCK_GUARD_FILE" 2>/dev/null
  if [ "${_lmlg_on:-0}" = "1" ]; then
    manual_lock_guard=1
    manual_lock_ts="${_lmlg_ts:-0}"
    manual_lock_seq="${_lmlg_seq:-0}"
    manual_lock_src="${_lmlg_src:-manual}"
    approach_armed=0
    leave_armed=0
    return 0
  fi
  return 1
}

manual_lock_guard_active() {
  [ "${manual_lock_guard:-0}" = "1" ]
}

_apply_manual_terminal() {
  _amt_st="$1"
  _amt_ts="$2"
  _amt_seq="$3"
  _amt_src="$4"
  _amt_now="$5"
  case "$_amt_st" in
    LOCKED)
      last_lock_ts="$_amt_ts"
      reset_relock_recovery
      if _manual_source_is_user "$_amt_src"; then
        _set_manual_lock_guard "$_amt_ts" "$_amt_seq" "$_amt_src"
        manual_departure_cnt=0
        approach_armed=0
        leave_armed=0
        near_cnt=0
        far_cnt=0
        prev_rssi=""
        prev_rssi_ts=0
        rssi_filter_reset
        log "MANUAL_LOCK_GUARD armed (source=${_amt_src}, seq=${_amt_seq}); auto unlock blocked until confirmed disconnect/manual unlock/departure"
      else
        leave_armed=0
      fi
      ;;
    UNLOCKED)
      if _manual_source_is_user "$_amt_src"; then
        clear_manual_lock_guard
      fi
      approach_armed=0
      leave_armed=1
      last_unlock_ts="$_amt_ts"
      last_lock_ts=0
      reset_relock_recovery
      ;;
  esac
}

# 在 OP_LOCK 临界区内一次读出 STATE/TS/SEQ/SOURCE，并标记 PENDING/APPLIED。
# 输出不会反向修改父 Shell 全局变量；调用方随后用 _consume_manual_snapshot 应用。
_manual_snapshot_locked() {
  _msl_now="$1"
  _msl_out="$2"
  _msl_st=""; _msl_ts=""; _msl_seq=0; _msl_src=""
  if [ -f "$MANUAL_STATE_FILE" ]; then
    read -r _msl_st _msl_ts _msl_seq _msl_src < "$MANUAL_STATE_FILE" 2>/dev/null
  fi
  case "$_msl_seq" in ''|*[!0-9]*) _msl_seq=0 ;; esac
  case "$_msl_ts" in ''|*[!0-9]*) _msl_ts=0 ;; esac
  _msl_newer=0
  if [ "$_msl_seq" -gt 0 ]; then
    [ "$_msl_seq" -gt "$last_manual_sync_seq" ] && _msl_newer=1
  elif [ "$_msl_ts" -gt "$last_manual_sync_ts" ] 2>/dev/null; then
    _msl_newer=1
  fi
  _msl_applied=0
  _msl_pending=0
  case "$_msl_st" in
    PENDING_*)
      # PENDING 只阻止本次自动发令，绝不推进 last_manual_sync_seq。
      _msl_pending=1
      ;;
    LOCKED|UNLOCKED)
      [ "$_msl_newer" = "1" ] && _msl_applied=1
      ;;
  esac
  printf '%s %s %s %s %s %s
'     "${_msl_st:-NONE}" "$_msl_ts" "$_msl_seq" "${_msl_src:-none}"     "$_msl_applied" "$_msl_pending" > "$_msl_out" 2>/dev/null
}

snapshot_manual_state() {
  _sms_now="${1:-$(now_epoch)}"
  if [ "$#" -ge 2 ] && [ -n "${2:-}" ]; then
    _sms_out="$2"
    _sms_keep=1
  else
    _sms_out="$BASE_DIR/.manual_snapshot.$$"
    _sms_keep=0
  fi
  run_with_lock "$OP_LOCK_FILE" 3 _manual_snapshot_locked "$_sms_now" "$_sms_out"
  _sms_rc=$?
  [ "$_sms_rc" -eq 0 ] && cat "$_sms_out" 2>/dev/null
  [ "$_sms_keep" = "1" ] || rm -f "$_sms_out" 2>/dev/null
  return "$_sms_rc"
}

_consume_manual_snapshot() {
  _cms_file="$1"
  _cms_now="$2"
  [ -r "$_cms_file" ] || return 1
  read -r _cms_st _cms_ts _cms_seq _cms_src _cms_applied _cms_pending < "$_cms_file" 2>/dev/null
  case "$_cms_seq" in ''|*[!0-9]*) _cms_seq=0 ;; esac
  case "$_cms_ts" in ''|*[!0-9]*) _cms_ts=0 ;; esac
  snapshot_decision_seq="$_cms_seq"
  manual_pending="${_cms_pending:-0}"
  if [ "${_cms_applied:-0}" = "1" ]; then
    [ "$_cms_seq" -gt "$last_manual_sync_seq" ] && last_manual_sync_seq="$_cms_seq"
    [ "$_cms_ts" -gt 0 ] && last_manual_sync_ts="$_cms_ts"
    _apply_manual_terminal "$_cms_st" "$_cms_ts" "$_cms_seq" "$_cms_src" "$_cms_now"
  fi
  return 0
}

_append_uwb_event() {
  ev_file="$BASE_DIR/events.jsonl"
  echo "{\"ts\":${1},\"time\":\"${2}\",\"source\":\"uwb\",\"action\":\"${3}\",\"rssi\":${4},\"posture\":\"${5}\",\"woke\":${6},\"retry\":${7}}" >> "$ev_file"
  ev_lines=$(wc -l < "$ev_file" 2>/dev/null)
  if [ -n "$ev_lines" ] && [ "$ev_lines" -gt 600 ]; then
    _etmp=$(mktemp "$ev_file.tmp.XXXXXX" 2>/dev/null || printf '%s' "$ev_file.tmp.$$")
    tail -n 500 "$ev_file" > "$_etmp" && mv -f "$_etmp" "$ev_file"
  fi
}

emit_uwb_event() {
  ev_action="$1"
  ev_rssi="$2"
  ev_posture="$3"
  ev_woke="$4"
  ev_retry="$5"
  (
    ev_ts=$(now_epoch)
    ev_time=$(date '+%F %T')
    run_with_lock "$EVENTS_LOCK_FILE" 3 _append_uwb_event "$ev_ts" "$ev_time" "$ev_action" "$ev_rssi" "$ev_posture" "$ev_woke" "$ev_retry"
    am broadcast --user 0 -a "com.lynk.uwb.ACTION_KEY_EVENT" -p "com.lynk.uwb" \
      --es source "uwb" --es action "$ev_action" --ei rssi "$ev_rssi" \
      --es posture "$ev_posture" --ei woke "$ev_woke" --ei retry "$ev_retry" --el ts "$ev_ts" >/dev/null 2>&1
  ) &
}

load_conf() {
  load_common_defaults
  CONFIG_PRESENT=0
  CONFIG_INTEGRITY_WARN=0
  if [ -f "$CONF_FILE" ]; then
    CONFIG_PRESENT=1
    load_config_safe "$CONF_FILE"
    _lcf_rc=$?
    [ "$_lcf_rc" -eq 2 ] && CONFIG_INTEGRITY_WARN=1
  fi
  # 配置缺失或含非法项：观察模式强制开启，只记录不发令。
  if [ "$CONFIG_PRESENT" = "0" ] || [ "$CONFIG_INTEGRITY_WARN" = "1" ]; then
    OBSERVE_ONLY_MODE=1
  fi
  case "${TEMP_PAUSE_UNTIL:-0}" in
    ''|*[!0-9]*|-*) TEMP_PAUSE_UNTIL=0 ;;
  esac
  [ "$TEMP_PAUSE_UNTIL" -lt 0 ] 2>/dev/null && TEMP_PAUSE_UNTIL=0
  last_conf_load_ts=$(now_epoch)
  # 内容发生变化时推进配置代次，使旧冷连补发立即失效。
  if [ "$CONFIG_PRESENT" = "1" ]; then
    config_touch_generation "$CONF_FILE" >/dev/null 2>&1 || true
  fi
}

# 锁内只读解析：不推进配置代次、不申请其他锁，避免嵌套死锁。
load_conf_ro() {
  load_common_defaults
  CONFIG_PRESENT=0
  CONFIG_INTEGRITY_WARN=0
  if [ -f "$CONF_FILE" ]; then
    CONFIG_PRESENT=1
    load_config_safe "$CONF_FILE"
    [ "$?" -eq 2 ] && CONFIG_INTEGRITY_WARN=1
  fi
  if [ "$CONFIG_PRESENT" = "0" ] || [ "$CONFIG_INTEGRITY_WARN" = "1" ]; then
    OBSERVE_ONLY_MODE=1
  fi
}

ensure_btm_acl_logtag() {
  command -v getprop >/dev/null 2>&1 || return 1
  if [ "$(getprop log.tag.btm_acl 2>/dev/null)" != "D" ]; then
    setprop log.tag.btm_acl D >/dev/null 2>&1
  fi
  if [ "$(getprop persist.log.tag.btm_acl 2>/dev/null)" != "D" ]; then
    setprop persist.log.tag.btm_acl D >/dev/null 2>&1
  fi
}

wake_hans_if_needed() {
  uid=$(get_lynk_uid)
  [ -z "$uid" ] && return 1
  adapter_wake_if_frozen "$PKG" "$uid"
}

is_screen_off() {
  wake=$(dumpsys power 2>/dev/null | grep "mWakefulness=" | head -n 1)
  case "$wake" in
    *Awake*) return 1 ;;
    *) return 0 ;;
  esac
}

vib_unlock() {
  cmd vibrator_manager synced oneshot 80 >/dev/null 2>&1
}

vib_lock() {
  cmd vibrator_manager synced oneshot 70 >/dev/null 2>&1
  if [ -x "$BUSYBOX" ]; then
    "$BUSYBOX" usleep 140000
  else
    sleep 1
  fi
  cmd vibrator_manager synced oneshot 70 >/dev/null 2>&1
}

# 统一发令临界区（在 flock 内运行）：
# 1) 复核暂停、场景、以及决策起点序号 decision_seq（期间若 App/音量键已操作则丢弃旧样本）
# 2) 先落盘 PENDING_xxx 新代次（立即作废任何旧补发；写盘失败则中止不广播）
# 3) 执行 am broadcast
# 4) 广播成功再落盘终态（仅终态落盘成功才返回 0）；广播失败写 FAILED_xxx 并返回失败
_do_auto_op_locked() {
  _cmd_val="$1"
  _state_word="$2"
  _ts="$3"
  _src="$4"
  _expected_seq="$5"
  _seq_out="$6"
  _expected_cfg="${7:-0}"

  if [ -f "$PAUSE_ALL" ] || [ -f "$PAUSE_AK" ] || temp_pause_active \
    || [ "$(cat "$STATE_FILE" 2>/dev/null)" != "OUTSIDE_ACTIVE" ]; then
    return 10
  fi
  if ! guard_heartbeat_fresh; then
    return 17
  fi

  # 锁内重新读取完整 manual_state：PENDING 代次禁止发令；终态序号必须等于决策起点。
  _cur=0
  _cur_st=""
  if [ -f "$MANUAL_STATE_FILE" ]; then
    read -r _cur_st _cur_ts _cur_seq _cur_src < "$MANUAL_STATE_FILE" 2>/dev/null
    case "$_cur_seq" in ''|*[!0-9]*) _cur_seq=0 ;; esac
    _cur="$_cur_seq"
  fi
  case "$_cur_st" in
    PENDING_*) return 15 ;;
  esac
  if [ "$_cur" != "$_expected_seq" ]; then
    return 11
  fi

  # 锁内重新解析有效配置与配置代次：关闭自动功能/改配置/进观察模式后旧决策立即作废。
  _now_cfg=$(config_seq_get)
  if [ "$_now_cfg" != "$_expected_cfg" ]; then
    return 16
  fi
  load_conf_ro
  if [ "$_state_word" = "UNLOCKED" ] && [ "$AUTO_UNLOCK_ENABLE" != "1" ]; then
    return 18
  fi
  if [ "$_state_word" = "LOCKED" ] && [ "$AUTO_LOCK_ENABLE" != "1" ]; then
    return 18
  fi
  if temp_pause_active; then
    return 10
  fi
  if [ "$OBSERVE_ONLY_MODE" = "1" ]; then
    # 观察模式：不落 PENDING、不发广播，由调用方写 OBSERVE_* 日志。
    return 20
  fi
  if [ "$_state_word" = "UNLOCKED" ] && manual_lock_guard_active; then
    return 19
  fi

  _next=$((_cur + 1))
  if ! _write_manual_atomic "PENDING_${_state_word}" "$_ts" "$_next" "$_src"; then
    return 12
  fi

  if am broadcast --user 0 -a "$DK_CTRL_ACTION" -f 0x10000010 --ei "$DK_CTRL_EXTRA_KEY" "$_cmd_val" >/dev/null 2>&1; then
    if _write_manual_atomic "$_state_word" "$_ts" "$_next" "$_src"; then
      printf '%s\n' "$_next" > "$_seq_out"
      return 0
    fi
    return 13
  else
    _write_manual_atomic "FAILED_${_state_word}" "$_ts" "$_next" "$_src" >/dev/null 2>&1
    return 14
  fi
}

send_and_commit_op() {
  _cmd_val="$1"
  _state_word="$2"
  _ts="$3"
  _src="$4"
  _expected_seq="$5"
  _expected_cfg="${6:-${decision_cfg_seq:-0}}"

  woke=0
  if wake_hans_if_needed; then
    woke=1
  fi
  LAST_HANS_WOKE="$woke"

  _seq_tmp=$(mktemp "$BASE_DIR/.ak_seq.XXXXXX" 2>/dev/null || printf '%s' "$BASE_DIR/.ak_seq.$$")
  run_with_lock "$OP_LOCK_FILE" 3 _do_auto_op_locked "$_cmd_val" "$_state_word" "$_ts" "$_src" "$_expected_seq" "$_seq_tmp" "$_expected_cfg"
  _rc=$?
  _committed_seq=$(cat "$_seq_tmp" 2>/dev/null)
  rm -f "$_seq_tmp" 2>/dev/null

  if [ "$_rc" -eq 0 ] && [ -n "$_committed_seq" ]; then
    LAST_OP_SEQ="$_committed_seq"
    last_manual_sync_seq="$_committed_seq"
    last_manual_sync_ts="$_ts"
    return 0
  fi
  return "$_rc"
}

was_recently_manual_locked() {
  now_t="$1"
  [ ! -f "$MANUAL_STATE_FILE" ] && return 1
  read -r m_st m_ts m_seq m_src < "$MANUAL_STATE_FILE" 2>/dev/null
  if [ "$m_st" = "LOCKED" ] && _manual_source_is_user "$m_src" && [ -n "$m_ts" ]; then
    if [ $((now_t - m_ts)) -ge 0 ] && [ $((now_t - m_ts)) -le 45 ]; then
      return 0
    fi
  fi
  return 1
}

# 统一三态 GATT 解析：0=已连；1=完整输出确认未连；2=未知/截断。
check_lynk_gatt_state() {
  check_lynk_gatt_state_common "$PKG"
}

parse_rssi_from_line() {
  _raw="$1"
  _after="${_raw##*rssi:}"
  [ "$_after" = "$_raw" ] && return 1
  _val=$(printf '%s' "$_after" | sed 's/^[[:space:]]*//; s/[[:space:]].*//')
  case "$_val" in
    -[0-9]|-[0-9][0-9]|-[0-9][0-9][0-9]|[0-9]|[0-9][0-9])
      if [ "$_val" -ge -127 ] && [ "$_val" -le 20 ] 2>/dev/null; then
        printf '%s' "$_val"
        return 0
      fi
      ;;
  esac
  return 1
}

_invalidate_pending_retries_locked() {
  _tag="$1"
  _ts="$2"
  _cur=$(read_manual_seq)
  _next=$((_cur + 1))
  _write_manual_atomic "$_tag" "$_ts" "$_next" "auto"
}

invalidate_pending_retries() {
  run_with_lock "$OP_LOCK_FILE" 3 _invalidate_pending_retries_locked "${1:-DISCONNECTED}" "$(now_epoch)" >/dev/null 2>&1
}

sync_manual_state() {
  now_t="$1"
  [ ! -f "$MANUAL_STATE_FILE" ] && return
  read -r m_st m_ts m_seq m_src < "$MANUAL_STATE_FILE" 2>/dev/null
  [ -z "$m_ts" ] && return
  case "$m_seq" in
    ''|*[!0-9]*) m_seq=0 ;;
  esac
  # PENDING 只阻止发令，绝不提前消费终态序号。
  case "$m_st" in
    PENDING_*) manual_pending=1; return ;;
  esac
  manual_pending=0
  _is_newer=0
  if [ "$m_seq" -gt 0 ]; then
    [ "$m_seq" -gt "$last_manual_sync_seq" ] && _is_newer=1
  else
    [ "$m_ts" -gt "$last_manual_sync_ts" ] 2>/dev/null && _is_newer=1
  fi
  if [ "$_is_newer" = "1" ]; then
    last_manual_sync_ts="$m_ts"
    [ "$m_seq" -gt "$last_manual_sync_seq" ] && last_manual_sync_seq="$m_seq"
    _apply_manual_terminal "$m_st" "$m_ts" "$m_seq" "$m_src" "$now_t"
  fi
}

# 状态机变量
stream_pid=""
stream_start_ts=""
stream_is_pgid=0
near_cnt=0
far_cnt=0
approach_armed=1
leave_armed=0
last_unlock_ts=0
last_cooldown_log_ts=0
last_lock_ts=0
last_rssi_ts=0
conn_first_rssi_ts=0
last_manual_sync_ts=0
last_manual_sync_seq=0
LAST_OP_SEQ=0
prev_rssi=""
prev_rssi_ts=0
last_conf_load_ts=0
last_housekeep_ts=0
last_svc_check_ts=0
LAST_HANS_WOKE=0
stream_dirty=1
manual_pending=0
manual_lock_guard=0
manual_lock_ts=0
manual_lock_seq=0
manual_lock_src=""
manual_departure_cnt=0
lock_rebound_guard_until=0
conn_session=0
decision_cfg_seq=0
snapshot_decision_seq=0
last_filter_log_ts=0
last_binding_diag_ts=0
last_wired_block_log_ts=0
# 非对称 RSSI 滤波器状态（3点滑动中位值 + 靠车快跟/离车慢降 EMA，纯整数 0-fork）
rssi_flt_has=0
rssi_flt_ema_x100=0
rssi_flt_last_ts=0
rssi_flt_out=0
rssi_win_cnt=0
rssi_win_0=0; rssi_win_ts0=0
rssi_win_1=0; rssi_win_ts1=0
rssi_win_2=0; rssi_win_ts2=0
# 自动回锁单次重开（Relock Recovery）状态
relock_recovery_used=0
relock_dipped=0
post_unlock_min_rssi=""

rssi_filter_reset() {
  rssi_flt_has=0
  rssi_flt_ema_x100=0
  rssi_flt_last_ts=0
  rssi_flt_out=0
  rssi_win_cnt=0
  rssi_win_0=0; rssi_win_ts0=0
  rssi_win_1=0; rssi_win_ts1=0
  rssi_win_2=0; rssi_win_ts2=0
}

rssi_filter_update() {
  _rf_raw="$1"
  _rf_now="$2"

  if [ "${RSSI_FILTER_ENABLE:-1}" != "1" ]; then
    rssi_flt_out="$_rf_raw"
    return 0
  fi

  # 间隔超过 3 秒自动重置，避免陈旧值拖累新连接/久停后的首帧秒开
  if [ "$rssi_flt_has" = "1" ] && [ $((_rf_now - rssi_flt_last_ts)) -gt 3 ]; then
    rssi_filter_reset
  fi

  # 维护最近 3 点滑窗（淘汰 >3s 旧样本）
  if [ "$rssi_win_cnt" -eq 0 ]; then
    rssi_win_0="$_rf_raw"; rssi_win_ts0="$_rf_now"
    rssi_win_cnt=1
  elif [ "$rssi_win_cnt" -eq 1 ]; then
    if [ $((_rf_now - rssi_win_ts0)) -gt 3 ]; then
      rssi_win_0="$_rf_raw"; rssi_win_ts0="$_rf_now"
      rssi_win_cnt=1
    else
      rssi_win_1="$_rf_raw"; rssi_win_ts1="$_rf_now"
      rssi_win_cnt=2
    fi
  elif [ "$rssi_win_cnt" -eq 2 ]; then
    if [ $((_rf_now - rssi_win_ts1)) -gt 3 ]; then
      rssi_win_0="$_rf_raw"; rssi_win_ts0="$_rf_now"
      rssi_win_cnt=1
    elif [ $((_rf_now - rssi_win_ts0)) -gt 3 ]; then
      rssi_win_0="$rssi_win_1"; rssi_win_ts0="$rssi_win_ts1"
      rssi_win_1="$_rf_raw"; rssi_win_ts1="$_rf_now"
      rssi_win_cnt=2
    else
      rssi_win_2="$_rf_raw"; rssi_win_ts2="$_rf_now"
      rssi_win_cnt=3
    fi
  else
    rssi_win_0="$rssi_win_1"; rssi_win_ts0="$rssi_win_ts1"
    rssi_win_1="$rssi_win_2"; rssi_win_ts1="$rssi_win_ts2"
    rssi_win_2="$_rf_raw"; rssi_win_ts2="$_rf_now"
    if [ $((_rf_now - rssi_win_ts0)) -gt 3 ]; then
      rssi_win_0="$rssi_win_1"; rssi_win_ts0="$rssi_win_ts1"
      rssi_win_1="$rssi_win_2"; rssi_win_ts1="$rssi_win_ts2"
      rssi_win_cnt=2
    fi
  fi

  # 计算滑窗中位值（定点 *100）
  if [ "$rssi_win_cnt" -eq 1 ]; then
    _rf_med_x100=$((rssi_win_0 * 100))
  elif [ "$rssi_win_cnt" -eq 2 ]; then
    _rf_med_x100=$(((rssi_win_0 + rssi_win_1) * 50))
  else
    _m_a="$rssi_win_0"; _m_b="$rssi_win_1"; _m_c="$rssi_win_2"
    if [ "$_m_a" -le "$_m_b" ]; then
      if [ "$_m_b" -le "$_m_c" ]; then _rf_med="$_m_b"
      elif [ "$_m_a" -le "$_m_c" ]; then _rf_med="$_m_c"
      else _rf_med="$_m_a"; fi
    else
      if [ "$_m_a" -le "$_m_c" ]; then _rf_med="$_m_a"
      elif [ "$_m_b" -le "$_m_c" ]; then _rf_med="$_m_c"
      else _rf_med="$_m_b"; fi
    fi
    _rf_med_x100=$((_rf_med * 100))
  fi

  if [ "$rssi_flt_has" = "0" ]; then
    rssi_flt_ema_x100="$_rf_med_x100"
    rssi_flt_has=1
  else
    _rf_dt=$((_rf_now - rssi_flt_last_ts))
    [ "$_rf_dt" -lt 0 ] && _rf_dt=0
    if [ "$_rf_med_x100" -ge "$rssi_flt_ema_x100" ]; then
      # 靠车上升：tau=350ms 快跟
      case "$_rf_dt" in
        0) _rf_alpha=76 ;;
        1) _rf_alpha=94 ;;
        *) _rf_alpha=100 ;;
      esac
    else
      # 离车衰减：tau=750ms 慢降抗抖
      case "$_rf_dt" in
        0) _rf_alpha=49 ;;
        1) _rf_alpha=74 ;;
        2) _rf_alpha=93 ;;
        *) _rf_alpha=98 ;;
      esac
    fi
    _rf_num=$((rssi_flt_ema_x100 * (100 - _rf_alpha) + _rf_med_x100 * _rf_alpha))
    if [ "$_rf_num" -ge 0 ]; then
      rssi_flt_ema_x100=$(((_rf_num + 50) / 100))
    else
      rssi_flt_ema_x100=$(((_rf_num - 50) / 100))
    fi
  fi

  rssi_flt_last_ts="$_rf_now"
  if [ "$rssi_flt_ema_x100" -ge 0 ]; then
    rssi_flt_out=$(((rssi_flt_ema_x100 + 50) / 100))
  else
    rssi_flt_out=$(((rssi_flt_ema_x100 - 50) / 100))
  fi
}

# 仅在即将触发自动离车闭锁时按需检查有线充电状态（零轮询、零常驻耗电）。
# 返回 0 表示正在有线充电（USB/AC），返回 1 表示未插线或无线充电。
is_wired_charging() {
  if [ -n "${MOCK_WIRED_CHARGING:-}" ]; then
    [ "$MOCK_WIRED_CHARGING" = "1" ] && return 0
    return 1
  fi
  _iwc_saw_sysfs=0
  for _iwc_dir in /sys/class/power_supply/*; do
    [ -r "$_iwc_dir/type" ] && [ -r "$_iwc_dir/online" ] || continue
    _iwc_saw_sysfs=1
    _iwc_type=$(cat "$_iwc_dir/type" 2>/dev/null)
    _iwc_on=$(cat "$_iwc_dir/online" 2>/dev/null)
    [ "$_iwc_on" = "1" ] || continue
    case "$_iwc_type" in
      USB|USB_*|Mains) return 0 ;;
    esac
  done
  if [ "$_iwc_saw_sysfs" = "0" ] && command -v dumpsys >/dev/null 2>&1; then
    _iwc_bat=$(dumpsys battery 2>/dev/null)
    case "$_iwc_bat" in
      *"AC powered: true"*|*"USB powered: true"*) return 0 ;;
    esac
  fi
  return 1
}

reset_relock_recovery() {
  relock_recovery_used=0
  relock_dipped=0
  post_unlock_min_rssi=""
}

kill_verified_stream() {
  _kp="$1"
  _kst="$2"
  _kpg="$3"
  { [ -z "$_kp" ] || [ "$_kp" = "$$" ]; } && return
  [ -d "/proc/$_kp" ] || return
  if [ -n "$_kst" ]; then
    _cur_st=$(get_proc_start_time "$_kp")
    [ "$_cur_st" != "$_kst" ] && return
  fi
  if [ "$_kpg" = "1" ]; then
    _cur_pg=$(get_proc_pgid "$_kp")
    if [ "$_cur_pg" = "$_kp" ]; then
      kill -9 -- -"$_kp" 2>/dev/null
    fi
  fi
  kill -9 "$_kp" 2>/dev/null
}

kill_tracked_stream_file() {
  if [ -f "$STREAM_PID_FILE" ]; then
    read -r _sp _sst _spg < "$STREAM_PID_FILE" 2>/dev/null
    kill_verified_stream "$_sp" "$_sst" "$_spg"
    rm -f "$STREAM_PID_FILE"
  fi
}

stop_stream() {
  if [ -z "$stream_pid" ] && [ "$stream_dirty" = "0" ]; then
    return
  fi
  exec 3>&- 3<&-
  if [ -n "$stream_pid" ]; then
    kill_verified_stream "$stream_pid" "$stream_start_ts" "$stream_is_pgid"
    wait "$stream_pid" 2>/dev/null
    stream_pid=""
    stream_start_ts=""
    stream_is_pgid=0
  fi
  kill_tracked_stream_file
  rm -f "$FIFO_FILE" "$BASE_DIR/.btlog.fifo"
  stream_dirty=0
}

if [ "${LYNK_TEST_MODE:-0}" != "1" ]; then
  trap '[ -n "$sleep_pid" ] && kill "$sleep_pid" 2>/dev/null; stop_stream; exit 0' INT TERM EXIT
fi

reset_conn_state() {
  conn_first_rssi_ts="$1"
  if manual_lock_guard_active; then
    approach_armed=0
  else
    approach_armed=1
  fi
  leave_armed=0
  near_cnt=0
  far_cnt=0
  prev_rssi=""
  prev_rssi_ts=0
  last_cooldown_log_ts=0
  lock_rebound_guard_until=0
  rssi_filter_reset
  reset_relock_recovery
}

relax_unlock_cooldown_on_disconnect() {
  _now_d=$(now_epoch)
  if [ "$last_unlock_ts" -gt 0 ] && [ "$AUTO_UNLOCK_COOLDOWN" -gt 3 ] 2>/dev/null; then
    _cap_ts=$((_now_d - AUTO_UNLOCK_COOLDOWN + 3))
    if [ "$last_unlock_ts" -gt "$_cap_ts" ]; then
      last_unlock_ts="$_cap_ts"
    fi
  fi
  last_cooldown_log_ts=0
}

# ACL 断开事件同样做归属校验；其他设备断开不得重置领克会话。
_acl_event_belongs_to_car() {
  _aeb_line="$1"
  _aeb_id=$(parse_btm_device_id "$_aeb_line" 2>/dev/null)
  _aeb_car=$(resolve_lynk_car_ble_id 2>/dev/null)
  [ -z "$_aeb_id" ] && return 0
  [ -z "$_aeb_car" ] && return 0
  case "$_aeb_id:$_aeb_car" in
    mac:*:mac:*)
      [ "${_aeb_id#mac:}" = "${_aeb_car#mac:}" ] && return 0
      return 1
      ;;
    handle:*:handle:*)
      [ "${_aeb_id#handle:}" = "${_aeb_car#handle:}" ] && return 0
      return 1
      ;;
  esac
  return 0
}

handle_acl_event() {
  _acl_line="$1"
  case "$_acl_line" in
    *"btm_acl_removed"*|*"BTM_ACL_REMOVED"*)
      if ! _acl_event_belongs_to_car "$_acl_line"; then
        _now_af=$(now_epoch)
        if [ $((_now_af - last_filter_log_ts)) -ge 10 ]; then
          last_filter_log_ts="$_now_af"
          log "FILTERED_OTHER_DEV acl_removed (not target car): $_acl_line"
        fi
        return
      fi
      if [ "$ACL_SETTLE_US1" -gt 0 ] 2>/dev/null; then
        sleep_us "$ACL_SETTLE_US1"
      fi
      check_lynk_gatt_state
      _acl_gatt_rc=$?
      if [ "$_acl_gatt_rc" -eq 0 ] && [ "$ACL_SETTLE_US2" -gt 0 ] 2>/dev/null; then
        sleep_us "$ACL_SETTLE_US2"
        check_lynk_gatt_state
        _acl_gatt_rc=$?
      fi
      if [ "$_acl_gatt_rc" -eq 1 ]; then
        invalidate_pending_retries "DISCONNECTED"
        if [ "$approach_armed" != "1" ] || [ "$leave_armed" != "0" ]; then
          log "BLE ACL removed (GATT=0) -> re-armed approach_unlock"
        fi
        # 真断连是解除人工闭锁保护、允许下一次“新连接”的唯一自动路径。
        if manual_lock_guard_active; then
          log "MANUAL_LOCK_GUARD cleared: confirmed GATT disconnect; next new connection may re-arm"
          clear_manual_lock_guard
        fi
        conn_session=$((conn_session + 1))
        relax_unlock_cooldown_on_disconnect
        reset_conn_state 0
        last_rssi_ts=0
      fi
      ;;
  esac
}

# 补发前完整门禁（P0-06）：重新读配置、配置代次、暂停、场景、心跳、GATT、人工状态、连接会话。
_retry_gate() {
  _rg_seq="$1"
  _rg_cfg="$2"
  _rg_session="$3"
  # 补发子 Shell 自己检测 config.conf 内容变化并推进代次，防止未收到 USR1 时漏取消。
  config_touch_generation "$CONF_FILE" >/dev/null 2>&1 || true
  load_conf_ro
  [ "$AUTO_UNLOCK_ENABLE" = "1" ] || return 1
  [ "$OBSERVE_ONLY_MODE" = "0" ] || return 1
  [ "$(config_seq_get)" = "$_rg_cfg" ] || return 1
  auto_control_paused && return 1
  [ "$(cat "$STATE_FILE" 2>/dev/null)" = "OUTSIDE_ACTIVE" ] || return 1
  [ "$conn_session" = "$_rg_session" ] || return 1
  guard_heartbeat_fresh || return 1
  manual_lock_guard_active && return 1
  check_lynk_gatt_state
  [ $? -eq 0 ] || return 1
  read -r _rg_st _rg_ts _rg_ms _rg_src < "$MANUAL_STATE_FILE" 2>/dev/null
  [ "$_rg_st" = "UNLOCKED" ] || return 1
  [ "$_rg_ms" = "$_rg_seq" ] || return 1
  return 0
}

_do_retry_stage_locked() {
  _my_seq="$1"
  _my_cfg="$2"
  _my_session="$3"
  if [ -f "$PAUSE_ALL" ] || [ -f "$PAUSE_AK" ] || temp_pause_active \
    || [ "$(cat "$STATE_FILE" 2>/dev/null)" != "OUTSIDE_ACTIVE" ]; then
    return 1
  fi
  guard_heartbeat_fresh || return 1
  load_conf_ro
  [ "$AUTO_UNLOCK_ENABLE" = "1" ] || return 1
  [ "$OBSERVE_ONLY_MODE" = "0" ] || return 1
  [ "$(config_seq_get)" = "$_my_cfg" ] || return 1
  [ "$conn_session" = "$_my_session" ] || return 1
  manual_lock_guard_active && return 1
  check_lynk_gatt_state
  [ $? -eq 0 ] || return 1
  read -r _ms _mt _mq _msrc < "$MANUAL_STATE_FILE" 2>/dev/null
  case "$_ms" in
    PENDING_*) return 1 ;;
  esac
  if [ "$_ms" != "UNLOCKED" ] || [ "$_mq" != "$_my_seq" ]; then
    return 1
  fi
  am broadcast --user 0 -a "$DK_CTRL_ACTION" -f 0x10000010 --ei "$DK_CTRL_EXTRA_KEY" "$DK_CMD_UNLOCK" >/dev/null 2>&1
}

run_retry_stage() {
  _my_seq="$1"
  _my_cfg="${2:-$(config_seq_get)}"
  _my_session="${3:-$conn_session}"
  _retry_gate "$_my_seq" "$_my_cfg" "$_my_session" || return 1
  run_with_lock "$OP_LOCK_FILE" 3 _do_retry_stage_locked "$_my_seq" "$_my_cfg" "$_my_session"
}

schedule_cold_retry() {
  _my_seq="$1"
  _retry_t1="$2"
  _retry_t2="$3"
  _sched_cfg=$(config_seq_get)
  _sched_session="$conn_session"
  # 纯协作取消：任何配置/序号/会话变化都会让旧补发在门禁处静默退出。
  (
    sleep "$_retry_t1"
    run_retry_stage "$_my_seq" "$_sched_cfg" "$_sched_session" || exit 0
    sleep "$_retry_t2"
    run_retry_stage "$_my_seq" "$_sched_cfg" "$_sched_session" >/dev/null 2>&1
  ) &
}

_hms_seconds() {
  _hs_raw="${1:-0:0:0}"
  _hs_h=${_hs_raw%%:*}; _hs_rest=${_hs_raw#*:}
  _hs_m=${_hs_rest%%:*}; _hs_s=${_hs_rest#*:}
  _hs_h=${_hs_h#0}; [ -z "$_hs_h" ] && _hs_h=0
  _hs_m=${_hs_m#0}; [ -z "$_hs_m" ] && _hs_m=0
  _hs_s=${_hs_s#0}; [ -z "$_hs_s" ] && _hs_s=0
  printf '%s' "$((_hs_h * 3600 + _hs_m * 60 + _hs_s))"
}

_should_log_filter() {
  _slf_now=$(now_epoch)
  if [ $((_slf_now - last_filter_log_ts)) -ge 10 ]; then
    last_filter_log_ts="$_slf_now"
    return 0
  fi
  return 1
}

handle_rssi_sample() {
  line_raw="$1"
  rssi_val="$2"
  now_ts=$(now_epoch)

  if auto_control_paused || [ "$(cat "$STATE_FILE" 2>/dev/null)" != "OUTSIDE_ACTIVE" ]; then
    return
  fi

  if [ $((now_ts - last_conf_load_ts)) -ge 8 ]; then
    load_conf
  fi

  hms=$(printf '%s' "$line_raw" | sed -n 's/^[0-9][0-9]-[0-9][0-9] \([0-9][0-9]:[0-9][0-9]:[0-9][0-9]\)\..*/\1/p')
  if [ -n "$hms" ]; then
    now_hms_s=$(_hms_seconds "$(date '+%H:%M:%S')")
    log_hms_s=$(_hms_seconds "$hms")
    age=$((now_hms_s - log_hms_s))
    [ "$age" -lt -43200 ] && age=$((age + 86400))
    if [ "$age" -gt 10 ] || [ "$age" -lt -5 ]; then
      return
    fi
  fi

  # P0-01：先确认 RSSI 属于当前领克 GATT 会话，再允许进入任何状态机路径。
  owner_kind=$(classify_rssi_owner "$line_raw" 2>/dev/null)
  owner_rc=$?
  if [ "$owner_rc" -ne 0 ] || [ -z "$owner_kind" ]; then
    if _should_log_filter; then
      case "$owner_kind" in
        filtered) log "FILTERED_OTHER_DEV rssi=${rssi_val}dBm (BDA/handle 不匹配当前领克车辆，丢弃)" ;;
        *) log "FILTERED_UNKNOWN rssi=${rssi_val}dBm (STRICT_CAR_BINDING=1 且无法确认单车辆连接，fail-closed)" ;;
      esac
    fi
    return
  fi
  if ! write_car_rssi_live "$now_ts" "$rssi_val" "$owner_kind"; then
    log "AUTO_OP blocked: failed to atomically write .car_rssi_live"
    return
  fi

  # P0-03：同步状态与决策序号在同一次 OP_LOCK 临界区完成。
  # 配置代次在读取决策前固定，临界区内任何变更都会作废本次决策。
  decision_cfg_seq=$(config_seq_get)
  _snap_file="$BASE_DIR/.manual_snapshot.$$"
  if snapshot_manual_state "$now_ts" "$_snap_file" >/dev/null 2>&1 && [ -s "$_snap_file" ]; then
    _consume_manual_snapshot "$_snap_file" "$now_ts"
    rm -f "$_snap_file" 2>/dev/null
  else
    rm -f "$_snap_file" 2>/dev/null
    log "AUTO_OP blocked: manual snapshot lock timeout; fail-closed"
    return
  fi
  decision_seq="${snapshot_decision_seq:-$(read_manual_seq)}"
  if [ "$manual_pending" = "1" ]; then
    if _should_log_filter; then
      log "AUTO_OP blocked: manual state is PENDING (seq=${decision_seq}), waiting terminal state"
    fi
    return
  fi

  # P1-22：90 心跳过期即场景未知，禁止自动发令。
  if ! guard_heartbeat_fresh; then
    if _should_log_filter; then
      log "AUTO_OP blocked: guard heartbeat missing/stale (>120s), scene unknown"
    fi
    return
  fi

  is_cold_first=0
  gatt_checked=0
  gatt_state=2

  if [ "$last_rssi_ts" -eq 0 ]; then
    check_lynk_gatt_state
    gatt_state=$?
    gatt_checked=1
    if [ "$gatt_state" -ne 0 ]; then
      return
    fi
    reset_conn_state "$now_ts"
    is_cold_first=1
  elif [ $((now_ts - last_rssi_ts)) -ge 6 ]; then
    check_lynk_gatt_state
    gatt_state=$?
    gatt_checked=1
    if [ "$gatt_state" -eq 0 ]; then
      if [ $((now_ts - last_rssi_ts)) -ge 15 ]; then
        near_cnt=0
        far_cnt=0
        prev_rssi=""
        prev_rssi_ts=0
      fi
    elif [ "$gatt_state" -eq 1 ]; then
      invalidate_pending_retries "DISCONNECTED"
      if manual_lock_guard_active; then
        log "MANUAL_LOCK_GUARD cleared: confirmed GATT disconnect (idle)"
        clear_manual_lock_guard
      fi
      conn_session=$((conn_session + 1))
      relax_unlock_cooldown_on_disconnect
      reset_conn_state 0
      last_rssi_ts=0
      return
    else
      return
    fi
  fi
  last_rssi_ts="$now_ts"

  rssi_raw="$rssi_val"
  rssi_filter_update "$rssi_raw" "$now_ts"
  rssi_val="$rssi_flt_out"

  early_hit=0
  screen_checked=0
  screen_off=0
  if [ "$UNLOCK_EARLY_SLOPE_ENABLE" = "1" ] && [ "$approach_armed" = "1" ] && [ "$rssi_val" -ge "$UNLOCK_EARLY_RSSI" ] && [ "$rssi_val" -lt "$UNLOCK_RSSI_POCKET" ] && [ -n "$prev_rssi" ]; then
    if [ "$prev_rssi" -le -91 ] && [ $((now_ts - prev_rssi_ts)) -le 6 ]; then
      delta=$((rssi_val - prev_rssi))
      if [ "$delta" -ge "$UNLOCK_EARLY_DELTA" ]; then
        screen_checked=1
        if is_screen_off; then
          screen_off=1
          early_hit=1
        fi
      fi
    fi
  fi

  if [ "$early_hit" = "1" ]; then
    unlock_th="$UNLOCK_EARLY_RSSI"
    posture="early_approach"
  elif [ "$rssi_val" -ge "$UNLOCK_RSSI_POCKET" ]; then
    if [ "$screen_checked" = "0" ]; then
      screen_checked=1
      if is_screen_off; then
        screen_off=1
      fi
    fi
    if [ "$screen_off" = "1" ]; then
      unlock_th="$UNLOCK_RSSI_POCKET"
      posture="screenoff"
    else
      unlock_th="$UNLOCK_RSSI_HAND"
      if [ "$rssi_val" -ge "$UNLOCK_RSSI_INSTANT" ]; then
        posture="instant"
      else
        posture="hand"
      fi
    fi
  else
    unlock_th="$UNLOCK_RSSI_HAND"
    posture="far"
  fi

  if [ "$is_cold_first" = "1" ]; then
    if [ "$screen_checked" = "0" ]; then
      screen_checked=1
      if is_screen_off; then
        screen_off=1
      fi
    fi
    log "BLE connected (cold rssi=${rssi_val}dBm, screen_off=${screen_off}, armed=${approach_armed}, gatt=${gatt_state}, owner=${owner_kind})"
  fi

  cold_near_th=$((UNLOCK_RSSI_INSTANT - 2))
  cold_near_hit=0
  if [ "$approach_armed" = "1" ] && [ "$screen_off" = "0" ] && [ $((now_ts - conn_first_rssi_ts)) -le 3 ] && [ "$rssi_val" -ge "$cold_near_th" ] && [ "$rssi_val" -lt "$UNLOCK_RSSI_INSTANT" ]; then
    cold_near_hit=1
    posture="cold_near"
  fi

  # 自动回锁单次重开（Relock Recovery）：已解锁状态下持续追踪信号低谷；
  # 若静默 >=60s 且曾跌破解锁阈值 >=2dBm 后回升 >=8dBm（或单步快升 >=12dBm），单次重上膛解锁。
  relock_recovery_hit=0
  if [ "${RELOCK_RECOVERY_ENABLE:-1}" = "1" ] && [ "$approach_armed" = "0" ] && [ "$leave_armed" = "1" ] && [ "$relock_recovery_used" = "0" ] && ! manual_lock_guard_active; then
    if [ -z "$post_unlock_min_rssi" ] || [ "$rssi_val" -lt "$post_unlock_min_rssi" ]; then
      post_unlock_min_rssi="$rssi_val"
    fi
    if [ "$rssi_val" -le $((unlock_th - 2)) ]; then
      relock_dipped=1
    fi
    if [ "$last_unlock_ts" -gt 0 ] && [ $((now_ts - last_unlock_ts)) -ge 60 ] && [ "$rssi_val" -ge "$unlock_th" ]; then
      _rr_rise=0
      [ -n "$post_unlock_min_rssi" ] && _rr_rise=$((rssi_val - post_unlock_min_rssi))
      _rr_fast=0
      [ -n "$prev_rssi" ] && _rr_fast=$((rssi_val - prev_rssi))
      if { [ "$relock_dipped" = "1" ] && [ "$_rr_rise" -ge 8 ]; } || [ "$_rr_fast" -ge 12 ]; then
        relock_recovery_hit=1
        relock_recovery_used=1
        approach_armed=1
        posture="relock_recovery"
        log "RELOCK_RECOVERY armed (rssi=${rssi_val}dBm, min=${post_unlock_min_rssi}dBm, rise=${_rr_rise}dBm, quiet=$((now_ts - last_unlock_ts))s)"
      fi
    fi
  fi

  # === 1. 近区判定 ===
  if [ "$early_hit" = "1" ] || [ "$cold_near_hit" = "1" ] || [ "$relock_recovery_hit" = "1" ] || [ "$rssi_val" -ge "$unlock_th" ]; then
    near_cnt=$((near_cnt + 1))
    far_cnt=0
    manual_departure_cnt=0

    need_n="$UNLOCK_CONSECUTIVE"
    if [ "$screen_off" = "1" ] || [ "$early_hit" = "1" ] || [ "$cold_near_hit" = "1" ] || [ "$relock_recovery_hit" = "1" ]; then
      need_n="$UNLOCK_CONSECUTIVE_SCREEN_OFF"
    fi

    near_ready=0
    if [ "$early_hit" = "1" ] || [ "$cold_near_hit" = "1" ] || [ "$relock_recovery_hit" = "1" ] || [ "$rssi_val" -ge "$UNLOCK_RSSI_INSTANT" ] || [ "$near_cnt" -ge "$need_n" ]; then
      near_ready=1
      leave_armed=1
    fi

    if [ "$AUTO_UNLOCK_ENABLE" = "1" ] && [ "$approach_armed" = "1" ] && [ "$near_ready" = "1" ]; then
      _unlock_guard_reason=""
      if manual_lock_guard_active; then
        _unlock_guard_reason="manual_lock_guard"
      elif [ "$lock_rebound_guard_until" -gt "$now_ts" ]; then
        _unlock_guard_reason="lock_rebound_${LOCK_REBOUND_GUARD_SEC}s"
      elif [ "$last_lock_ts" -gt 0 ] && [ $((now_ts - last_lock_ts)) -lt "$LOCK_REBOUND_GUARD_SEC" ]; then
        _unlock_guard_reason="recent_lock"
      fi
      if [ -n "$_unlock_guard_reason" ]; then
        log "AUTO_UNLOCK guarded: ${_unlock_guard_reason} (rssi=${rssi_val}dBm, instant=${UNLOCK_RSSI_INSTANT}dBm)"
      elif [ "$last_unlock_ts" -eq 0 ] || [ $((now_ts - last_unlock_ts)) -ge "$AUTO_UNLOCK_COOLDOWN" ]; then
        if [ "$gatt_checked" = "0" ]; then
          check_lynk_gatt_state
          gatt_state=$?
          gatt_checked=1
        fi
        if [ "$gatt_state" -ne 0 ]; then
          log "AUTO_UNLOCK blocked: Lynk GATT state=${gatt_state} (rssi=${rssi_val}dBm)"
          return
        fi
        send_and_commit_op "$DK_CMD_UNLOCK" "UNLOCKED" "$now_ts" "auto" "$decision_seq" "$decision_cfg_seq"
        _op_rc=$?
        if [ "$_op_rc" -eq 0 ]; then
          vib_unlock &
          last_unlock_ts="$now_ts"
          last_cooldown_log_ts=0
          last_lock_ts=0
          approach_armed=0
          leave_armed=1
          relock_dipped=0
          post_unlock_min_rssi=""
          [ "$relock_recovery_hit" = "1" ] || relock_recovery_used=0

          cold_retry=0
          if [ "$UNLOCK_COLD_CONN_RETRY_SEC" -gt 0 ] 2>/dev/null && [ $((now_ts - conn_first_rssi_ts)) -le 4 ]; then
            cold_retry=1
            schedule_cold_retry "$LAST_OP_SEQ" "$UNLOCK_COLD_CONN_RETRY_SEC" 3
          fi

          log "AUTO_UNLOCK sent! (rssi=${rssi_val}dBm, raw=${rssi_raw}dBm, posture=${posture}, owner=${owner_kind}, n=${near_cnt}/${need_n}, seq=${LAST_OP_SEQ}, cmd=${DK_CMD_UNLOCK}, woke=${LAST_HANS_WOKE}, retry=${cold_retry})"
          emit_uwb_event "unlock" "$rssi_val" "$posture" "$LAST_HANS_WOKE" "$cold_retry"
        elif [ "$_op_rc" -eq 20 ]; then
          log "OBSERVE_UNLOCK (rssi=${rssi_val}dBm, posture=${posture}, owner=${owner_kind}, seq=${decision_seq}); 未发送广播"
        elif [ "$_op_rc" -eq 19 ]; then
          log "AUTO_UNLOCK blocked: manual_lock_guard active in commit lock"
        else
          log "WARN: AUTO_UNLOCK aborted/failed (rc=${_op_rc}, rssi=${rssi_val}dBm)"
        fi
      else
        if [ "$last_cooldown_log_ts" != "$last_unlock_ts" ]; then
          last_cooldown_log_ts="$last_unlock_ts"
          _cd_rem=$((AUTO_UNLOCK_COOLDOWN - (now_ts - last_unlock_ts)))
          log "AUTO_UNLOCK cooled down: ${_cd_rem}s left (rssi=${rssi_val}dBm, posture=${posture})"
        fi
      fi
    fi

  # === 2. 远区判定 ===
  elif [ "$rssi_val" -le "$LOCK_RSSI_THRESHOLD" ]; then
    far_cnt=$((far_cnt + 1))
    near_cnt=0

    if [ "$screen_checked" = "0" ]; then
      screen_checked=1
      if is_screen_off; then
        screen_off=1
      fi
    fi

    if [ "$screen_off" = "1" ]; then
      need_lock_n="$LOCK_CONSECUTIVE_SCREEN_OFF"
      lock_posture="leave_screenoff"
    else
      need_lock_n="$LOCK_CONSECUTIVE"
      lock_posture="leave"
    fi

    if manual_lock_guard_active; then
      manual_departure_cnt=$((manual_departure_cnt + 1))
      if [ "$manual_departure_cnt" -ge 3 ] && [ "$far_cnt" -ge "$need_lock_n" ] \
        && [ $((now_ts - manual_lock_ts)) -ge 5 ]; then
        log "MANUAL_LOCK_GUARD cleared: sustained weak departure (n=${manual_departure_cnt}, rssi=${rssi_val}dBm)"
        clear_manual_lock_guard
        approach_armed=1
      fi
    fi

    if [ "$far_cnt" -ge "$need_lock_n" ]; then
      # P0-04：解锁后的 UNLOCK_LOCK_GUARD_SEC 是硬保护期，任何 RSSI（含 <=-92）都不得绕过。
      if [ "$last_unlock_ts" -gt 0 ] && [ $((now_ts - last_unlock_ts)) -lt "$UNLOCK_LOCK_GUARD_SEC" ]; then
        log "AUTO_LOCK guarded: <${UNLOCK_LOCK_GUARD_SEC}s after unlock (rssi=${rssi_val}dBm)"
      else
        approach_armed=1

        if [ "$AUTO_LOCK_ENABLE" = "1" ] && [ "$leave_armed" = "1" ]; then
          if [ "${WIRED_CHARGE_BLOCK_LOCK:-1}" = "1" ] && is_wired_charging; then
            if [ $((now_ts - last_wired_block_log_ts)) -ge 30 ]; then
              last_wired_block_log_ts="$now_ts"
              log "AUTO_LOCK blocked: wired charging active (rssi=${rssi_val}dBm, raw=${rssi_raw}dBm)"
            fi
          elif was_recently_manual_locked "$now_ts"; then
            leave_armed=0
            log "AUTO_LOCK skipped: manually locked <45s ago (rssi=${rssi_val}dBm, re-armed unlock)"
          elif [ "$last_lock_ts" -eq 0 ] || [ $((now_ts - last_lock_ts)) -ge "$AUTO_LOCK_COOLDOWN" ]; then
            if [ "$gatt_checked" = "0" ]; then
              check_lynk_gatt_state
              gatt_state=$?
              gatt_checked=1
            fi
            if [ "$gatt_state" -ne 0 ]; then
              log "AUTO_LOCK blocked: Lynk GATT state=${gatt_state} (rssi=${rssi_val}dBm)"
              return
            fi
            send_and_commit_op "$DK_CMD_LOCK" "LOCKED" "$now_ts" "auto" "$decision_seq" "$decision_cfg_seq"
            _op_rc=$?
            if [ "$_op_rc" -eq 0 ]; then
              vib_lock &
              last_lock_ts="$now_ts"
              # 不把 last_unlock_ts 清零：即使单条强信号也不能绕过闭锁反弹保护。
              lock_rebound_guard_until=$((now_ts + LOCK_REBOUND_GUARD_SEC))
              leave_armed=0
              reset_relock_recovery
              log "AUTO_LOCK sent! (rssi=${rssi_val}dBm, raw=${rssi_raw}dBm, posture=${lock_posture}, n=${far_cnt}/${need_lock_n}, seq=${LAST_OP_SEQ}, cmd=${DK_CMD_LOCK}, woke=${LAST_HANS_WOKE})"
              emit_uwb_event "lock" "$rssi_val" "$lock_posture" "$LAST_HANS_WOKE" "0"
            elif [ "$_op_rc" -eq 20 ]; then
              log "OBSERVE_LOCK (rssi=${rssi_val}dBm, raw=${rssi_raw}dBm, posture=${lock_posture}, owner=${owner_kind}, seq=${decision_seq}); 未发送广播"
            else
              log "WARN: AUTO_LOCK aborted/failed (rc=${_op_rc}, rssi=${rssi_val}dBm)"
            fi
          fi
        fi
      fi
    fi

  # === 3. 迟滞死区 ===
  else
    near_cnt=0
    far_cnt=0
    manual_departure_cnt=0
  fi

  prev_rssi="$rssi_val"
  prev_rssi_ts="$now_ts"
}

if [ "${LYNK_TEST_MODE:-0}" = "1" ]; then
  return 0 2>/dev/null || exit 0
fi

load_conf
load_manual_lock_guard || true
ensure_btm_acl_logtag
log "autokey guard $(module_version) started (pid=$$, strict_binding=$STRICT_CAR_BINDING, observe=$OBSERVE_ONLY_MODE, cfg_seq=$(config_seq_get))"

while true; do
  if [ "$cfg_reload_requested" = "1" ]; then
    cfg_reload_requested=0
    # USR1 是 App 保存配置后的显式重载信号：先推进代次，再读取新配置。
    bump_config_seq >/dev/null 2>&1 || true
    load_conf
    log "config reloaded by USR1 (cfg_seq=$(config_seq_get), observe=$OBSERVE_ONLY_MODE)"
  fi

  if auto_control_paused; then
    stop_stream
    last_rssi_ts=0
    sleep_interruptible 8
    continue
  fi

  cur_state=$(cat "$STATE_FILE" 2>/dev/null)
  if [ "$cur_state" != "OUTSIDE_ACTIVE" ] || [ "$(settings get global bluetooth_on 2>/dev/null)" != "1" ]; then
    stop_stream
    reset_conn_state 0
    last_rssi_ts=0
    if [ "$cur_state" != "OUTSIDE_ACTIVE" ]; then
      sleep_interruptible 30
    else
      sleep_interruptible 8
    fi
    continue
  fi

  load_conf

  if ! pidof "$PKG:dkservice" >/dev/null 2>&1; then
    stop_stream
    invalidate_pending_retries "DK_DEAD"
    reset_conn_state 0
    last_rssi_ts=0
    sleep_interruptible 4
    continue
  fi

  ensure_btm_acl_logtag
  stop_stream
  if ! mkfifo "$FIFO_FILE" 2>/dev/null || [ ! -p "$FIFO_FILE" ]; then
    log "WARN: mkfifo failed for $FIFO_FILE, retry in 4s"
    sleep_interruptible 4
    continue
  fi
  chmod 0600 "$FIFO_FILE" 2>/dev/null

  _logcat_cmd="logcat -T 1 -v time -s btm_acl:D 2>/dev/null"
  _filter_cmd="grep -E 'btm_read_rssi_complete|btm_acl_removed|BTM_ACL_REMOVED'"
  if have_busybox && "$BUSYBOX" awk 'BEGIN{exit 0}' >/dev/null 2>&1; then
    _filter_cmd="\"$BUSYBOX\" awk '/btm_read_rssi_complete|btm_acl_removed|BTM_ACL_REMOVED/{print; fflush()}'"
  fi
  if have_busybox && "$BUSYBOX" setsid true >/dev/null 2>&1; then
    "$BUSYBOX" setsid sh -c "$_logcat_cmd | $_filter_cmd > \"$FIFO_FILE\" 2>/dev/null" </dev/null >/dev/null 2>&1 &
    stream_is_pgid=1
  elif command -v setsid >/dev/null 2>&1; then
    setsid sh -c "$_logcat_cmd | $_filter_cmd > \"$FIFO_FILE\" 2>/dev/null" </dev/null >/dev/null 2>&1 &
    stream_is_pgid=1
  else
    sh -c "$_logcat_cmd | $_filter_cmd > \"$FIFO_FILE\" 2>/dev/null" </dev/null >/dev/null 2>&1 &
    stream_is_pgid=0
  fi
  stream_pid=$!
  stream_start_ts=$(get_proc_start_time "$stream_pid")
  printf '%s %s %s\n' "$stream_pid" "${stream_start_ts:-0}" "$stream_is_pgid" > "$STREAM_PID_FILE"
  stream_dirty=1
  sleep_us 100000
  if [ ! -d "/proc/$stream_pid" ]; then
    log "WARN: logcat stream exited immediately, retry in 4s"
    stop_stream
    sleep_interruptible 4
    continue
  fi
  # O_RDWR 打开 FIFO 不等待写端，避免写端启动失败时主循环永久阻塞。
  if ( exec 9<>"$FIFO_FILE" ) 2>/dev/null; then
    if ! exec 3<>"$FIFO_FILE"; then
      log "WARN: nonblocking open FIFO failed, retry in 4s"
      stop_stream
      sleep_interruptible 4
      continue
    fi
  else
    log "WARN: FIFO not openable read-write, retry in 4s"
    stop_stream
    sleep_interruptible 4
    continue
  fi
  log "streaming logcat btm_acl:D (pipe_pid=$stream_pid, pgid=$stream_is_pgid)"

  last_housekeep_ts=$(now_epoch)
  last_svc_check_ts="$last_housekeep_ts"

  while true; do
    if IFS= read -t 6 -r line <&3; then
      if auto_control_paused || [ "$(cat "$STATE_FILE" 2>/dev/null)" != "OUTSIDE_ACTIVE" ]; then
        break
      fi
      now_in=$(now_epoch)
      if [ $((now_in - last_svc_check_ts)) -ge 10 ]; then
        last_svc_check_ts="$now_in"
        if ! pidof "$PKG:dkservice" >/dev/null 2>&1; then
          log "dkservice exited during active stream -> stopping stream & resetting state"
          invalidate_pending_retries "DK_DEAD"
          reset_conn_state 0
          last_rssi_ts=0
          break
        fi
      fi
      case "$line" in
        *"btm_acl_removed"*|*"BTM_ACL_REMOVED"*)
          handle_acl_event "$line"
          ;;
        *"btm_read_rssi_complete"*"rssi:"*)
          if rssi_val=$(parse_rssi_from_line "$line"); then
            handle_rssi_sample "$line" "$rssi_val"
          fi
          ;;
      esac
    else
      if [ ! -d "/proc/$stream_pid" ]; then
        break
      fi
      now_hk=$(now_epoch)
      if [ $((now_hk - last_svc_check_ts)) -ge 10 ]; then
        last_svc_check_ts="$now_hk"
        if ! pidof "$PKG:dkservice" >/dev/null 2>&1; then
          log "dkservice exited during idle stream -> stopping stream & resetting state"
          invalidate_pending_retries "DK_DEAD"
          reset_conn_state 0
          last_rssi_ts=0
          break
        fi
      fi
      if [ $((now_hk - last_housekeep_ts)) -ge 10 ]; then
        last_housekeep_ts="$now_hk"
        load_conf
        if auto_control_paused; then
          break
        fi
        if [ "$(cat "$STATE_FILE" 2>/dev/null)" != "OUTSIDE_ACTIVE" ] || [ "$(settings get global bluetooth_on 2>/dev/null)" != "1" ]; then
          break
        fi
        if [ "$(getprop log.tag.btm_acl 2>/dev/null)" != "D" ]; then
          ensure_btm_acl_logtag
        fi
        if [ "$last_rssi_ts" -gt 0 ] && [ $((now_hk - last_rssi_ts)) -ge 15 ]; then
          check_lynk_gatt_state
          if [ $? -eq 1 ]; then
            invalidate_pending_retries "DISCONNECTED"
            if [ "$approach_armed" != "1" ] || [ "$leave_armed" != "0" ]; then
              log "BLE disconnected (GATT=0, idle >=15s) -> re-armed approach_unlock"
            fi
            if manual_lock_guard_active; then
              log "MANUAL_LOCK_GUARD cleared: confirmed GATT disconnect (idle)"
              clear_manual_lock_guard
            fi
            conn_session=$((conn_session + 1))
            relax_unlock_cooldown_on_disconnect
            reset_conn_state 0
            last_rssi_ts=0
          fi
        fi
      fi
    fi
  done

  stop_stream
  sleep 1
done
