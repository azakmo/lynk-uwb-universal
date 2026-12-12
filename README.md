# 领克 08 伪 UWB 通用版 (`lynk-uwb-universal` v2.1.4)

面向 **已 Root 的 Android 手机（Magisk / KernelSU / APatch）+ 领克 08 蓝牙数字钥匙** 的低延迟自动解闭锁套件，由**标准通用 Root 模块**与 **配套客户端 App** 组成。

通过后台监听蓝牙底层 `btm_acl` 信号强度（RSSI）并结合领克官方数字钥匙服务（`:dkservice`），在保持低耗电的前提下实现接近 UWB 体验的**靠近自动纯解锁、离车自动纯闭锁**，同时支持息屏音量键盲操、到家自动休眠与实车两步快速标定。

> **适用边界**：本套件仅针对 **领克 08** 蓝牙数字钥匙协议（`com.lynkco.customer`），不适用于其他车型；需设备已获取 Root 权限并提前在领克官方 App 中激活蓝牙数字钥匙。

---

## 实机界面讲解

以下截图均采自真我 GT8（Android 16 / ColorOS 16 / KernelSU）运行 `v2.1.4` 正式版的实机画面。

### 1. 状态页：环境自检与实时控车

| 通用适配环境面板 | 实时信号与自动控车总闸 |
| :---: | :---: |
| <img src="docs/screenshots/01-status-adapter.png" width="300" alt="状态页-通用适配环境" /> | <img src="docs/screenshots/02-status-control.png" width="300" alt="状态页-控车与总闸" /> |

- **通用适配环境卡片（左图）**：自动读取模块探针 `probe.json`，一眼确认 ROM 阵营、保活适配模式（ColorOS 满血 / AOSP 通用底座）、Root 管理器、`btm_acl` 日志探针状态、`90` 守护心跳、系统免杀白名单与通用模块挂载状态；各项绿灯即表示底层底座已就绪。
- **实时信号与直控（右图上半）**：展示当前车距信号（dBm）、网络/蓝牙/守护状态，可直接点击 **「纯解锁 / 纯闭锁」** 手动发令或进入 **「实时信号曲线」** 观察走近/走远时的 RSSI 波形。
- **自动控车总闸（右图下半）**：
  - **观察模式（`OBSERVE_ONLY_MODE`）**：新装模块默认开启（只记录日志与预判、不实际发解锁/闭锁指令），方便用户先走一圈确认信号稳定再关闭进入正式控车；
  - **临时暂停**：支持一键暂停 **10 分钟 / 30 分钟 / 2 小时**（洗车、装行李、车旁聊天防反复解闭锁），随时可点「解除」恢复。

### 2. 历史页：全来源解闭锁审计

| 解闭锁历史统计与明细 |
| :---: |
| <img src="docs/screenshots/03-history.png" width="300" alt="历史页-解闭锁明细" /> |

- 按 **全部 / 伪 UWB / 音量键 / 手动** 分类汇总今日与累计触发次数。
- 每条记录清晰标注**触发时间、动作类型、瞬时 RSSI（dBm）、触发原因**（如 `贴门秒开`、`冷连近距秒开`、`离车闭锁`、`直连 :dkservice 广播执行`）以及是否命中 `冷补发`，方便实车调参与复盘。

### 3. 设置页：开关总控、两步标定与精细调参

| 守护总控与实车两步标定 | 精细阈值滑块调参 |
| :---: | :---: |
| <img src="docs/screenshots/04-settings-top.png" width="300" alt="设置页-总控与标定" /> | <img src="docs/screenshots/05-settings-bottom.png" width="300" alt="设置页-阈值滑块" /> |

- **外观与守护总控（左图）**：支持跟随系统 / 白天 / 夜间配色；独立开关总守护、伪 UWB 自动解闭锁、息屏音量键盲操（默认关闭，按需开启）；右上角 **「诊断」** 按钮可一键导出脱敏排障报告。
- **实车两步自动标定 RSSI（左图底部）**：不同手机蓝牙天线衰减差异很大，直接在领克 08 旁完成「贴主驾门把手 3 秒采样 + 退至理想闭锁距离 3 秒采样」，系统自动推算整套解锁/闭锁/逼近阈值并热生效，无需手算 dBm。
- **精细阈值调参（右图）**：所有参数写入 `/data/adb/lynk_key/config.conf` 并支持 8 秒内热重载，可微调熄屏秒开阈值、逼近预判门槛、离车闭锁阈值、解锁后防误锁保护期、闭锁防回弹保护与到家休眠延迟。

---

## 核心特性

1. **全 Root 框架兼容**：标准模块封装，兼容 Magisk / KernelSU / APatch；自动探测 BusyBox，统一显式调用 `/system/bin/ps` 规避 `ASH_STANDALONE` 差异，卸载模块自动停服并清理托管文件。
2. **分层 ROM 保活适配（Adapter）**：
   - **AOSP 通用底座（全机型必走）**：Doze 白名单、`appops` 后台与精确闹钟放行、`standby-bucket active`、`:dkservice` `oom_score_adj=-800`、动态探测 `cgroup.freeze`、外出态 25s 冷却轻量直发 `BROADCAST_TRIGGER` 兜底心跳。
   - **ColorOS / Realme UI / OnePlus 满血适配器**：内置 `hans_wake.dex`（运行时安全托管至 `/data/system/lynk08_uwb/hans_wake.dex`，权限 `0:1000 0750/0440`），在外出态维持 `Hans FreezerExempt` 免冻与 `StageProtect` 防 `o-kill`；`post-fs-data.sh` 动态读取目标机原厂 `/system_ext/oplus/sys_alarm_filterpackages_list.xml`（兼容 CRLF 换行）增量注入 `com.lynkco.customer` 后 bind mount，异常时自动优雅降级为 AOSP 底座。
3. **经过实车打磨的状态机防回归设计**：
   - 内核级 `flock`（无 `flock` 时自动回退可回收目录锁）避免并发发令竞争；
   - 四段 `.manual_state` 保证人工闭锁绝对优先，防止刚锁车就被自动重新解锁；
   - GATT 严格三态与真断连 200ms/250ms 防竞态重上膛、冷连握手 2s+5s 两段静默补发、真断连 3s 冷却压缩、离车 5s 防边缘回弹；
   - 在家 Wi-Fi 围栏进入 `HOME_SLEEP` 后彻底停流释放持有锁，实现休眠态近 0 额外耗电。
4. **音量键盲操自动探测**：通过 `getevent -lp` 自动识别 `KEY_VOLUMEUP` / `KEY_VOLUMEDOWN`（兼容单节点与分节点机型），过滤耳机与虚拟设备，默认关闭（`VOLKEY_ENABLED=0`）。

---

## 成品下载与安装步骤

最新版本（**v2.1.4**）成品位于 `dist/` 目录：
- **通用 Root 模块**：`dist/lynk08-uwb-universal-module-v2.1.4.zip`
- **配套客户端 APK**：`dist/lynk08-uwb-universal-v2.1.4.apk`（`versionCode=25`，包名 `com.lynk.uwb`）

### 首次安装步骤

1. **准备官方钥匙**：在手机上安装领克官方 App（`com.lynkco.customer`），登录并完成领克 08 蓝牙数字钥匙开通与绑定。
2. **刷入通用模块并重启**：在 Magisk / KernelSU / APatch 中刷入 `dist/lynk08-uwb-universal-module-v2.1.4.zip`，然后**完整重启一次手机**。
   - *从旧版 `service.d` 专机脚本升级*：请先移除 `/data/adb/service.d/90_lynk_key_guard.sh`、`91_lynk_volkey_guard.sh`、`92_lynk_autokey_guard.sh` 及旧 `lynk_alarm_wl` 模块；原 `/data/adb/lynk_key/config.conf`、`home_ssids.conf` 与历史记录会自动保留。
3. **安装并授权客户端**：安装 `dist/lynk08-uwb-universal-v2.1.4.apk`，打开后授予 Root 权限。
4. **放行系统后台权限**：在 App 首页引导或设置中打开领克 App 系统设置，设为 **允许完全后台行为 / 电池无限制 / 允许自启动**。
5. **1 分钟实车两步标定**：站在领克 08 旁，打开 App → 设置 → **「实车两步自动标定 RSSI」**，按引导完成门把手与闭锁距离两次 3 秒采样并保存。
6. **观察模式试跑与转正**：先保持 **观察模式 = 开** 走近/走远试跑一次，在状态页确认信号与状态流转正常后，关闭观察模式即可进入日常自动解闭锁。

---

## 遇到问题？使用仓库内置 AI 排障 Skill

本仓库内置了一套专门针对 `lynk-uwb-universal` 的 **AI 诊断与排障 Skill**：

- 排障 Skill 文件：[`skills/lynk08-uwb-troubleshoot/SKILL.md`](skills/lynk08-uwb-troubleshoot/SKILL.md)

**其他手机用户遇到问题时的推荐用法**：
1. 打开客户端 App → **设置** → 点击右上角 **「诊断」**，导出脱敏诊断报告（保存于 `/sdcard/Download/`）；
2. 将导出的诊断报告 + 本仓库的 `skills/lynk08-uwb-troubleshoot/SKILL.md`（或直接把本 Skill 加载进 Antigravity / Claude Code / Codex / Cursor 等 AI 助手）一并交给 AI，并简单描述现象（如“走近不解锁”“走远不闭锁”“免杀白名单未挂载”“非 ColorOS 机型熄屏断连”）；
3. AI 会按固定排查树定位根因，只读核验后给出最小化修复方案与回滚路径，避免盲改系统文件。

---

## 仓库目录说明

```text
lynk-uwb-universal/
├── dist/                               # 发布的通用模块 ZIP 与客户端 APK（最新 v2.1.4）
├── module/                             # Root 模块源码（post-fs-data / service / core 90-92 / adapters / lib）
├── app/                                # Kotlin + Jetpack Compose 客户端源码
├── docs/
│   ├── screenshots/                    # v2.1.4 实机界面截图
│   └── mockups/                        # UI 磨砂底栏设计参考稿
├── skills/
│   └── lynk08-uwb-troubleshoot/        # 专用 AI 问题排查 Skill（可直接喂给 AI 助手）
│       └── SKILL.md
└── scripts/                            # 离线自动化回归测试与模块白名单打包脚本
```

---

## 验证状态与已知边界

- **已实测通过**：
  - 真我 GT8（Android 16 / ColorOS 16 / KernelSU）完整冷重启验收：`ColorOS 满血` 模式、Alarm 白名单 bind mount、`/data/system/lynk08_uwb/hans_wake.dex` 托管、`HOLD_OK + STAGE_PROTECT=OK`、`90/91/92` 三守护与客户端 `v2.1.4` 全部正常；
  - 离线自动化回归 `sh scripts/test_universal.sh`（102 项用例，覆盖语法/LF/无 BOM、状态机核心防回归、CRLF 大 XML 注入与白名单打包校验）。
- **待跨机型实测边界**：
  - 非 ColorOS 机型（HyperOS / OriginOS / OneUI / 类原生 AOSP）的熄屏蓝牙扫描稳定性与 `btm_acl` 日志输出能力因厂商 ROM 策略而异，建议首次使用先通过 App 诊断面板与上述 AI 排障 Skill 核验 `btm_acl` 探针状态。

---

*Author: mito*
