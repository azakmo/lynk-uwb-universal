# 领克 08 伪 UWB 通用版 (`lynk-uwb-universal`)

> **当前版本**：Root 模块 **`v2.2.0`**（`versionCode=220`） · 配套客户端 APK **`v2.2.1`**（`versionCode=27`，包名 `com.lynk.uwb`）  
> 客户端与模块采用主次版本兼容判定（同属 `2.2.x` 视为协议兼容，客户端小版本修复不会误报版本错配）。

面向 **已 Root 的 Android 手机（Magisk / KernelSU / APatch）+ 领克 08 蓝牙数字钥匙** 的低延迟自动解闭锁套件，由**标准通用 Root 模块**与 **配套客户端 App** 组成。

通过后台监听蓝牙底层 `btm_acl` 信号强度（RSSI）并结合领克官方数字钥匙服务（`:dkservice`），在保持在家休眠态近 0 额外耗电的前提下，实现接近 UWB 体验的**靠近自动纯解锁、离车自动纯闭锁**，同时支持**桌面液态玻璃小组件、下拉快捷磁贴「领克总守护」、息屏音量键盲操、到家 Wi-Fi 围栏自动休眠**与**实车两步快速标定**。

> **适用边界**：本套件仅针对 **领克 08** 蓝牙数字钥匙协议（`com.lynkco.customer`），不适用于其他车型；需设备已获取 Root 权限，并提前在领克官方 App 中完成蓝牙数字钥匙开通与绑定。

---

## v2.2.0 / v2.2.1 核心更新亮点

- **非对称 RSSI 滤波（模块 `v2.2.0`，`RSSI_FILTER_ENABLE=1`）**：采用 3 点滑动中位值 + 靠车快跟 / 离车慢降 EMA（纯整数零 fork 实现），超过 3 秒无新样本自动重置，既压制单帧离群毛刺降低临界区误闭锁，又不拖累冷连首帧秒开。
- **车内有线充电防误锁（模块 `v2.2.0`，`WIRED_CHARGE_BLOCK_LOCK=1`）**：检测到手机正在车内插线充电（USB/AC）时自动抑制离车闭锁，防止车内充电期间蓝牙偶发波动导致误锁车。
- **自动回锁单次重开（模块 `v2.2.0`，`RELOCK_RECOVERY_ENABLE=1`）**：解锁后若长时间未拉门导致车辆自动回锁，再次走近门把手时允许受控触发一次恢复重开（不破坏「人工闭锁绝对优先」红线）。
- **开机 `logd` 竞态根治（模块 `v2.2.0`）**：`service.sh` 启动时最长等待 15 秒至 `logd` 就绪并预先配置 `btm_acl` 日志标签再执行探测；`90` 守护在开机稳定后若发现探针仍为 `unsupported`，自动静默补探测一次（零常驻开销）。
- **液态玻璃桌面小组件（客户端 `v2.2.1`）**：重构 2×2 与 4×2 桌面小组件为深浅双主题自动适配的原生半透明玻璃高光风格（零额外 Bitmap 内存占用与后台耗电）；主动点击强制穿透 20 秒缓存并即时弹 Toast 反馈，与下拉磁贴双向联动。
- **下拉快捷磁贴直控总守护（客户端 `v2.2.1`）**：系统下拉控制中心磁贴更名为 **「领克总守护」**，直接读写 `/data/adb/lynk_key/paused`（<150ms 响应 + 500ms 防抖），一键启停全部守护并实时同步桌面小组件。
- **阈值滑块防误触锁（客户端 `v2.2.1`）**：设置页全部 9 个精细参数滑块默认锁定，滑动或点击「解锁调整」先弹出「是否调整参数？」确认框，保存或应用两步标定后自动重新上锁，防止上下滑屏时误改阈值。
- **模块版本展示与仓库清理**：状态页直接读取并显示当前已刷入的 Root 模块版本号；移除 `scripts/` 下历史遗留的旧专机脚本，新增 `scripts/test_92_replay.sh` 状态机回放回归测试。

---

## 实机界面讲解

以下截图采自真我 GT8（Android 16 / ColorOS 16 / KernelSU）实机画面（`v2.2.1` 在此基础上新增了模块版本展示、滑块防误触锁、液态玻璃小组件与「领克总守护」下拉磁贴）。

### 1. 状态页：环境自检与实时控车

| 通用适配环境面板 | 实时信号与自动控车总闸 |
| :---: | :---: |
| <img src="docs/screenshots/01-status-adapter.png" width="300" alt="状态页-通用适配环境" /> | <img src="docs/screenshots/02-status-control.png" width="300" alt="状态页-控车与总闸" /> |

- **通用适配环境卡片（左图）**：自动读取模块探针 `probe.json` 与 `module.prop`，直观展示 ROM 阵营、保活适配模式（ColorOS 满血 / AOSP 通用底座）、Root 管理器、已刷模块版本、`btm_acl` 日志探针状态、`90` 守护心跳、系统免杀白名单与通用模块挂载状态。
- **实时信号与直控（右图上半）**：展示当前车距信号（dBm）、网络/蓝牙/守护状态，可直接点击 **「纯解锁 / 纯闭锁」** 手动发令，或进入 **「实时信号曲线」** 观察走近/走远时的 RSSI 波形。
- **自动控车总闸（右图下半）**：
  - **观察模式（`OBSERVE_ONLY_MODE`）**：新装模块默认开启（只记录日志与预判、不实际发解锁/闭锁指令），方便先实车走一圈确认信号稳定，再关闭进入正式控车；
  - **临时暂停**：支持一键暂停 **10 分钟 / 30 分钟 / 2 小时**（洗车、装行李、车旁聊天防反复解闭锁），随时可点「解除」恢复。

### 2. 历史页：全来源解闭锁审计

| 解闭锁历史统计与明细 |
| :---: |
| <img src="docs/screenshots/03-history.png" width="300" alt="历史页-解闭锁明细" /> |

- 按 **全部 / 伪 UWB / 音量键 / 手动** 分类汇总今日与累计触发次数。
- 每条记录清晰标注**触发时间、动作类型、瞬时 RSSI（dBm）、触发原因**（如 `贴门秒开`、`冷连近距秒开`、`自动回锁重开`、`离车闭锁`、`直连 :dkservice 广播执行`）以及是否命中 `冷补发`，方便实车调参与复盘。

### 3. 设置页：开关总控、两步标定与精细调参

| 守护总控与实车两步标定 | 精细阈值滑块调参 |
| :---: | :---: |
| <img src="docs/screenshots/04-settings-top.png" width="300" alt="设置页-总控与标定" /> | <img src="docs/screenshots/05-settings-bottom.png" width="300" alt="设置页-阈值滑块" /> |

- **外观与守护总控（左图）**：支持跟随系统 / 白天 / 夜间配色；独立开关总守护、伪 UWB 自动解闭锁、息屏音量键盲操（默认关闭，按需开启）；右上角 **「诊断」** 按钮可一键导出脱敏排障报告至 `/sdcard/Download/`。
- **实车两步自动标定 RSSI（左图底部）**：不同手机蓝牙天线衰减差异极大，直接在领克 08 旁完成「贴主驾门把手 3 秒采样 + 退至理想闭锁距离 3 秒采样」，系统自动推算整套解锁/闭锁/逼近阈值并热生效，无需手算 dBm。
- **精细阈值调参（右图）**：所有参数写入 `/data/adb/lynk_key/config.conf` 并支持 8 秒内热重载。`v2.2.1` 起滑块区域默认处于**防误触锁定态**，点击滑块或顶部「解锁调整」按钮并确认弹窗后方可拖动，保存或应用标定后自动重新上锁。

---

## 保姆级安装与配置步骤（从零上手）

> **成品获取说明**：为了保持 Git 仓库轻量，`dist/` 目录已加入 `.gitignore`，成品 ZIP 与 APK 请从 **GitHub Releases** 下载，或参考文末「源码构建与打包」章节自行编译。

### 准备条件
1. 手机已解锁并获取 Root 权限（支持 **Magisk / KernelSU / APatch**）。
2. 已安装领克官方 App（`com.lynkco.customer`），登录账号并**提前开通并绑定好领克 08 蓝牙数字钥匙**，确保在领克官方 App 内手动点解锁/闭锁正常。

### 第 1 步：刷入通用 Root 模块并完整重启
1. 下载最新通用模块 **`lynk08-uwb-universal-module-v2.2.0.zip`**。
2. 打开 Magisk / KernelSU / APatch → 模块 → 从本地安装 → 选中上述 ZIP 刷入。
3. **刷完必须完整重启一次手机**（重启后 `post-fs-data.sh` 与 `service.sh` 才会完成挂载、探针自检并拉起 `90/91/92` 守护）。
4. *仅从旧版 `/data/adb/service.d/` 专机脚本迁移的用户注意*：刷入前请先备份并删除旧 `/data/adb/service.d/90_lynk_key_guard.sh`、`91_lynk_volkey_guard.sh`、`92_lynk_autokey_guard.sh`，以及卸载旧 `lynk_alarm_wl` 模块，避免双进程争抢锁；原有的 `/data/adb/lynk_key/config.conf`、`home_ssids.conf` 与历史记录会自动保留。

### 第 2 步：安装并授权配套客户端 APK
1. 安装 **`lynk08-uwb-universal-v2.2.1.apk`**（包名 `com.lynk.uwb`）。
2. 打开客户端，在弹出的 Root 授权提示中授予 **永久允许**（KernelSU 用户请确认已在管理器中为 `com.lynk.uwb` 开启超级用户权限）。
3. 进入状态页，查看「通用适配环境」卡片：
   - **已刷模块版本** 应显示 `v2.2.0`（绿灯）；
   - **90 守护心跳** 应显示鲜活在线；
   - **`btm_acl` 探针**：未在车旁时显示 `tag_set_no_samples`（标签已就绪、暂无样本）属**完全正常**，走近领克 08 后会自动变为 `ok`。

### 第 3 步：放行领克 App 系统后台权限（关键！）
为了让熄屏状态下领克 `:dkservice` 蓝牙钥匙服务不被系统冻结或查杀，请在手机系统设置中找到 **领克官方 App（`com.lynkco.customer`）**，按不同 ROM 做好以下设置：

| 手机 ROM 阵营 | 套件保活模式 | 推荐系统设置（针对领克 App） |
| :--- | :--- | :--- |
| **ColorOS / Realme UI / OnePlus** | **ColorOS 满血模式**（自动托管 `hans_wake.dex` + 注入 Alarm 白名单） | 应用信息 → 耗电管理 → 开启 **允许完全后台行为**、**允许后台活动**、**允许自启动**；建议同时关闭「智能后台冻结/睡眠待机优化」对该 App 的限制 |
| **小米 HyperOS / MIUI** | **AOSP 通用底座** | 应用信息 → 省电策略选 **无限制**；开启 **自启动**、**后台弹出界面**；多任务卡片下拉 **锁定** |
| **vivo OriginOS / iQOO** | **AOSP 通用底座** | 电池 → 后台耗电管理 → 设为 **允许后台高耗电**；开启 **自启动** 与 **关联启动** |
| **三星 OneUI / 类原生 AOSP** | **AOSP 通用底座** | 电池设为 **不受限制**；将领克 App 加入「从不休眠的应用程序」 |

> **说明**：非 ColorOS 机型在状态页看到「免杀白名单未挂载」属于正常非适用项（该白名单是 OPlus 系统专属文件），并非故障。

### 第 4 步：配置在家 Wi-Fi 围栏（实现在家近 0 额外耗电）
1. 打开客户端 → **设置** → 开启 **「在家 Wi-Fi 围栏」**。
2. 填入你家的 Wi-Fi 名称（SSID，每行一个，存入 `/data/adb/lynk_key/home_ssids.conf`）。
   - **双频提醒**：如果家里 2.4G 和 5G Wi-Fi 名称不同，请把两个名称都填进去。
   - **地库避坑**：如果你的车位还能勉强连到家里 Wi-Fi，可能导致在车旁仍处于 `HOME_SLEEP` 不解锁；此时请移除地库能连到的那个 SSID 或关闭 Wi-Fi 围栏。
3. 到家连上白名单 Wi-Fi 并超过「到家休眠延迟」（默认 180 秒）后，状态自动切为 `HOME_SLEEP`，`92` 守护彻底停掉 `btm_acl` 日志流并释放 `Hans Hold`，实现休眠态近 0 额外耗电；出门断开家 Wi-Fi 后自动秒切回 `OUTSIDE_ACTIVE`。

### 第 5 步：1 分钟实车两步自动标定 RSSI（必做）
不同手机蓝牙天线增益与机身遮挡差异极大（常见相差 10~15 dBm），**切勿直接硬套别人的阈值**，强烈建议首次上车前标定一次：
1. 手机蓝牙保持开启，确认领克 08 蓝牙数字钥匙处于可连接状态，且此时未连在家里 Wi-Fi（状态页应为 `OUTSIDE_ACTIVE`）。
2. 打开客户端 → **设置** → 点击 **「实车两步自动标定 RSSI」**。
3. **第一步（贴门采样）**：站到主驾门把手旁（平时想触发解锁的距离，手机按日常放口袋或手握姿势），点开始采样 3 秒。
4. **第二步（离车采样）**：退到你希望自动锁车的距离（通常车尾/车侧 3~5 米），点开始采样 3 秒。
5. 点击保存应用，系统会自动推算整套解锁/逼近/闭锁阈值，写入 `config.conf` 并在 8 秒内热生效（同时自动锁定滑块防误触）。

### 第 6 步：观察模式试跑与正式转正
1. 新装模块默认 **观察模式 = 开（`OBSERVE_ONLY_MODE=1`）**：此时所有测距、滤波、预判与日志都会正常运行，但**不会真正发送解锁/闭锁指令**。
2. 带着手机向车辆走近再走远 1~2 趟，打开客户端查看 **状态页实时 RSSI** 与 **历史页/日志**，确认靠近与离车预判时机符合预期。
3. 确认无误后，在状态页关闭 **「观察模式」**，即可正式进入日常无感自动解闭锁！

### 第 7 步：添加桌面小组件与下拉快捷磁贴（推荐）
- **桌面液态玻璃小组件**：长按手机桌面 → 添加小组件 → 找到 **领克 uwb**，提供两种尺寸：
  - **2×2 紧凑卡片**：实时状态徽章、一键刷新、总守护启停、手动纯解锁 / 纯闭锁；
  - **4×2 完整卡片**：额外展示当前场景状态（外出活跃 / 在家休眠）、实时信号（dBm）与快捷控车按钮；
  - 自动跟随系统深浅色切换，点击后即时弹 Toast 反馈，无后台轮询耗电。
- **下拉快捷磁贴「领克总守护」**：下拉系统控制中心 → 编辑磁贴 → 将 **「领克总守护」** 拖入常用区域。点击可一键暂停或恢复**总守护**（等同读写 `/data/adb/lynk_key/paused`），洗车、交车代泊或临时停用时无需打开 App，切换后桌面小组件会同步刷新。

---

## 核心参数与配置说明（`/data/adb/lynk_key/config.conf`）

绝大多数参数可直接在客户端「设置」页可视化调整（滑块默认加锁防误触，点「解锁调整」确认后可拖），修改后 **8 秒内自动热重载**，无需重启手机。部分进阶布尔开关也可在 `config.conf` 中按需微调：

| 配置项 | 默认值 | 说明与调优建议 |
| :--- | :---: | :--- |
| `OBSERVE_ONLY_MODE` | `1`（新装）/ `0` | 观察模式：`1` 为只演练记日志不控车，试跑正常后在状态页关掉即可 |
| `UNLOCK_RSSI` / `LOCK_RSSI` | 由两步标定生成 | 靠近解锁阈值 / 离车闭锁阈值（dBm），两者建议保留至少 `4~6 dB` 迟滞带防临界抖动 |
| `UNLOCK_LOCK_GUARD_SEC` | `6` | 解锁后防误锁保护期（秒）：刚解锁后该时间内不会立刻触发离车闭锁 |
| `LOCK_REBOUND_GUARD_SEC` | `8` | 闭锁防回弹保护（秒）：刚锁车后屏蔽边缘信号抖动引起的二次解锁 |
| `HOME_SLEEP_DELAY_SEC` | `180` | 到家连上白名单 Wi-Fi 后延迟多少秒进入 `HOME_SLEEP` |
| `STRICT_CAR_BINDING` | `1` | 严格车辆 BLE MAC 绑定：防止同时连着蓝牙耳机/手表时误触发，自动识别并提取 `CAR_BLE_MAC` |
| `RSSI_FILTER_ENABLE` | `1` | **`v2.2.0` 新增**：非对称 3 点中位值 + 靠车快跟/离车慢降 EMA 滤波，显著降低单帧噪声导致的误闭锁 |
| `WIRED_CHARGE_BLOCK_LOCK` | `1` | **`v2.2.0` 新增**：车内有线充电（USB/AC）时阻止离车自动闭锁 |
| `RELOCK_RECOVERY_ENABLE` | `1` | **`v2.2.0` 新增**：解锁后若车辆超时自动回锁，再次靠近门把手允许单次恢复重开 |
| `VOLKEY_ENABLED` | `0` | 息屏音量键盲操总开关（默认关闭）：开启后息屏长按音量上/下（默认 `700ms`）分别触发纯解锁/纯闭锁 |
| `TEMP_PAUSE_UNTIL` | `0` | 临时暂停截止时间戳（Unix 秒），由状态页 10 分钟 / 30 分钟 / 2 小时按钮写入 |

> **人工闭锁优先保护**：无论自动解闭锁是否开启，只要你通过 App 手动闭锁、桌面小组件闭锁或音量键闭锁，系统都会写入 `.manual_state` / `.manual_lock_guard`，在彻底离开重连或保护期结束前**绝不会**被自动解锁覆盖。

---

## 核心技术特性与低功耗机制

1. **全 Root 框架兼容**：标准模块封装，兼容 Magisk / KernelSU / APatch；自动探测 BusyBox，统一显式调用 `/system/bin/ps` 规避 `ASH_STANDALONE` 差异；卸载模块时 `uninstall.sh` 自动停服并清理托管文件。
2. **分层 ROM 保活适配（Adapter）**：
   - **AOSP 通用底座（全机型必走）**：Doze 白名单、`appops` 后台与精确闹钟放行、`standby-bucket active`、`:dkservice` `oom_score_adj=-800`、动态探测 `cgroup.freeze`、外出态 25s 冷却轻量直发 `BROADCAST_TRIGGER` 兜底心跳。
   - **ColorOS / Realme UI / OnePlus 满血适配器**：内置 `hans_wake.dex`（运行时安全托管至 `/data/system/lynk08_uwb/hans_wake.dex`，权限 `0:1000 0750/0440`），在外出态维持 `Hans FreezerExempt` 免冻与 `StageProtect` 防 `o-kill`；`post-fs-data.sh` 动态读取原厂 `/system_ext/oplus/sys_alarm_filterpackages_list.xml`（兼容 CRLF 换行）增量注入 `com.lynkco.customer` 后 bind mount，异常时自动优雅降级为 `aosp_fallback`。
3. **经过实车打磨的状态机防回归设计**：
   - 内核级 `flock`（无 `flock` 时自动回退可回收目录锁）避免并发发令竞争；
   - GATT 严格三态与真断连 200ms/250ms 防竞态重上膛、冷连握手 2s+5s 两段静默补发、真断连 3s 冷却压缩、离车 5s 防边缘回弹；
   - `HOME_SLEEP` 在家态彻底停止 `logcat` 流并释放 `Hans Hold`，休眠态无常驻轮询。
4. **音量键盲操自动探测**：通过 `getevent -lp` 自动识别 `KEY_VOLUMEUP` / `KEY_VOLUMEDOWN`（兼容单节点与分节点机型），自动过滤耳机与虚拟设备，默认关闭（`VOLKEY_ENABLED=0`）。

---

## 升级、应急暂停与彻底卸载

- **平滑升级模块 / 客户端**：
  - 直接在 Root 管理器中覆盖刷入新版模块 ZIP 并重启，或覆盖安装新版客户端 APK；`/data/adb/lynk_key/` 下的 `config.conf`、`home_ssids.conf` 和历史记录均会完整保留，无需重新标定。
- **应急一键暂停全部守护（无需卸载）**：
  - 方式 1：点击下拉快捷磁贴 **「领克总守护」** 或桌面小组件开关；
  - 方式 2：在终端执行 `su -c "touch /data/adb/lynk_key/paused"`（恢复执行 `su -c "rm -f /data/adb/lynk_key/paused /data/adb/lynk_key/autokey.paused"`）。
- **彻底卸载**：
  - 在 Magisk / KernelSU / APatch 中卸载 `lynk08_uwb` 模块并重启（自动清理 `/data/system/lynk08_uwb` 及运行态进程），随后卸载客户端 App（`com.lynk.uwb`）即可；如需一并清除历史配置，再手动删除 `/data/adb/lynk_key/`。

---

## 遇到问题？使用仓库内置 AI 排障 Skill

本仓库内置了一套专门针对 `lynk-uwb-universal`（已同步更新至 `v2.2.0` / `v2.2.1`）的 **AI 诊断与排障 Skill**：

- 排障 Skill 文件：[`skills/lynk08-uwb-troubleshoot/SKILL.md`](skills/lynk08-uwb-troubleshoot/SKILL.md)

**推荐用法**：
1. 打开客户端 App → **设置** → 点击右上角 **「诊断」**，导出脱敏诊断报告（保存于 `/sdcard/Download/`）；
2. 将导出的诊断报告 + 本仓库的 `skills/lynk08-uwb-troubleshoot/SKILL.md`（或直接加载进 Antigravity / Claude Code / Codex / Cursor 等 AI 助手）一并交给 AI，并简述现象（如「走近不解锁」「走远不闭锁」「小组件/磁贴无反应」「有线充电误锁」「非 ColorOS 熄屏断连」）；
3. AI 会严格按「先只读取证 → 定位根因 → 最小化可回滚修复 → 验收标准」流程帮你排查，不盲改系统文件。

---

## 仓库目录与自行构建

```text
lynk-uwb-universal/
├── module/                             # Root 模块源码（post-fs-data / service / core 90-92 / adapters / lib）
├── app/                                # Kotlin + Jetpack Compose 客户端源码（含液态玻璃小组件与下拉磁贴）
├── docs/
│   ├── screenshots/                    # 实机界面截图
│   └── mockups/                        # UI 磨砂底栏设计参考稿
├── skills/
│   └── lynk08-uwb-troubleshoot/        # 专用 AI 问题排查 Skill（已同步至 v2.2.1）
│       └── SKILL.md
└── scripts/
    ├── build_module_zip.sh             # 白名单打包通用 Root 模块 ZIP
    ├── test_universal.sh               # 离线自动化回归测试（语法/LF/状态机/XML 注入/打包校验）
    └── test_92_replay.sh               # 92 守护状态机与非对称 RSSI 滤波器回放单测
```

**自行构建与离线回归测试**：
```sh
# 1. 运行离线回归与状态机回放测试
sh scripts/test_universal.sh
sh scripts/test_92_replay.sh

# 2. 打包 Root 模块 ZIP（输出至 dist/）
sh scripts/build_module_zip.sh

# 3. 编译客户端 Release APK（需 JDK 21 + Android SDK 35 + Gradle 8.13）
gradle assembleRelease --no-daemon
```

---

## 验证状态与已知边界

- **已实测通过**：
  - 真我 GT8（Android 16 / ColorOS 16 / KernelSU）完整冷重启与桌面交互验收：Root 模块 `v2.2.0` + 客户端 `v2.2.1` 组合就绪，`ColorOS 满血` 模式、Alarm 白名单 bind mount、`/data/system/lynk08_uwb/hans_wake.dex` 托管、`HOLD_OK + STAGE_PROTECT=OK`、`90/91/92` 三守护、开机 `logd` 探针、液态玻璃小组件与「领克总守护」下拉磁贴状态同步均已验证；
  - 离线自动化回归 `scripts/test_universal.sh` 与状态机回放单测 `scripts/test_92_replay.sh` 全部通过。
- **待实测与跨机型边界**：
  - 真我 GT8 上 `v2.2.0` 新特性（非对称 RSSI 滤波、有线充电防误锁、自动回锁单次重开）的实车全链路体验及 1~2 天连续待机耗电对比正在实车验证中；
  - 非 ColorOS 机型（HyperOS / OriginOS / OneUI / 类原生 AOSP）的熄屏蓝牙扫描稳定性与 `btm_acl` 日志输出能力因厂商 ROM 策略而异，Magisk / APatch 暂以脚本规范兼容与离线单测为主、尚未全量实车抽测。

---

*Author: mito*
