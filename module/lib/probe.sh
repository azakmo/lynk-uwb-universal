#!/system/bin/sh
# 领克 08 伪 UWB 通用 Root 模块 - 设备自动探针
# 生成 $BASE_DIR/probe.env（shell 可 source）与 $BASE_DIR/probe.json（App 可直接解析）
# 可独立运行：sh lib/probe.sh
# 也可被 service.sh / core/90 通过 "." 加载后调用 probe_main / parse_volkey_devices。

BASE_DIR="${BASE_DIR:-/data/adb/lynk_key}"
PKG="${PKG:-com.lynkco.customer}"
PROBE_ENV_FILE="${PROBE_ENV_FILE:-$BASE_DIR/probe.env}"
PROBE_JSON_FILE="${PROBE_JSON_FILE:-$BASE_DIR/probe.json}"

# 推断 MODDIR（仅在未导出时）
if [ -z "${MODDIR:-}" ]; then
  case "${0:-}" in
    */lib/probe.sh) MODDIR="${0%/lib/probe.sh}" ;;
    */core/*) MODDIR="${0%/core/*}" ;;
    *) MODDIR="" ;;
  esac
fi

# 有 common.sh 时复用其 BusyBox / UID / cgroup 实现
if [ -n "${MODDIR:-}" ] && [ -r "$MODDIR/lib/common.sh" ]; then
  # shellcheck disable=SC1091
  . "$MODDIR/lib/common.sh"
fi

# ---------- 离线/通用降级实现 ----------
if ! command -v detect_busybox >/dev/null 2>&1; then
  detect_busybox() {
    for _bb in "${MODDIR:-}/bin/busybox" /data/adb/ksu/bin/busybox \
      /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
      [ -n "$_bb" ] && [ -x "$_bb" ] && { printf '%s' "$_bb"; return 0; }
    done
    _bb=$(command -v busybox 2>/dev/null)
    [ -n "$_bb" ] && { printf '%s' "$_bb"; return 0; }
    printf '%s' ""
    return 1
  }
fi

if ! command -v get_lynk_uid >/dev/null 2>&1; then
  get_lynk_uid() {
    _u=""
    if command -v pm >/dev/null 2>&1; then
      _u=$(pm list packages -U "$PKG" 2>/dev/null | awk -v want="package:$PKG" '
        $1 == want { for (i = 1; i <= NF; i++) if ($i ~ /^uid:/) { sub(/^uid:/, "", $i); print $i; exit } }
      ')
    fi
    case "$_u" in ''|*[!0-9]*) _u="" ;; esac
    [ -z "$_u" ] && _u=$(stat -c %u "/data/data/$PKG" 2>/dev/null)
    case "$_u" in ''|*[!0-9]*) _u="" ;; esac
    printf '%s' "$_u"
  }
fi

if ! command -v find_cgroup_freeze_path >/dev/null 2>&1; then
  find_cgroup_freeze_path() {
    _u="${1:-}"
    [ -z "$_u" ] && return 1
    for _f in "/sys/fs/cgroup/apps/uid_${_u}/cgroup.freeze" \
      "/sys/fs/cgroup/uid_${_u}/cgroup.freeze" \
      "/sys/fs/cgroup/freezer/uid_${_u}/cgroup.freeze"; do
      [ -e "$_f" ] && { printf '%s' "$_f"; return 0; }
    done
    return 1
  }
fi

if ! command -v json_escape >/dev/null 2>&1; then
  json_escape() {
    printf '%s' "${1:-}" | tr -d '\r\n' | sed 's/\\/\\\\/g; s/"/\\"/g; s/	/ /g'
  }
fi

# ---------- 属性读取（支持 MOCK_PROPS 注入） ----------
# MOCK_PROPS 可以是 "key=value" 多行文本，也可以是指向属性文件的路径。
_prop() {
  _p_key="$1"
  if [ -n "${MOCK_PROPS:-}" ]; then
    if [ -f "$MOCK_PROPS" ]; then
      awk -F= -v k="$_p_key" '$1 == k { sub(/^[^=]*=/, ""); print; exit }' "$MOCK_PROPS" 2>/dev/null
    else
      printf '%s\n' "$MOCK_PROPS" | awk -F= -v k="$_p_key" '$1 == k { sub(/^[^=]*=/, ""); print; exit }'
    fi
    return 0
  fi
  command -v getprop >/dev/null 2>&1 || return 1
  getprop "$_p_key" 2>/dev/null
}

# ---------- ROM 识别 ----------
detect_rom_family() {
  _rf_brand=$(_prop ro.product.brand)
  _rf_brand_l=$(printf '%s' "$_rf_brand" | tr 'A-Z' 'a-z')
  if [ -n "$(_prop ro.build.version.oplusrom)" ] \
    || [ -n "$(_prop ro.oplus.version.my_product)" ] \
    || [ -n "$(_prop ro.build.version.oplusrom.display)" ]; then
    printf '%s' "coloros"
    return 0
  fi
  case "$_rf_brand_l" in
    oppo|realme|oneplus)
      printf '%s' "coloros"
      return 0
      ;;
  esac
  if [ -n "$(_prop ro.mi.os.version.name)" ] || [ -n "$(_prop ro.miui.ui.version.name)" ]; then
    printf '%s' "hyperos"
    return 0
  fi
  if [ -n "$(_prop ro.vivo.os.version)" ]; then
    printf '%s' "originos"
    return 0
  fi
  if [ -n "$(_prop ro.build.version.oneui)" ] \
    || [ -n "$(_prop ro.build.version.sem)" ] \
    || [ "$_rf_brand_l" = "samsung" ]; then
    printf '%s' "oneui"
    return 0
  fi
  printf '%s' "aosp"
}

detect_rom_display() {
  _rd_brand=$(_prop ro.product.brand)
  _rd_model=$(_prop ro.product.model)
  _rd_ver=$(_prop ro.build.version.release)
  _rd_out=""
  [ -n "$_rd_brand" ] && _rd_out="$_rd_brand"
  [ -n "$_rd_model" ] && _rd_out="${_rd_out:+$_rd_out }$_rd_model"
  [ -n "$_rd_ver" ] && _rd_out="${_rd_out:+$_rd_out }(Android $_rd_ver)"
  [ -z "$_rd_out" ] && _rd_out="Android"
  printf '%s' "$_rd_out"
}

# ---------- Root 管理器识别 ----------
detect_root_type() {
  if [ -n "${LYNK_ROOT_TYPE:-}" ]; then
    printf '%s' "$LYNK_ROOT_TYPE"
    return 0
  fi
  if [ -d /data/adb/ksu ]; then
    printf '%s' "ksu"
  elif [ -d /data/adb/ap ]; then
    printf '%s' "apatch"
  elif [ -d /data/adb/magisk ]; then
    printf '%s' "magisk"
  else
    printf '%s' "unknown"
  fi
}

# ---------- 音量键节点解析 ----------
# 输入：getevent -lp 文本（stdin 或第一个参数为文件）
# 输出：VOLUP_DEV=... / VOLDN_DEV=... 并写回同名全局变量
# 兼容：同一节点同时上报两个键；两个键分属不同节点。
parse_volkey_devices() {
  _pvd_src=""
  if [ "$#" -ge 1 ] && [ -n "${1:-}" ]; then
    if [ -f "$1" ] && [ -r "$1" ]; then
      _pvd_src=$(cat "$1" 2>/dev/null)
    else
      _pvd_src="$1"
    fi
  else
    _pvd_src=$(cat 2>/dev/null)
  fi

  _pvd_out=$(printf '%s\n' "$_pvd_src" | awk '
    function mark_codes(s,   line) {
      line = tolower(s)
      if (index(line, "key_volumeup") > 0 || line ~ /(^|[^0-9a-f])0073([^0-9a-f]|$)/) has_up = 1
      if (index(line, "key_volumedown") > 0 || line ~ /(^|[^0-9a-f])0072([^0-9a-f]|$)/) has_dn = 1
    }
    function flush_block() {
      if (dev == "") return
      # 默认只接受内部按键节点；耳机/虚拟 uinput 不作为盲操节点。
      if (name !~ /Headset|Button Jack|uinput|Virtual/) {
        if (has_up && up_main == "") up_main = dev
        if (has_dn && dn_main == "") dn_main = dev
      }
      dev = ""; name = ""; has_up = 0; has_dn = 0; key_open = 0
    }
    /^add device / {
      flush_block()
      dev = $NF
      next
    }
    /^[[:space:]]*name:/ {
      name = $0
      key_open = 0
      next
    }
    /^[[:space:]]*[A-Z]+ \(0001\):/ {
      key_open = 1
      mark_codes($0)
      next
    }
    /^[[:space:]]*[A-Z]+ \([0-9A-Fa-f]+\):/ {
      key_open = 0
      next
    }
    key_open {
      # KEY (0001) 的多行续行：可能是纯 16 进制键码，也可能带 KEY_XXX 名称。
      if ($0 ~ /^[[:space:]]+[0-9a-fA-F[:space:]]+$/ || $0 ~ /KEY_/) mark_codes($0)
    }
    END {
      flush_block()
      printf "VOLUP_DEV=%s\nVOLDN_DEV=%s\n", up_main, dn_main
    }
  ')

  VOLUP_DEV=$(printf '%s\n' "$_pvd_out" | sed -n 's/^VOLUP_DEV=//p' | head -n 1)
  VOLDN_DEV=$(printf '%s\n' "$_pvd_out" | sed -n 's/^VOLDN_DEV=//p' | head -n 1)
  # P1-15：绝不在只识别到一个键时推断另一个键位于同一节点。
  if [ -n "$VOLUP_DEV" ] && [ "$VOLUP_DEV" = "$VOLDN_DEV" ]; then
    VOLKEY_SAME_DEV=1
  else
    VOLKEY_SAME_DEV=0
  fi
  printf 'VOLUP_DEV=%s\nVOLDN_DEV=%s\nVOLKEY_SAME_DEV=%s\n' \
    "$VOLUP_DEV" "$VOLDN_DEV" "$VOLKEY_SAME_DEV"
}

resolve_volkeys_live() {
  _rv_out=""
  if [ -n "${MOCK_GETEVENT_FILE:-}" ] && [ -r "$MOCK_GETEVENT_FILE" ]; then
    _rv_out=$(cat "$MOCK_GETEVENT_FILE" 2>/dev/null)
  elif command -v getevent >/dev/null 2>&1; then
    _rv_out=$(getevent -lp 2>/dev/null)
  fi
  if [ -n "$_rv_out" ]; then
    parse_volkey_devices "$_rv_out" >/dev/null 2>&1
  else
    VOLUP_DEV=""
    VOLDN_DEV=""
    VOLKEY_SAME_DEV=0
  fi
}

# ---------- 蓝牙 btm_acl 日志能力 ----------
check_btm_acl_support() {
  _bt_tag=$(_prop log.tag.btm_acl)
  _bt_ptag=$(_prop persist.log.tag.btm_acl)
  BTM_ACL_TAG="$_bt_tag"
  [ -z "$BTM_ACL_TAG" ] && BTM_ACL_TAG="$_bt_ptag"

  if [ -n "${MOCK_LOGCAT_OUTPUT:-}" ]; then
    _bt_out="$MOCK_LOGCAT_OUTPUT"
    _bt_rc="${MOCK_LOGCAT_RC:-0}"
  elif [ -n "${MOCK_LOGCAT_RC:-}" ]; then
    _bt_out=""
    _bt_rc="$MOCK_LOGCAT_RC"
  elif command -v logcat >/dev/null 2>&1; then
    _bt_out=$(logcat -d -t 50 -s btm_acl:D 2>/dev/null)
    _bt_rc=$?
  else
    BTM_ACL_SUPPORT="unsupported"
    BTM_ACL_STATUS="unsupported"
    printf '%s' "$BTM_ACL_SUPPORT"
    return 1
  fi

  if [ "$_bt_rc" -ne 0 ]; then
    BTM_ACL_SUPPORT="unsupported"
    BTM_ACL_STATUS="unsupported"
  elif printf '%s' "$_bt_out" | grep -Eq 'btm_acl|btm_read_rssi_complete|btm_acl_removed'; then
    BTM_ACL_SUPPORT="ready"
    BTM_ACL_STATUS="active"
  elif [ "$_bt_tag" = "D" ] || [ "$_bt_ptag" = "D" ]; then
    BTM_ACL_SUPPORT="tag_set_no_samples"
    BTM_ACL_STATUS="tag_set_no_samples"
  else
    BTM_ACL_SUPPORT="unsupported"
    BTM_ACL_STATUS="unsupported"
  fi
  printf '%s' "$BTM_ACL_SUPPORT"
  [ "$BTM_ACL_STATUS" = "active" ]
}

# ---------- 采集与落盘 ----------
probe_collect() {
  PROBE_ROM_FAMILY=$(detect_rom_family)
  PROBE_ROM_DISPLAY=$(detect_rom_display)
  PROBE_DEVICE_MODEL=$(_prop ro.product.model)
  PROBE_ANDROID_VERSION=$(_prop ro.build.version.release)
  PROBE_ROOT_TYPE=$(detect_root_type)
  PROBE_BUSYBOX_PATH="${BUSYBOX:-}"
  [ -z "$PROBE_BUSYBOX_PATH" ] && PROBE_BUSYBOX_PATH=$(detect_busybox 2>/dev/null)
  PROBE_LYNK_UID=$(get_lynk_uid)
  PROBE_CGROUP_FREEZE=""
  [ -n "$PROBE_LYNK_UID" ] && PROBE_CGROUP_FREEZE=$(find_cgroup_freeze_path "$PROBE_LYNK_UID" 2>/dev/null)

  resolve_volkeys_live
  PROBE_VOLUP_DEV="$VOLUP_DEV"
  PROBE_VOLDN_DEV="$VOLDN_DEV"
  PROBE_VOLKEY_SAME_DEV="$VOLKEY_SAME_DEV"

  check_btm_acl_support >/dev/null 2>&1
  PROBE_BTM_ACL_TAG="$BTM_ACL_TAG"
  PROBE_BTM_ACL_SUPPORT="$BTM_ACL_SUPPORT"
  PROBE_BTM_ACL_STATUS="${BTM_ACL_STATUS:-unsupported}"

  PROBE_ALARM_WL_MOUNTED=0
  if awk '$2 == "/system_ext/oplus/sys_alarm_filterpackages_list.xml" { found=1 } END { exit(found ? 0 : 1) }' /proc/mounts 2>/dev/null \
    && [ "$(cat "$BASE_DIR/.alarm_wl_mounted" 2>/dev/null)" = "1" ] \
    && grep -q 'com.lynkco.customer' /system_ext/oplus/sys_alarm_filterpackages_list.xml 2>/dev/null; then
    PROBE_ALARM_WL_MOUNTED=1
  fi

  PROBE_ADAPTER_FALLBACK_REASON=""
  PROBE_ADAPTER_DEGRADED=0
  if [ -r "$BASE_DIR/.adapter_runtime" ]; then
    _pc_degraded=$(sed -n 's/^DEGRADED=//p' "$BASE_DIR/.adapter_runtime" 2>/dev/null | head -n 1)
    if [ "${_pc_degraded:-0}" = "1" ]; then
      PROBE_ADAPTER_DEGRADED=1
      PROBE_ADAPTER_FALLBACK_REASON=$(sed -n 's/^REASON=//p' "$BASE_DIR/.adapter_runtime" 2>/dev/null | head -n 1)
    fi
  fi

  case "$PROBE_ROM_FAMILY" in
    coloros)
      if [ "$PROBE_ADAPTER_DEGRADED" = "1" ]; then
        PROBE_ADAPTER_MODE="aosp_fallback"
      else
        PROBE_ADAPTER_MODE="coloros"
      fi
      ;;
    *) PROBE_ADAPTER_MODE="aosp" ;;
  esac
  PROBE_PROBED_AT=$(date +%s 2>/dev/null)
  [ -z "$PROBE_PROBED_AT" ] && PROBE_PROBED_AT=0
}

# shell 单引号转义
_probe_sq() {
  printf '%s' "${1:-}" | sed "s/'/'\\\\''/g"
}

probe_write_files() {
  mkdir -p "$BASE_DIR" 2>/dev/null
  [ -n "${PROBE_PROBED_AT:-}" ] || PROBE_PROBED_AT=$(date +%s 2>/dev/null)
  [ -n "${PROBE_PROBED_AT:-}" ] || PROBE_PROBED_AT=0
  case "${PROBE_LYNK_UID:-}" in ''|*[!0-9]*) PROBE_LYNK_UID=0 ;; esac
  case "${PROBE_VOLKEY_SAME_DEV:-}" in ''|*[!0-9]*) PROBE_VOLKEY_SAME_DEV=0 ;; esac

  _pw_tmp="${PROBE_ENV_FILE}.tmp.$$"
  {
    printf "ROM_FAMILY='%s'\n" "$(_probe_sq "${PROBE_ROM_FAMILY:-aosp}")"
    printf "ROM_DISPLAY='%s'\n" "$(_probe_sq "${PROBE_ROM_DISPLAY:-}")"
    printf "DEVICE_MODEL='%s'\n" "$(_probe_sq "${PROBE_DEVICE_MODEL:-}")"
    printf "ANDROID_VERSION='%s'\n" "$(_probe_sq "${PROBE_ANDROID_VERSION:-}")"
    printf "ROOT_TYPE='%s'\n" "$(_probe_sq "${PROBE_ROOT_TYPE:-unknown}")"
    printf "BUSYBOX_PATH='%s'\n" "$(_probe_sq "${PROBE_BUSYBOX_PATH:-}")"
    printf "LYNK_UID='%s'\n" "${PROBE_LYNK_UID:-0}"
    printf "CGROUP_FREEZE_PATH='%s'\n" "$(_probe_sq "${PROBE_CGROUP_FREEZE:-}")"
    printf "VOLUP_DEV='%s'\n" "$(_probe_sq "${PROBE_VOLUP_DEV:-}")"
    printf "VOLDN_DEV='%s'\n" "$(_probe_sq "${PROBE_VOLDN_DEV:-}")"
    printf "VOLKEY_SAME_DEV=%s\n" "${PROBE_VOLKEY_SAME_DEV:-0}"
    printf "BTM_ACL_TAG='%s'\n" "$(_probe_sq "${PROBE_BTM_ACL_TAG:-}")"
    printf "BTM_ACL_SUPPORT='%s'\n" "$(_probe_sq "${PROBE_BTM_ACL_SUPPORT:-unknown}")"
    printf "BTM_ACL_STATUS='%s'\n" "$(_probe_sq "${PROBE_BTM_ACL_STATUS:-unsupported}")"
    printf "ALARM_WL_MOUNTED=%s\n" "${PROBE_ALARM_WL_MOUNTED:-0}"
    printf "ADAPTER_MODE='%s'\n" "$(_probe_sq "${PROBE_ADAPTER_MODE:-aosp}")"
    printf "ADAPTER_FALLBACK_REASON='%s'\n" "$(_probe_sq "${PROBE_ADAPTER_FALLBACK_REASON:-}")"
    printf "PROBED_AT=%s\n" "${PROBE_PROBED_AT:-0}"
  } > "$_pw_tmp" 2>/dev/null && mv -f "$_pw_tmp" "$PROBE_ENV_FILE" 2>/dev/null
  rm -f "$_pw_tmp" 2>/dev/null

  _pj_tmp="${PROBE_JSON_FILE}.tmp.$$"
  {
    printf '{\n'
    printf '  "rom_family": "%s",\n' "$(json_escape "${PROBE_ROM_FAMILY:-aosp}")"
    printf '  "rom_display": "%s",\n' "$(json_escape "${PROBE_ROM_DISPLAY:-}")"
    printf '  "device_model": "%s",\n' "$(json_escape "${PROBE_DEVICE_MODEL:-}")"
    printf '  "android_version": "%s",\n' "$(json_escape "${PROBE_ANDROID_VERSION:-}")"
    printf '  "root_type": "%s",\n' "$(json_escape "${PROBE_ROOT_TYPE:-unknown}")"
    printf '  "busybox_path": "%s",\n' "$(json_escape "${PROBE_BUSYBOX_PATH:-}")"
    printf '  "lynk_uid": %s,\n' "${PROBE_LYNK_UID:-0}"
    printf '  "cgroup_freeze_path": "%s",\n' "$(json_escape "${PROBE_CGROUP_FREEZE:-}")"
    printf '  "volup_dev": "%s",\n' "$(json_escape "${PROBE_VOLUP_DEV:-}")"
    printf '  "voldn_dev": "%s",\n' "$(json_escape "${PROBE_VOLDN_DEV:-}")"
    printf '  "volkey_same_dev": %s,\n' "${PROBE_VOLKEY_SAME_DEV:-0}"
    printf '  "btm_acl_tag": "%s",\n' "$(json_escape "${PROBE_BTM_ACL_TAG:-}")"
    printf '  "btm_acl_support": "%s",\n' "$(json_escape "${PROBE_BTM_ACL_SUPPORT:-unknown}")"
    printf '  "btm_acl_status": "%s",\n' "$(json_escape "${PROBE_BTM_ACL_STATUS:-unsupported}")"
    printf '  "alarm_wl_mounted": %s,\n' "${PROBE_ALARM_WL_MOUNTED:-0}"
    printf '  "adapter_mode": "%s",\n' "$(json_escape "${PROBE_ADAPTER_MODE:-aosp}")"
    printf '  "adapter_fallback_reason": "%s",\n' "$(json_escape "${PROBE_ADAPTER_FALLBACK_REASON:-}")"
    printf '  "probed_at": %s\n' "${PROBE_PROBED_AT:-0}"
    printf '}\n'
  } > "$_pj_tmp" 2>/dev/null && mv -f "$_pj_tmp" "$PROBE_JSON_FILE" 2>/dev/null
  rm -f "$_pj_tmp" 2>/dev/null
}

probe_main() {
  probe_collect
  probe_write_files
  printf 'probe: rom=%s root=%s adapter=%s uid=%s volup=%s voldn=%s same=%s\n' \
    "${PROBE_ROM_FAMILY:-aosp}" "${PROBE_ROOT_TYPE:-unknown}" "${PROBE_ADAPTER_MODE:-aosp}" \
    "${PROBE_LYNK_UID:-0}" "${PROBE_VOLUP_DEV:-}" "${PROBE_VOLDN_DEV:-}" "${PROBE_VOLKEY_SAME_DEV:-0}"
}

# 仅在直接执行 probe.sh 时运行；被 source 时只暴露函数
case "${0##*/}" in
  probe.sh) probe_main ;;
esac
