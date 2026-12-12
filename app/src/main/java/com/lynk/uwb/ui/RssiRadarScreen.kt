package com.lynk.uwb.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynk.uwb.ui.theme.CardHeader
import com.lynk.uwb.ui.theme.DividerLine
import com.lynk.uwb.ui.theme.GlassCard
import com.lynk.uwb.ui.theme.HealthLevel
import com.lynk.uwb.ui.theme.IconChip
import com.lynk.uwb.ui.theme.LynkColors
import com.lynk.uwb.ui.theme.MetricTile
import com.lynk.uwb.ui.theme.NumericStyle
import com.lynk.uwb.ui.theme.SecondaryButton
import com.lynk.uwb.ui.theme.StatusPill

@Composable
fun RssiRadarScreen(
    state: MainUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit
) {
    DisposableEffect(Unit) {
        onStart()
        onDispose { onStop() }
    }

    val samples = state.rssiSamples
    val latest = samples.lastOrNull()
    val cfg = state.snapshot.config

    val zoneText = when {
        latest == null -> "等待车辆信号"
        latest.rssi >= cfg.unlockRssiInstant -> "贴门秒开区"
        latest.rssi >= cfg.unlockRssiPocket -> "靠近解锁区"
        latest.rssi <= cfg.lockRssiThreshold -> "离车闭锁区"
        else -> "迟滞缓冲区"
    }
    val rssiColor = when {
        latest == null -> LynkColors.TextMuted
        latest.rssi >= cfg.unlockRssiInstant -> LynkColors.Ok
        latest.rssi >= cfg.unlockRssiPocket -> LynkColors.Cyan
        latest.rssi <= cfg.lockRssiThreshold -> LynkColors.Warn
        else -> LynkColors.TextPrimary
    }

    // Canvas 的 draw lambda 不是 composable 上下文，颜色先在此取值
    val cOk = LynkColors.Ok
    val cCyan = LynkColors.Cyan
    val cWarn = LynkColors.Warn
    val cDot = LynkColors.TextPrimary
    val cGrid = LynkColors.Border
    val cChartBg = LynkColors.Bg

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 顶栏：返回 + 标题 + 采样状态
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconChip(
                icon = Icons.AutoMirrored.Outlined.ArrowBack,
                tint = LynkColors.TextPrimary,
                onClick = onBack
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "实时信号",
                    color = LynkColors.TextPrimary,
                    fontSize = 24.sp,
                    lineHeight = 29.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp
                )
                Text("退出本页自动停流 · 0 后台耗电", color = LynkColors.TextMuted, fontSize = 11.sp)
            }
            StatusPill(
                text = if (state.rssiStreaming) "采样中" else "已暂停",
                level = if (state.rssiStreaming) HealthLevel.OK else HealthLevel.WARN
            )
        }

        // 大号实时值
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column {
                    Text("当前蓝牙 RSSI", color = LynkColors.TextMuted, fontSize = 11.sp)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = latest?.rssi?.toString() ?: "--",
                            style = NumericStyle,
                            fontSize = 54.sp,
                            lineHeight = 56.sp,
                            fontWeight = FontWeight.Bold,
                            color = rssiColor
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "dBm",
                            fontSize = 14.sp,
                            color = LynkColors.TextMuted,
                            modifier = Modifier.padding(bottom = 10.dp)
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 6.dp)) {
                    Text(zoneText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = rssiColor)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = latest?.rawTime ?: "--:--:--",
                        style = NumericStyle,
                        fontSize = 11.5.sp,
                        color = LynkColors.TextMuted
                    )
                }
            }
            DividerLine()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile(
                    label = "样本数",
                    value = samples.size.toString(),
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "贴门线",
                    value = "${cfg.unlockRssiInstant}",
                    valueColor = LynkColors.Ok,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "熄屏线",
                    value = "${cfg.unlockRssiPocket}",
                    valueColor = LynkColors.Cyan,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "闭锁线",
                    value = "${cfg.lockRssiThreshold}",
                    valueColor = LynkColors.Warn,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 曲线 + 阈值标线
        GlassCard {
            CardHeader(
                icon = Icons.Outlined.Timeline,
                title = "信号曲线",
                subtitle = "纵轴 −105 ~ −55 dBm，虚线为当前阈值",
                accent = LynkColors.Cyan
            )
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(cChartBg)
            ) {
                val minDbm = -105f
                val maxDbm = -55f
                fun yFor(dbm: Int): Float {
                    val norm = ((dbm.coerceIn(-105, -55) - minDbm) / (maxDbm - minDbm))
                    return size.height * (1f - norm)
                }

                // 背景水平网格
                for (i in 0..4) {
                    val y = size.height * i / 4f
                    drawLine(
                        color = cGrid,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1f
                    )
                }

                val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 9f), 0f)
                // 阈值线：贴门 / 熄屏 / 闭锁
                drawLine(
                    color = cOk.copy(alpha = 0.75f),
                    start = Offset(0f, yFor(cfg.unlockRssiInstant)),
                    end = Offset(size.width, yFor(cfg.unlockRssiInstant)),
                    strokeWidth = 1.5f,
                    pathEffect = dash
                )
                drawLine(
                    color = cCyan.copy(alpha = 0.75f),
                    start = Offset(0f, yFor(cfg.unlockRssiPocket)),
                    end = Offset(size.width, yFor(cfg.unlockRssiPocket)),
                    strokeWidth = 1.5f,
                    pathEffect = dash
                )
                drawLine(
                    color = cWarn.copy(alpha = 0.75f),
                    start = Offset(0f, yFor(cfg.lockRssiThreshold)),
                    end = Offset(size.width, yFor(cfg.lockRssiThreshold)),
                    strokeWidth = 1.5f,
                    pathEffect = dash
                )

                if (samples.size >= 2) {
                    val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
                    val line = Path()
                    val area = Path()
                    samples.forEachIndexed { idx, s ->
                        val x = idx * stepX
                        val y = yFor(s.rssi)
                        if (idx == 0) {
                            line.moveTo(x, y)
                            area.moveTo(x, y)
                        } else {
                            line.lineTo(x, y)
                            area.lineTo(x, y)
                        }
                    }
                    // 曲线下方填充
                    area.lineTo(size.width, size.height)
                    area.lineTo(0f, size.height)
                    area.close()
                    drawPath(path = area, color = cCyan.copy(alpha = 0.12f))
                    drawPath(
                        path = line,
                        color = cCyan,
                        style = Stroke(width = 3f, cap = StrokeCap.Round)
                    )
                    val lastX = (samples.size - 1) * stepX
                    val lastY = yFor(samples.last().rssi)
                    drawCircle(color = cCyan.copy(alpha = 0.28f), radius = 11f, center = Offset(lastX, lastY))
                    drawCircle(color = cDot, radius = 4.5f, center = Offset(lastX, lastY))
                } else {
                    drawLine(
                        color = cDot.copy(alpha = 0.22f),
                        start = Offset(size.width * 0.08f, size.height * 0.5f),
                        end = Offset(size.width * 0.92f, size.height * 0.5f),
                        strokeWidth = 1.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f), 0f)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                LegendDot("贴门秒开 ${cfg.unlockRssiInstant}", LynkColors.Ok)
                LegendDot("熄屏解锁 ${cfg.unlockRssiPocket}", LynkColors.Cyan)
                LegendDot("离车闭锁 ${cfg.lockRssiThreshold}", LynkColors.Warn)
            }
        }

        // 控制
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton(
                text = if (state.rssiStreaming) "暂停采样" else "继续采样",
                modifier = Modifier.weight(1f),
                icon = if (state.rssiStreaming) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                onClick = { if (state.rssiStreaming) onStop() else onStart() }
            )
            SecondaryButton(
                text = "清空曲线",
                modifier = Modifier.weight(1f),
                icon = Icons.Outlined.DeleteOutline,
                enabled = samples.isNotEmpty(),
                onClick = onClear
            )
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "样本仅在页面存活期间采集，不写入磁盘",
                color = LynkColors.TextMuted,
                fontSize = 10.5.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
private fun LegendDot(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(color)
        )
        Spacer(Modifier.width(5.dp))
        Text(text, color = LynkColors.TextSecondary, fontSize = 10.5.sp)
    }
}
