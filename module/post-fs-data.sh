#!/system/bin/sh
# ColorOS / Realme UI / OnePlus 动态 Alarm 白名单注入
#
# 只在目标机存在 /system_ext/oplus/sys_alarm_filterpackages_list.xml 时执行；
# 其他 ROM 直接 exit 0，零副作用。
# 绝不覆盖原厂 XML：读取原文件 -> 仅在对应区块追加领克包名 -> bind mount 回去。
# 提供纯 POSIX/awk 函数 inject_alarm_whitelist，便于离线单测。

PKG="${PKG:-com.lynkco.customer}"
ALARM_XML="/system_ext/oplus/sys_alarm_filterpackages_list.xml"

# inject_alarm_whitelist <src_xml> <dst_xml> <pkg>
# 支持两种真实厂商格式：
#   1) 重复标签：<PkgWhiteArray>com.foo</PkgWhiteArray>
#   2) 容器：<PkgWhiteArray><string>com.foo</string></PkgWhiteArray>
# 保持原文件其余行 100% 原样，仅去除 CR 与 BOM，输出 UTF-8 + LF。
_xml_alarm_has_pkg() {
  _xah_file="$1"
  _xah_tag="$2"
  _xah_pkg="$3"
  awk -v tag="$_xah_tag" -v pkg="$_xah_pkg" '
    BEGIN { inb = 0; found = 0; opent = "<" tag ">"; closet = "</" tag ">" }
    index($0, opent) { inb = 1 }
    inb && index($0, ">" pkg "<") { found = 1 }
    inb && index($0, closet) { inb = 0 }
    END { exit(found ? 0 : 1) }
  ' "$_xah_file" 2>/dev/null
}

inject_alarm_whitelist() {
  _ia_src="${1:-}"
  _ia_dst="${2:-}"
  _ia_pkg="${3:-$PKG}"
  [ -n "$_ia_src" ] && [ -r "$_ia_src" ] || return 1
  [ -n "$_ia_dst" ] || return 1
  [ -n "$_ia_pkg" ] || return 1
  grep -q '</filter-conf>' "$_ia_src" 2>/dev/null || return 1

  _ia_tmp="${_ia_dst}.tmp.$$"
  awk -v pkg="$_ia_pkg" '
    function indent_of(s,   p) {
      p = index(s, "<")
      if (p <= 1) return "    "
      return substr(s, 1, p - 1)
    }
    function add_post(pos, text) {
      if (pos in post) post[pos] = post[pos] "\n" text
      else post[pos] = text
    }
    function add_pre(pos, text) {
      if (pos in pre) pre[pos] = pre[pos] "\n" text
      else pre[pos] = text
    }
    {
      line = $0
      sub(/\r$/, "", line)
      if (NR == 1) sub(/^\357\273\277/, "", line)
      lines[NR] = line
    }
    END {
      n = NR
      root_close = 0
      for (i = 1; i <= n; i++) {
        if (index(lines[i], "</filter-conf>") > 0) root_close = i
      }
      if (root_close == 0) exit 3

      for (ti = 1; ti <= 2; ti++) {
        tag = (ti == 1) ? "PkgWhiteArray" : "PkgPlusWhiteArray"
        open_tag = "<" tag ">"
        close_tag = "</" tag ">"
        token = open_tag pkg close_tag

        present = 0
        last_entry = 0
        container_open = 0
        container_close = 0
        child_indent = ""

        for (i = 1; i <= n; i++) {
          l = lines[i]
          if (index(l, token) > 0) present = 1
          if (index(l, open_tag) > 0) {
            if (index(l, close_tag) > 0) {
              last_entry = i
            } else if (container_open == 0) {
              container_open = i
            }
          }
          if (container_open > 0 && i > container_open && container_close == 0 \
              && index(l, close_tag) > 0) {
            container_close = i
          }
          if (container_open > 0 && i > container_open && container_close == 0 \
              && child_indent == "" && index(l, "<string>") > 0) {
            child_indent = indent_of(l)
          }
        }

        if (container_open > 0 && container_close > 0 && !present) {
          for (i = container_open + 1; i < container_close; i++) {
            if (index(lines[i], pkg) > 0) { present = 1; break }
          }
        }

        if (present) continue

        if (container_open > 0 && container_close > 0) {
          if (child_indent == "") child_indent = indent_of(lines[container_close]) "    "
          add_pre(container_close, child_indent "<string>" pkg "</string>")
        } else if (last_entry > 0) {
          add_post(last_entry, indent_of(lines[last_entry]) open_tag pkg close_tag)
        } else {
          add_pre(root_close, "    " open_tag pkg close_tag)
        }
      }

      for (i = 1; i <= n; i++) {
        if (i in pre) print pre[i]
        print lines[i]
        if (i in post) print post[i]
      }
    }
  ' "$_ia_src" > "$_ia_tmp" 2>/dev/null
  _ia_rc=$?
  if [ "$_ia_rc" -ne 0 ] || [ ! -s "$_ia_tmp" ]; then
    rm -f "$_ia_tmp" 2>/dev/null
    return 1
  fi

  _ia_src_size=$(tr -d '\r' < "$_ia_src" 2>/dev/null | wc -c | tr -d ' ')
  _ia_dst_size=$(tr -d '\r' < "$_ia_tmp" 2>/dev/null | wc -c | tr -d ' ')
  case "$_ia_src_size" in ''|*[!0-9]*) _ia_src_size=0 ;; esac
  case "$_ia_dst_size" in ''|*[!0-9]*) _ia_dst_size=0 ;; esac
  if [ "$_ia_dst_size" -lt "$_ia_src_size" ] \
    || ! _xml_alarm_has_pkg "$_ia_tmp" "PkgWhiteArray" "$_ia_pkg" \
    || ! _xml_alarm_has_pkg "$_ia_tmp" "PkgPlusWhiteArray" "$_ia_pkg"; then
    rm -f "$_ia_tmp" 2>/dev/null
    return 1
  fi

  if mv -f "$_ia_tmp" "$_ia_dst" 2>/dev/null; then
    return 0
  fi
  rm -f "$_ia_tmp" 2>/dev/null
  return 1
}

_apply_alarm_whitelist() {
  BASE_DIR="${BASE_DIR:-/data/adb/lynk_key}"
  LOG_FILE="${LOG_FILE:-$BASE_DIR/post-fs-data.log}"
  mkdir -p "$BASE_DIR" 2>/dev/null

  _al_log() {
    echo "$(date '+%F %T') $1" >> "$LOG_FILE" 2>/dev/null
  }

  [ -f "$ALARM_XML" ] || return 0

  _al_marker="$BASE_DIR/.alarm_wl_mounted"
  atomic_write() {
    _aw_f="$1"; _aw_v="$2"; _aw_t="${_aw_f}.tmp.$$"
    printf '%s\n' "$_aw_v" > "$_aw_t" 2>/dev/null && mv -f "$_aw_t" "$_aw_f" 2>/dev/null
  }

  _al_dst="$BASE_DIR/alarm_filterpackages_list.xml"
  # 已 bind mount 且目标 XML 已包含领克双白名单节点才跳过；否则拒绝误报成功。
  if grep -q "$ALARM_XML" /proc/mounts 2>/dev/null; then
    if [ -f "$_al_dst" ] \
      && _xml_alarm_has_pkg "$ALARM_XML" "PkgWhiteArray" "$PKG" \
      && _xml_alarm_has_pkg "$ALARM_XML" "PkgPlusWhiteArray" "$PKG"; then
      atomic_write "$_al_marker" "1"
      _al_log "alarm whitelist already bind-mounted with $PKG, skip"
      return 0
    fi
    atomic_write "$_al_marker" "0"
    _al_log "WARN: $ALARM_XML is mounted from unknown source without $PKG; refuse to claim success"
    return 1
  fi

  if ! inject_alarm_whitelist "$ALARM_XML" "$_al_dst" "$PKG"; then
    atomic_write "$_al_marker" "0"
    _al_log "WARN: inject_alarm_whitelist failed; original XML left untouched"
    return 1
  fi
  _al_src_size=$(tr -d '\r' < "$ALARM_XML" 2>/dev/null | wc -c | tr -d ' ')
  _al_dst_size=$(tr -d '\r' < "$_al_dst" 2>/dev/null | wc -c | tr -d ' ')
  case "$_al_src_size" in ''|*[!0-9]*) _al_src_size=0 ;; esac
  case "$_al_dst_size" in ''|*[!0-9]*) _al_dst_size=0 ;; esac
  if [ "$_al_dst_size" -lt "$_al_src_size" ] \
    || ! _xml_alarm_has_pkg "$_al_dst" "PkgWhiteArray" "$PKG" \
    || ! _xml_alarm_has_pkg "$_al_dst" "PkgPlusWhiteArray" "$PKG"; then
    atomic_write "$_al_marker" "0"
    _al_log "WARN: injected XML validation failed (size/nodes); not mounting"
    return 1
  fi

  # 对齐原文件权限与 SELinux context
  _al_mode=$(stat -c %a "$ALARM_XML" 2>/dev/null)
  [ -n "$_al_mode" ] && chmod "$_al_mode" "$_al_dst" 2>/dev/null
  _al_owner=$(stat -c %u:%g "$ALARM_XML" 2>/dev/null)
  [ -n "$_al_owner" ] && chown "$_al_owner" "$_al_dst" 2>/dev/null
  if command -v chcon >/dev/null 2>&1; then
    if ! chcon --reference="$ALARM_XML" "$_al_dst" 2>/dev/null \
      && ! chcon u:object_r:system_file:s0 "$_al_dst" 2>/dev/null; then
      atomic_write "$_al_marker" "0"
      _al_log "WARN: failed to set safe SELinux context; not mounting"
      return 1
    fi
  else
    _al_log "WARN: chcon unavailable, relying on bind mount visibility check"
  fi

  if mount -o bind "$_al_dst" "$ALARM_XML" 2>/dev/null \
    && grep -q "$ALARM_XML" /proc/mounts 2>/dev/null; then
    atomic_write "$_al_marker" "1"
    _al_log "alarm whitelist injected & bind-mounted ($PKG)"
  else
    atomic_write "$_al_marker" "0"
    _al_log "WARN: bind mount failed or not visible for $ALARM_XML"
    return 1
  fi
  return 0
}

case "${0##*/}" in
  post-fs-data.sh) _apply_alarm_whitelist ;;
esac
