#!/bin/sh
# 领克 08 伪 UWB 通用 Root 模块 - 全量离线验收测试
#
# 覆盖：
#   1. module/ 与 scripts/ 全部 .sh 的 sh -n / CRLF / BOM / 可执行权限
#   2. 零专机硬编码红线
#   3. 音量键同节点 / 分节点解析
#   4. ColorOS Alarm XML 注入与幂等
#   5. ROM 识别、适配器分派与 probe.json 合法性
#   6. 92 核心状态机全量回放（复用 scripts/test_92_replay.sh）
#   7. 打包产物 ZIP 验收
#
# 退出码：0 表示全部 PASS。

set -u

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd)
ROOT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/.." 2>/dev/null && pwd)
MODDIR="$ROOT_DIR/module"
TMP_ROOT=$(mktemp -d 2>/dev/null || mktemp -d -t lynk_universal)
trap 'rm -rf "$TMP_ROOT"' EXIT HUP INT TERM

PASS=0
FAIL=0

pass() {
  PASS=$((PASS + 1))
  printf 'PASS: %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf 'FAIL: %s\n' "$1"
}

assert_eq() {
  _ae_name="$1"
  _ae_expected="$2"
  _ae_actual="$3"
  if [ "$_ae_expected" = "$_ae_actual" ]; then
    pass "$_ae_name"
  else
    fail "$_ae_name (expected='$_ae_expected', actual='$_ae_actual')"
  fi
}

assert_file() {
  if [ -f "$2" ]; then
    pass "$1"
  else
    fail "$1 (missing: $2)"
  fi
}

section() {
  printf '\n=== %s ===\n' "$1"
}

CR=$(printf '\r')

# ============================================================
section "1. 语法 / 格式 / 权限"
# ============================================================
SH_COUNT=0
SYNTAX_BAD=0
FORMAT_BAD=0
find "$MODDIR" "$SCRIPT_DIR" -type f -name '*.sh' 2>/dev/null | sort > "$TMP_ROOT/sh_list"
while IFS= read -r _sh_file; do
  [ -n "$_sh_file" ] || continue
  SH_COUNT=$((SH_COUNT + 1))
  if ! sh -n "$_sh_file"; then
    fail "sh -n: ${_sh_file#$ROOT_DIR/}"
    SYNTAX_BAD=$((SYNTAX_BAD + 1))
  fi
  if grep -q "$CR" "$_sh_file" 2>/dev/null; then
    fail "CRLF: ${_sh_file#$ROOT_DIR/}"
    FORMAT_BAD=$((FORMAT_BAD + 1))
  fi
  if [ "$(head -c 3 "$_sh_file" 2>/dev/null | od -An -tx1 | tr -d ' \n')" = "efbbbf" ]; then
    fail "UTF-8 BOM: ${_sh_file#$ROOT_DIR/}"
    FORMAT_BAD=$((FORMAT_BAD + 1))
  fi
done < "$TMP_ROOT/sh_list"

[ "$SYNTAX_BAD" -eq 0 ] && pass "全部 $SH_COUNT 个 .sh 通过 sh -n"
[ "$FORMAT_BAD" -eq 0 ] && pass "全部 $SH_COUNT 个 .sh 为 UTF-8 无 BOM + LF"

for _perm_rel in \
  customize.sh service.sh post-fs-data.sh uninstall.sh \
  lib/common.sh lib/probe.sh \
  adapters/rom_aosp.sh adapters/rom_coloros.sh \
  core/90_lynk_key_guard.sh core/91_lynk_volkey_guard.sh core/92_lynk_autokey_guard.sh; do
  if [ -x "$MODDIR/$_perm_rel" ]; then
    pass "可执行权限: module/$_perm_rel"
  else
    fail "缺少可执行权限: module/$_perm_rel"
  fi
done
for _perm_rel in module.prop assets/hans_wake.dex; do
  if [ -r "$MODDIR/$_perm_rel" ] && [ ! -x "$MODDIR/$_perm_rel" ]; then
    pass "只读资产权限: module/$_perm_rel"
  else
    fail "资产权限异常: module/$_perm_rel"
  fi
done
if [ -x "$SCRIPT_DIR/build_module_zip.sh" ] && [ -x "$SCRIPT_DIR/test_universal.sh" ]; then
  pass "scripts/ 入口脚本具备可执行权限"
else
  fail "scripts/ 入口脚本缺少可执行权限"
fi

# 必需文件与元数据
for _req in \
  module.prop customize.sh service.sh post-fs-data.sh uninstall.sh \
  lib/common.sh lib/probe.sh adapters/rom_aosp.sh adapters/rom_coloros.sh \
  core/90_lynk_key_guard.sh core/91_lynk_volkey_guard.sh core/92_lynk_autokey_guard.sh \
  assets/hans_wake.dex; do
  assert_file "必需文件存在: module/$_req" "$MODDIR/$_req"
done
assert_eq "module.prop id" "id=lynk08_uwb" "$(grep -m1 '^id=' "$MODDIR/module.prop" 2>/dev/null)"
assert_eq "module.prop version" "version=v2.1.3" "$(grep -m1 '^version=' "$MODDIR/module.prop" 2>/dev/null)"
assert_eq "module.prop versionCode" "versionCode=213" "$(grep -m1 '^versionCode=' "$MODDIR/module.prop" 2>/dev/null)"

# service.sh / uninstall.sh 结构细节
if grep -q '90_lynk_key_guard.sh' "$MODDIR/service.sh" \
  && grep -q '91_lynk_volkey_guard.sh' "$MODDIR/service.sh" \
  && grep -q '92_lynk_autokey_guard.sh' "$MODDIR/service.sh"; then
  pass "service.sh 拉起 90/91/92 三守护"
else
  fail "service.sh 未完整拉起 90/91/92"
fi
if grep -q '/data/local/tmp/lynk_hans_wake.dex' "$MODDIR/uninstall.sh"; then
  pass "uninstall.sh 清理 /data/local/tmp/lynk_hans_wake.dex"
else
  fail "uninstall.sh 未清理 dex"
fi
if grep -q 'config.conf' "$MODDIR/uninstall.sh" \
  && grep -q '保留' "$MODDIR/uninstall.sh"; then
  pass "uninstall.sh 保留用户配置并提示"
else
  fail "uninstall.sh 未提示保留用户配置"
fi

# ============================================================
section "2. 零个人 / 专机硬编码红线"
# ============================================================
_HITS=$(grep -rEnI 'lsh_5G|肥猫|10421|sofire|nandswap|/dev/input/event0|/dev/input/event3' "$MODDIR" 2>/dev/null)
if [ -z "$_HITS" ]; then
  pass "module/ 无个人/专机硬编码"
else
  fail "module/ 命中红线: $(printf '%s' "$_HITS" | head -n 5)"
fi

# ============================================================
section "3. 音量键节点解析"
# ============================================================
cat > "$TMP_ROOT/volkey_same.txt" <<'EOF'
add device 1: /dev/input/event2
  bus: 0000
  name: "gpio-keys"
  events:
    KEY (0001): 0072 0073
EOF
cat > "$TMP_ROOT/volkey_split.txt" <<'EOF'
add device 1: /dev/input/event3
  bus: 0000
  name: "mtk-tpd"
  events:
    KEY (0001): 0073
add device 2: /dev/input/event0
  bus: 0000
  name: "gpio-keys"
  events:
    KEY (0001): 0072
EOF

_PARSE_SCRIPT='
  . "$MODDIR/lib/probe.sh"
  parse_volkey_devices "$1"
'
_SAME_OUT=$(
  MODDIR="$MODDIR" BASE_DIR="$TMP_ROOT/p_same" sh -c "$_PARSE_SCRIPT" sh "$TMP_ROOT/volkey_same.txt"
)
_SPLIT_OUT=$(
  MODDIR="$MODDIR" BASE_DIR="$TMP_ROOT/p_split" sh -c "$_PARSE_SCRIPT" sh "$TMP_ROOT/volkey_split.txt"
)
assert_eq "用例A 同节点 VOLUP_DEV" "/dev/input/event2" "$(printf '%s\n' "$_SAME_OUT" | sed -n 's/^VOLUP_DEV=//p' | head -n1)"
assert_eq "用例A 同节点 VOLDN_DEV" "/dev/input/event2" "$(printf '%s\n' "$_SAME_OUT" | sed -n 's/^VOLDN_DEV=//p' | head -n1)"
assert_eq "用例A 同节点 VOLKEY_SAME_DEV" "1" "$(printf '%s\n' "$_SAME_OUT" | sed -n 's/^VOLKEY_SAME_DEV=//p' | head -n1)"
assert_eq "用例B 分节点 VOLUP_DEV" "/dev/input/event3" "$(printf '%s\n' "$_SPLIT_OUT" | sed -n 's/^VOLUP_DEV=//p' | head -n1)"
assert_eq "用例B 分节点 VOLDN_DEV" "/dev/input/event0" "$(printf '%s\n' "$_SPLIT_OUT" | sed -n 's/^VOLDN_DEV=//p' | head -n1)"
assert_eq "用例B 分节点 VOLKEY_SAME_DEV" "0" "$(printf '%s\n' "$_SPLIT_OUT" | sed -n 's/^VOLKEY_SAME_DEV=//p' | head -n1)"

# ============================================================
section "4. ColorOS 动态 Alarm XML 注入"
# ============================================================
cat > "$TMP_ROOT/alarm_src.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<filter-conf>
    <PkgWhiteArray>com.oplus.foo</PkgWhiteArray>
    <PkgWhiteArray>com.oplus.bar</PkgWhiteArray>
    <PkgPlusWhiteArray>com.oplus.baz</PkgPlusWhiteArray>
    <Other>keep-me</Other>
</filter-conf>
EOF
(
  . "$MODDIR/post-fs-data.sh"
  inject_alarm_whitelist "$TMP_ROOT/alarm_src.xml" "$TMP_ROOT/alarm_dst.xml" "com.lynkco.customer"
)
assert_eq "XML 注入返回成功" "0" "$?"
assert_eq "PkgWhiteArray 含领克且仅 1 行" "1" "$(grep -c '<PkgWhiteArray>com.lynkco.customer</PkgWhiteArray>' "$TMP_ROOT/alarm_dst.xml" 2>/dev/null)"
assert_eq "PkgPlusWhiteArray 含领克且仅 1 行" "1" "$(grep -c '<PkgPlusWhiteArray>com.lynkco.customer</PkgPlusWhiteArray>' "$TMP_ROOT/alarm_dst.xml" 2>/dev/null)"
assert_eq "原厂 PkgWhiteArray 条目保留" "2" "$(grep -c '<PkgWhiteArray>com.oplus.' "$TMP_ROOT/alarm_dst.xml" 2>/dev/null)"
assert_eq "原厂 PkgPlusWhiteArray 条目保留" "1" "$(grep -c '<PkgPlusWhiteArray>com.oplus.' "$TMP_ROOT/alarm_dst.xml" 2>/dev/null)"
assert_eq "原厂其他节点保留" "keep-me" "$(grep -o 'keep-me' "$TMP_ROOT/alarm_dst.xml" 2>/dev/null | head -n1)"
if grep -q "$CR" "$TMP_ROOT/alarm_dst.xml" 2>/dev/null; then
  fail "注入 XML 含 CRLF"
else
  pass "注入 XML 为 LF"
fi
if [ "$(head -c 3 "$TMP_ROOT/alarm_dst.xml" | od -An -tx1 | tr -d ' \n')" = "efbbbf" ]; then
  fail "注入 XML 含 BOM"
else
  pass "注入 XML 无 BOM"
fi

(
  . "$MODDIR/post-fs-data.sh"
  inject_alarm_whitelist "$TMP_ROOT/alarm_dst.xml" "$TMP_ROOT/alarm_dst2.xml" "com.lynkco.customer"
)
assert_eq "XML 二次注入返回成功" "0" "$?"
if cmp -s "$TMP_ROOT/alarm_dst.xml" "$TMP_ROOT/alarm_dst2.xml"; then
  pass "XML 注入幂等（无重复行）"
else
  fail "XML 二次注入产生差异"
fi

# 容器格式（<PkgWhiteArray><string>pkg</string></PkgWhiteArray>）
cat > "$TMP_ROOT/alarm_container.xml" <<'EOF'
<filter-conf>
    <PkgWhiteArray>
        <string>com.oplus.foo</string>
    </PkgWhiteArray>
    <PkgPlusWhiteArray>
        <string>com.oplus.bar</string>
    </PkgPlusWhiteArray>
</filter-conf>
EOF
(
  . "$MODDIR/post-fs-data.sh"
  inject_alarm_whitelist "$TMP_ROOT/alarm_container.xml" "$TMP_ROOT/alarm_container_out.xml" "com.lynkco.customer"
)
assert_eq "容器格式 XML 注入返回成功" "0" "$?"
assert_eq "容器格式两个区块各追加 1 条" "2" "$(grep -c '<string>com.lynkco.customer</string>' "$TMP_ROOT/alarm_container_out.xml" 2>/dev/null)"

# P1-12：未知/截断 XML 必须拒绝，绝不把节点追加到文件末尾后继续挂载。
cat > "$TMP_ROOT/alarm_bad.xml" <<'EOF'
<filter-conf>
    <PkgWhiteArray>com.oplus.foo</PkgWhiteArray>
EOF
(
  . "$MODDIR/post-fs-data.sh"
  inject_alarm_whitelist "$TMP_ROOT/alarm_bad.xml" "$TMP_ROOT/alarm_bad_out.xml" "com.lynkco.customer"
)
assert_eq "P1-12 未知 XML 根结构拒绝注入" "1" "$?"
if [ ! -e "$TMP_ROOT/alarm_bad_out.xml" ]; then
  pass "P1-12 注入失败不落入目标文件"
else
  fail "P1-12 注入失败仍生成目标文件"
fi

# 注入后净大小不得小于源文件，且双节点必须真实存在。
if [ "$(wc -c < "$TMP_ROOT/alarm_dst.xml" 2>/dev/null)" -ge "$(wc -c < "$TMP_ROOT/alarm_src.xml" 2>/dev/null)" ]; then
  pass "P1-12 注入后文件大小不小于源文件"
else
  fail "P1-12 注入后文件小于源文件"
fi

# ColorOS 16 真机回归：多行 CRLF 原厂 XML（去除 \r 后字节数小于裸源文件）必须注入成功。
python3 - "$TMP_ROOT/alarm_crlf.xml" <<'PY'
import sys
lines = ['<?xml version="1.0" encoding="UTF-8"?>', '<filter-conf>']
for i in range(250):
    lines.append(f'    <PkgWhiteArray>com.vendor.demo{i}</PkgWhiteArray>')
lines.append('    <PkgPlusWhiteArray>com.vendor.plus0</PkgPlusWhiteArray>')
lines.append('</filter-conf>')
with open(sys.argv[1], 'wb') as fh:
    fh.write(('\r\n'.join(lines) + '\r\n').encode('utf-8'))
PY
(
  . "$MODDIR/post-fs-data.sh"
  inject_alarm_whitelist "$TMP_ROOT/alarm_crlf.xml" "$TMP_ROOT/alarm_crlf_out.xml" "com.lynkco.customer"
)
assert_eq "ColorOS CRLF 大 XML 注入返回成功" "0" "$?"
assert_eq "ColorOS CRLF 注入双白名单节点完整" "2" "$(grep -c '>com.lynkco.customer<' "$TMP_ROOT/alarm_crlf_out.xml" 2>/dev/null)"

# ============================================================
section "5. ROM 识别 / 适配器 / probe.json"
# ============================================================
_rom_of() {
  MODDIR="$MODDIR" BASE_DIR="$TMP_ROOT/p_rom" MOCK_PROPS="$1" \
    sh -c '. "$MODDIR/lib/probe.sh"; detect_rom_family'
}
assert_eq "ROM: ColorOS" "coloros" "$(_rom_of 'ro.build.version.oplusrom=13.1
ro.product.brand=realme')"
assert_eq "ROM: HyperOS" "hyperos" "$(_rom_of 'ro.mi.os.version.name=1.0
ro.product.brand=Xiaomi')"
assert_eq "ROM: OriginOS" "originos" "$(_rom_of 'ro.vivo.os.version=4.0
ro.product.brand=vivo')"
assert_eq "ROM: OneUI" "oneui" "$(_rom_of 'ro.build.version.oneui=6.1
ro.product.brand=samsung')"
assert_eq "ROM: AOSP" "aosp" "$(_rom_of 'ro.product.brand=Google')"

_COS_ADAPTER=$(MODDIR="$MODDIR" BASE_DIR="$TMP_ROOT/p_adapter" \
  sh -c '. "$MODDIR/lib/probe.sh"; . "$MODDIR/adapters/rom_coloros.sh"; adapter_name')
_AOSP_HOLD=$(MODDIR="$MODDIR" BASE_DIR="$TMP_ROOT/p_adapter" \
  sh -c '. "$MODDIR/lib/probe.sh"; . "$MODDIR/adapters/rom_aosp.sh"; adapter_hold_check')
assert_eq "适配器分派: ColorOS -> coloros" "coloros" "$_COS_ADAPTER"
assert_eq "适配器分派: AOSP -> AOSP_NATIVE" "AOSP_NATIVE" "$_AOSP_HOLD"

(
  BASE_DIR="$TMP_ROOT/p_json"
  PROBE_ENV_FILE="$BASE_DIR/probe.env"
  PROBE_JSON_FILE="$BASE_DIR/probe.json"
  MOCK_PROPS='ro.build.version.oplusrom=13.1
ro.product.brand=realme
ro.product.model=RMX "Test" Phone
ro.build.version.release=15'
  MOCK_LOGCAT_RC=0
  MOCK_LOGCAT_OUTPUT='12-01 10:00:00.000 btm_acl btm_read_rssi_complete rssi:-70 handle=0x1'
  export BASE_DIR PROBE_ENV_FILE PROBE_JSON_FILE MOCK_PROPS MOCK_LOGCAT_RC MOCK_LOGCAT_OUTPUT MODDIR
  . "$MODDIR/lib/probe.sh"
  probe_collect
  probe_write_files
)
assert_file "probe.env 生成" "$TMP_ROOT/p_json/probe.env"
assert_file "probe.json 生成" "$TMP_ROOT/p_json/probe.json"
if python3 -m json.tool "$TMP_ROOT/p_json/probe.json" >/dev/null 2>&1; then
  pass "probe.json 通过 python3 -m json.tool"
else
  fail "probe.json 不是合法 JSON"
fi
if python3 - "$TMP_ROOT/p_json/probe.json" <<'PY'
import json
import sys

with open(sys.argv[1], "r", encoding="utf-8") as fh:
    data = json.load(fh)
required = [
    "rom_family", "rom_display", "device_model", "android_version",
    "root_type", "busybox_path", "lynk_uid", "cgroup_freeze_path",
    "volup_dev", "voldn_dev", "volkey_same_dev", "btm_acl_tag",
    "btm_acl_support", "btm_acl_status", "alarm_wl_mounted",
    "adapter_mode", "probed_at",
]
missing = [key for key in required if key not in data]
if missing:
    print("missing keys: " + ",".join(missing))
    sys.exit(1)
if data["rom_family"] != "coloros" or data["adapter_mode"] != "coloros":
    print("rom/adapter mismatch: %r/%r" % (data["rom_family"], data["adapter_mode"]))
    sys.exit(1)
if data["device_model"] != 'RMX "Test" Phone':
    print("quote escaping mismatch: %r" % data["device_model"])
    sys.exit(1)
if data["btm_acl_status"] != "active":
    print("btm_acl_status mismatch: %r" % data["btm_acl_status"])
    sys.exit(1)
if data["alarm_wl_mounted"] not in (0, 1):
    print("alarm_wl_mounted invalid: %r" % data["alarm_wl_mounted"])
    sys.exit(1)
sys.exit(0)
PY
then
  pass "probe.json 字段齐全、值正确、引号转义合法"
else
  fail "probe.json 字段或值不符合规格"
fi

# ============================================================
section "6. 92 核心状态机全量回放"
# ============================================================
_REPLAY_OUT="$TMP_ROOT/replay.out"
TARGET_SCRIPT="$MODDIR/core/92_lynk_autokey_guard.sh" MODDIR="$MODDIR" \
  sh "$SCRIPT_DIR/test_92_replay.sh" > "$_REPLAY_OUT" 2>&1
_REPLAY_RC=$?
_REPLAY_SUMMARY=$(grep '^--- Summary:' "$_REPLAY_OUT" 2>/dev/null | tail -n1)
_REPLAY_PASS=$(printf '%s' "$_REPLAY_SUMMARY" | sed -n 's/.*PASS=\([0-9]*\).*/\1/p')
_REPLAY_FAIL=$(printf '%s' "$_REPLAY_SUMMARY" | sed -n 's/.*FAIL=\([0-9]*\).*/\1/p')
[ -z "$_REPLAY_PASS" ] && _REPLAY_PASS=0
[ -z "$_REPLAY_FAIL" ] && _REPLAY_FAIL=0
assert_eq "test_92_replay.sh 退出码" "0" "$_REPLAY_RC"
assert_eq "92 回放 FAIL 数" "0" "$_REPLAY_FAIL"
if [ "$_REPLAY_PASS" -ge 57 ]; then
  pass "92 回放 PASS 数 >= 57 (实际 $_REPLAY_PASS)"
else
  fail "92 回放 PASS 数不足 (实际 $_REPLAY_PASS)"
fi
if [ "$_REPLAY_FAIL" -ne 0 ] || [ "$_REPLAY_RC" -ne 0 ]; then
  printf '%s\n' "--- replay tail ---"
  tail -n 30 "$_REPLAY_OUT"
fi

# ============================================================
section "6b. P1 Root 安全 / 配置 / 探针回归"
# ============================================================
_PWN="/tmp/lynk_pwned_$$"
rm -f "$_PWN"
mkdir -p "$TMP_ROOT/p_cfg"
cat > "$TMP_ROOT/p_cfg/config.conf" <<EOF
AUTO_UNLOCK_ENABLE=0
UNLOCK_RSSI_INSTANT=-76; touch $_PWN
CAR_BLE_MAC="AA:BB:CC:DD:EE:FF"
EOF
_CFG_OUT=$(
  BASE_DIR="$TMP_ROOT/p_cfg" MODDIR="$MODDIR" sh -c '
    . "$MODDIR/lib/common.sh"
    load_common_defaults
    load_config_safe "$BASE_DIR/config.conf"
    printf "RC=%s AUTO=%s RSSI=%s MAC=%s\n" "$?" "$AUTO_UNLOCK_ENABLE" "$UNLOCK_RSSI_INSTANT" "$CAR_BLE_MAC"
  '
)
assert_eq "P1-04 恶意配置不执行命令、非法数值回退" "RC=2 AUTO=0 RSSI=-76 MAC=AA:BB:CC:DD:EE:FF" "$_CFG_OUT"
if [ ! -e "$_PWN" ]; then
  pass "P1-04 配置注入未创建 /tmp/pwned"
else
  fail "P1-04 配置注入命令被执行"
  rm -f "$_PWN"
fi
if grep -q 'load_config_safe' "$MODDIR/core/90_lynk_key_guard.sh" \
  && grep -q 'load_config_safe' "$MODDIR/core/91_lynk_volkey_guard.sh" \
  && grep -q 'load_config_safe' "$MODDIR/core/92_lynk_autokey_guard.sh" \
  && grep -q 'load_config_safe' "$MODDIR/customize.sh"; then
  pass "P1-04 90/91/92/customize 全部使用安全解析器"
else
  fail "P1-04 仍有守护未使用 load_config_safe"
fi

# P1-15 多行 KEY (0001) 续行 + 单键不推断
cat > "$TMP_ROOT/volkey_multiline.txt" <<'EOF'
add device 1: /dev/input/event5
  name: "gpio-keys"
  events:
    KEY (0001): 0072
                0073
add device 2: /dev/input/event9
  name: "Headset"
  events:
    KEY (0001): 0072 0073
EOF
cat > "$TMP_ROOT/volkey_only_dn.txt" <<'EOF'
add device 1: /dev/input/event6
  name: "gpio-keys"
  events:
    KEY (0001): 0072
EOF
_ML_OUT=$(MODDIR="$MODDIR" BASE_DIR="$TMP_ROOT/p_ml" sh -c '. "$MODDIR/lib/probe.sh"; parse_volkey_devices "$1"' sh "$TMP_ROOT/volkey_multiline.txt")
_OD_OUT=$(MODDIR="$MODDIR" BASE_DIR="$TMP_ROOT/p_od" sh -c '. "$MODDIR/lib/probe.sh"; parse_volkey_devices "$1"' sh "$TMP_ROOT/volkey_only_dn.txt")
assert_eq "P1-15 多行续行识别 VOLUP" "/dev/input/event5" "$(printf '%s\n' "$_ML_OUT" | sed -n 's/^VOLUP_DEV=//p')"
assert_eq "P1-15 多行续行识别 VOLDN" "/dev/input/event5" "$(printf '%s\n' "$_ML_OUT" | sed -n 's/^VOLDN_DEV=//p')"
assert_eq "P1-15 耳机节点不作为盲操节点" "0" "$(grep -c 'event9' <<EOF
$_ML_OUT
EOF
)"
assert_eq "P1-15 仅单键时另一键保持为空" "" "$(printf '%s\n' "$_OD_OUT" | sed -n 's/^VOLUP_DEV=//p')"

# P1-13 btm_acl 三态
_btm_state() {
  BASE_DIR="$TMP_ROOT/p_btm" MODDIR="$MODDIR" MOCK_PROPS="${1:-}" MOCK_LOGCAT_RC="${2:-}" MOCK_LOGCAT_OUTPUT="${3:-}" \
    sh -c '. "$MODDIR/lib/probe.sh"; check_btm_acl_support >/dev/null 2>&1; printf "%s" "$BTM_ACL_STATUS"'
}
assert_eq "P1-13 实测 btm_acl 日志 -> active" "active" \
  "$(_btm_state 'log.tag.btm_acl=D' 0 'btm_acl btm_read_rssi_complete rssi:-70')"
assert_eq "P1-13 tag=D 但无样本 -> tag_set_no_samples" "tag_set_no_samples" \
  "$(_btm_state 'log.tag.btm_acl=D' 0 '')"
assert_eq "P1-13 logcat 失败 -> unsupported" "unsupported" \
  "$(_btm_state 'log.tag.btm_acl=D' 1 '')"

# P1-03 dex 私有路径与拒绝共享临时目录
if grep -Fq 'HANS_WAKE_SRC="${HANS_WAKE_SRC:-$MODDIR/assets/hans_wake.dex}"' "$MODDIR/lib/common.sh" \
  && ! grep -Eq 'cp .*data/local/tmp/lynk_hans_wake\.dex' "$MODDIR/customize.sh" "$MODDIR/lib/common.sh"; then
  pass "P1-03 Hans dex 默认只从模块私有 assets 加载"
else
  fail "P1-03 仍存在复制 dex 到 /data/local/tmp 的路径"
fi
_FAKE_MOD="$TMP_ROOT/fake_mod"
mkdir -p "$_FAKE_MOD/assets"
printf 'dex' > "$_FAKE_MOD/assets/hans_wake.dex"
(
  BASE_DIR="$TMP_ROOT/p_dex" MODDIR="$MODDIR"
  HANS_WAKE_SRC="$_FAKE_MOD/assets/hans_wake.dex"
  HANS_WAKE_DEX="/data/local/tmp/lynk_hans_wake.dex"
  export BASE_DIR MODDIR HANS_WAKE_SRC HANS_WAKE_DEX
  . "$MODDIR/lib/common.sh"
  ensure_hans_dex
)
assert_eq "P1-03 ensure_hans_dex 拒绝 /data/local/tmp 目标" "1" "$?"

# P1-05 无 flock 的僵尸目录锁回收
mkdir -p "$TMP_ROOT/p_lock/.stale.flock.d"
printf '999999\n' > "$TMP_ROOT/p_lock/.stale.flock.d/pid"
printf '0\n' > "$TMP_ROOT/p_lock/.stale.flock.d/start"
printf '1\n' > "$TMP_ROOT/p_lock/.stale.flock.d/ts"
_LOCK_OUT=$(BASE_DIR="$TMP_ROOT/p_lock" MODDIR="$MODDIR" sh -c '
  . "$MODDIR/lib/common.sh"
  FLOCK_CMD=""
  run_with_lock "$BASE_DIR/.stale.flock" 2 sh -c "printf OK"
')
assert_eq "P1-05 失效目录锁被安全回收并继续执行" "OK" "$_LOCK_OUT"
if [ ! -d "$TMP_ROOT/p_lock/.stale.flock.d" ]; then
  pass "P1-05 僵尸锁目录执行后已清理"
else
  fail "P1-05 僵尸锁目录残留"
fi

# P1-06 FIFO 使用 O_RDWR 非阻塞打开
if grep -Fq 'exec 3<>"$FIFO_FILE"' "$MODDIR/core/92_lynk_autokey_guard.sh" \
  && ! grep -Fq 'exec 3<"$FIFO_FILE"' "$MODDIR/core/92_lynk_autokey_guard.sh"; then
  pass "P1-06 92 FIFO 使用非阻塞 O_RDWR 打开"
else
  fail "P1-06 92 仍可能阻塞在 FIFO 读端打开"
fi
if grep -Fq 'nonblocking open FIFO' "$MODDIR/core/92_lynk_autokey_guard.sh"; then
  pass "P1-06 92 FIFO 失败有超时退避路径"
else
  fail "P1-06 92 FIFO 缺少失败退避"
fi

if command -v timeout >/dev/null 2>&1; then
  _FIFO_OPEN=$(timeout 2 sh -c 'mkfifo "$1" 2>/dev/null; exec 3<>"$1"; printf FIFO_OK' sh "$TMP_ROOT/test.fifo")
  assert_eq "P1-06 无写端 FIFO 的 O_RDWR 打开不阻塞" "FIFO_OK" "$_FIFO_OPEN"
else
  pass "P1-06 宿主无 timeout，跳过真实 FIFO 阻塞测试"
fi

# P1-07 无 BusyBox 平滑降级
_NOBB_OUT=$(BASE_DIR="$TMP_ROOT/p_nobb" MODDIR="$MODDIR" BUSYBOX="/definitely_missing_bb" sh -c '
  . "$MODDIR/lib/common.sh"
  sleep_us 1000 || exit 1
  FLOCK_CMD=""
  run_with_lock "$BASE_DIR/.b.flock" 1 sh -c "printf NOBB_OK"
')
assert_eq "P1-07 无 BusyBox 时 sleep_us + 目录锁正常" "NOBB_OK" "$_NOBB_OUT"

# P1-01 卸载强校验：校验失败绝不 kill
_UNINSTALL_OUT=$(
  LYNK_TEST_MODE=1 MODDIR="$MODDIR" BASE_DIR="$TMP_ROOT/p_uninstall" \
    sh -c '
      . "$MODDIR/uninstall.sh"
      sleep 30 &
      _p=$!
      _st=$(sed "s/^.*) //" "/proc/$_p/stat" | tr -s " " | cut -d" " -f20)
      _kill_pid_verified "$_p" "not-this-process" "$_st"
      _rc1=$?
      _kill_pid_verified "$_p" "sleep 30" "1"
      _rc2=$?
      kill -0 "$_p" 2>/dev/null && _alive=1 || _alive=0
      kill "$_p" 2>/dev/null
      printf "R1=%s R2=%s ALIVE=%s\n" "$_rc1" "$_rc2" "$_alive"
    '
)
assert_eq "P1-01 PID/starttime/cmdline 校验失败时跳过 kill" "R1=1 R2=1 ALIVE=1" "$_UNINSTALL_OUT"
if grep -q '_pid_identity_ok' "$MODDIR/uninstall.sh"; then
  pass "P1-01 卸载脚本包含 starttime + cmdline 双重复核"
else
  fail "P1-01 卸载脚本缺少身份复核"
fi

# P1-09 / P1-10 模块禁用与旧版迁移
if grep -q 'MODDIR/disable' "$MODDIR/service.sh" && grep -q 'MODDIR/remove' "$MODDIR/service.sh"; then
  pass "P1-10 service.sh 遵守模块 disable/remove 标记"
else
  fail "P1-10 service.sh 未检查 disable/remove"
fi
if grep -q 'legacy service.d copy' "$MODDIR/service.sh" \
  && grep -q 'disabled-by-v2.1.0' "$MODDIR/customize.sh"; then
  pass "P1-09 旧版 service.d 检测/备份禁用提示齐全"
else
  fail "P1-09 旧版 service.d 迁移保护缺失"
fi

# P1-16 关闭音量键后取消未执行任务
if grep -q 'pending key task cancelled' "$MODDIR/core/91_lynk_volkey_guard.sh" \
  && grep -q 'VOLKEY_ENABLED" != "1"' "$MODDIR/core/91_lynk_volkey_guard.sh"; then
  pass "P1-16 91 长按/发令前复核 VOLKEY_ENABLED 并取消旧任务"
else
  fail "P1-16 91 缺少关闭后取消逻辑"
fi

# P1-18 ColorOS 降级同步 probe.json
mkdir -p "$TMP_ROOT/p_coloros"
cat > "$TMP_ROOT/p_coloros/probe.json" <<'EOF'
{
  "adapter_mode": "coloros",
  "probed_at": 1
}
EOF
(
  BASE_DIR="$TMP_ROOT/p_coloros" MODDIR="$MODDIR"
  PROBE_JSON_FILE="$BASE_DIR/probe.json"
  COLOROS_RUNTIME_FILE="$BASE_DIR/.adapter_runtime"
  export BASE_DIR MODDIR PROBE_JSON_FILE COLOROS_RUNTIME_FILE
  . "$MODDIR/lib/common.sh"
  . "$MODDIR/adapters/rom_coloros.sh"
  _coloros_mark_degraded "3 consecutive hold failures"
)
if python3 - "$TMP_ROOT/p_coloros/probe.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as fh:
    data = json.load(fh)
assert data["adapter_mode"] == "aosp_fallback", data
assert "3 consecutive" in data.get("adapter_fallback_reason", ""), data
PY
then
  pass "P1-18 ColorOS 降级回写 probe.json adapter_mode=aosp_fallback"
else
  fail "P1-18 ColorOS 降级未正确回写 probe.json"
fi
if grep -q '^DEGRADED=1' "$TMP_ROOT/p_coloros/.adapter_runtime" 2>/dev/null; then
  pass "P1-18 降级运行态持久化"
else
  fail "P1-18 降级运行态未持久化"
fi

# P1-08 新安装观察模式与临时暂停默认值
if grep -q '^OBSERVE_ONLY_MODE=1' "$MODDIR/customize.sh" \
  && grep -q '^TEMP_PAUSE_UNTIL=0' "$MODDIR/customize.sh"; then
  pass "P1-08 新安装默认观察模式 + TEMP_PAUSE_UNTIL=0"
else
  fail "P1-08 新安装安全默认值缺失"
fi

# ============================================================
section "7. 模块 ZIP 产物"
# ============================================================
_BUILD_OUT="$TMP_ROOT/build.out"
sh "$SCRIPT_DIR/build_module_zip.sh" > "$_BUILD_OUT" 2>&1
_BUILD_RC=$?
assert_eq "build_module_zip.sh 退出码" "0" "$_BUILD_RC"
_ZIP="$ROOT_DIR/dist/lynk08-uwb-universal-module-v2.1.3.zip"
if [ -s "$_ZIP" ]; then
  pass "ZIP 已生成: dist/lynk08-uwb-universal-module-v2.1.3.zip"
else
  fail "ZIP 未生成或为空"
  tail -n 30 "$_BUILD_OUT"
fi
if python3 - "$_ZIP" "$MODDIR" <<'PY'
import sys
import zipfile

zip_path, module_dir = sys.argv[1], sys.argv[2]
required = {
    "module.prop",
    "customize.sh",
    "service.sh",
    "post-fs-data.sh",
    "uninstall.sh",
    "lib/common.sh",
    "lib/probe.sh",
    "adapters/rom_aosp.sh",
    "adapters/rom_coloros.sh",
    "core/90_lynk_key_guard.sh",
    "core/91_lynk_volkey_guard.sh",
    "core/92_lynk_autokey_guard.sh",
    "assets/hans_wake.dex",
}
with zipfile.ZipFile(zip_path) as zf:
    names = set(zf.namelist())
    missing = sorted(required - names)
    if missing:
        print("missing: " + ",".join(missing))
        sys.exit(1)
    for name in names:
        if name.startswith("module/") or name.startswith("dist/"):
            print("invalid root: " + name)
            sys.exit(1)
    for name in names:
        if name.endswith(".sh"):
            mode = (zf.getinfo(name).external_attr >> 16) & 0o777
            if mode != 0o755:
                print("bad mode %s: %o" % (name, mode))
                sys.exit(1)
    dex = zf.read("assets/hans_wake.dex")
    with open(module_dir + "/assets/hans_wake.dex", "rb") as fh:
        if dex != fh.read():
            print("dex content mismatch")
            sys.exit(1)
sys.exit(0)
PY
then
  pass "ZIP 根目录格式、必需条目、0755 权限、dex 内容全部正确"
else
  fail "ZIP 内容校验失败"
fi

# ============================================================
printf '\n==============================\n'
printf 'TOTAL: PASS=%s FAIL=%s\n' "$PASS" "$FAIL"
printf '==============================\n'
[ "$FAIL" -eq 0 ]
