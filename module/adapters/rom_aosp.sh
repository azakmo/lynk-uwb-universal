#!/system/bin/sh
# 全 Android 通用保活底座（Magisk / KernelSU / APatch 通用）
# 不依赖任何厂商私有接口，只使用 AOSP 公开命令。
# 接口由 core/90 与 core/92 按 ROM_FAMILY 加载。

adapter_name() {
  printf '%s' "aosp"
}

_aosp_harden_perms() {
  _ah_pkg="${1:-$PKG}"
  _ah_uid="${2:-}"
  dumpsys deviceidle whitelist +"$_ah_pkg" >/dev/null 2>&1
  cmd appops set "$_ah_pkg" RUN_IN_BACKGROUND allow >/dev/null 2>&1
  cmd appops set "$_ah_pkg" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1
  cmd appops set "$_ah_pkg" SCHEDULE_EXACT_ALARM allow >/dev/null 2>&1
  cmd appops set "$_ah_pkg" WAKE_LOCK allow >/dev/null 2>&1
  am set-standby-bucket "$_ah_pkg" active >/dev/null 2>&1
  return 0
}

adapter_harden_perms() {
  _aosp_harden_perms "${1:-$PKG}" "${2:-}"
}

# AOSP 底座无常驻 JVM：hold_start/stop 为轻量 no-op。
# 实际保活依赖白名单 + :dkservice oom_score_adj=-800 + 90 心跳兜底。
adapter_hold_start() {
  return 0
}

adapter_hold_stop() {
  return 0
}

# AOSP 模式视为正常，绝不触发异常告警
adapter_hold_is_alive() {
  return 0
}

adapter_hold_check() {
  printf '%s' "AOSP_NATIVE"
}

# 可选扩展：供 90 清理孤儿 hold 进程；AOSP 无进程
adapter_hold_find_pids() {
  return 1
}

# 仅在 cgroup.freeze 确实等于 1 时尝试唤醒
adapter_wake_if_frozen() {
  _aw_pkg="${1:-$PKG}"
  _aw_uid="${2:-}"
  [ -z "$_aw_uid" ] && _aw_uid=$(get_lynk_uid 2>/dev/null)
  [ -z "$_aw_uid" ] && return 1
  _aw_path=$(find_cgroup_freeze_path "$_aw_uid" 2>/dev/null)
  [ -z "$_aw_path" ] && return 1
  [ "$(cat "$_aw_path" 2>/dev/null)" = "1" ] || return 1

  log "AOSP adapter: detected frozen cgroup, attempting service wake ($_aw_pkg)" 2>/dev/null
  am start-foreground-service -n "$SVC" -a "$SVC_ACTION" >/dev/null 2>&1 \
    || am startservice -n "$SVC" -a "$SVC_ACTION" >/dev/null 2>&1
  return 0
}
