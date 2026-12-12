package com.lynk.uwb.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynk.uwb.data.GuardScene
import com.lynk.uwb.data.PauseTarget
import com.lynk.uwb.data.RuntimeMode
import com.lynk.uwb.ui.theme.CardHeader
import com.lynk.uwb.ui.theme.CheckRow
import com.lynk.uwb.ui.theme.DividerLine
import com.lynk.uwb.ui.theme.GlassCard
import com.lynk.uwb.ui.theme.HealthLevel
import com.lynk.uwb.ui.theme.IconChip
import com.lynk.uwb.ui.theme.LynkColors
import com.lynk.uwb.ui.theme.MetricTile
import com.lynk.uwb.ui.theme.MiniButton
import com.lynk.uwb.ui.theme.NumericStyle
import com.lynk.uwb.ui.theme.PageHeader
import com.lynk.uwb.ui.theme.PrimaryButton
import com.lynk.uwb.ui.theme.SecondaryButton
import com.lynk.uwb.ui.theme.StatusPill
import com.lynk.uwb.ui.theme.SwitchRow
import com.lynk.uwb.ui.theme.TintedButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun StatusScreen(
    state: MainUiState,
    onRefresh: () -> Unit,
    onManualUnlock: () -> Unit,
    onManualLock: () -> Unit,
    onTogglePause: (PauseTarget, Boolean) -> Unit,
    onRepair: () -> Unit,
    onOpenRadar: () -> Unit,
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    bottomPadding: PaddingValues,
    onOpenLynkSettings: () -> Unit = {},
    onSetTempPause: (Int) -> Unit = {},
    onSetObserveMode: (Boolean) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onSetGuideDismissed: (Boolean) -> Unit = {}
) {
    val snap = state.snapshot
    val uwb = snap.uwb
    val vk = snap.volKey
    val base = snap.base
    val cfg = snap.config
    val probe = snap.probe
    val colorOs = probe.isColorOsAdapter

    val fetchedStr = if (snap.fetchedAtMs > 0L) {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(snap.fetchedAtMs))
    } else "--:--:--"

    val controlEnabled = !state.isBusy && snap.hasRoot

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = bottomPadding.calculateBottomPadding() + 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            PageHeader(
                title = "领克uwb",
                subtitle = "领克 08 · 同步于 $fetchedStr",
                trailing = {
                    IconChip(
                        icon = if (isDark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                        tint = LynkColors.TextSecondary,
                        onClick = onToggleTheme
                    )
                    IconChip(
                        icon = Icons.Outlined.Radar,
                        label = "测距",
                        tint = LynkColors.Cyan,
                        onClick = onOpenRadar
                    )
                    IconChip(
                        icon = Icons.Outlined.Refresh,
                        tint = LynkColors.TextPrimary,
                        loading = state.isLoading,
                        onClick = onRefresh
                    )
                }
            )
        }

        // 首次安装与上手指引（带实时勾选状态；收起后可随时在顶部或设置页重开）
        item {
            val stepRootOk = snap.hasRoot
            val stepModuleOk = probe.moduleInstalled && !base.moduleDisabled && base.guardAlive
            val isHomeSleepGuide = base.scene == GuardScene.HOME_SLEEP
            val stepLynkOk = base.lynkInstalled && (base.dkServicePid.isNotBlank() || isHomeSleepGuide)
            val stepKeepAliveOk = colorOs || (base.lynkInstalled && (base.dkServicePid.isNotBlank() || isHomeSleepGuide))
            val stepReadyOk = stepRootOk && stepModuleOk && stepLynkOk && !cfg.observeOnlyMode
            val doneCount = listOf(stepRootOk, stepModuleOk, stepLynkOk, stepKeepAliveOk, stepReadyOk).count { it }
            val hasBlockingTodo = !stepRootOk || !stepModuleOk || !base.lynkInstalled

            if (!state.guideDismissed) {
                GlassCard(accentBorder = if (hasBlockingTodo) LynkColors.Blue else null) {
                    CardHeader(
                        icon = Icons.Outlined.Info,
                        title = "首次安装与上手指引",
                        subtitle = "按顺序完成以下步骤即可稳定使用（已完成 $doneCount/5）",
                        pillText = if (doneCount >= 5) "已就绪" else "待完成 ${5 - doneCount} 项",
                        level = if (doneCount >= 5) HealthLevel.OK else HealthLevel.WARN,
                        accent = LynkColors.Blue,
                        trailing = {
                            MiniButton(
                                text = "收起",
                                onClick = { onSetGuideDismissed(true) }
                            )
                        }
                    )
                    DividerLine()
                    GuideStepRow(
                        index = 1,
                        title = "授予本 App Root 权限",
                        done = stepRootOk,
                        detail = if (stepRootOk) {
                            "已获取 Root 权限（${probe.rootType.uppercase()}）"
                        } else {
                            "在 KernelSU / APatch / Magisk 超级用户列表中授予「领克uwb」Root 权限，然后点右上角刷新"
                        }
                    )
                    GuideStepRow(
                        index = 2,
                        title = "刷入通用模块并重启手机",
                        done = stepModuleOk,
                        detail = when {
                            stepModuleOk -> "模块已生效，90/91/92 守护运行正常"
                            base.moduleDisabled -> "模块当前在 Root 管理器中被禁用，请重新启用并重启"
                            else -> "在 Root 管理器刷入 lynk08-uwb-universal-module.zip 并重启，确保守护进程启动"
                        }
                    )
                    GuideStepRow(
                        index = 3,
                        title = "安装领克 App 并开通领克 08 蓝牙钥匙",
                        done = stepLynkOk,
                        detail = when {
                            !base.lynkInstalled -> "尚未检测到领克 App（com.lynkco.customer）；请先安装并登录，绑定领克 08 蓝牙数字钥匙"
                            base.dkServicePid.isBlank() && isHomeSleepGuide -> "已安装领克 App · 当前在家休眠，出门断开家庭 Wi-Fi 后自动拉起 :dkservice"
                            base.dkServicePid.isBlank() -> "已安装领克 App，但 :dkservice 未运行；请打开领克 App 登录并确认蓝牙钥匙可手动控车"
                            else -> "领克 App 与 :dkservice 已就绪（PID ${base.dkServicePid}）"
                        }
                    )
                    GuideStepRow(
                        index = 4,
                        title = if (colorOs) "后台防杀配置（ColorOS 自动接管）" else "给领克 App 配置系统后台保活",
                        done = stepKeepAliveOk,
                        detail = if (colorOs) {
                            "当前为 ColorOS 满血适配，已自动启用 Hans 免冻护航，无需手动设置"
                        } else {
                            "非 ColorOS 机型请为领克 App 设置「电池无限制」+「允许自启动」+「多任务加锁」，防止熄屏被系统杀后台"
                        }
                    )
                    GuideStepRow(
                        index = 5,
                        title = "靠车两步标定，确认后再退出观察模式",
                        done = stepReadyOk,
                        detail = if (cfg.observeOnlyMode) {
                            "新装默认「观察模式」（只记录判定日志、不发控车指令）。请打开蓝牙靠近车辆，在「设置 → 1 分钟两步标定」采集阈值，确认 1~2 次上下车判定正常后再关闭观察模式"
                        } else {
                            "已退出观察模式，自动解锁 / 闭锁正常接管中；随时可下拉卡片临时暂停"
                        }
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!colorOs && base.lynkInstalled) {
                            SecondaryButton(
                                text = "去设领克保活",
                                modifier = Modifier.weight(1f),
                                onClick = onOpenLynkSettings
                            )
                        }
                        TintedButton(
                            text = "去设置与标定",
                            accent = LynkColors.Blue,
                            modifier = Modifier.weight(1f),
                            onClick = onOpenSettings
                        )
                    }
                }
            } else if (hasBlockingTodo) {
                GlassCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSetGuideDismissed(false) },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "还有未完成的前置配置（已完成 $doneCount/5）",
                                color = LynkColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "点击展开首次安装与上手指引",
                                color = LynkColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        MiniButton(text = "展开指引", onClick = { onSetGuideDismissed(false) })
                    }
                }
            }
        }

        // 通用适配环境：ROM / 适配模式 / Root / btm_acl 三态 / 模块与心跳
        item {
            val romName = when (probe.romFamily.lowercase()) {
                "coloros" -> "ColorOS"
                "hyperos" -> "HyperOS"
                "originos" -> "OriginOS"
                "oneui" -> "OneUI"
                else -> "AOSP"
            }
            val rootName = when (probe.rootType.lowercase()) {
                "ksu" -> "KernelSU"
                "apatch" -> "APatch"
                "magisk" -> "Magisk"
                else -> "未识别"
            }
            val adapterName = when {
                colorOs -> "ColorOS 满血"
                probe.adapterFallback -> "AOSP 通用（已降级）"
                else -> "AOSP 通用"
            }
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Build,
                    title = "通用适配环境",
                    subtitle = probe.romDisplay.ifBlank { "Android ${probe.androidVersion.ifBlank { "-" }}" },
                    pillText = if (snap.base.moduleDisabled) "模块已禁用" else adapterName,
                    level = when {
                        snap.base.moduleDisabled -> HealthLevel.ERROR
                        probe.moduleInstalled -> HealthLevel.OK
                        else -> HealthLevel.WARN
                    },
                    accent = if (snap.base.moduleDisabled) LynkColors.Error else LynkColors.Blue
                )
                DividerLine()
                CheckRow(
                    label = "ROM 阵营",
                    value = romName,
                    detail = "型号 ${probe.deviceModel.ifBlank { "-" }} · Android ${probe.androidVersion.ifBlank { "-" }}",
                    level = HealthLevel.OK
                )
                CheckRow(
                    label = "适配模式",
                    value = if (colorOs) "ColorOS 满血（Hans 免冻）" else "AOSP 通用（Doze + OOM + 心跳）",
                    detail = when {
                        colorOs -> "adapter_mode=coloros"
                        probe.adapterFallback -> "adapter_mode=aosp_fallback · ${probe.adapterFallbackReason.ifBlank { "ROM 适配器降级" }}"
                        else -> "adapter_mode=${probe.adapterMode.ifBlank { "aosp" }}"
                    },
                    level = if (colorOs || probe.adapterFallback || probe.adapterMode.isNotBlank()) HealthLevel.OK else HealthLevel.MUTED
                )
                CheckRow(
                    label = "Root 管理器",
                    value = rootName,
                    detail = "BusyBox：${probe.busyboxPath.ifBlank { "未检测到，自动降级系统命令" }}",
                    level = if (probe.rootType == "unknown") HealthLevel.WARN else HealthLevel.OK
                )
                BtmStatusRow(
                    status = probe.btmAclStatus.ifBlank { "unsupported" },
                    logTag = uwb.logTagBtmAcl,
                    probeTag = probe.btmAclTag
                )
                CheckRow(
                    label = "90 守护心跳",
                    value = if (base.guardHeartbeatFresh) "鲜活" else "缺失 / 过期",
                    detail = if (base.guardHeartbeatFresh) {
                        "/data/adb/lynk_key/.guard_heartbeat 120s 内有效"
                    } else {
                        "心跳失效时 92 拒绝自动发令，请先修复 90"
                    },
                    level = if (base.guardHeartbeatFresh) HealthLevel.OK else HealthLevel.ERROR
                )
                CheckRow(
                    label = "免杀白名单",
                    value = when {
                        !colorOs -> "不适用（仅 ColorOS 需要）"
                        probe.alarmWlMounted -> "已挂载"
                        else -> "未挂载"
                    },
                    detail = if (colorOs) {
                        "OPlus / Athena Alarm 白名单独立探针（/system_ext/oplus）"
                    } else {
                        "当前为 AOSP 通用模式，无需挂载 OPlus Alarm 白名单"
                    },
                    level = when {
                        !colorOs -> HealthLevel.MUTED
                        probe.alarmWlMounted -> HealthLevel.OK
                        else -> HealthLevel.WARN
                    }
                )
                CheckRow(
                    label = "通用模块",
                    value = when {
                        snap.base.moduleDisabled -> "已被 Root 管理器禁用"
                        probe.moduleInstalled -> "已安装"
                        else -> "未检测到"
                    },
                    detail = when {
                        snap.base.moduleDisabled -> "启用模块后重新刷新；App 不会强行拉起被禁用的守护"
                        probe.moduleInstalled -> "探针时间 ${probe.probedAt.ifBlank { "-" }}"
                        else -> "请先刷入 /data/adb/modules/lynk08_uwb 通用模块并重启"
                    },
                    level = when {
                        snap.base.moduleDisabled -> HealthLevel.ERROR
                        probe.moduleInstalled -> HealthLevel.OK
                        else -> HealthLevel.ERROR
                    }
                )
            }
        }

        // Root 缺失时的唯一阻塞提示
        if (!snap.hasRoot && !state.isLoading) {
            item {
                GlassCard(accentBorder = LynkColors.Error) {
                    CardHeader(
                        icon = Icons.Outlined.WarningAmber,
                        title = "Root 权限未就绪",
                        subtitle = snap.errorMessage ?: "请在 KernelSU / APatch / Magisk 中授予「领克uwb」超级用户权限后刷新",
                        pillText = "功能受限",
                        level = HealthLevel.ERROR,
                        accent = LynkColors.Error,
                    )
                }
            }
        }

        // 模块被 Root 管理器禁用：明确提示，不提供「强行拉起」
        if (snap.base.moduleDisabled && !state.isLoading) {
            item {
                GlassCard(accentBorder = LynkColors.Error) {
                    CardHeader(
                        icon = Icons.Outlined.WarningAmber,
                        title = "模块已被禁用",
                        subtitle = "检测到 /data/adb/modules/lynk08_uwb/disable 或 remove 标记，守护不会被拉起，App 也不会强行启动",
                        pillText = "需手动启用",
                        level = HealthLevel.ERROR,
                        accent = LynkColors.Error
                    )
                    DividerLine()
                    Text(
                        text = "请在 KernelSU / APatch / Magisk 的模块列表里启用 lynk08_uwb，重启后回到本页刷新。",
                        color = LynkColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
        }

        // 主卡：当前场景 + 实时 RSSI + 一对手动动作
        item {
            val sceneLevel = when {
                !snap.hasRoot -> HealthLevel.ERROR
                base.moduleDisabled -> HealthLevel.ERROR
                snap.isTempPaused || cfg.observeOnlyMode -> HealthLevel.WARN
                base.allPaused -> HealthLevel.WARN
                base.scene == GuardScene.HOME_SLEEP -> HealthLevel.OK
                snap.isHealthy -> HealthLevel.OK
                else -> HealthLevel.ERROR
            }
            val sceneLabel = when (snap.runtimeMode) {
                RuntimeMode.NO_ROOT -> "Root 未就绪"
                RuntimeMode.MODULE_DISABLED -> "模块已禁用"
                RuntimeMode.TEMP_PAUSED -> "临时暂停中"
                RuntimeMode.OBSERVE_ONLY -> "观察模式 · 不控车"
                RuntimeMode.ALL_PAUSED -> "全部已暂停"
                RuntimeMode.OUTSIDE_ACTIVE -> "外出护航中"
                RuntimeMode.HOME_SLEEP -> "在家休眠 · 0 耗电"
                RuntimeMode.IDLE -> if (snap.isHealthy) "守护就绪" else "状态待同步"
            }
            val rssi = uwb.lastRssi
            val rssiColor = when {
                rssi == null -> LynkColors.TextMuted
                rssi >= cfg.unlockRssiInstant -> LynkColors.Ok
                rssi <= cfg.lockRssiThreshold -> LynkColors.Warn
                else -> LynkColors.TextPrimary
            }
            val sampleText = uwb.lastRssiIntervalSec?.let {
                String.format(Locale.US, "%.1fs", it)
            } ?: "--"

            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(text = sceneLabel, level = sceneLevel)
                    Text(
                        text = "自动解闭锁" + if (uwb.autoUnlockEnabled || uwb.autoLockEnabled) " · 开" else " · 关",
                        color = LynkColors.TextMuted,
                        fontSize = 11.sp
                    )
                }

                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = rssi?.toString() ?: "--",
                        style = NumericStyle,
                        fontSize = 46.sp,
                        lineHeight = 48.sp,
                        fontWeight = FontWeight.Bold,
                        color = rssiColor
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "dBm",
                        fontSize = 13.sp,
                        color = LynkColors.TextMuted,
                        modifier = Modifier.padding(bottom = 9.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 6.dp)) {
                        Text("车距估计", color = LynkColors.TextMuted, fontSize = 10.5.sp)
                        Text(
                            text = estimateDistanceHint(rssi, uwb.lastRssiAgeSec),
                            color = LynkColors.TextSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "网络",
                        value = if (base.wifiSsid.isNotBlank()) "Wi-Fi" else "移动",
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "蓝牙",
                        value = if (base.bluetoothOn) "已开" else "已关",
                        valueColor = if (base.bluetoothOn) LynkColors.TextPrimary else LynkColors.TextMuted,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "采样间隔",
                        value = sampleText,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "守护",
                        value = if (base.allPaused) "暂停" else "运行",
                        valueColor = if (base.allPaused) LynkColors.Warn else LynkColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton(
                        text = "纯解锁",
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.LockOpen,
                        enabled = controlEnabled,
                        loading = state.isBusy,
                        onClick = onManualUnlock
                    )
                    SecondaryButton(
                        text = "纯闭锁",
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.Lock,
                        enabled = controlEnabled,
                        onClick = onManualLock
                    )
                }

                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenRadar)
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("实时信号曲线", color = LynkColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Icon(
                        Icons.Outlined.ChevronRight,
                        contentDescription = "打开测距",
                        tint = LynkColors.Cyan,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // 自动控车总闸：观察模式 + 临时暂停（洗车 / 装行李 / 车旁聊天）
        item {
            val cfgNow = snap.config
            val modeLabel = snap.runtimeMode.label
            GlassCard(accentBorder = if (cfgNow.observeOnlyMode || snap.isTempPaused) LynkColors.Warn else null) {
                CardHeader(
                    icon = Icons.Outlined.Visibility,
                    title = "自动控车总闸",
                    subtitle = "观察模式只记录不控车；临时暂停到点自动恢复",
                    pillText = modeLabel,
                    level = when {
                        !snap.hasRoot || snap.base.moduleDisabled -> HealthLevel.ERROR
                        cfgNow.observeOnlyMode || snap.isTempPaused -> HealthLevel.WARN
                        snap.autoControlEffective -> HealthLevel.OK
                        else -> HealthLevel.MUTED
                    },
                    accent = if (cfgNow.observeOnlyMode || snap.isTempPaused) LynkColors.Warn else LynkColors.Cyan
                )
                DividerLine()
                if (cfgNow.observeOnlyMode) {
                    Text(
                        text = "观察模式已开启：只记录事件与 RSSI，不会发出解锁 / 闭锁指令。确认车位环境后再关闭。",
                        color = LynkColors.Warn,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(2.dp))
                }
                SwitchRow(
                    title = "观察模式（仅记录不控车）",
                    subtitle = "OBSERVE_ONLY_MODE · 新装模块默认 1",
                    checked = cfgNow.observeOnlyMode,
                    enabled = controlEnabled && !snap.base.moduleDisabled,
                    onCheckedChange = onSetObserveMode
                )
                DividerLine(Modifier.padding(vertical = 4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (snap.isTempPaused) {
                            "临时暂停中 · 剩余 ${snap.tempPauseText}"
                        } else {
                            "临时暂停（洗车 / 装行李 / 车旁聊天）"
                        },
                        color = if (snap.isTempPaused) LynkColors.Warn else LynkColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.weight(1f))
                    if (snap.isTempPaused) {
                        Text("${snap.tempPauseRemainSec}s", color = LynkColors.TextMuted, fontSize = 10.5.sp)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MiniButton("10 分钟", accent = LynkColors.Cyan, enabled = controlEnabled) {
                        onSetTempPause(10)
                    }
                    MiniButton("30 分钟", accent = LynkColors.Cyan, enabled = controlEnabled) {
                        onSetTempPause(30)
                    }
                    MiniButton("2 小时", accent = LynkColors.Cyan, enabled = controlEnabled) {
                        onSetTempPause(120)
                    }
                    MiniButton("解除", accent = LynkColors.Ok, enabled = controlEnabled) {
                        onSetTempPause(0)
                    }
                }
                if (snap.isTempPaused) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "TEMP_PAUSE_UNTIL=${cfgNow.tempPauseUntil} · 到点由 92 自动恢复，无需手动解除",
                        color = LynkColors.TextMuted,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp
                    )
                }
            }
        }

        // ① 伪 UWB 状态检查
        item {
            val uwbLevel = when {
                uwb.paused -> HealthLevel.WARN
                !uwb.daemonAlive -> HealthLevel.ERROR
                base.scene == GuardScene.HOME_SLEEP -> HealthLevel.MUTED
                uwb.logTagBtmAcl == "D" && uwb.streamAlive -> HealthLevel.OK
                else -> HealthLevel.WARN
            }
            val uwbBadge = when {
                uwb.paused -> "已暂停"
                !uwb.daemonAlive -> "守护离线"
                base.scene == GuardScene.HOME_SLEEP -> "在家待机"
                uwb.streamAlive -> "实时监听中"
                else -> "等待连车"
            }
            val intervalStr = uwb.lastRssiIntervalSec?.let { String.format(Locale.US, "%.1fs/次", it) } ?: "--"
            val earlyStr = if (cfg.unlockEarlySlopeEnable) "预判 ${cfg.unlockEarlyRssi}dBm/+${cfg.unlockEarlyDelta}dB" else "预判关"

            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Radar,
                    title = "伪 UWB 自动解闭锁",
                    subtitle = "零延迟流 · 守护 92",
                    pillText = uwbBadge,
                    level = uwbLevel,
                    accent = LynkColors.Cyan,
                    trailing = {
                        Switch(
                            checked = !uwb.paused,
                            onCheckedChange = { enabled -> onTogglePause(PauseTarget.UWB, !enabled) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = LynkColors.Ok,
                                uncheckedThumbColor = LynkColors.TextSecondary,
                                uncheckedTrackColor = LynkColors.Surface3,
                            )
                        )
                    }
                )
                DividerLine()
                CheckRow(
                    label = "守护进程 (92)",
                    value = if (uwb.daemonAlive) "PID ${uwb.pid}" else "未运行",
                    level = if (uwb.daemonAlive) HealthLevel.OK else HealthLevel.ERROR
                )
                CheckRow(
                    label = "RSSI 日志通道",
                    value = "cur=${uwb.logTagBtmAcl.ifBlank { "-" }} · persist=${uwb.persistLogTagBtmAcl.ifBlank { "-" }}",
                    detail = "需为 D 才能拿到 btm_acl 零延迟流",
                    level = if (uwb.logTagBtmAcl == "D") HealthLevel.OK else HealthLevel.ERROR
                )
                CheckRow(
                    label = "logcat 实时流",
                    value = if (uwb.streamAlive) "活跃阻塞流" else if (base.scene == GuardScene.HOME_SLEEP) "休眠暂停" else "未建流",
                    level = when {
                        uwb.streamAlive -> HealthLevel.OK
                        base.scene == GuardScene.HOME_SLEEP -> HealthLevel.MUTED
                        else -> HealthLevel.WARN
                    }
                )
                CheckRow(
                    label = "解闭锁阈值策略",
                    value = "熄屏 ${cfg.unlockRssiPocket}×${cfg.unlockConsecutiveScreenOff} · 锁 ${cfg.lockRssiThreshold}×${cfg.lockConsecutiveScreenOff}",
                    detail = "亮屏 ${cfg.unlockRssiInstant}/${cfg.unlockRssiHand} · $earlyStr · 采样 $intervalStr · 护 ${cfg.unlockLockGuardSec}s",
                    level = if (uwb.autoUnlockEnabled || uwb.autoLockEnabled) HealthLevel.OK else HealthLevel.WARN
                )
                CheckRow(
                    label = "最近一次触发",
                    value = uwb.lastEventSummary.ifBlank { "暂无记录" },
                    level = HealthLevel.MUTED
                )
            }
        }

        // ② 按键解锁状态检查
        item {
            val volKeyEnabled = cfg.volKeyEnabled
            val vkLevel = when {
                !volKeyEnabled -> HealthLevel.MUTED
                vk.paused -> HealthLevel.WARN
                !vk.daemonAlive -> HealthLevel.ERROR
                vk.volUpEventAlive && vk.volDownEventAlive -> HealthLevel.OK
                else -> HealthLevel.WARN
            }
            val vkBadge = when {
                !volKeyEnabled -> "已关闭"
                vk.paused -> "已暂停"
                !vk.daemonAlive -> "守护离线"
                vk.volUpEventAlive && vk.volDownEventAlive -> "双键就绪"
                else -> "监听异常"
            }
            val upDev = deviceShortName(probe.volUpDev).ifBlank { "未识别" }
            val dnDev = deviceShortName(probe.volDownDev).ifBlank { "未识别" }
            val devText = if (probe.volKeySameDev && upDev == dnDev) {
                "$upDev(同节点)"
            } else {
                "$upDev / $dnDev"
            }

            GlassCard {
                CardHeader(
                    icon = Icons.AutoMirrored.Outlined.VolumeUp,
                    title = "息屏音量键盲操",
                    subtitle = "上键解锁 / 下键闭锁 · 守护 91",
                    pillText = vkBadge,
                    level = vkLevel,
                    accent = if (volKeyEnabled) LynkColors.Violet else LynkColors.TextMuted,
                    trailing = {
                        Switch(
                            checked = !vk.paused,
                            enabled = volKeyEnabled,
                            onCheckedChange = { enabled -> onTogglePause(PauseTarget.VOLKEY, !enabled) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = LynkColors.Ok,
                                uncheckedThumbColor = LynkColors.TextSecondary,
                                uncheckedTrackColor = LynkColors.Surface3,
                            )
                        )
                    }
                )
                DividerLine()
                if (!volKeyEnabled) {
                    CheckRow(
                        label = "开关状态",
                        value = "已关闭（按需开启，0 耗电）",
                        detail = "在「设置 → 参数调优」打开 VOLKEY_ENABLED 后立即生效",
                        level = HealthLevel.OK
                    )
                    CheckRow(
                        label = "设备节点",
                        value = devText,
                        detail = "开启后自动监听音量键，无需手动指定 event 节点",
                        level = HealthLevel.MUTED
                    )
                } else {
                    CheckRow(
                        label = "守护进程 (91)",
                        value = if (vk.daemonAlive) "PID ${vk.pid}" else "未运行",
                        level = if (vk.daemonAlive) HealthLevel.OK else HealthLevel.ERROR
                    )
                    CheckRow(
                        label = "双音量键监听",
                        value = "${if (vk.volUpEventAlive) "上键 OK" else "上键断"} · ${if (vk.volDownEventAlive) "下键 OK" else "下键断"}",
                        detail = "节点 $devText · 长按 ${vk.holdMs}ms 触发",
                        level = if (vk.volUpEventAlive && vk.volDownEventAlive) HealthLevel.OK else HealthLevel.ERROR
                    )
                }
                CheckRow(
                    label = "连车校验",
                    value = if (vk.carBleConnected) "已连车 · GATT ${vk.gattConnectedCount}" else "未检测到连车",
                    detail = if (vk.requireCarNearby) "已开校验，未连车自动唤醒 DK_START" else "未开校验（随时可发）",
                    level = if (vk.carBleConnected) HealthLevel.OK else HealthLevel.MUTED
                )
                CheckRow(
                    label = "最近一次按键",
                    value = vk.lastEventSummary.ifBlank { "暂无记录" },
                    level = HealthLevel.MUTED
                )
            }
        }

        // ③ 保活与防杀底座
        item {
            val isHomeSleep = base.scene == GuardScene.HOME_SLEEP
            // 与小组件 / 快捷磁贴共用同一套判定，不再各自复制旧逻辑（P1-25）
            val baseOk = snap.isHealthy
            val baseBadgeText = when {
                base.moduleDisabled -> "模块已禁用"
                !base.lynkInstalled -> "未装领克 App"
                base.allPaused -> "已暂停"
                !base.guardAlive -> "守护离线"
                !base.guardHeartbeatFresh -> "心跳过期"
                isHomeSleep -> "在家省电"
                baseOk -> "底座稳固"
                else -> "需修复"
            }
            val baseBadgeLevel = when {
                base.moduleDisabled || !base.guardAlive || !base.guardHeartbeatFresh -> HealthLevel.ERROR
                !base.lynkInstalled || base.allPaused -> HealthLevel.WARN
                baseOk -> HealthLevel.OK
                else -> HealthLevel.ERROR
            }
            val frozenText = when (base.cgroupFrozen) {
                0 -> { if (base.hansHoldAlive) "未冻结 · Hold 锁定" else "未冻结" }
                1 -> "已冻结 · 冰封省电"
                else -> { if (isHomeSleep && base.dkServicePid.isBlank()) "进程已停 · 0 耗电" else "未知" }
            }
            val aospFrozenText = when (base.cgroupFrozen) {
                0 -> "未冻结"
                1 -> "已冻结"
                else -> { if (isHomeSleep && base.dkServicePid.isBlank()) "进程已停 · 0 耗电" else "未知" }
            }

            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Shield,
                    title = "保活与防杀底座",
                    subtitle = if (colorOs) "围栏守护 90 · Hans v3" else "围栏守护 90 · AOSP 通用",
                    pillText = baseBadgeText,
                    level = baseBadgeLevel,
                    accent = LynkColors.Ok,
                )
                DividerLine()
                CheckRow(
                    label = "围栏守护 (90)",
                    value = if (base.guardAlive) "PID ${base.guardPid}" else "未运行",
                    level = if (base.guardAlive) HealthLevel.OK else HealthLevel.ERROR
                )
                CheckRow(
                    label = "钥匙核心服务 (:dkservice)",
                    value = when {
                        !base.lynkInstalled -> "未安装领克 App"
                        base.dkServicePid.isNotBlank() -> "PID ${base.dkServicePid} · oom ${base.dkOomScoreAdj ?: "?"}"
                        else -> "未存活"
                    },
                    detail = if (!base.lynkInstalled) {
                        "请先安装并登录官方领克 App，绑定领克 08 蓝牙数字钥匙"
                    } else {
                        "外出态目标 oom_score_adj = -800"
                    },
                    level = when {
                        !base.lynkInstalled -> HealthLevel.WARN
                        base.dkServicePid.isNotBlank() -> HealthLevel.OK
                        isHomeSleep -> HealthLevel.MUTED
                        else -> HealthLevel.ERROR
                    }
                )
                if (colorOs) {
                    CheckRow(
                        label = "Hans 免冻护航",
                        value = frozenText,
                        level = when {
                            isHomeSleep && (base.cgroupFrozen == 1 || (base.cgroupFrozen == null && base.dkServicePid.isBlank())) -> HealthLevel.OK
                            base.scene == GuardScene.OUTSIDE_ACTIVE && base.cgroupFrozen == 0 && base.hansHoldAlive -> HealthLevel.OK
                            else -> HealthLevel.WARN
                        }
                    )
                    CheckRow(
                        label = "Athena 免杀白名单",
                        value = if (base.stageProtectActive) "已保护 · 防 o-kill" else if (isHomeSleep) "在家已释放" else "未保护",
                        level = when {
                            base.stageProtectActive -> HealthLevel.OK
                            isHomeSleep -> HealthLevel.MUTED
                            else -> HealthLevel.ERROR
                        }
                    )
                } else {
                    CheckRow(
                        label = "AOSP 通用保活底座",
                        value = "Doze 白名单 + OOM=-800 + 心跳兜底",
                        detail = "免冻结状态：$aospFrozenText · 无需 Hans Hold，适配所有已 Root 安卓手机",
                        level = when {
                            isHomeSleep -> HealthLevel.MUTED
                            baseOk -> HealthLevel.OK
                            else -> HealthLevel.WARN
                        }
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TintedButton(
                        text = if (isHomeSleep) "临时唤醒并自检" else "一键自检修复",
                        accent = LynkColors.Blue,
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.Build,
                        enabled = controlEnabled,
                        onClick = onRepair
                    )
                    if (!colorOs) {
                        SecondaryButton(
                            text = "领克 App 保活设置",
                            modifier = Modifier.weight(1f),
                            onClick = onOpenLynkSettings
                        )
                    }
                }
            }
        }

        item {
            val netText = base.wifiSsid.ifBlank { "移动网络" }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$netText · 下拉可随时暂停",
                    color = LynkColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "UWB ${uwb.lastRssi ?: "--"}dBm",
                    color = LynkColors.TextMuted,
                    fontSize = 10.5.sp
                )
            }
        }
    }
}

/**
 * btm_acl 三态：active 绿 / tag_set_no_samples 蓝 / unsupported 红。
 * 颜色按语义直接给出，避免把「标签已置但无样本」误判成失败。
 */
@Composable
private fun BtmStatusRow(status: String, logTag: String, probeTag: String) {
    val key = status.trim().lowercase()
    val (text, color, hint) = when (key) {
        "active" -> Triple(
            "active · 已有车辆 RSSI 样本",
            LynkColors.Ok,
            "log.tag.btm_acl=${logTag.ifBlank { "-" }}"
        )
        "tag_set_no_samples" -> Triple(
            "tag_set_no_samples",
            LynkColors.Blue,
            "日志标签已置 D，但尚未采集到 btm_acl 样本，靠近车辆即可"
        )
        else -> Triple(
            "unsupported",
            LynkColors.Error,
            "该 ROM 未开启 btm_acl RSSI 日志，伪UWB 只能依赖通用回退策略"
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("btm_acl 探针", color = LynkColors.TextSecondary, fontSize = 12.5.sp, lineHeight = 17.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                text = hint + "（探针标签 ${probeTag.ifBlank { "-" }}）",
                color = LynkColors.TextMuted,
                fontSize = 10.5.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(Modifier.width(12.dp))
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.End) {
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .size(5.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(color)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = text,
                color = color,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
        }
    }
}

private fun deviceShortName(path: String): String {
    val trimmed = path.trim()
    if (trimmed.isEmpty()) return ""
    return trimmed.substringAfterLast('/').ifBlank { trimmed }
}

@Composable
private fun GuideStepRow(
    index: Int,
    title: String,
    done: Boolean,
    detail: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        if (done) {
            Icon(
                imageVector = Icons.Outlined.CheckCircle,
                contentDescription = "已完成",
                tint = LynkColors.Ok,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(LynkColors.Blue.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = index.toString(),
                    color = LynkColors.Blue,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (done) LynkColors.TextSecondary else LynkColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = if (done) FontWeight.Medium else FontWeight.SemiBold,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = detail,
                color = LynkColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.5.sp
            )
        }
    }
}

private fun estimateDistanceHint(rssi: Int?, ageSec: Long?): String {
    if (rssi == null) return "未检测到近期车钥匙信号"
    val dist = when {
        rssi >= -74 -> "贴门 ≤1.5m"
        rssi >= -81 -> "车旁 1.5~3m"
        rssi >= -85 -> "过渡 3~4.5m"
        rssi >= -92 -> "离车 5~8m"
        else -> "较远 >10m"
    }
    val ageStr = when {
        ageSec == null -> ""
        ageSec <= 5 -> "刚刚"
        ageSec < 60 -> "${ageSec}秒前"
        else -> "${ageSec / 60}分钟前"
    }
    return if (ageStr.isNotEmpty()) "$dist · $ageStr" else dist
}
