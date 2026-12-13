---
name: lynk08-uwb-troubleshoot
description: 领克 08 伪 UWB 通用版（lynk-uwb-universal v2.2.x，Magisk/KernelSU/APatch Root 模块 + com.lynk.uwb 客户端）专用诊断与排障指南。当任意 Android 手机用户遇到不解锁、不闭锁、靠近延迟、有线充电防误锁、自动回锁重开、btm_acl 探针异常、免杀白名单未挂载、Hans 降级、桌面小组件/下拉磁贴失效、滑块锁、音量键盲操失效、守护离线或耗电异常时，按本 Skill 收集证据、定位根因并给出安全可回滚的修复方案。
---

# 领克 08 伪 UWB 通用版 (`lynk-uwb-universal`) 专用排障 Skill

本 Skill 面向 **任意已 Root Android 手机（ColorOS / HyperOS / OriginOS / OneUI / AOSP，Magisk / KernelSU / APatch）** 使用 `lynk-uwb-universal`（领克 08 蓝牙数字钥匙伪 UWB 套件，已同步至 **Root 模块 `v2.2.0` + 客户端 `v2.2.1`**）时的系统化排查。

---

## 1. 排障原则（AI 必须遵守）

1. **先只读取证，后给方案**：未拿到诊断报告、日志或关键状态文件前，不要猜测根因，更不要让用户盲改系统文件或重刷系统。
2. **严格区分「已核实事实」「合理推断」「未知边界」**：特别是跨品牌非 ColorOS 机型，蓝牙底层日志与厂商杀后台策略差异极大，必须以实机回显为准。
3. **不破坏低功耗与防误触红线**：
   - 禁止建议全局关闭 Doze、常驻 `PARTIAL_WAKE_LOCK` 或让 `HOME_SLEEP` 期间继续跑 `logcat`；
   - 任何修改 `/data/adb/lynk_key/config.conf` 或模块文件前，先备份原文件并说明回滚方式。
4. **隐私脱敏**：若用户计划公开分享日志或截图，提醒遮盖家庭 Wi-Fi 名称（`home_ssids.conf`）与车辆蓝牙 MAC（`CAR_CLASSIC_MAC` / `CAR_BLE_MAC`）。

---

## 2. 系统架构速查（定位根因的地图）

| 组件 | 路径 / 进程 | 职责 |
| :--- | :--- | :--- |
| Root 模块目录 | `/data/adb/modules/lynk08_uwb/` | `post-fs-data.sh`（早期挂载）、`service.sh`（等待 `logd` 就绪后跑探针并拉起三守护）、`lib/probe.sh`、`adapters/rom_*.sh`、`core/90..92` |
| 运行态与配置目录 | `/data/adb/lynk_key/` | 全部配置、状态与日志均在此目录下 |
| 90 主守护 | `90_lynk_key_guard.sh` | 场景切换（`HOME_SLEEP` / `OUTSIDE_ACTIVE`）、保活加固、写入 `.guard_heartbeat`、开机稳定后若探针为 `unsupported` 自动补探测一次 |
| 91 音量键守护 | `91_lynk_volkey_guard.sh` | 息屏长按音量上/下盲操纯解锁/纯闭锁（**默认关闭** `VOLKEY_ENABLED=0`） |
| 92 自动控车守护 | `92_lynk_autokey_guard.sh` | 监听 `btm_acl:D` RSSI 流 + 非对称中位值/EMA 滤波 + GATT 三态校验 + 有线充电防误锁 + 自动回锁单次重开状态机 |
| 领克官方钥匙服务 | `com.lynkco.customer:dkservice` | 领克 08 蓝牙数字钥匙后台服务（由官方 App 提供） |
| ColorOS 托管 Dex | `/data/system/lynk08_uwb/hans_wake.dex` | `v2.1.4+` 托管路径（`0:1000 0750/0440`），供 `su 1000` 运行 `LynkHansWake hold` 免冻与防 `o-kill` |
| 客户端 App | `com.lynk.uwb` | 读取 `probe.json` 与 `module.prop` 版本、展示状态/历史、两步 RSSI 标定、滑块防误触锁热写 `config.conf`、液态玻璃 2×2/4×2 小组件、下拉磁贴「领克总守护」、导出诊断报告 |

### 关键运行态文件（`/data/adb/lynk_key/`）

- `probe.json` / `probe.env`：设备探针结果（ROM 阵营、适配模式、Root 类型、BusyBox、`btm_acl` 状态、音量键节点、Alarm 白名单挂载状态）。
- `state`：当前场景状态（`HOME_SLEEP` 或 `OUTSIDE_ACTIVE`）。
- `config.conf`：核心参数与 RSSI 阈值（修改后 8 秒内热重载）。`v2.2.0` 新增：`RSSI_FILTER_ENABLE=1`、`WIRED_CHARGE_BLOCK_LOCK=1`、`RELOCK_RECOVERY_ENABLE=1`。
- `home_ssids.conf`：在家 Wi-Fi 白名单（每行一个 SSID）。
- `.guard_heartbeat`：90 守护心跳时间戳（120s 内为鲜活）。
- `.manual_state` / `.manual_lock_guard`：人工闭锁优先状态与保护期标记。
- `.adapter_runtime`：ColorOS 适配器是否降级为 `aosp_fallback` 及原因。
- `paused` / `autokey.paused` / `volkey.paused`：存在即表示对应功能处于暂停态；其中 `paused` 为**总守护暂停标志**（下拉磁贴「领克总守护」直接控制此文件）。
- 日志文件：`guard.log`、`autokey.log`、`volkey.log`、`hans_hold.log`、`events.jsonl`。

---

## 3. 第一步：快速收集诊断证据

根据用户是否有电脑，二选一收集最小完备证据：

### 方式 A：纯手机端（推荐优先）
让用户执行以下两步并把内容发给 AI：
1. 打开 **领克 uwb App → 设置 → 点击右上角「诊断」**，导出脱敏诊断报告（保存在 `/sdcard/Download/`）；
2. 截取 **状态页**（包含「通用适配环境」与「自动控车总闸」卡片）并简述现象（手机型号、系统版本、Root 管理器、具体哪一步不对）。

### 方式 B：电脑连接 ADB（只读一键采集）
> **Windows PowerShell 注意**：切勿在 `adb shell "su -c '... | ...'"` 里直接写复杂管道，避免 PowerShell 提前解析。推荐写成临时脚本推送执行，或在 `adb shell su` 中直接运行以下只读命令：

```sh
echo "=== MODULE & APP ==="
cat /data/adb/modules/lynk08_uwb/module.prop 2>/dev/null
dumpsys package com.lynk.uwb 2>/dev/null | grep -E "versionCode|versionName" | head -n 4
ls -la /data/adb/service.d/ 2>/dev/null | grep -i lynk || true

echo "=== PROBE & STATE ==="
cat /data/adb/lynk_key/probe.json 2>/dev/null
echo ""
echo "state=$(cat /data/adb/lynk_key/state 2>/dev/null)"
echo "heartbeat=$(cat /data/adb/lynk_key/.guard_heartbeat 2>/dev/null) now=$(date +%s)"
ls -la /data/adb/lynk_key/*paused* /data/adb/lynk_key/.adapter_runtime 2>/dev/null || true
cat /data/adb/lynk_key/.adapter_runtime 2>/dev/null || true

echo "=== PROCESSES ==="
/system/bin/ps -ef | grep -E "90_lynk|91_lynk|92_lynk|LynkHansWake|dkservice|btm_acl" | grep -v grep

echo "=== BTM_ACL PROPS ==="
echo "log.tag.btm_acl=$(getprop log.tag.btm_acl)"
echo "persist.log.tag.btm_acl=$(getprop persist.log.tag.btm_acl)"

echo "=== CONFIG (REDACTED) ==="
sed -E 's/^(CAR_CLASSIC_MAC|CAR_BLE_MAC)=.*/\1=<REDACTED>/' /data/adb/lynk_key/config.conf 2>/dev/null

echo "=== LOG TAILS ==="
echo "-- guard.log --"; tail -n 30 /data/adb/lynk_key/guard.log 2>/dev/null
echo "-- autokey.log --"; tail -n 40 /data/adb/lynk_key/autokey.log 2>/dev/null
echo "-- hans_hold.log --"; tail -n 20 /data/adb/lynk_key/hans_hold.log 2>/dev/null
```

---

## 4. 常见故障排查决策树（按现象对号入座）

### 故障 1：靠近车不解锁 / 毫无反应

按以下顺序逐项排除（命中即停）：

1. **检查是否仍在「观察模式」**：
   - 新装通用模块**默认 `OBSERVE_ONLY_MODE=1`**（只记录不发控车指令）。
   - 核对 `config.conf` 中 `OBSERVE_ONLY_MODE` 或 App 状态页「观察模式」开关，确认试跑无误后需手动关闭。
2. **检查是否被总守护/磁贴暂停，或误停在 `HOME_SLEEP`**：
   - 检查是否存在 `/data/adb/lynk_key/paused`（可能误点了下拉磁贴「领克总守护」或小组件暂停按钮）、`autokey.paused`，或 `config.conf` 中 `TEMP_PAUSE_UNTIL` 大于当前时间戳。
   - 检查 `state` 是否误停在 `HOME_SLEEP`（例如在车库仍连着家里的 Wi-Fi，且该 SSID 在 `home_ssids.conf` 中）。若车库有家 Wi-Fi 覆盖，可关闭「在家 Wi-Fi 围栏」或移除对应 SSID。
3. **检查 `92` 守护与 `btm_acl` 日志流是否工作**：
   - 看 `autokey.log` 走近车辆时是否有 RSSI 采样输出。
   - 若完全无 RSSI，转查 **[故障 3：`btm_acl` 探针异常](#故障-3状态页-btm_acl-探针异常)**。
4. **检查多蓝牙设备过滤 / 车辆 MAC 绑定**：
   - 若 `STRICT_CAR_BINDING=1` 且用户手填了错误的 `CAR_BLE_MAC`（或车辆更换了随机广播地址），会导致合法车钥匙信号被丢弃。
   - 查 `autokey.log` 是否有 `ignore` / `filtered` / `mismatch` 字样；排查时可先清空手动填写的 `CAR_BLE_MAC` 让系统自动提取。
5. **检查 RSSI 阈值是否偏严（不同机型天线差异极大）**：
   - 例如手机贴门时实测只有 `-80 dBm`，而解锁阈值设为 `-74 dBm`，永远无法触发。
   - **解法**：站在领克 08 旁打开 App → 设置 → 运行 **「实车两步自动标定 RSSI」**。
6. **检查人工闭锁保护期 & 自动回锁场景**：
   - 刚通过 App、小组件或音量键手动锁车后，`.manual_state` 与 `.manual_lock_guard` 会屏蔽自动解锁，防止刚锁车就被秒开；需走离车辆断连重连或等待保护期结束。
   - 若是「解锁后未及时拉门，车辆超时自动回锁，再次走近没重开」：确认模块已升级至 `v2.2.0+` 且 `RELOCK_RECOVERY_ENABLE=1`（每个连接周期允许单次受控恢复重开；若已用过一次则需离开重连）。
7. **检查领克 `:dkservice` 是否被系统杀掉或冻结**：
   - 看 `ps -ef | grep dkservice` 是否存活；若在非 ColorOS 机型（HyperOS / OriginOS / OneUI）熄屏后消失，需检查系统电池策略是否设为「无限制」、是否开启「允许自启动 / 后台弹出界面 / 锁定后台任务」。

---

### 故障 2：离开车不闭锁，或刚闭锁又反复解锁（回弹）

1. **检查是否触发了「车内有线充电防误锁」（`v2.2.0` 新增）**：
   - 查 `autokey.log` 是否出现有线充电屏蔽闭锁日志；当 `WIRED_CHARGE_BLOCK_LOCK=1` 且手机正连着 USB/AC 充电线（如车充或充电宝）时，系统会主动拦截离车自动闭锁，属正常防误锁保护。如用户确需插着充电宝离车也能自动锁车，可将 `WIRED_CHARGE_BLOCK_LOCK` 设为 `0`。
2. **离车不闭锁 / 闭锁明显偏慢**：
   - 查 `autokey.log`：看离车过程中原始/滤波后 RSSI 最低跌到多少就断连了。
   - 若手机天线衰减快，蓝牙在 `-82 dBm` 就直接断连而 `LOCK_RSSI` 设在 `-88 dBm`，就会来不及触发闭锁 → 适当调高（往 0 靠近，如 `-82` / `-84`）离车闭锁阈值，或重跑两步自动标定。
   - 检查是否命中 `UNLOCK_LOCK_GUARD_SEC`（解锁后防误锁保护期，默认 6 秒）：刚解锁 6 秒内走开不会立刻闭锁，属正常保护。
   - `v2.2.0` 默认开启 `RSSI_FILTER_ENABLE=1`（靠车快跟、离车慢降 EMA），离车时会有轻微平滑防误锁；若排查怀疑滤波导致个别机型断连前来不及压低到闭锁线，可先备份 `config.conf` 后临时设 `RSSI_FILTER_ENABLE=0` 对比验证。
3. **闭锁后边缘回弹解锁**：
   - 确认 `RSSI_FILTER_ENABLE=1` 已开启；
   - 适当增大设置页 **「闭锁防回弹保护」**（`LOCK_REBOUND_GUARD_SEC`，默认 8 秒），并确认解锁阈值与闭锁阈值之间留有至少 `4~6 dB` 迟滞带（避免两阈值贴太近导致临界抖动）。

---

### 故障 3：状态页 `btm_acl` 探针异常

先区分两种完全不同的状态，切勿混淆：

| 状态值 | 含义 | 是否异常 & 处理方式 |
| :--- | :--- | :--- |
| `ok` | 已设标签且采到真实 `btm_acl` 样本 | **完全正常** |
| `tag_set_no_samples` | `log.tag.btm_acl=D` 已生效，但近期未靠近车辆无样本 | **正常现象**（离车或刚重启都会如此），靠近领克 08 即可自动变绿 |
| `unsupported` | 探针未检测到 `btm_acl` 日志输出 | **需区分版本与 ROM 裁剪**（见下方排查） |

**`unsupported` 排查步骤**：
1. **先确认模块版本**：`v2.2.0` 已在 `service.sh` 中增加 `_wait_logd_ready`（最长 15s 等待 `logd` 就绪）以及 `90` 启动稳定后的静默补探测；若仍在使用 `v2.1.4` 及更早版本，建议直接升级到 `v2.2.0` 并重启。
2. **手动复核探针**：
   ```sh
   su -c "sh /data/adb/modules/lynk08_uwb/lib/probe.sh && cat /data/adb/lynk_key/probe.json"
   ```
   若变为 `tag_set_no_samples` 或 `ok`，说明仅是极端慢开机竞态，系统实际支持。
3. **排查 ROM 底层裁剪（跨品牌机型常见）**：在领克 08 车旁、蓝牙已连上车钥匙时执行：
   ```sh
   su -c "setprop log.tag.btm_acl D; setprop persist.log.tag.btm_acl D; logcat -d -s btm_acl:D | tail -n 20"
   ```
   - 若能看到含 `rssi` 的 `btm_acl` 日志 → 蓝牙栈支持，继续查 `92` 守护日志。
   - 若车旁连着钥匙仍**完全无任何 `btm_acl` 输出** → 该机型 ROM 在编译蓝牙栈时关闭/裁剪了 `btm_acl` Debug 日志，伪 UWB 自动测距在此 ROM 上受底层限制（可改用手动按钮、桌面小组件与息屏音量键盲操）。

---

### 故障 4：免杀白名单显示「未挂载」或保活底座「降级 / 需修复」

**首先确认手机 ROM 阵营（最常见误判！）**：
- **非 ColorOS 机型（小米 HyperOS、vivo OriginOS、三星 OneUI、类原生 AOSP）**：
  - 本套件自动使用 **AOSP 通用底座**（`adapter_mode=aosp`）；
  - OPlus 专属的 `/system_ext/oplus/sys_alarm_filterpackages_list.xml` 在非绿厂手机上本就不存在，因此「免杀白名单未挂载」属于正常非适用项，**不是故障**。只需在系统设置中给领克 App 开「电池无限制 + 允许后台自启动」即可。
- **ColorOS / Realme UI / OnePlus 机型**：
  1. **先查模块与 App 版本**：确认模块已升级到 **`v2.2.0`**（至少 `v2.1.4+`），客户端 **`v2.2.1`**。
     - `v2.1.2` 及以前存在原厂 CRLF XML 字节校验误拦、`/proc/mounts` 误判 dm 块设备、以及 `/data/adb`（`0700`）导致 `su 1000` 无法读取 `hans_wake.dex` 三个已知问题，已在 `v2.1.4+` 全部根治。
  2. **检查 Alarm 白名单挂载**：
     ```sh
     su -c "cat /data/adb/lynk_key/.alarm_wl_mounted; grep -c com.lynkco.customer /system_ext/oplus/sys_alarm_filterpackages_list.xml; grep sys_alarm_filterpackages_list /proc/mounts"
     ```
     正常应为 `1`、计数 `>= 1` 且 `/proc/mounts` 存在挂载条目。若模块刚刷入还没重启，`post-fs-data.sh` 尚未执行，**重启一次即可**。
  3. **检查 `Hans Hold`（仅在 `OUTSIDE_ACTIVE` 外出态运行）**：
     - 注意：**在 `HOME_SLEEP` 在家态下，`LynkHansWake hold` 本来就是关闭的**（省电设计），排查前请先断开家 Wi-Fi 切入流量进入 `OUTSIDE_ACTIVE`。
     - 核查托管 Dex 权限与日志：
       ```sh
       su -c "ls -ldZ /data/system/lynk08_uwb /data/system/lynk08_uwb/hans_wake.dex; cat /data/adb/lynk_key/hans_hold.log"
       ```
       正常权限应为 `root:system`（`0750` / `0440`），日志出现 `HOLD_OK` 与 `STAGE_PROTECT=OK`。
     - 若提示反射类/方法不存在（例如极新或极旧 ColorOS 版本改了私有接口），适配器会自动安全降级为 `aosp_fallback`，不影响核心自动解闭锁逻辑，只需做好领克 App 系统后台放行。

---

### 故障 5：首次引导第 3 步（领克 08 蓝牙钥匙）未打勾

1. 确认手机确实安装了官方包名 `com.lynkco.customer` 且已在领克 App 内完成领克 08 蓝牙钥匙激活；
2. 若当前在家连接了白名单 Wi-Fi（处于 `HOME_SLEEP`），`:dkservice` 处于休眠未强拉状态属正常（`v2.1.4+` 客户端已兼容该场景，若仍用旧版客户端请升级到 `v2.2.1` 或切一次移动流量刷新即可）。

---

### 故障 6：息屏音量键盲操无反应

1. **检查开关**：通用版默认关闭（`VOLKEY_ENABLED=0`），需在 App → 设置中手动开启 **「息屏音量键盲操」**。
2. **检查按键节点探测**：看 `probe.json` 中 `volup_dev` 与 `voldn_dev` 是否非空；
   - 若为空，运行 `su -c "getevent -lp"` 查看真实按键设备名与 `KEY_VOLUMEUP` (`0073`) / `KEY_VOLUMEDOWN` (`0072`) 所在 `/dev/input/eventX`（模块会自动过滤含 `Headset|Button Jack|uinput|Virtual` 的节点，极少数机型若驱动命名包含这些词会导致被过滤）。
3. **检查按压时长**：默认需在息屏下长按 `700 ms`（可在设置页微调 `VOLKEY_LONGPRESS_MS`），检查 `volkey.log` 是否有触发记录。

---

### 故障 7：90 守护心跳离线 / 升级旧版后行为错乱

1. **检查旧专机版残留冲突**（高频坑）：
   ```sh
   su -c "ls -la /data/adb/service.d/ /data/adb/modules/"
   ```
   若 `/data/adb/service.d/` 下仍残留旧的 `90_lynk_key_guard.sh`、`91_lynk_volkey_guard.sh`、`92_lynk_autokey_guard.sh` 或旧模块 `lynk_alarm_wl`，会与通用模块 `lynk08_uwb` 争抢锁与状态文件 → 备份后删除旧 `service.d` 脚本并卸载 `lynk_alarm_wl`，重启手机。
2. **检查 Root 模块状态与 BusyBox**：确认 Magisk / KernelSU / APatch 中 `lynk08_uwb` 已启用且未处于 disable 状态；检查 `probe.json` 中 `busybox` 路径是否有效。

---

### 故障 8：待机耗电偏高

按以下清单核查（目标是在家休眠态近 0 额外耗电）：
1. 在家连上 Wi-Fi 并超过「到家休眠延迟」（默认 180 秒）后，确认 `/data/adb/lynk_key/state` 为 `HOME_SLEEP`；
2. 确认 `HOME_SLEEP` 下没有残留 `logcat`（`btm_acl`）流进程，也没有残留 `LynkHansWake hold` 进程；
3. 若在家一直停留在 `OUTSIDE_ACTIVE`，检查：
   - 设置页是否开启了「在家 Wi-Fi 围栏」且已把当前 Wi-Fi SSID 填入 `home_ssids.conf`；
   - 路由器 2.4G / 5G 名称不同时是否只填了一个；
   - 守护通过 Root `dumpsys wifi` 读取 SSID，可查 `guard.log` 确认识别到的 SSID 名称是否与 `home_ssids.conf` 一致。

---

### 故障 9：桌面小组件或下拉快捷磁贴「领克总守护」无反应 / 不同步（`v2.2.1` 新增）

1. **确认客户端版本**：`v2.2.0` 及以前存在小组件 20 秒缓存拦截主动刷新、局部 `RemoteViews` 更新丢失点击事件、以及下拉磁贴仅切局部 UWB 的问题；请升级客户端至 **`v2.2.1`（`versionCode=27`）及以上**。
2. **确认 `com.lynk.uwb` 已获永久 Root 授权**：
   - 小组件与「领克总守护」磁贴直接读写 `/data/adb/lynk_key/paused` 并向 `90/92` 发信号；若 KernelSU / Magisk 中未授予 `com.lynk.uwb` 永久 Root 权限，点击会失败。
3. **重放小组件与检查后台广播**：
   - 升级客户端后若旧桌面小组件仍残留旧布局或未绑定新 `PendingIntent`，长按移除后重新从桌面小组件列表添加 **领克 uwb（2×2 或 4×2）** 即可；
   - 通过 ADB 验证小组件广播与状态（可选）：
     ```sh
     adb shell am broadcast -a com.lynk.uwb.WIDGET_ACTION_REFRESH -n com.lynk.uwb/com.lynk.uwb.system.LynkWidget2x2Provider
     ```
4. **区分总守护暂停与局部暂停**：
   - 下拉磁贴 **「领克总守护」** 控制 `/data/adb/lynk_key/paused`（总暂停）；若总守护已开启但自动控车仍暂停，请检查 `/data/adb/lynk_key/autokey.paused` 或 `TEMP_PAUSE_UNTIL` 是否仍生效。

---

### 故障 10：设置页滑块拖不动 / 状态页提示版本错配（`v2.2.1` 新增）

1. **滑块拖不动**：
   - `v2.2.1` 为防止上下滑动设置页时误触改坏阈值，全部 9 个阈值滑块默认锁定；点击任意滑块或滑块区顶部 **「解锁调整」**，在「是否调整参数？」弹窗点确认即可正常拖动，保存或应用标定后自动重新上锁（属正常保护设计，非页面卡死）。
2. **状态页提示「模块与客户端版本错配」**：
   - `v2.2.1` 按主次版本（`major.minor`，例如客户端 `2.2.1` 兼容模块 `2.2.0`）判断是否兼容；
   - 若提示错配，通常是手机里仍停留在旧版模块（如 `v2.1.4`）而客户端升到了 `v2.2.1` → 刷入同系列 `v2.2.0` Root 模块并完整重启一次即可。

---

## 5. 安全止血与回滚命令

当排查期间需要立即恢复原厂状态或临时停用时，优先使用以下无损命令：

- **一键暂停全部守护（不卸载）**：
  - 点击下拉快捷磁贴 **「领克总守护」**，或执行：
  ```sh
  su -c "touch /data/adb/lynk_key/paused"
  ```
- **恢复运行**：
  ```sh
  su -c "rm -f /data/adb/lynk_key/paused /data/adb/lynk_key/autokey.paused"
  ```
- **彻底卸载**：在 Magisk / KernelSU / APatch 中卸载 `lynk08_uwb` 模块并重启（`uninstall.sh` 会自动清理 `/data/system/lynk08_uwb` 与运行时残留），再卸载 `com.lynk.uwb` 客户端。

---

## 6. AI 输出排障答复的推荐结构

给用户输出结论时，按以下 4 段简明呈现：
1. **结论先行**：一句话说明当前最可能的根因（明确标注「已从日志核实」还是「待进一步确认」）。
2. **依据**：列出日志/探针中的 2~3 条关键字段。
3. **修复步骤**：给出最小化、可逆的操作步骤（优先 App 内操作，其次只读验证 + 备份后修改）。
4. **验收标准**：明确告诉用户改完后看哪个指标/日志即算修好。
