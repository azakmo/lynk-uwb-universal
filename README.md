# 领克 08 伪 UWB 通用版 (`lynk-uwb-universal` v2.1.0)

适用于 **所有已 Root 的 Android 手机（Magisk / KernelSU / APatch）+ 领克 08 蓝牙数字钥匙** 的低延迟伪 UWB 自动解闭锁套件，由**标准通用 Root 模块**与 **App 2.0 客户端**组成。

## 成品文件

位于 `dist/` 目录：
1. **通用 Root 模块（Magisk / KernelSU / APatch 通用）**：`dist/lynk08-uwb-universal-module-v2.1.0.zip`
2. **配套客户端 APK（v2.1.0, `versionCode=21`, `com.lynk.uwb`）**：`dist/lynk08-uwb-universal-v2.1.0.apk`

## 核心特性（相对真我 GT8 专版的通用化升级）

- **标准模块封装**：兼容 Magisk / KernelSU / APatch，自动发现 BusyBox，统一显式调用 `/system/bin/ps` 规避 `ASH_STANDALONE` 差异；卸载模块自动清理守护与临时文件。
- **ROM 保活适配层（Adapter）**：
  - **AOSP 通用底座（所有手机必走）**：Doze 白名单、`appops` 后台/精确闹钟放行、`standby-bucket active`、`:dkservice` `oom_score_adj=-800`、动态探测 `cgroup.freeze` 路径、外出态 25s 冷却轻量直发 `BROADCAST_TRIGGER` 兜底扫描心跳。
  - **ColorOS / Realme UI / OnePlus 满血适配器**：内置 `hans_wake.dex`（`Hans FreezerExempt` 免冻 + `StageProtect` 防 `o-kill`），`post-fs-data.sh` 动态从目标机原厂 `/system_ext/oplus/sys_alarm_filterpackages_list.xml` 增量注入 `com.lynkco.customer` 后 bind mount，不覆盖原厂其他配置，反射异常自动优雅降级为 AOSP 底座。
- **保留领克 08 全部核心状态机修复**：`flock` 协同锁、四段 `.manual_state`、GATT 严格三态、真断连 200ms/250ms 防竞态重上膛、冷连握手 2s+5s 两段静默补发、真断连 3s 冷却压缩、离车 5s 防边缘回弹、休眠态 0 CPU。
- **音量键盲操自动探测节点**：通过 `getevent -lp` 自动发现 `KEY_VOLUMEUP` / `KEY_VOLUMEDOWN`（同时兼容同节点与分节点机型），默认关闭（`VOLKEY_ENABLED=0`），按需在 App 开启。
- **App 2.0 通用化体验**：
  - 自动读取 `probe.json` 展示 ROM 适配模式、Root 类型、`btm_acl` 日志探针与音量键探测状态；
  - 内置 **「1 分钟实车两步 RSSI 标定向导」**（贴门 3 秒采样 + 离车 3 秒采样自动推算整套阈值，抹平不同机型蓝牙天线差异）；
  - 支持开关在家 Wi-Fi 围栏（白名单为空或关闭时自动保持外出护航）；
  - 支持一键跳转领克 App 系统保活设置与一键导出脱敏诊断报告（保存到 `/sdcard/Download/`）。

## 安装与使用步骤

1. **前置条件**：手机已安装领克官方 App（`com.lynkco.customer`）并完成领克 08 蓝牙数字钥匙激活。
2. **刷入模块**：在 Magisk / KernelSU / APatch 中刷入 `dist/lynk08-uwb-universal-module-v2.0.0.zip`，然后**重启手机**。
   - 若从旧版 `service.d` 专版升级，请先移除 `/data/adb/service.d/90_lynk_key_guard.sh`、`91_lynk_volkey_guard.sh`、`92_lynk_autokey_guard.sh`（以及旧的 `lynk_alarm_wl` 模块），原 `/data/adb/lynk_key/config.conf` 与 `home_ssids.conf` 会自动保留。
3. **安装客户端**：安装 `dist/lynk08-uwb-universal-v2.0.0.apk` 并授予 Root 权限。
4. **系统后台权限**：在 App 内点击「打开领克 App 系统保活设置」，为领克 App 开启“允许后台完全运行 / 无限制电池 / 允许自启动”。
5. **1 分钟实车标定**：携带手机走到领克 08 旁，打开 App → 设置 → **「实车两步自动标定 RSSI」**，分别在主驾门把手旁与理想闭锁距离完成 3 秒采样并保存即可。

## 验证说明

- **离线自动化测试（已实测通过）**：`sh scripts/test_universal.sh` **100/100 PASS**（含全部 `.sh` 语法/LF/无 BOM 检查、零专机硬编码、P0-01 多设备 RSSI 过滤、P0-02 人工闭锁绝对优先、P0-03 `PENDING` 双窗口防竞态、P0-04 闭锁防回弹与解锁硬保护期、P0-06 关闭开关取消冷连补发、P1 安全 `KEY=VALUE` 防注入解析、多行 `getevent` 节点识别、`90` 心跳保鲜、`OBSERVE_ONLY_MODE` 观察模式、`TEMP_PAUSE_UNTIL` 临时暂停、白名单 ZIP 打包校验）。
- **APK 构建（已实测通过）**：Android SDK 35 + Gradle 8.13 `assembleRelease`（含 `lintVitalRelease` 与 R8）零报错、零警告通过。
- **待实机验证边界**：真机刷入模块开机自启流程、非 ColorOS 机型（HyperOS / OriginOS / 类原生）实际熄屏扫描与 `btm_acl` 日志输出表现需在目标真机上实测确认。
