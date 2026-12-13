#!/system/bin/sh
# 领克 08 伪 UWB 通用 Root 模块 - 开机自启入口
#
# 生命周期：
#   1. 等待 sys.boot_completed=1（最多 240s，超时也继续，避免卡死开机流程）
#   2. 运行 lib/probe.sh，刷新 probe.env / probe.json
#   3. 依次拉起 core/90、core/91、core/92 三个守护
#
# 守护脚本自身带单例 flock 与 boot_completed 等待，因此本脚本重复执行是安全的。
# 兼容 Magisk / KernelSU / APatch，不依赖任何厂商私有启动器。

SELF_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd)
MODDIR="${MODDIR:-$SELF_DIR}"
BASE_DIR="${BASE_DIR:-/data/adb/lynk_key}"
PKG="${PKG:-com.lynkco.customer}"
export MODDIR BASE_DIR PKG

mkdir -p "$BASE_DIR" 2>/dev/null
LOG_FILE="$BASE_DIR/service.log"

log() {
  echo "$(date '+%F %T') $1" >> "$LOG_FILE" 2>/dev/null
}

# shellcheck disable=SC1091
. "$MODDIR/lib/common.sh" 2>/dev/null || {
  log "FATAL: common.sh not found under $MODDIR/lib"
  exit 1
}

# P1-10：Root 管理器禁用/待移除时绝不拉起守护。
if [ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ]; then
  log "module disabled/remove flag present ($MODDIR), service.sh will not start guards"
  exit 0
fi

# P1-09：检测旧版 service.d 副本，避免新旧同名守护双份混跑。
# 先快照进程表再匹配，避免管道并发时 safe_ps_list 扫到下游 awk 自身命令行导致误报。
_legacy_found=0
_legacy_running=0
_ps_snapshot=$(safe_ps_list 2>/dev/null)
for _legacy_name in 90_lynk_key_guard.sh 91_lynk_volkey_guard.sh 92_lynk_autokey_guard.sh; do
  _legacy_path="/data/adb/service.d/$_legacy_name"
  if [ -e "$_legacy_path" ]; then
    _legacy_found=1
    log "WARN: legacy service.d copy exists: $_legacy_path"
  fi
  # 即使安装器已把旧脚本改名为 .disabled-by-v2.1.0，旧进程 cmdline 仍可能保留原路径。
  _legacy_pids=$(printf '%s\n' "$_ps_snapshot" | awk -v p="$_legacy_path" -v me="$$" '
    $1 ~ /^[0-9]+$/ && $1 != me && $2 !~ /(^|\/)(awk|gawk|mawk|nawk|grep|sed)$/ && index($0, p) > 0 {print $1}
  ')
  if [ -n "$_legacy_pids" ]; then
    _legacy_running=1
    log "CRITICAL: legacy guard is still running (pid=$_legacy_pids, path=$_legacy_path); block new auto-control guard to avoid dual control"
  fi
done
if [ "$_legacy_found" = "0" ] && [ "$_legacy_running" = "0" ]; then
  log "legacy service.d check: clear"
fi
if [ "$_legacy_found" = "1" ]; then
  log "migration hint: 请删除/重命名 /data/adb/service.d 下旧版 90/91/92 脚本；安装器已自动备份禁用"
fi

_wait_boot_completed() {
  _wbc_elapsed=0
  while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ]; do
    if [ "$_wbc_elapsed" -ge 240 ]; then
      log "WARN: sys.boot_completed not set after ${_wbc_elapsed}s, continue anyway"
      return 1
    fi
    sleep 2
    _wbc_elapsed=$((_wbc_elapsed + 2))
  done
  return 0
}

_guard_alive() {
  _ga_name="$1"
  _ga_pid_file="$2"
  [ -f "$_ga_pid_file" ] || return 1
  _ga_pid=$(cat "$_ga_pid_file" 2>/dev/null)
  pid_matches "$_ga_pid" "$_ga_name"
}

_spawn_detached() {
  _sd_script="$1"
  _sd_boot_log="$2"
  if have_busybox && "$BUSYBOX" setsid true >/dev/null 2>&1; then
    "$BUSYBOX" setsid sh "$_sd_script" </dev/null >>"$_sd_boot_log" 2>&1 &
    return 0
  fi
  if command -v setsid >/dev/null 2>&1; then
    setsid sh "$_sd_script" </dev/null >>"$_sd_boot_log" 2>&1 &
    return 0
  fi
  if command -v nohup >/dev/null 2>&1; then
    nohup sh "$_sd_script" </dev/null >>"$_sd_boot_log" 2>&1 &
    return 0
  fi
  sh "$_sd_script" </dev/null >>"$_sd_boot_log" 2>&1 &
  return 0
}

_start_guard() {
  _sg_name="$1"
  _sg_script="$2"
  _sg_pid_file="$3"
  _sg_boot_log="$4"

  if [ ! -r "$_sg_script" ]; then
    log "WARN: guard script missing: $_sg_script"
    return 1
  fi
  if _guard_alive "$_sg_name" "$_sg_pid_file"; then
    log "skip $_sg_name: already running (pid=$(cat "$_sg_pid_file" 2>/dev/null))"
    return 0
  fi
  _spawn_detached "$_sg_script" "$_sg_boot_log"
  log "launched $_sg_name"
  return 0
}

_wait_logd_ready() {
  _wlr_elapsed=0
  command -v logcat >/dev/null 2>&1 || return 1
  while ! logcat -d -t 1 >/dev/null 2>&1; do
    if [ "$_wlr_elapsed" -ge 15 ]; then
      log "WARN: logd not ready after ${_wlr_elapsed}s, continue probe anyway"
      return 1
    fi
    sleep 1
    _wlr_elapsed=$((_wlr_elapsed + 1))
  done
  return 0
}

log "service.sh started (brand=$(getprop ro.product.brand 2>/dev/null), busybox=${BUSYBOX:-none})"

_wait_boot_completed || true
_wait_logd_ready || true
ensure_btm_acl_logtag >/dev/null 2>&1 || true

if [ -r "$MODDIR/lib/probe.sh" ]; then
  sh "$MODDIR/lib/probe.sh" >/dev/null 2>&1 || log "WARN: probe.sh returned non-zero"
fi
if [ -r "$BASE_DIR/probe.env" ]; then
  # shellcheck disable=SC1090
  . "$BASE_DIR/probe.env"
  log "probe ready: rom=${ROM_FAMILY:-unknown} root=${ROOT_TYPE:-unknown} adapter=${ADAPTER_MODE:-aosp} uid=${LYNK_UID:-0} volup=${VOLUP_DEV:-none} voldn=${VOLDN_DEV:-none}"
else
  log "WARN: probe.env missing, guards will retry probe at runtime"
fi

_start_guard "90_lynk_key_guard.sh" \
  "$MODDIR/core/90_lynk_key_guard.sh" "$BASE_DIR/guard.pid" "$BASE_DIR/90.boot.log"
_start_guard "91_lynk_volkey_guard.sh" \
  "$MODDIR/core/91_lynk_volkey_guard.sh" "$BASE_DIR/volkey.pid" "$BASE_DIR/91.boot.log"
if [ "$_legacy_running" = "1" ]; then
  log "skip 92: legacy autokey guard still running; fix migration before enabling auto control"
else
  _start_guard "92_lynk_autokey_guard.sh" \
    "$MODDIR/core/92_lynk_autokey_guard.sh" "$BASE_DIR/autokey.pid" "$BASE_DIR/92.boot.log"
fi

# 给守护一点时间完成单例登记，便于日志判断启动是否成功
sleep 2
log "service.sh finished: 90=$(_guard_alive 90_lynk_key_guard.sh "$BASE_DIR/guard.pid" && echo up || echo pending) 91=$(_guard_alive 91_lynk_volkey_guard.sh "$BASE_DIR/volkey.pid" && echo up || echo pending) 92=$(_guard_alive 92_lynk_autokey_guard.sh "$BASE_DIR/autokey.pid" && echo up || echo pending)"

exit 0
