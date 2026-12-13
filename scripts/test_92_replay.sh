#!/bin/sh
# 离线回放测试：验证 92_lynk_autokey_guard.sh v2.1.0
# 覆盖原有决策序号/补发/GATT 回归，并新增 P0-01/02/03/04/06、P1-22、TEMPPAUSE、OBSERVE。
set -u

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
MODDIR="${MODDIR:-$(cd "$SCRIPT_DIR/.." && pwd)/module}"
export MODDIR
TARGET_SCRIPT="${TARGET_SCRIPT:-$MODDIR/core/92_lynk_autokey_guard.sh}"

TMP_ROOT="$(mktemp -d 2>/dev/null || mktemp -d -t lynk_test)"
trap 'rm -rf "$TMP_ROOT"' EXIT

PASS=0
FAIL=0

assert_eq() {
  _name="$1"; _expected="$2"; _actual="$3"
  if [ "$_expected" = "$_actual" ]; then
    echo "PASS: $_name"; PASS=$((PASS + 1))
  else
    echo "FAIL: $_name (expected='$_expected', actual='$_actual')"; FAIL=$((FAIL + 1))
  fi
}

assert_ne() {
  _name="$1"; _not_expected="$2"; _actual="$3"
  if [ "$_not_expected" != "$_actual" ]; then
    echo "PASS: $_name"; PASS=$((PASS + 1))
  else
    echo "FAIL: $_name (unexpected='$_not_expected')"; FAIL=$((FAIL + 1))
  fi
}

setup_env() {
  BASE_DIR="$TMP_ROOT/$1"
  mkdir -p "$BASE_DIR"
  CMD_LOG="$BASE_DIR/cmds.log"
  : > "$CMD_LOG"
  echo "OUTSIDE_ACTIVE" > "$BASE_DIR/state"
  cat > "$BASE_DIR/config.conf" <<'CFG'
AUTO_UNLOCK_ENABLE=1
AUTO_LOCK_ENABLE=1
OBSERVE_ONLY_MODE=0
STRICT_CAR_BINDING=1
TEMP_PAUSE_UNTIL=0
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
LOCK_REBOUND_GUARD_SEC=8
AUTO_UNLOCK_COOLDOWN=20
AUTO_LOCK_COOLDOWN=15
CFG
  chmod 0600 "$BASE_DIR/config.conf"
  echo 0 > "$BASE_DIR/.config_seq"
  echo "$(date +%s) $$ OUTSIDE_ACTIVE" > "$BASE_DIR/.guard_heartbeat"

  LYNK_TEST_MODE=1
  BUSYBOX="/nonexistent_busybox"
  export LYNK_TEST_MODE BASE_DIR BUSYBOX
  # shellcheck disable=SC1090
  . "$TARGET_SCRIPT"

  MOCK_NOW=1000
  MOCK_GATT=0
  MOCK_SCREEN_OFF=0
  MOCK_AM_RC=0
  CAR_MAC="aa:bb:cc:dd:ee:ff"
  ACTIVE_CONNS=1

  now_epoch() { echo "$MOCK_NOW"; }
  is_screen_off() { return "$MOCK_SCREEN_OFF"; }
  check_lynk_gatt_state() { return "$MOCK_GATT"; }
  resolve_lynk_car_ble_id() { [ -n "$CAR_MAC" ] && echo "mac:$CAR_MAC"; }
  count_active_bt_connections() { echo "$ACTIVE_CONNS"; }
  wake_hans_if_needed() { return 1; }
  vib_unlock() { :; }
  vib_lock() { :; }
  emit_uwb_event() { :; }
  schedule_cold_retry() {
    LAST_SCHEDULED_SEQ="$1"
    LAST_SCHEDULED_CFG="$(config_seq_get)"
    LAST_SCHEDULED_SESSION="$conn_session"
  }
  am() {
    [ "$MOCK_AM_RC" -ne 0 ] && return "$MOCK_AM_RC"
    _cmd_arg=""
    while [ "$#" -gt 0 ]; do
      if [ "$1" = "--ei" ] && [ "$#" -ge 3 ]; then
        _cmd_arg="$3"
        shift 3
        continue
      fi
      shift
    done
    [ -n "$_cmd_arg" ] && echo "CMD=$_cmd_arg" >> "$CMD_LOG"
    return 0
  }

  load_conf
  LAST_SCHEDULED_SEQ=""
  LAST_SCHEDULED_CFG=""
  LAST_SCHEDULED_SESSION=""
}

cmd_count() { wc -l < "$CMD_LOG" 2>/dev/null | tr -d ' '; }
cmd_line() { tr '\n' ' ' < "$CMD_LOG" 2>/dev/null | sed 's/[[:space:]]*$//'; }
line() { echo "btm_read_rssi_complete rssi:$1 bda=$2 handle=$3"; }

# === Test 1: RSSI 解析函数 ===
setup_env "t1_parse"
assert_eq "T1a parse_rssi 无空格" "-75" "$(parse_rssi_from_line 'btm_read_rssi_complete rssi:-75 status=0')"
assert_eq "T1b parse_rssi 有空格" "-82" "$(parse_rssi_from_line 'btm_read_rssi_complete rssi: -82 handle=0x40')"
parse_rssi_from_line 'btm_read_rssi_complete rssi: abc' >/dev/null 2>&1
assert_eq "T1c parse_rssi 拒绝非数字" "1" "$?"
parse_rssi_from_line 'btm_read_rssi_complete rssi: -999' >/dev/null 2>&1
assert_eq "T1d parse_rssi 拒绝越界值" "1" "$?"

# === Test 2: 两段补发 + 自动闭锁协作取消旧补发 ===
setup_env "t2_coop_retry"
MOCK_NOW=1000
handle_rssi_sample "$(line -75 "$CAR_MAC" 0x40)" -75
old_seq="$LAST_SCHEDULED_SEQ"
run_retry_stage "$old_seq" "$LAST_SCHEDULED_CFG" "$LAST_SCHEDULED_SESSION"
assert_eq "T2a 未闭锁前补发正常执行" "CMD=1 CMD=1" "$(cmd_line)"
MOCK_NOW=1007
handle_rssi_sample "$(line -93 "$CAR_MAC" 0x40)" -93
run_retry_stage "$old_seq" "$LAST_SCHEDULED_CFG" "$LAST_SCHEDULED_SESSION"
assert_eq "T2b 闭锁后旧补发返回失败" "1" "$?"
assert_eq "T2c 闭锁后绝无旧解锁倒灌" "CMD=1 CMD=1 CMD=2" "$(cmd_line)"

# === Test 3: 决策期间 App 插入闭锁，锁内序号复核必须拒绝旧样本 ===
setup_env "t3_decision_seq"
MOCK_NOW=1200
wake_hans_if_needed() {
  printf 'LOCKED 1200 1 manual\n' > "$MANUAL_STATE_FILE"
  return 1
}
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "T3 决策期间序号变化拦截旧首发解锁" "" "$(cmd_line)"

# === Test 4: 广播失败写 FAILED_UNLOCKED，不推进状态机 ===
setup_env "t4_bcast_fail"
MOCK_AM_RC=1
MOCK_NOW=1500
handle_rssi_sample "$(line -72 "$CAR_MAC" 0x40)" -72
case "$(cat "$MANUAL_STATE_FILE" 2>/dev/null)" in
  FAILED_UNLOCKED*) assert_eq "T4a 广播失败落盘 FAILED_UNLOCKED" "1" "1" ;;
  *) assert_eq "T4a 广播失败落盘 FAILED_UNLOCKED" "FAILED_UNLOCKED*" "$(cat "$MANUAL_STATE_FILE" 2>/dev/null)" ;;
esac
assert_eq "T4b 广播失败不推进 approach_armed" "1" "$approach_armed"

# === Test 5: 耳机断开不误重置车辆会话 + 真实断连重上膛 ===
setup_env "t5_acl"
MOCK_NOW=2000
handle_rssi_sample "$(line -68 "$CAR_MAC" 0x40)" -68
assert_eq "T5a 首次车辆解锁" "CMD=1" "$(cmd_line)"
MOCK_NOW=2030
handle_acl_event "btm_acl_removed handle=0x000c bda=11:22:33:44:55:66"
handle_rssi_sample "$(line -66 "$CAR_MAC" 0x40)" -66
assert_eq "T5b 耳机断开不触发车内误解锁" "1" "$(cmd_count)"
MOCK_GATT=1
handle_acl_event "btm_acl_removed handle=0x0040 bda=$CAR_MAC"
assert_eq "T5c 确认 GATT=0 后重新上膛" "1" "$approach_armed"
MOCK_GATT=0
MOCK_NOW=2100
handle_rssi_sample "$(line -74 "$CAR_MAC" 0x40)" -74
assert_eq "T5d 车辆回连后自动解锁" "CMD=1 CMD=1" "$(cmd_line)"

# === Test 6: GATT 三态边界 ===
setup_env "t6_gatt_strict"
. "$TARGET_SCRIPT"
dumpsys() { printf '%s\n' "$MOCK_DUMP"; return "$MOCK_DUMP_RC"; }
MOCK_DUMP_RC=0
MOCK_DUMP="Bluetooth Status"
check_lynk_gatt_state; assert_eq "T6a 仅 Bluetooth Status 截断返回 2" "2" "$?"
MOCK_DUMP="GATT
  com.lynkco.customer
  Connections: 0
  com.other.headset
  Connections: 1"
check_lynk_gatt_state; assert_eq "T6b 领克 0 后紧跟他包 1 不被串读" "1" "$?"
MOCK_DUMP="GATT
  com.lynkco.customer
  Connections: 1
  com.other.headset
  Connections: 0"
check_lynk_gatt_state; assert_eq "T6c 领克真实已连返回 0" "0" "$?"
MOCK_DUMP="Can't find service: bluetooth_manager"
check_lynk_gatt_state; assert_eq "T6d dumpsys 报错文本返回 2" "2" "$?"
MOCK_DUMP="BluetoothManagerService
GATT Client Map
  com.lynkco.customer
  Application ID : 17"
check_lynk_gatt_state; assert_eq "T6e 目标块缺 Connections 返回 2 而不是断连" "2" "$?"
dumpsys() {
  awk 'BEGIN {
    print "BluetoothManagerService"
    print "GATT Client Map"
    print "  com.lynkco.customer (Registered)"
    print "  Connections: 1"
    for (i = 0; i < 4000; i++) print "padding line 0123456789abcdef0123456789abcdef " i
  }'
  return 0
}
check_lynk_gatt_state; assert_eq "T6f 超 350KB 大输出流式解析不触发 E2BIG" "0" "$?"

# === Test 7: GATT 未知态与 state 缺失禁止自动发令 ===
setup_env "t7_gates"
MOCK_GATT=2
MOCK_NOW=4000
handle_rssi_sample "$(line -60 "$CAR_MAC" 0x40)" -60
assert_eq "T7a GATT 未知态禁止发令" "" "$(cmd_line)"
MOCK_GATT=0
rm -f "$BASE_DIR/state"
handle_rssi_sample "$(line -60 "$CAR_MAC" 0x40)" -60
assert_eq "T7b state 缺失禁止发令" "" "$(cmd_line)"

# === Test 8: 同秒手动闭锁同步并拦截旧补发 ===
setup_env "t8_same_sec"
MOCK_NOW=5000
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
old_seq="$LAST_SCHEDULED_SEQ"
next_seq=$((old_seq + 1))
printf 'LOCKED 5000 %s manual\n' "$next_seq" > "$MANUAL_STATE_FILE"
handle_rssi_sample "$(line -83 "$CAR_MAC" 0x40)" -83
assert_eq "T8a 同秒手动闭锁同步 leave_armed=0" "0" "$leave_armed"
assert_eq "T8b 同秒手动闭锁 arm 人工保护" "1" "$manual_lock_guard"
run_retry_stage "$old_seq" "$LAST_SCHEDULED_CFG" "$LAST_SCHEDULED_SESSION"
assert_eq "T8c 同秒手动闭锁拦截旧补发" "1" "$?"

# === Test 9: 冷连握手断连后 3s 防抖与冷却压缩 ===
setup_env "t9_reconnect_cooldown"
MOCK_NOW=6000
handle_rssi_sample "$(line -76 "$CAR_MAC" 0x40)" -76
assert_eq "T9a 首次冷连秒开" "CMD=1" "$(cmd_line)"
MOCK_NOW=6001
MOCK_GATT=1
handle_acl_event "btm_acl_removed handle=0x0040 bda=$CAR_MAC"
MOCK_NOW=6003
MOCK_GATT=0
handle_rssi_sample "$(line -73 "$CAR_MAC" 0x40)" -73
assert_eq "T9b 断连后 2s 内极短防抖拦截" "1" "$(cmd_count)"
MOCK_NOW=6005
handle_rssi_sample "$(line -73 "$CAR_MAC" 0x40)" -73
assert_eq "T9c 断连 4s 后重连不再被 20s 冷却锁死" "CMD=1 CMD=1" "$(cmd_line)"

# === P0-01: 多设备 RSSI 混入必须过滤，匹配车辆才触发 ===
setup_env "p001_binding"
MOCK_NOW=7000
ACTIVE_CONNS=2
handle_rssi_sample "$(line -58 11:22:33:44:55:66 0x11)" -58
assert_eq "P0-01a 手表/耳机 -58dBm 强 RSSI 被拦截 0 误解锁" "0" "$(cmd_count)"
[ -f "$BASE_DIR/.car_rssi_live" ] && assert_eq "P0-01b 被过滤样本不得写入 .car_rssi_live" "absent" "present" || assert_eq "P0-01b 被过滤样本不得写入 .car_rssi_live" "absent" "absent"
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "P0-01c 匹配车辆 BDA 的 RSSI 正常触发解锁" "CMD=1" "$(cmd_line)"
assert_eq "P0-01d .car_rssi_live 原子写入匹配数据" "7000 -70 matched" "$(cat "$BASE_DIR/.car_rssi_live" 2>/dev/null)"
ACTIVE_CONNS=2
handle_rssi_sample "btm_read_rssi_complete rssi:-58 handle=0x11" -58
assert_eq "P0-01e 多连接且无 BDA 时 fail-closed" "1" "$(cmd_count)"
handle_rssi_sample "$(line -58 11:22:33:44:55:66 0x11)" -58
assert_eq "P0-01f 过滤诊断日志 FILTERED_OTHER_DEV" "1" "$(grep -c 'FILTERED_OTHER_DEV' "$BASE_DIR/autokey.log" 2>/dev/null)"

# === P0-02: 人工闭锁绝对优先 ===
setup_env "p002_manual_guard"
MOCK_NOW=8000
approach_armed=1
last_unlock_ts=0
printf 'LOCKED 8000 1 manual\n' > "$MANUAL_STATE_FILE"
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "P0-02a 人工闭锁后 -70dBm 强信号 0 反向解锁" "0" "$(cmd_count)"
assert_eq "P0-02b approach 资格被立即清除" "0" "$approach_armed"
assert_eq "P0-02c 人工锁保护已持久化" "1 $(grep -c '^1 ' "$BASE_DIR/.manual_lock_guard" 2>/dev/null | head -n1)" "1 1"
MOCK_GATT=1
handle_acl_event "btm_acl_removed handle=0x0040 bda=$CAR_MAC"
assert_eq "P0-02d 真断连后才清除人工保护" "0" "$manual_lock_guard"
MOCK_GATT=0
MOCK_NOW=8010
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "P0-02e 新连接重新接近可恢复自动解锁" "CMD=1" "$(cmd_line)"

# === P0-03: PENDING 同序号不提前消费 ===
setup_env "p003_pending_seq"
MOCK_NOW=9000
printf 'PENDING_LOCKED 9000 41 manual\n' > "$MANUAL_STATE_FILE"
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "P0-03a PENDING 阶段不推进 last_manual_sync_seq" "0" "$last_manual_sync_seq"
assert_eq "P0-03b PENDING 阶段阻止本次自动发令" "0" "$(cmd_count)"
printf 'LOCKED 9001 41 manual\n' > "$MANUAL_STATE_FILE"
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "P0-03c 终态 LOCKED seq=41 被正确消费" "41" "$last_manual_sync_seq"
assert_eq "P0-03d 终态人工闭锁拦截后续解锁" "0" "$(cmd_count)"
assert_eq "P0-03e 终态后人工保护生效" "1" "$manual_lock_guard"

# === P0-04: 闭锁反弹保护 + 解锁后硬最短保护 ===
setup_env "p004_rebound"
MOCK_NOW=10000
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "P0-04a 自动解锁首发" "CMD=1" "$(cmd_line)"
MOCK_NOW=10007
handle_rssi_sample "$(line -93 "$CAR_MAC" 0x40)" -93
assert_eq "P0-04b 6s 后自动闭锁" "CMD=1 CMD=2" "$(cmd_line)"
MOCK_NOW=10009
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "P0-04c 自动闭锁 2s 内 -70dBm 0 反转" "2" "$(cmd_count)"
setup_env "p004_unlock_guard"
MOCK_NOW=11000
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
MOCK_NOW=11003
handle_rssi_sample "$(line -95 "$CAR_MAC" 0x40)" -95
assert_eq "P0-04d 自动解锁 3s 内 -95dBm 受 6s 硬保护 0 误闭锁" "CMD=1" "$(cmd_line)"

# === P0-06: 关闭自动解锁/递增配置代次后旧补发取消 ===
setup_env "p006_retry_cancel"
MOCK_NOW=12000
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
rseq="$LAST_SCHEDULED_SEQ"
rcfg="$LAST_SCHEDULED_CFG"
rsess="$LAST_SCHEDULED_SESSION"
sed -i 's/^AUTO_UNLOCK_ENABLE=1/AUTO_UNLOCK_ENABLE=0/' "$BASE_DIR/config.conf"
bump_config_seq >/dev/null 2>&1
run_retry_stage "$rseq" "$rcfg" "$rsess"
assert_eq "P0-06a 2s 补发在 AUTO_UNLOCK_ENABLE=0 后取消" "1" "$?"
run_retry_stage "$rseq" "$rcfg" "$rsess"
assert_eq "P0-06b 5s 补发同样取消" "1" "$?"
assert_eq "P0-06c 无任何旧解锁倒灌" "CMD=1" "$(cmd_line)"
setup_env "p006_seq_cancel"
MOCK_NOW=13000
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
rseq="$LAST_SCHEDULED_SEQ"; rcfg="$LAST_SCHEDULED_CFG"; rsess="$LAST_SCHEDULED_SESSION"
bump_config_seq >/dev/null 2>&1
run_retry_stage "$rseq" "$rcfg" "$rsess"
assert_eq "P0-06d 仅配置代次变化也取消旧补发" "1" "$?"

# === P1-22: 90 心跳过期 fail-closed ===
setup_env "p122_heartbeat"
MOCK_NOW=14000
_old_hb=$(( $(date +%s) - 999 ))
echo "$_old_hb 999999 OUTSIDE_ACTIVE" > "$BASE_DIR/.guard_heartbeat"
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "P1-22 心跳过期且 90 不存在时拒绝发令" "0" "$(cmd_count)"

# === P1-08: TEMP_PAUSE_UNTIL 未过期拦截 / 过期恢复 ===
setup_env "p108_temp_pause"
MOCK_NOW=15000
sed -i 's/^TEMP_PAUSE_UNTIL=0/TEMP_PAUSE_UNTIL=15100/' "$BASE_DIR/config.conf"
load_conf
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "TEMP_PAUSE_UNTIL 未过期拦截" "0" "$(cmd_count)"
sed -i 's/^TEMP_PAUSE_UNTIL=15100/TEMP_PAUSE_UNTIL=14900/' "$BASE_DIR/config.conf"
load_conf
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "TEMP_PAUSE_UNTIL 过期后自动恢复" "CMD=1" "$(cmd_line)"

# === P1-08: OBSERVE_ONLY_MODE 只记录不发广播 ===
setup_env "p108_observe"
MOCK_NOW=16000
sed -i 's/^OBSERVE_ONLY_MODE=0/OBSERVE_ONLY_MODE=1/' "$BASE_DIR/config.conf"
load_conf
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "OBSERVE_ONLY_MODE=1 不发广播" "0" "$(cmd_count)"
assert_eq "OBSERVE_ONLY_MODE=1 记录 OBSERVE_UNLOCK" "1" "$(grep -c 'OBSERVE_UNLOCK' "$BASE_DIR/autokey.log" 2>/dev/null)"

# === V220-1: 非对称中位值 + EMA 滤波抗单点毛刺，且真离车正常闭锁 ===
setup_env "v220_filter"
MOCK_WIRED_CHARGING=0
MOCK_NOW=17000
handle_rssi_sample "$(line -74 "$CAR_MAC" 0x40)" -74
assert_eq "V220-1a 首帧靠车直接解锁" "CMD=1" "$(cmd_line)"
MOCK_NOW=17010
handle_rssi_sample "$(line -74 "$CAR_MAC" 0x40)" -74
MOCK_NOW=17011
handle_rssi_sample "$(line -92 "$CAR_MAC" 0x40)" -92
MOCK_NOW=17012
handle_rssi_sample "$(line -75 "$CAR_MAC" 0x40)" -75
assert_eq "V220-1b 单点 -92dBm 毛刺被滤波吸收 0 误闭锁" "CMD=1" "$(cmd_line)"
MOCK_NOW=17013
handle_rssi_sample "$(line -86 "$CAR_MAC" 0x40)" -86
MOCK_NOW=17014
handle_rssi_sample "$(line -90 "$CAR_MAC" 0x40)" -90
MOCK_NOW=17015
handle_rssi_sample "$(line -93 "$CAR_MAC" 0x40)" -93
MOCK_NOW=17016
handle_rssi_sample "$(line -93 "$CAR_MAC" 0x40)" -93
assert_eq "V220-1c 持续远离后滤波收敛并正常闭锁" "CMD=1 CMD=2" "$(cmd_line)"

# === V220-2: 有线充电拦截自动离车闭锁，拔线后恢复 ===
setup_env "v220_wired_block"
MOCK_WIRED_CHARGING=1
MOCK_NOW=18000
handle_rssi_sample "$(line -72 "$CAR_MAC" 0x40)" -72
assert_eq "V220-2a 有线充电不拦靠车解锁" "CMD=1" "$(cmd_line)"
MOCK_NOW=18010
handle_rssi_sample "$(line -93 "$CAR_MAC" 0x40)" -93
MOCK_NOW=18011
handle_rssi_sample "$(line -94 "$CAR_MAC" 0x40)" -94
assert_eq "V220-2b 有线充电时拦截自动离车闭锁" "CMD=1" "$(cmd_line)"
assert_eq "V220-2c 拦截期间保留 leave_armed=1" "1" "$leave_armed"
assert_eq "V220-2d 记录 wired charging active 日志" "1" "$(grep -c 'wired charging active' "$BASE_DIR/autokey.log" 2>/dev/null)"
MOCK_WIRED_CHARGING=0
MOCK_NOW=18020
handle_rssi_sample "$(line -93 "$CAR_MAC" 0x40)" -93
MOCK_NOW=18021
handle_rssi_sample "$(line -94 "$CAR_MAC" 0x40)" -94
assert_eq "V220-2e 拔线后立即恢复自动离车闭锁" "CMD=1 CMD=2" "$(cmd_line)"

# === V220-3: 自动回锁单次重开（Relock Recovery）+ 单次防抖 ===
setup_env "v220_relock_recovery"
MOCK_WIRED_CHARGING=0
MOCK_NOW=19000
handle_rssi_sample "$(line -72 "$CAR_MAC" 0x40)" -72
assert_eq "V220-3a 首次解锁成功" "CMD=1" "$(cmd_line)"
MOCK_NOW=19030
handle_rssi_sample "$(line -84 "$CAR_MAC" 0x40)" -84
MOCK_NOW=19065
handle_rssi_sample "$(line -74 "$CAR_MAC" 0x40)" -74
assert_eq "V220-3b 60s 后跌落再回升触发单次 Relock Recovery 重开" "CMD=1 CMD=1" "$(cmd_line)"
assert_eq "V220-3c 记录 RELOCK_RECOVERY 日志" "1" "$(grep -c 'RELOCK_RECOVERY armed' "$BASE_DIR/autokey.log" 2>/dev/null)"
MOCK_NOW=19100
handle_rssi_sample "$(line -84 "$CAR_MAC" 0x40)" -84
MOCK_NOW=19140
handle_rssi_sample "$(line -72 "$CAR_MAC" 0x40)" -72
assert_eq "V220-3d 同次连接不重复触发第二次 Relock Recovery" "CMD=1 CMD=1" "$(cmd_line)"

# === V220-4: 人工闭锁保护下 Relock Recovery 绝不破防 ===
setup_env "v220_relock_manual_guard"
MOCK_WIRED_CHARGING=0
MOCK_NOW=20000
handle_rssi_sample "$(line -72 "$CAR_MAC" 0x40)" -72
printf 'LOCKED 20010 9 manual\n' > "$MANUAL_STATE_FILE"
MOCK_NOW=20030
handle_rssi_sample "$(line -84 "$CAR_MAC" 0x40)" -84
MOCK_NOW=20080
handle_rssi_sample "$(line -70 "$CAR_MAC" 0x40)" -70
assert_eq "V220-4 人工闭锁后 Relock Recovery 绝不反向解锁" "CMD=1" "$(cmd_line)"

echo "--- Summary: PASS=$PASS FAIL=$FAIL ---"
[ "$FAIL" -eq 0 ]
