#!/system/bin/sh
# 领克 08 伪 UWB 通用 Root 模块 - 安装脚本
# 兼容 Magisk / KernelSU / APatch 的标准 customize.sh 生命周期。

MODPATH="${MODPATH:-$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd)}"
MODDIR="${MODDIR:-$MODPATH}"
BASE_DIR="${BASE_DIR:-/data/adb/lynk_key}"
PKG="${PKG:-com.lynkco.customer}"

if ! command -v ui_print >/dev/null 2>&1; then
  ui_print() { echo "$1"; }
fi

if [ -r "$MODPATH/lib/common.sh" ]; then
  # shellcheck disable=SC1091
  . "$MODPATH/lib/common.sh"
fi

ui_print "****************************************"
ui_print " 领克08 伪UWB 通用数字钥匙 v2.1.0"
ui_print "****************************************"

# ---------- 权限 ----------
for _d in "$MODPATH" "$MODPATH/lib" "$MODPATH/adapters" "$MODPATH/core" "$MODPATH/assets"; do
  [ -d "$_d" ] && chmod 0755 "$_d" 2>/dev/null
done
if command -v find >/dev/null 2>&1; then
  find "$MODPATH" -type f -name '*.sh' -exec chmod 0755 {} \; 2>/dev/null
fi
for _f in "$MODPATH/module.prop" "$MODPATH/assets/hans_wake.dex"; do
  [ -f "$_f" ] && chmod 0644 "$_f" 2>/dev/null
done

# ---------- 运行时目录 ----------
mkdir -p "$BASE_DIR" 2>/dev/null
chmod 0700 "$BASE_DIR" 2>/dev/null

# ---------- 默认配置（存在则保留个人参数，仅补齐安全键） ----------
CONF_FILE="$BASE_DIR/config.conf"

_upsert_cfg() {
  _uc_key="$1"
  _uc_val="$2"
  if grep -q "^${_uc_key}=" "$CONF_FILE" 2>/dev/null; then
    return 0
  fi
  if [ -s "$CONF_FILE" ]; then
    _uc_last=$(tail -c 1 "$CONF_FILE" 2>/dev/null | od -An -tx1 | tr -d ' \n')
    [ "$_uc_last" = "0a" ] || printf '\n' >> "$CONF_FILE" 2>/dev/null
  fi
  printf '%s=%s\n' "$_uc_key" "$_uc_val" >> "$CONF_FILE" 2>/dev/null
}

if [ -f "$CONF_FILE" ]; then
  ui_print "- 检测到已有配置，保留个人参数并补齐 v2.1.0 安全键: $CONF_FILE"
  if command -v load_config_safe >/dev/null 2>&1; then
    load_common_defaults
    load_config_safe "$CONF_FILE" >/dev/null 2>&1 || true
  fi
  # 老用户已有有效阈值时继续 0；空/损坏配置保持新安装的安全观察模式 1。
  _mig_observe=1
  if grep -Eq '^UNLOCK_RSSI_INSTANT=-?[0-9]+' "$CONF_FILE" 2>/dev/null; then
    _mig_observe=0
  fi
  _upsert_cfg "OBSERVE_ONLY_MODE" "$_mig_observe"
  _upsert_cfg "STRICT_CAR_BINDING" "1"
  _upsert_cfg "LOCK_REBOUND_GUARD_SEC" "8"
  _upsert_cfg "CAR_BLE_MAC" ""
  _upsert_cfg "TEMP_PAUSE_UNTIL" "0"
else
  cat > "$CONF_FILE" <<'EOF'
# 领克 08 伪 UWB 通用模块配置 v2.1.0
# 修改后无需重启：90/91/92 会周期性热重载（约 8s）

# ===== 安全开关（新安装默认观察模式，标定/确认后再关闭） =====
# 1=只跑状态机并记录 OBSERVE_UNLOCK/OBSERVE_LOCK，不广播控车；0=允许自动发令
OBSERVE_ONLY_MODE=1
# 临时暂停到指定 Unix 时间戳，0=不暂停；到期自动恢复
TEMP_PAUSE_UNTIL=0
# 1=无法确认 RSSI 归属车辆时 fail-closed
STRICT_CAR_BINDING=1
# 可选：已知车辆 BLE MAC；留空则从领克 GATT 区块自动识别
CAR_BLE_MAC=""

# ===== 场景 / Wi-Fi 围栏 =====
# 1=启用在家围栏（home_ssids.conf 有有效 SSID 时才生效）；0=永远保持外出态
HOME_WIFI_FENCE_ENABLED=1
# home_ssids.conf 为空时自动视为未启用围栏，保持 OUTSIDE_ACTIVE
POLL_INTERVAL=20
OUTSIDE_RECHECK_TICKS=6
HOME_SLEEP_DELAY_SEC=180
AUTO_BT_ON_OUTSIDE=1
AUTO_BT_OFF_AT_HOME=1

# ===== 音量键盲操（默认关闭，0 耗电） =====
VOLKEY_ENABLED=0
VOLKEY_HOLD_MS=700
VOLKEY_COOLDOWN_SEC=2
VIBRATE_UNLOCK_MS=75
VIBRATE_LOCK_MS=70
REQUIRE_CAR_NEARBY=1
# 可选：车机经典蓝牙 MAC；留空则只用 GATT 连接判定
CAR_CLASSIC_MAC=""

# ===== 车端数字钥匙广播 =====
DK_CTRL_ACTION="com.snc.dk.rv.notification.ctrl"
DK_CTRL_EXTRA_KEY="com.extra.cmd"
DK_CMD_UNLOCK=1
DK_CMD_LOCK=2

# ===== 伪 UWB 自动解锁 / 闭锁 =====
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
# 自动闭锁后 8s 内禁止任何单样本反向解锁
LOCK_REBOUND_GUARD_SEC=8
EOF
  chmod 0600 "$CONF_FILE" 2>/dev/null
  ui_print "- 已生成默认配置（观察模式）: $CONF_FILE"
fi

if command -v config_touch_generation >/dev/null 2>&1; then
  config_touch_generation "$CONF_FILE" >/dev/null 2>&1 || true
  [ -f "$BASE_DIR/.config_seq" ] || atomic_write "$BASE_DIR/.config_seq" "1"
fi

SSID_FILE="$BASE_DIR/home_ssids.conf"
if [ -f "$SSID_FILE" ]; then
  ui_print "- 检测到已有家庭 Wi-Fi 列表，保留不覆盖"
else
  cat > "$SSID_FILE" <<'EOF'
# 每行一个家庭 Wi-Fi SSID；# 开头为注释。
# 留空或全部注释时，模块不启用在家围栏，始终保持 OUTSIDE_ACTIVE。
# 示例：
# MyHome_5G
EOF
  chmod 0600 "$SSID_FILE" 2>/dev/null
  ui_print "- 已生成家庭 Wi-Fi 列表模板: $SSID_FILE"
fi

# ---------- dex 资产（模块私有只读路径，绝不写共享 /data/local/tmp） ----------
rm -f /data/local/tmp/lynk_hans_wake.dex 2>/dev/null
if [ -f "$MODPATH/assets/hans_wake.dex" ]; then
  chmod 0755 "$MODPATH" "$MODPATH/assets" 2>/dev/null
  chmod 0644 "$MODPATH/assets/hans_wake.dex" 2>/dev/null
  chown 0:0 "$MODPATH/assets/hans_wake.dex" 2>/dev/null
  if command -v chcon >/dev/null 2>&1; then
    chcon u:object_r:system_file:s0 "$MODPATH/assets/hans_wake.dex" 2>/dev/null || true
  fi
  ui_print "- LynkHansWake dex: $MODPATH/assets/hans_wake.dex (root:root 0644)"
else
  ui_print "- WARN: assets/hans_wake.dex 缺失，ColorOS Hans 能力将自动降级 AOSP"
fi

# ---------- P1-09 旧版 service.d 迁移 ----------
for _old_name in 90_lynk_key_guard.sh 91_lynk_volkey_guard.sh 92_lynk_autokey_guard.sh; do
  _old_path="/data/adb/service.d/$_old_name"
  [ -e "$_old_path" ] || continue
  _old_bak="${_old_path}.disabled-by-v2.1.0"
  if [ ! -e "$_old_bak" ] && mv -f "$_old_path" "$_old_bak" 2>/dev/null; then
    ui_print "- 已备份禁用旧版: $_old_path -> $_old_bak"
  else
    chmod 0644 "$_old_path" 2>/dev/null
    ui_print "- WARN: 旧版仍存在（可能正在运行）: $_old_path，请重启后确认"
  fi
done

# ---------- 设备探针 ----------
if [ -r "$MODPATH/lib/probe.sh" ]; then
  sh "$MODPATH/lib/probe.sh" >/dev/null 2>&1
fi
if [ -r "$BASE_DIR/probe.env" ]; then
  # shellcheck disable=SC1090
  . "$BASE_DIR/probe.env"
  ui_print "- ROM: ${ROM_FAMILY:-unknown} (${ROM_DISPLAY:-unknown})"
  ui_print "- 适配器: ${ADAPTER_MODE:-aosp}"
  ui_print "- Root: ${ROOT_TYPE:-unknown}"
  ui_print "- 音量键: up=${VOLUP_DEV:-未识别} down=${VOLDN_DEV:-未识别} same=${VOLKEY_SAME_DEV:-0}"
else
  ui_print "- 探针未生成，首次开机后由 service.sh 自动补跑"
fi

ui_print "- 配置目录: $BASE_DIR"
ui_print "- 安装完成。v2.1.0 首次安装默认观察模式，标定/确认后再设 OBSERVE_ONLY_MODE=0；"
ui_print "  如需音量键盲操，请把 VOLKEY_ENABLED 改为 1。"
