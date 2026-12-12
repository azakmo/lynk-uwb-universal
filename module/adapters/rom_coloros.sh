#!/system/bin/sh
# ColorOS / Realme UI / OnePlus 专属增强适配器
# 复用已验证的 LynkHansWake hold/cancel/wake 逻辑，并在 dex 反射失败时优雅降级为 AOSP 底座。
# 必须由 core/90 或 core/92 在加载 common.sh 之后 source。

_ADAPTER_DIR="${MODDIR:-}/adapters"
[ -r "$_ADAPTER_DIR/rom_aosp.sh" ] && . "$_ADAPTER_DIR/rom_aosp.sh"

HOLD_PID_FILE="${HOLD_PID_FILE:-$BASE_DIR/hans_hold.pid}"
HOLD_LOG_FILE="${HOLD_LOG_FILE:-$BASE_DIR/hans_hold.log}"
COLOROS_HOLD_DEGRADED="${COLOROS_HOLD_DEGRADED:-0}"
COLOROS_HOLD_FAIL_TS="${COLOROS_HOLD_FAIL_TS:-0}"
COLOROS_HOLD_FAIL_COUNT="${COLOROS_HOLD_FAIL_COUNT:-0}"
COLOROS_RUNTIME_FILE="${COLOROS_RUNTIME_FILE:-$BASE_DIR/.adapter_runtime}"

_coloros_load_runtime() {
  [ -r "$COLOROS_RUNTIME_FILE" ] || return 0
  _clr_deg=$(sed -n 's/^DEGRADED=//p' "$COLOROS_RUNTIME_FILE" 2>/dev/null | head -n 1)
  _clr_ts=$(sed -n 's/^FAIL_TS=//p' "$COLOROS_RUNTIME_FILE" 2>/dev/null | head -n 1)
  _clr_cnt=$(sed -n 's/^FAIL_COUNT=//p' "$COLOROS_RUNTIME_FILE" 2>/dev/null | head -n 1)
  case "$_clr_deg" in 0|1) COLOROS_HOLD_DEGRADED="$_clr_deg" ;; esac
  case "$_clr_ts" in ''|*[!0-9]*) ;; *) COLOROS_HOLD_FAIL_TS="$_clr_ts" ;; esac
  case "$_clr_cnt" in ''|*[!0-9]*) ;; *) COLOROS_HOLD_FAIL_COUNT="$_clr_cnt" ;; esac
}

_coloros_write_runtime() {
  _cwr_reason="${1:-}"
  {
    printf 'DEGRADED=%s\n' "${COLOROS_HOLD_DEGRADED:-0}"
    printf 'REASON=%s\n' "$_cwr_reason"
    printf 'FAIL_COUNT=%s\n' "${COLOROS_HOLD_FAIL_COUNT:-0}"
    printf 'FAIL_TS=%s\n' "${COLOROS_HOLD_FAIL_TS:-0}"
    printf 'UPDATED=%s\n' "$(date +%s 2>/dev/null)"
  } > "${COLOROS_RUNTIME_FILE}.tmp.$$" 2>/dev/null \
    && mv -f "${COLOROS_RUNTIME_FILE}.tmp.$$" "$COLOROS_RUNTIME_FILE" 2>/dev/null
  rm -f "${COLOROS_RUNTIME_FILE}.tmp.$$" 2>/dev/null
  if command -v probe_json_set_runtime >/dev/null 2>&1; then
    if [ "$COLOROS_HOLD_DEGRADED" = "1" ]; then
      probe_json_set_runtime "aosp_fallback" "$_cwr_reason" >/dev/null 2>&1 || true
    else
      probe_json_set_runtime "coloros" "" >/dev/null 2>&1 || true
    fi
  fi
}

_coloros_load_runtime

adapter_name() {
  printf '%s' "coloros"
}

_coloros_is_hold_pid() {
  _ch_pid="${1:-}"
  _ch_pkg="${2:-$PKG}"
  case "$_ch_pid" in
    ''|*[!0-9]*) return 1 ;;
  esac
  [ -d "/proc/$_ch_pid" ] || return 1
  _ch_cmd=$(read_proc_cmdline "$_ch_pid" 2>/dev/null) || return 1
  printf '%s\n' "$_ch_cmd" | awk -v pkg="$_ch_pkg" '
    {
      if ($1 !~ /(^|\/)app_process(32|64)?$/) exit 1
      step = 0
      for (i = 2; i <= NF; i++) {
        if (step == 0 && $i == "LynkHansWake") step = 1
        else if (step == 1 && $i == "hold") step = 2
        else if (step == 2 && $i == pkg) { step = 3; break }
      }
      exit (step == 3 ? 0 : 1)
    }
  '
}

adapter_hold_find_pids() {
  _fh_pkg="${1:-$PKG}"
  safe_ps_list 2>/dev/null | awk -v pkg="$_fh_pkg" '
    $1 ~ /^[0-9]+$/ && $2 ~ /(^|\/)app_process(32|64)?$/ {
      step = 0
      for (i = 3; i <= NF; i++) {
        if (step == 0 && $i == "LynkHansWake") step = 1
        else if (step == 1 && $i == "hold") step = 2
        else if (step == 2 && $i == pkg) { step = 3; break }
      }
      if (step == 3) print $1
    }
  '
}

_coloros_hold_alive() {
  _ha_pkg="${1:-$PKG}"
  if [ -f "$HOLD_PID_FILE" ]; then
    _ha_pid=$(cat "$HOLD_PID_FILE" 2>/dev/null)
    if _coloros_is_hold_pid "$_ha_pid" "$_ha_pkg"; then
      return 0
    fi
  fi
  _ha_first=""
  for _ha_p in $(adapter_hold_find_pids "$_ha_pkg"); do
    _coloros_is_hold_pid "$_ha_p" "$_ha_pkg" || continue
    if [ -z "$_ha_first" ]; then
      _ha_first="$_ha_p"
      printf '%s\n' "$_ha_first" > "$HOLD_PID_FILE.tmp.$$" 2>/dev/null \
        && mv -f "$HOLD_PID_FILE.tmp.$$" "$HOLD_PID_FILE" 2>/dev/null
    else
      kill -9 "$_ha_p" 2>/dev/null
    fi
  done
  [ -n "$_ha_first" ] && return 0
  return 1
}

_coloros_mark_degraded() {
  COLOROS_HOLD_DEGRADED=1
  _coloros_write_runtime "${1:-hans hold unavailable}"
  log "WARN: ColorOS Hans hold unavailable ($1), degraded to AOSP native keep-alive; probe.json -> aosp_fallback" 2>/dev/null
}

adapter_hold_start() {
  _hs_pkg="${1:-$PKG}"
  _hs_uid="${2:-}"
  [ -z "$_hs_uid" ] && _hs_uid=$(get_lynk_uid 2>/dev/null)

  if [ "$COLOROS_HOLD_DEGRADED" = "1" ]; then
    # 降级不永久锁死：每 5 分钟允许一次低频恢复探测。
    _hs_recover_now=$(date +%s 2>/dev/null)
    [ -z "$_hs_recover_now" ] && _hs_recover_now=0
    if [ "${COLOROS_HOLD_FAIL_TS:-0}" -gt 0 ] \
      && [ $((_hs_recover_now - COLOROS_HOLD_FAIL_TS)) -ge 300 ]; then
      COLOROS_HOLD_DEGRADED=0
      COLOROS_HOLD_FAIL_COUNT=0
      _coloros_write_runtime ""
      log "ColorOS adapter: low-frequency recovery probe after 300s degradation" 2>/dev/null
    else
      return 1
    fi
  fi
  _coloros_hold_alive "$_hs_pkg" && return 0

  _hs_now=$(date +%s 2>/dev/null)
  [ -z "$_hs_now" ] && _hs_now=0
  if [ "$COLOROS_HOLD_FAIL_TS" -gt 0 ] 2>/dev/null \
    && [ $((_hs_now - COLOROS_HOLD_FAIL_TS)) -lt 60 ]; then
    return 1
  fi

  [ -z "$_hs_uid" ] && { _coloros_mark_degraded "lynk uid not found"; return 1; }

  if ! command -v su >/dev/null 2>&1; then
    _coloros_mark_degraded "su unavailable"
    return 1
  fi
  if ! ensure_hans_dex || [ ! -r "$HANS_WAKE_DEX" ]; then
    _coloros_mark_degraded "hans_wake.dex missing"
    return 1
  fi

  # 单实例清理：启动前清掉所有历史 hold
  for _hs_p in $(adapter_hold_find_pids "$_hs_pkg"); do
    _coloros_is_hold_pid "$_hs_p" "$_hs_pkg" && kill -9 "$_hs_p" 2>/dev/null
  done
  rm -f "$HOLD_PID_FILE" 2>/dev/null

  # 只解冻，绝不写 1
  unfreeze_lynk_cgroup >/dev/null 2>&1
  : > "$HOLD_LOG_FILE" 2>/dev/null

  if have_busybox; then
    "$BUSYBOX" setsid su 1000 -c "exec env CLASSPATH=\"$HANS_WAKE_DEX\" app_process /system/bin LynkHansWake hold $_hs_pkg $_hs_uid" \
      </dev/null >"$HOLD_LOG_FILE" 2>&1 &
  else
    su 1000 -c "exec env CLASSPATH=\"$HANS_WAKE_DEX\" app_process /system/bin LynkHansWake hold $_hs_pkg $_hs_uid" \
      </dev/null >"$HOLD_LOG_FILE" 2>&1 &
  fi

  _hs_real=""
  _hs_tries=0
  while [ "$_hs_tries" -lt 10 ]; do
    sleep_us 300000
    _hs_cand=$(adapter_hold_find_pids "$_hs_pkg" | head -n 1)
    if _coloros_is_hold_pid "$_hs_cand" "$_hs_pkg"; then
      _hs_real="$_hs_cand"
      break
    fi
    _hs_tries=$((_hs_tries + 1))
  done

  if [ -n "$_hs_real" ] && _coloros_is_hold_pid "$_hs_real" "$_hs_pkg"; then
    printf '%s\n' "$_hs_real" > "$HOLD_PID_FILE.tmp.$$" 2>/dev/null \
      && mv -f "$HOLD_PID_FILE.tmp.$$" "$HOLD_PID_FILE" 2>/dev/null
    COLOROS_HOLD_FAIL_TS=0
    COLOROS_HOLD_FAIL_COUNT=0
    _coloros_write_runtime ""
    log "Hans FreezerExempt hold active (pid=$_hs_real, uid=$_hs_uid)" 2>/dev/null
    return 0
  fi

  COLOROS_HOLD_FAIL_TS=$(date +%s 2>/dev/null)
  [ -z "$COLOROS_HOLD_FAIL_TS" ] && COLOROS_HOLD_FAIL_TS=0
  COLOROS_HOLD_FAIL_COUNT=$((COLOROS_HOLD_FAIL_COUNT + 1))
  log "WARN: Hans hold failed to start, backoff 60s (count=$COLOROS_HOLD_FAIL_COUNT, $(tr '\n' ' ' < "$HOLD_LOG_FILE" 2>/dev/null))" 2>/dev/null
  _coloros_write_runtime "hold start failed (count=$COLOROS_HOLD_FAIL_COUNT)"
  if [ "$COLOROS_HOLD_FAIL_COUNT" -ge 3 ]; then
    _coloros_mark_degraded "3 consecutive hold failures"
  fi
  return 1
}

adapter_hold_stop() {
  _hp_pkg="${1:-$PKG}"
  _hp_uid="${2:-}"
  _hp_force="${3:-}"
  [ -z "$_hp_uid" ] && _hp_uid=$(get_lynk_uid 2>/dev/null)
  _hp_had=0

  if [ -f "$HOLD_PID_FILE" ]; then
    _hp_had=1
    _hp_pid=$(cat "$HOLD_PID_FILE" 2>/dev/null)
    if _coloros_is_hold_pid "$_hp_pid" "$_hp_pkg"; then
      kill "$_hp_pid" 2>/dev/null
      sleep 1
      if _coloros_is_hold_pid "$_hp_pid" "$_hp_pkg"; then
        kill -9 -- -"$_hp_pid" 2>/dev/null
        kill -9 "$_hp_pid" 2>/dev/null
      fi
    fi
    rm -f "$HOLD_PID_FILE" 2>/dev/null
  fi

  for _hp_p in $(adapter_hold_find_pids "$_hp_pkg"); do
    _coloros_is_hold_pid "$_hp_p" "$_hp_pkg" || continue
    _hp_had=1
    kill "$_hp_p" 2>/dev/null
    kill -9 "$_hp_p" 2>/dev/null
  done

  if [ "$_hp_had" = "1" ] || [ "$_hp_force" = "force" ]; then
    if [ -n "$_hp_uid" ] && command -v su >/dev/null 2>&1; then
      ensure_hans_dex >/dev/null 2>&1
      if [ -r "$HANS_WAKE_DEX" ]; then
        su 1000 -c "CLASSPATH=\"$HANS_WAKE_DEX\" app_process /system/bin LynkHansWake cancel $_hp_pkg $_hp_uid" >/dev/null 2>&1
      fi
    fi
  fi
  return 0
}

adapter_hold_is_alive() {
  if [ "$COLOROS_HOLD_DEGRADED" = "1" ]; then
    return 0
  fi
  _hi_pkg="${1:-$PKG}"
  _coloros_hold_alive "$_hi_pkg"
  return $?
}

adapter_hold_check() {
  if [ "$COLOROS_HOLD_DEGRADED" = "1" ]; then
    printf '%s' "COLOROS_DEGRADED_AOSP"
  elif _coloros_hold_alive "${1:-$PKG}"; then
    printf '%s' "HANS_HOLD"
  else
    printf '%s' "HANS_DOWN"
  fi
}

ensure_no_frozen_whitelist() {
  _nf_cur=$(settings get secure no_frozen 2>/dev/null)
  [ -z "$_nf_cur" ] || [ "$_nf_cur" = "null" ] && return 0
  case ",$_nf_cur," in
    *,"$PKG",*) ;;
    *)
      _nf_new="${_nf_cur%,},$PKG,"
      settings put secure no_frozen "$_nf_new" >/dev/null 2>&1
      log "added $PKG to ColorOS no_frozen whitelist" 2>/dev/null
      ;;
  esac
  return 0
}

ensure_doze_wl_local() {
  _dwl="/data/oplus/os/battery/doze_wl_local.xml"
  [ -f "$_dwl" ] || return 0
  grep -q "<wl>$PKG</wl>" "$_dwl" 2>/dev/null && return 0
  if ! grep -q "</gs>" "$_dwl" 2>/dev/null; then
    log "WARN: doze_wl_local.xml missing </gs> tag, skipped" 2>/dev/null
    return 1
  fi
  _dwl_tmp="${_dwl}.tmp.$$"
  if sed "s|</gs>|<wl>$PKG</wl></gs>|" "$_dwl" > "$_dwl_tmp" 2>/dev/null \
    && grep -q "<wl>$PKG</wl>" "$_dwl_tmp" 2>/dev/null; then
    if chown system:system "$_dwl_tmp" 2>/dev/null \
      && chmod 600 "$_dwl_tmp" 2>/dev/null \
      && mv -f "$_dwl_tmp" "$_dwl" 2>/dev/null \
      && grep -q "<wl>$PKG</wl>" "$_dwl" 2>/dev/null; then
      log "added $PKG to doze_wl_local.xml" 2>/dev/null
    else
      rm -f "$_dwl_tmp" 2>/dev/null
      log "WARN: failed to set perm or replace doze_wl_local.xml" 2>/dev/null
    fi
  else
    rm -f "$_dwl_tmp" 2>/dev/null
    log "WARN: failed to build doze_wl_local.xml temp file" 2>/dev/null
  fi
  return 0
}

adapter_harden_perms() {
  _ahp_pkg="${1:-$PKG}"
  _ahp_uid="${2:-}"
  _aosp_harden_perms "$_ahp_pkg" "$_ahp_uid"
  ensure_no_frozen_whitelist
  ensure_doze_wl_local
}

adapter_wake_if_frozen() {
  _awf_pkg="${1:-$PKG}"
  _awf_uid="${2:-}"
  [ -z "$_awf_uid" ] && _awf_uid=$(get_lynk_uid 2>/dev/null)
  [ -z "$_awf_uid" ] && return 1
  _awf_path=$(find_cgroup_freeze_path "$_awf_uid" 2>/dev/null)
  [ -z "$_awf_path" ] && return 1
  [ "$(cat "$_awf_path" 2>/dev/null)" = "1" ] || return 1

  unfreeze_lynk_cgroup >/dev/null 2>&1
  if command -v su >/dev/null 2>&1 && ensure_hans_dex >/dev/null 2>&1 && [ -r "$HANS_WAKE_DEX" ]; then
    su 1000 -c "CLASSPATH=\"$HANS_WAKE_DEX\" app_process /system/bin LynkHansWake wake $_awf_pkg $_awf_uid 120" >/dev/null 2>&1
    if [ "$(cat "$_awf_path" 2>/dev/null)" != "1" ]; then
      return 0
    fi
  fi

  # dex 反射失败时退化为 AOSP 前台服务唤醒
  log "WARN: Hans wake failed, fallback to AOSP service wake ($_awf_pkg)" 2>/dev/null
  am start-foreground-service -n "$SVC" -a "$SVC_ACTION" >/dev/null 2>&1 \
    || am startservice -n "$SVC" -a "$SVC_ACTION" >/dev/null 2>&1
  return 0
}
