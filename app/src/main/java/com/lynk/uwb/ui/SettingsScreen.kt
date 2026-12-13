package com.lynk.uwb.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynk.uwb.BuildConfig
import com.lynk.uwb.data.EventSource
import com.lynk.uwb.data.GitHubReleaseInfo
import com.lynk.uwb.data.GitHubUpdater
import com.lynk.uwb.data.LogSource
import com.lynk.uwb.data.LynkConfig
import com.lynk.uwb.data.NotifyStyle
import com.lynk.uwb.data.PauseTarget
import com.lynk.uwb.data.ThemeMode
import com.lynk.uwb.data.normalizeThresholds
import kotlinx.coroutines.launch
import com.lynk.uwb.ui.theme.CardHeader
import com.lynk.uwb.ui.theme.CheckRow
import com.lynk.uwb.ui.theme.ChipButton
import com.lynk.uwb.ui.theme.CodeBlock
import com.lynk.uwb.ui.theme.DividerLine
import com.lynk.uwb.ui.theme.GlassCard
import com.lynk.uwb.ui.theme.HealthLevel
import com.lynk.uwb.ui.theme.IconChip
import com.lynk.uwb.ui.theme.LynkColors
import com.lynk.uwb.ui.theme.MiniButton
import com.lynk.uwb.ui.theme.PageHeader
import com.lynk.uwb.ui.theme.PrimaryButton
import com.lynk.uwb.ui.theme.SecondaryButton
import com.lynk.uwb.ui.theme.SliderRow
import com.lynk.uwb.ui.theme.SwitchRow
import com.lynk.uwb.ui.theme.TintedButton
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    state: MainUiState,
    onTogglePause: (PauseTarget, Boolean) -> Unit,
    onSaveConfig: (LynkConfig) -> Unit,
    onSaveSsids: (List<String>) -> Unit,
    onSetNotifyStyle: (NotifyStyle) -> Unit,
    onSetHealthAlert: (Boolean) -> Unit,
    onSetNotifyManual: (Boolean) -> Unit,
    onTestNotify: (EventSource) -> Unit,
    onLoadLog: (LogSource) -> Unit,
    onCopyDiagnostic: () -> Unit,
    onCopyCrash: () -> Unit,
    onClearCrash: () -> Unit,
    themeMode: ThemeMode,
    onSetThemeMode: (ThemeMode) -> Unit,
    bottomPadding: PaddingValues,
    onRefreshProbe: () -> Unit = {},
    onExportDiagnostic: () -> Unit = {},
    onOpenLynkSettings: () -> Unit = {},
    onShowGuide: () -> Unit = {}
) {
    val snap = state.snapshot
    // 草稿独立保存 + dirty 标记：刷新不会覆盖尚未保存的编辑（P1-24 设置页部分）
    var draft by remember { mutableStateOf(snap.config) }
    var dirty by remember { mutableStateOf(false) }
    var thresholdHint by remember { mutableStateOf<String?>(null) }
    var ssidList by remember(snap.homeSsids) { mutableStateOf(snap.homeSsids) }
    var newSsidInput by remember { mutableStateOf("") }
    var showCalibration by remember { mutableStateOf(false) }
    var slidersUnlocked by remember { mutableStateOf(false) }
    var showSliderUnlockDialog by remember { mutableStateOf(false) }

    LaunchedEffect(snap.config) {
        if (!dirty) draft = snap.config
    }

    fun commit(next: LynkConfig) {
        val normalized = normalizeThresholds(next)
        draft = normalized.config.copy(
            // 临时暂停 / 观察模式由独立快捷入口管理，保存设置时不得被旧草稿覆盖
            tempPauseUntil = snap.config.tempPauseUntil
        )
        dirty = true
        thresholdHint = if (normalized.adjusted) {
            "已自动约束：需保持 贴门 > 亮屏 > 熄屏 > 闭锁，且相邻迟滞 ≥ 3 dBm"
        } else {
            null
        }
    }

    val configTrustworthy = !state.isLoading && snap.fetchedAtMs > 0L &&
        snap.errorMessage == null && snap.hasRoot
    val canSaveConfig = !state.isBusy && configTrustworthy

    LaunchedEffect(Unit) {
        if (state.logContent.isBlank()) {
            onLoadLog(state.selectedLogSource)
        }
    }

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
                title = "控制与调参",
                subtitle = "config.conf 与白名单 · 8s 热重载",
                trailing = {
                    IconChip(
                        icon = Icons.Outlined.ContentCopy,
                        label = "诊断",
                        tint = LynkColors.Cyan,
                        onClick = onCopyDiagnostic
                    )
                }
            )
        }

        // 外观（黑白主题）
        item {
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Palette,
                    title = "外观",
                    subtitle = "只换配色，不改布局",
                    pillText = themeMode.label,
                    level = HealthLevel.MUTED,
                    accent = LynkColors.Violet
                )
                DividerLine()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        ChipButton(
                            text = mode.label,
                            selected = themeMode == mode,
                            onClick = { onSetThemeMode(mode) }
                        )
                    }
                }
                Text(
                    text = themeMode.desc,
                    color = LynkColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        // 上次异常
        if (!state.lastCrash.isNullOrBlank()) {
            item {
                GlassCard(accentBorder = LynkColors.Error) {
                    CardHeader(
                        icon = Icons.Outlined.BugReport,
                        title = "上次异常记录",
                        subtitle = "App 崩溃 / 守护异常退出时自动留档",
                        pillText = "需关注",
                        level = HealthLevel.ERROR,
                        accent = LynkColors.Error
                    )
                    CodeBlock(text = state.lastCrash.take(360), maxLines = 8)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniButton("复制异常", accent = LynkColors.Error, onClick = onCopyCrash)
                        MiniButton("清除", accent = LynkColors.TextSecondary, onClick = onClearCrash)
                    }
                }
            }
        }

        // 1. 守护总控
        item {
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Shield,
                    title = "守护总控",
                    subtitle = "关闭等同写入 paused，三守护一起停",
                    pillText = if (snap.base.allPaused) "已暂停" else "运行中",
                    level = if (snap.base.allPaused) HealthLevel.WARN else HealthLevel.OK,
                    accent = LynkColors.Ok
                )
                DividerLine()
                SwitchRow(
                    title = "总守护运行",
                    subtitle = "关闭后不再自动解闭锁，仅保留手动与音量键",
                    checked = !snap.base.allPaused,
                    onCheckedChange = { onTogglePause(PauseTarget.ALL, !it) }
                )
                SwitchRow(
                    title = "伪 UWB 自动解闭锁",
                    subtitle = "洗车或长时间停在车旁时可临时关闭",
                    checked = !snap.uwb.paused,
                    onCheckedChange = { onTogglePause(PauseTarget.UWB, !it) }
                )
                SwitchRow(
                    title = "息屏音量键盲操",
                    subtitle = "音量上长按纯解锁，音量下长按纯闭锁",
                    checked = !snap.volKey.paused,
                    onCheckedChange = { onTogglePause(PauseTarget.VOLKEY, !it) }
                )
            }
        }

        // 2. 参数调优
        item {
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Tune,
                    title = "伪 UWB 与按键参数",
                    subtitle = "/data/adb/lynk_key/config.conf",
                    accent = LynkColors.Blue
                )
                DividerLine()
                TintedButton(
                    text = "实车两步自动标定 RSSI",
                    accent = LynkColors.Cyan,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Outlined.Radar,
                    enabled = !state.isBusy,
                    onClick = { showCalibration = true }
                )
                Text(
                    text = "贴门 3 秒 + 离车 3 秒，自动推算 5 项阈值；无车也可手动输入。",
                    color = LynkColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                DividerLine(Modifier.padding(vertical = 4.dp))
                SwitchRow(
                    title = "靠近自动纯解锁",
                    subtitle = "AUTO_UNLOCK_ENABLE",
                    checked = draft.autoUnlockEnable,
                    onCheckedChange = { commit(draft.copy(autoUnlockEnable = it)) }
                )
                SwitchRow(
                    title = "离开自动纯闭锁",
                    subtitle = "AUTO_LOCK_ENABLE",
                    checked = draft.autoLockEnable,
                    onCheckedChange = { commit(draft.copy(autoLockEnable = it)) }
                )
                SwitchRow(
                    title = "熄屏逼近预判",
                    subtitle = "单步跃升 ≥+${draft.unlockEarlyDelta}dB 且跨过 ${draft.unlockEarlyRssi}dBm 即提前秒开",
                    checked = draft.unlockEarlySlopeEnable,
                    onCheckedChange = { commit(draft.copy(unlockEarlySlopeEnable = it)) }
                )
                SwitchRow(
                    title = "熄屏单次即锁",
                    subtitle = "熄屏跌破闭锁线即锁，亮屏仍连 2 次防毛刺",
                    checked = draft.lockConsecutiveScreenOff == 1,
                    onCheckedChange = { commit(draft.copy(lockConsecutiveScreenOff = if (it) 1 else 2)) }
                )
                SwitchRow(
                    title = "按键需检测连车",
                    subtitle = "REQUIRE_CAR_NEARBY · 未连车防误触",
                    checked = draft.requireCarNearby,
                    onCheckedChange = { commit(draft.copy(requireCarNearby = it)) }
                )
                SwitchRow(
                    title = "息屏音量键盲操开关",
                    subtitle = "VOLKEY_ENABLED · 关闭时 91 守护待机，0 耗电",
                    checked = draft.volKeyEnabled,
                    onCheckedChange = { commit(draft.copy(volKeyEnabled = it)) }
                )
                SwitchRow(
                    title = "在家 Wi-Fi 围栏",
                    subtitle = "HOME_WIFI_FENCE_ENABLED · 命中白名单后进入 0 耗电休眠",
                    checked = draft.homeWifiFenceEnabled,
                    onCheckedChange = { commit(draft.copy(homeWifiFenceEnabled = it)) }
                )
                SwitchRow(
                    title = "观察模式（仅记录不控车）",
                    subtitle = "OBSERVE_ONLY_MODE · 新装模块默认 1，确认环境后再关",
                    checked = draft.observeOnlyMode,
                    onCheckedChange = { commit(draft.copy(observeOnlyMode = it)) }
                )
                SwitchRow(
                    title = "严格车辆 RSSI 绑定",
                    subtitle = "STRICT_CAR_BINDING · 无法确认唯一车辆时 fail-closed，拒绝误用其他设备信号",
                    checked = draft.strictCarBinding,
                    onCheckedChange = { commit(draft.copy(strictCarBinding = it)) }
                )

                DividerLine(Modifier.padding(vertical = 6.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(LynkColors.Surface2)
                        .border(1.dp, LynkColors.Border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (slidersUnlocked) "滑块已解锁（保存后自动重新锁定）" else "滑块已锁定防误触 · 点击任一滑块解锁",
                        color = if (slidersUnlocked) LynkColors.Warn else LynkColors.TextMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    MiniButton(
                        text = if (slidersUnlocked) "重新锁定" else "解锁调整",
                        accent = if (slidersUnlocked) LynkColors.TextSecondary else LynkColors.Blue,
                        onClick = {
                            if (slidersUnlocked) slidersUnlocked = false
                            else showSliderUnlockDialog = true
                        },
                    )
                }

                SliderRow(
                    label = "贴门秒开阈值（亮屏 1 次）",
                    valueText = "${draft.unlockRssiInstant} dBm",
                    value = draft.unlockRssiInstant.toFloat(),
                    range = -85f..-60f,
                    locked = !slidersUnlocked,
                    onLockedTap = { showSliderUnlockDialog = true },
                    onValueChange = { commit(draft.copy(unlockRssiInstant = it.roundToInt())) }
                )
                SliderRow(
                    label = "亮屏靠近阈值（连 2 次）",
                    valueText = "${draft.unlockRssiHand} dBm",
                    value = draft.unlockRssiHand.toFloat(),
                    range = -88f..-64f,
                    locked = !slidersUnlocked,
                    onLockedTap = { showSliderUnlockDialog = true },
                    onValueChange = { commit(draft.copy(unlockRssiHand = it.roundToInt())) }
                )
                SliderRow(
                    label = "熄屏秒开阈值（1 次秒开）",
                    valueText = "${draft.unlockRssiPocket} dBm",
                    value = draft.unlockRssiPocket.toFloat(),
                    range = -90f..-66f,
                    locked = !slidersUnlocked,
                    onLockedTap = { showSliderUnlockDialog = true },
                    onValueChange = { commit(draft.copy(unlockRssiPocket = it.roundToInt())) }
                )
                if (draft.unlockEarlySlopeEnable) {
                    SliderRow(
                        label = "逼近预判门槛（跃升 ≥+${draft.unlockEarlyDelta}dB）",
                        valueText = "${draft.unlockEarlyRssi} dBm",
                        value = draft.unlockEarlyRssi.toFloat(),
                        range = -94f..-72f,
                        locked = !slidersUnlocked,
                        onLockedTap = { showSliderUnlockDialog = true },
                        onValueChange = { commit(draft.copy(unlockEarlyRssi = it.roundToInt())) }
                    )
                }
                SliderRow(
                    label = if (draft.lockConsecutiveScreenOff == 1) "离车闭锁阈值（熄屏 1 次 / 亮屏 2 次）" else "离车闭锁阈值（连 2 次）",
                    valueText = "${draft.lockRssiThreshold} dBm",
                    value = draft.lockRssiThreshold.toFloat(),
                    range = -98f..-76f,
                    locked = !slidersUnlocked,
                    onLockedTap = { showSliderUnlockDialog = true },
                    onValueChange = { commit(draft.copy(lockRssiThreshold = it.roundToInt())) }
                )
                SliderRow(
                    label = "解锁后防误锁保护期",
                    valueText = "${draft.unlockLockGuardSec} 秒",
                    value = draft.unlockLockGuardSec.toFloat(),
                    range = 0f..15f,
                    locked = !slidersUnlocked,
                    onLockedTap = { showSliderUnlockDialog = true },
                    onValueChange = { commit(draft.copy(unlockLockGuardSec = it.roundToInt())) }
                )
                SliderRow(
                    label = "音量键长按时长",
                    valueText = "${draft.volKeyHoldMs} ms",
                    value = draft.volKeyHoldMs.toFloat(),
                    range = 400f..1200f,
                    locked = !slidersUnlocked,
                    onLockedTap = { showSliderUnlockDialog = true },
                    onValueChange = { commit(draft.copy(volKeyHoldMs = (it / 50f).roundToInt() * 50)) }
                )
                SliderRow(
                    label = "到家休眠延迟",
                    valueText = "${draft.homeSleepDelaySec} 秒",
                    value = draft.homeSleepDelaySec.toFloat(),
                    range = 30f..600f,
                    locked = !slidersUnlocked,
                    onLockedTap = { showSliderUnlockDialog = true },
                    onValueChange = { commit(draft.copy(homeSleepDelaySec = (it / 30f).roundToInt() * 30)) }
                )
                SliderRow(
                    label = "闭锁防回弹保护",
                    valueText = "${draft.lockReboundGuardSec} 秒",
                    value = draft.lockReboundGuardSec.toFloat(),
                    range = 0f..30f,
                    locked = !slidersUnlocked,
                    onLockedTap = { showSliderUnlockDialog = true },
                    onValueChange = { commit(draft.copy(lockReboundGuardSec = it.roundToInt())) }
                )

                DividerLine(Modifier.padding(vertical = 4.dp))
                Text(
                    text = "车辆 BLE MAC（可选绑定）",
                    color = LynkColors.TextSecondary,
                    fontSize = 12.5.sp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(LynkColors.Surface2)
                        .border(1.dp, LynkColors.Border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 11.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    BasicTextField(
                        value = draft.carBleMac,
                        onValueChange = { commit(draft.copy(carBleMac = sanitizeMacInput(it))) },
                        singleLine = true,
                        textStyle = TextStyle(color = LynkColors.TextPrimary, fontSize = 12.5.sp),
                        cursorBrush = SolidColor(LynkColors.Blue),
                        decorationBox = { inner ->
                            Box {
                                if (draft.carBleMac.isEmpty()) {
                                    Text(
                                        "留空 = 不绑定；如 AA:BB:CC:DD:EE:FF",
                                        color = LynkColors.TextMuted,
                                        fontSize = 12.sp
                                    )
                                }
                                inner()
                            }
                        }
                    )
                }
                Text(
                    text = "CAR_BLE_MAC：填写后仅接受该车辆 BLE 连接；与 STRICT_CAR_BINDING 叠加生效。",
                    color = LynkColors.TextMuted,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp
                )

                if (thresholdHint != null) {
                    Text(
                        text = thresholdHint ?: "",
                        color = LynkColors.Warn,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
                if (!configTrustworthy && !state.isLoading) {
                    Text(
                        text = "状态不完整（采集超时或缺少结束标记），已禁用保存，避免用默认值覆盖个性配置。",
                        color = LynkColors.Error,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        text = "保存并生效",
                        modifier = Modifier.weight(1f),
                        enabled = canSaveConfig,
                        loading = state.isBusy,
                        onClick = {
                            val normalized = normalizeThresholds(
                                draft.copy(tempPauseUntil = snap.config.tempPauseUntil)
                            )
                            draft = normalized.config
                            dirty = false
                            slidersUnlocked = false
                            onSaveConfig(normalized.config)
                        }
                    )
                    SecondaryButton(
                        text = "推荐预设",
                        enabled = !state.isBusy,
                        onClick = {
                            commit(
                                LynkConfig(
                                    homeSleepDelaySec = draft.homeSleepDelaySec,
                                    autoBtOnOutside = draft.autoBtOnOutside,
                                    autoBtOffAtHome = draft.autoBtOffAtHome,
                                    volKeyHoldMs = draft.volKeyHoldMs,
                                    requireCarNearby = draft.requireCarNearby,
                                    volKeyEnabled = draft.volKeyEnabled,
                                    homeWifiFenceEnabled = draft.homeWifiFenceEnabled,
                                    strictCarBinding = draft.strictCarBinding,
                                    observeOnlyMode = draft.observeOnlyMode,
                                    tempPauseUntil = draft.tempPauseUntil,
                                    lockReboundGuardSec = draft.lockReboundGuardSec,
                                    carBleMac = draft.carBleMac
                                )
                            )
                        }
                    )
                }
            }
        }

        // 3. 在家 Wi-Fi 白名单
        item {
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Wifi,
                    title = "在家 Wi-Fi 白名单",
                    subtitle = "满延迟进入 0 耗电冰封 · 别加车机热点",
                    pillText = "${ssidList.size} 个",
                    level = HealthLevel.MUTED,
                    accent = LynkColors.Cyan
                )

                if (ssidList.isEmpty()) {
                    Text(
                        text = "还没有白名单，可在下方输入或一键加入当前 Wi-Fi",
                        color = LynkColors.TextMuted,
                        fontSize = 11.5.sp
                    )
                }
                ssidList.forEach { ssid ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = ssid,
                            color = LynkColors.TextPrimary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(8.dp))
                        MiniButton("移除", accent = LynkColors.Error) {
                            val next = ssidList.filterNot { it == ssid }
                            ssidList = next
                            onSaveSsids(next)
                        }
                    }
                }

                DividerLine(Modifier.padding(vertical = 4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(LynkColors.Surface2)
                            .border(1.dp, LynkColors.Border, RoundedCornerShape(10.dp))
                            .padding(horizontal = 11.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        BasicTextField(
                            value = newSsidInput,
                            onValueChange = { newSsidInput = it },
                            singleLine = true,
                            textStyle = TextStyle(color = LynkColors.TextPrimary, fontSize = 12.5.sp),
                            cursorBrush = SolidColor(LynkColors.Blue),
                            decorationBox = { inner ->
                                Box {
                                    if (newSsidInput.isEmpty()) {
                                        Text("输入 Wi-Fi 名称", color = LynkColors.TextMuted, fontSize = 12.5.sp)
                                    }
                                    inner()
                                }
                            }
                        )
                    }
                    MiniButton("添加", accent = LynkColors.TextPrimary) {
                        val trimmed = newSsidInput.trim()
                        if (trimmed.isNotEmpty() && trimmed !in ssidList) {
                            val next = ssidList + trimmed
                            ssidList = next
                            newSsidInput = ""
                            onSaveSsids(next)
                        }
                    }
                }
                if (snap.base.wifiSsid.isNotBlank() && snap.base.wifiSsid !in ssidList) {
                    MiniButton("加入当前 Wi-Fi：${snap.base.wifiSsid}", accent = LynkColors.Cyan) {
                        val next = ssidList + snap.base.wifiSsid
                        ssidList = next
                        onSaveSsids(next)
                    }
                }
            }
        }

        // 4. 通知与告警
        item {
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Notifications,
                    title = "通知与异常告警",
                    subtitle = "通知模式决定弹出方式，与守护状态无关",
                    accent = LynkColors.Violet
                )
                DividerLine()
                NotifyStyle.entries.forEach { style ->
                    val selected = state.notifyStyle == style
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSetNotifyStyle(style) }
                            .padding(vertical = 7.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .border(1.5.dp, if (selected) LynkColors.Blue else LynkColors.BorderStrong, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (selected) {
                                Box(Modifier.size(9.dp).clip(CircleShape).background(LynkColors.Blue))
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = style.label,
                                color = if (selected) LynkColors.TextPrimary else LynkColors.TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                            )
                            Text(style.desc, color = LynkColors.TextMuted, fontSize = 11.sp, lineHeight = 15.sp)
                        }
                    }
                }
                DividerLine(Modifier.padding(vertical = 4.dp))
                SwitchRow(
                    title = "守护 / 防杀异常告警",
                    subtitle = "外出护航期间 :dkservice 异常退出或被冻结时推送",
                    checked = state.healthAlertEnabled,
                    onCheckedChange = onSetHealthAlert
                )
                SwitchRow(
                    title = "App 手动控制也发通知",
                    subtitle = "关闭后仅伪 UWB 与音量键盲操弹通知",
                    checked = state.notifyOnManual,
                    onCheckedChange = onSetNotifyManual
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MiniButton("测试伪UWB", accent = LynkColors.BadgeUwb) { onTestNotify(EventSource.UWB) }
                    MiniButton("测试音量键", accent = LynkColors.BadgeVolKey) { onTestNotify(EventSource.VOLKEY) }
                }
            }
        }

        // 5. 设备与诊断
        item {
            val probe = snap.probe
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
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Build,
                    title = "设备与诊断",
                    subtitle = "/data/adb/lynk_key/probe.json · 报告自动脱敏",
                    pillText = if (probe.moduleInstalled) "模块已安装" else "模块未检测到",
                    level = if (probe.moduleInstalled) HealthLevel.OK else HealthLevel.WARN,
                    accent = LynkColors.Blue
                )
                DividerLine()
                val modVerText = when {
                    !probe.moduleInstalled -> "未安装"
                    probe.moduleVersion.isNotBlank() -> probe.moduleVersion
                    else -> "已安装（版本号未知）"
                }
                val modVerMatched = probe.moduleInstalled && probe.matchesAppVersion(BuildConfig.VERSION_NAME)
                val modVerDetail = when {
                    !probe.moduleInstalled -> "请在 KernelSU / APatch / Magisk 中刷入配套模块 ZIP"
                    probe.moduleVersion.isBlank() -> "未读到 module.prop 版本字段"
                    modVerMatched -> "与客户端 v${BuildConfig.VERSION_NAME} 配套"
                    else -> "客户端为 v${BuildConfig.VERSION_NAME}，版本不一致建议同步更新"
                }
                val modVerLevel = when {
                    !probe.moduleInstalled -> HealthLevel.WARN
                    modVerMatched -> HealthLevel.OK
                    else -> HealthLevel.WARN
                }
                CheckRow(
                    label = "Root 模块版本",
                    value = modVerText,
                    detail = modVerDetail,
                    level = modVerLevel
                )
                CheckRow(
                    label = "ROM 阵营",
                    value = romName,
                    detail = probe.romDisplay.ifBlank { "Android ${probe.androidVersion.ifBlank { "-" }}" },
                    level = HealthLevel.OK
                )
                CheckRow(
                    label = "适配模式",
                    value = if (probe.isColorOsAdapter) "ColorOS 满血" else "AOSP 通用",
                    level = HealthLevel.OK
                )
                CheckRow(
                    label = "Root 管理器",
                    value = rootName,
                    detail = "BusyBox：${probe.busyboxPath.ifBlank { "未检测到，自动降级系统命令" }}",
                    level = if (probe.rootType == "unknown") HealthLevel.WARN else HealthLevel.OK
                )
                CheckRow(
                    label = "探针时间",
                    value = probe.probedAt.ifBlank { "尚未探测" },
                    detail = "设备节点 up=${probe.volUpDev.ifBlank { "-" }} down=${probe.volDownDev.ifBlank { "-" }}",
                    level = if (probe.moduleInstalled) HealthLevel.MUTED else HealthLevel.ERROR
                )
                Spacer(Modifier.height(4.dp))
                TintedButton(
                    text = "重新探测设备环境（运行 probe.sh）",
                    accent = LynkColors.Cyan,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Outlined.Refresh,
                    enabled = !state.isBusy && !state.isLoading,
                    onClick = onRefreshProbe
                )
                SecondaryButton(
                    text = "打开领克 App 系统保活设置",
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Outlined.Build,
                    onClick = onOpenLynkSettings
                )
                TintedButton(
                    text = "导出脱敏诊断报告（保存到 Download 并复制）",
                    accent = LynkColors.Blue,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Outlined.ContentCopy,
                    enabled = !state.isBusy,
                    onClick = onExportDiagnostic
                )
            }
        }

        // 6. 日志与诊断
        item {
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Description,
                    title = "守护日志",
                    subtitle = "读取 /data/adb/lynk_key/*.log 尾部",
                    accent = LynkColors.TextSecondary,
                    trailing = {
                        IconChip(
                            icon = Icons.Outlined.Refresh,
                            loading = state.logLoading,
                            onClick = { onLoadLog(state.selectedLogSource) }
                        )
                    }
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LogSource.entries.forEach { src ->
                        ChipButton(
                            text = src.label,
                            selected = state.selectedLogSource == src,
                            onClick = { onLoadLog(src) }
                        )
                    }
                }
                CodeBlock(
                    text = if (state.logLoading) "正在读取日志…" else state.logContent.takeLast(3500),
                    maxLines = 16
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TintedButton(
                        text = "复制诊断报告",
                        accent = LynkColors.Blue,
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.ContentCopy,
                        onClick = onCopyDiagnostic
                    )
                    SecondaryButton(
                        text = "查看上手指引",
                        modifier = Modifier.weight(1f),
                        onClick = onShowGuide
                    )
                }
            }
        }

        // 7. 关于与作者署名
        item {
            GlassCard {
                CardHeader(
                    icon = Icons.Outlined.Info,
                    title = "关于",
                    subtitle = "领克 08 通用版蓝牙数字钥匙套件",
                    pillText = "v${BuildConfig.VERSION_NAME}",
                    level = HealthLevel.MUTED,
                    accent = LynkColors.TextSecondary
                )
                DividerLine()
                CheckRow(
                    label = "Root 模块",
                    value = if (snap.probe.moduleInstalled) {
                        snap.probe.moduleVersion.ifBlank { "已安装" }
                    } else {
                        "未检测到"
                    },
                    detail = if (snap.probe.moduleInstalled && snap.probe.moduleVersion.isNotBlank() && !snap.probe.matchesAppVersion(BuildConfig.VERSION_NAME)) {
                        "与客户端 v${BuildConfig.VERSION_NAME} 不一致"
                    } else null,
                    level = when {
                        !snap.probe.moduleInstalled -> HealthLevel.WARN
                        snap.probe.matchesAppVersion(BuildConfig.VERSION_NAME) -> HealthLevel.OK
                        else -> HealthLevel.WARN
                    }
                )
                CheckRow(
                    label = "作者",
                    value = "mito",
                    level = HealthLevel.OK
                )
                CheckRow(
                    label = "适用车型",
                    value = "领克 08（全系已 Root Android）",
                    level = HealthLevel.MUTED
                )
                CheckRow(
                    label = "运行方式",
                    value = "本地离线 · 诊断自动脱敏",
                    level = HealthLevel.MUTED
                )
                CheckRow(
                    label = "更新仓库",
                    value = "${GitHubUpdater.REPO_OWNER}/${GitHubUpdater.REPO_NAME}",
                    level = HealthLevel.MUTED
                )
                Spacer(Modifier.height(6.dp))
                val ctx = LocalContext.current
                val updateScope = rememberCoroutineScope()
                var showUpdateDialog by remember { mutableStateOf(false) }
                var checkingUpdate by remember { mutableStateOf(false) }
                var updateRelease by remember { mutableStateOf<GitHubReleaseInfo?>(null) }
                var updateError by remember { mutableStateOf<String?>(null) }
                var downloading by remember { mutableStateOf(false) }
                var downloadPct by remember { mutableStateOf(0) }
                var downloadStatus by remember { mutableStateOf<String?>(null) }

                fun triggerCheckUpdate() {
                    showUpdateDialog = true
                    checkingUpdate = true
                    updateError = null
                    downloadStatus = null
                    updateScope.launch {
                        GitHubUpdater.checkLatestRelease()
                            .onSuccess { info ->
                                updateRelease = info
                                checkingUpdate = false
                            }
                            .onFailure { err ->
                                updateRelease = null
                                updateError = err.message ?: "网络连接失败，请检查网络或代理"
                                checkingUpdate = false
                            }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrimaryButton(
                        text = if (checkingUpdate) "检查中..." else "检查 GitHub 更新",
                        modifier = Modifier.weight(1.2f),
                        enabled = !checkingUpdate,
                        onClick = { triggerCheckUpdate() },
                    )
                    SecondaryButton(
                        text = "GitHub 仓库",
                        modifier = Modifier.weight(0.9f),
                        onClick = {
                            runCatching {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GitHubUpdater.RELEASES_URL)))
                            }
                        },
                    )
                }

                if (showUpdateDialog) {
                    AlertDialog(
                        onDismissRequest = { if (!downloading) showUpdateDialog = false },
                        containerColor = LynkColors.Surface,
                        titleContentColor = LynkColors.TextPrimary,
                        textContentColor = LynkColors.TextSecondary,
                        title = {
                            Text(
                                text = when {
                                    checkingUpdate -> "正在检查更新..."
                                    updateError != null -> "检查更新失败"
                                    updateRelease == null -> "暂未发现新版本"
                                    GitHubUpdater.isNewerVersion(updateRelease!!.tagName, BuildConfig.VERSION_NAME) ->
                                        "发现新版本 ${updateRelease!!.tagName}"
                                    else -> "当前已是最新版 (${updateRelease!!.tagName})"
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        text = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "当前客户端 v${BuildConfig.VERSION_NAME} · 模块 ${snap.probe.moduleVersion.ifBlank { "未知" }}",
                                    fontSize = 12.sp,
                                    color = LynkColors.TextMuted,
                                )
                                when {
                                    checkingUpdate -> {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        Text("正在连接 GitHub 获取最新版本地址...", fontSize = 13.sp)
                                    }
                                    updateError != null -> {
                                        Text(updateError!!, fontSize = 13.sp, color = LynkColors.Error)
                                    }
                                    updateRelease == null -> {
                                        Text(
                                            "仓库 ${GitHubUpdater.REPO_OWNER}/${GitHubUpdater.REPO_NAME} 尚未发布正式 Release，可点击下方按钮打开 GitHub 仓库查看。",
                                            fontSize = 13.sp,
                                            lineHeight = 19.sp,
                                        )
                                    }
                                    else -> {
                                        val rel = updateRelease!!
                                        if (rel.body.isNotBlank()) {
                                            Text(
                                                text = rel.body.take(600),
                                                fontSize = 12.5.sp,
                                                lineHeight = 18.sp,
                                                color = LynkColors.TextSecondary,
                                            )
                                        }
                                        if (downloading) {
                                            LinearProgressIndicator(
                                                progress = { (downloadPct / 100f).coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                        downloadStatus?.let { msg ->
                                            Text(
                                                text = msg,
                                                fontSize = 12.sp,
                                                color = if (msg.contains("失败")) LynkColors.Error else LynkColors.Ok,
                                                lineHeight = 17.sp,
                                            )
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        rel.apkAsset?.let { apk ->
                                            PrimaryButton(
                                                text = if (downloading) "下载中 $downloadPct%" else "一键下载并安装 APK (${apk.name})",
                                                modifier = Modifier.fillMaxWidth(),
                                                enabled = !downloading,
                                                onClick = {
                                                    downloading = true
                                                    downloadPct = 0
                                                    downloadStatus = "正在从 GitHub 下载客户端..."
                                                    updateScope.launch {
                                                        GitHubUpdater.downloadAssetToDownloads(ctx.cacheDir, apk) { pct ->
                                                            downloadPct = pct
                                                        }.onSuccess { savedPath ->
                                                            downloadStatus = "下载完成，正在通过 Root 覆盖安装..."
                                                            GitHubUpdater.installApkViaRoot(savedPath)
                                                                .onSuccess {
                                                                    downloadStatus = "已安装完成（$savedPath）"
                                                                }
                                                                .onFailure { err ->
                                                                    downloadStatus = "已保存至 $savedPath，静默安装失败：${err.message}"
                                                                }
                                                        }.onFailure { err ->
                                                            downloadStatus = "下载失败：${err.message}"
                                                        }
                                                        downloading = false
                                                    }
                                                },
                                            )
                                        }
                                        rel.moduleZipAsset?.let { zip ->
                                            SecondaryButton(
                                                text = "下载 Root 模块 ZIP (${zip.name})",
                                                modifier = Modifier.fillMaxWidth(),
                                                enabled = !downloading,
                                                onClick = {
                                                    downloading = true
                                                    downloadPct = 0
                                                    downloadStatus = "正在从 GitHub 下载 Root 模块..."
                                                    updateScope.launch {
                                                        GitHubUpdater.downloadAssetToDownloads(ctx.cacheDir, zip) { pct ->
                                                            downloadPct = pct
                                                        }.onSuccess { savedPath ->
                                                            downloadStatus = "模块已下载至 $savedPath，请打开 KernelSU/Magisk 刷入并重启"
                                                        }.onFailure { err ->
                                                            downloadStatus = "下载失败：${err.message}"
                                                        }
                                                        downloading = false
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    val url = updateRelease?.htmlUrl ?: GitHubUpdater.RELEASES_URL
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                }
                            ) {
                                Text("打开网页", color = LynkColors.Blue, fontWeight = FontWeight.SemiBold)
                            }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !downloading,
                                onClick = { showUpdateDialog = false }
                            ) {
                                Text("关闭", color = LynkColors.TextSecondary)
                            }
                        },
                    )
                }
            }
        }
    }

    if (showCalibration) {
        CalibrationDialog(
            baseConfig = draft,
            onDismiss = { showCalibration = false },
            onApply = { calibrated ->
                val normalized = normalizeThresholds(
                    calibrated.copy(tempPauseUntil = snap.config.tempPauseUntil)
                )
                draft = normalized.config
                dirty = false
                slidersUnlocked = false
                onSaveConfig(normalized.config)
                showCalibration = false
            }
        )
    }

    if (showSliderUnlockDialog) {
        AlertDialog(
            onDismissRequest = { showSliderUnlockDialog = false },
            containerColor = LynkColors.Surface,
            titleContentColor = LynkColors.TextPrimary,
            textContentColor = LynkColors.TextSecondary,
            title = {
                Text(
                    text = "是否调整参数？",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "参数滑块默认处于锁定状态以防止浏览页面时误触。确认解锁后即可拖动调整，点击「保存并生效」后会自动重新锁定。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        slidersUnlocked = true
                        showSliderUnlockDialog = false
                    }
                ) {
                    Text("确认调整", color = LynkColors.Blue, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSliderUnlockDialog = false }) {
                    Text("取消", color = LynkColors.TextSecondary)
                }
            },
        )
    }
}

/** MAC 输入清洗：仅保留十六进制与 :/- ，最长 17 字符。 */
private fun sanitizeMacInput(raw: String): String =
    raw.uppercase(Locale.US)
        .filter { it.isDigit() || it in "ABCDEF" || it == ':' || it == '-' }
        .take(17)
