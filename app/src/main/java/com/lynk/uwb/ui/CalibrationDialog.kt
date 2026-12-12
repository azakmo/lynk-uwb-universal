package com.lynk.uwb.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.lynk.uwb.data.LynkConfig
import com.lynk.uwb.data.LynkRepository
import com.lynk.uwb.data.calculateCalibratedConfig
import com.lynk.uwb.ui.theme.CheckRow
import com.lynk.uwb.ui.theme.DividerLine
import com.lynk.uwb.ui.theme.HealthLevel
import com.lynk.uwb.ui.theme.LynkColors
import com.lynk.uwb.ui.theme.MiniButton
import com.lynk.uwb.ui.theme.PrimaryButton
import com.lynk.uwb.ui.theme.SecondaryButton
import com.lynk.uwb.ui.theme.TintedButton
import kotlinx.coroutines.launch

/**
 * 1 分钟实车两步 RSSI 标定向导。
 *
 * 步骤 1：贴门采样（0.5~1m）
 * 步骤 2：离车采样（期望闭锁距离，4~6m）
 * 步骤 3：预览 5 项阈值并写入 config.conf
 *
 * 无车/无日志时可直接输入或点 +/- 微调，保证离线也能完成标定。
 */
@Composable
fun CalibrationDialog(
    baseConfig: LynkConfig,
    onDismiss: () -> Unit,
    onApply: (LynkConfig) -> Unit
) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(1) }
    var nearText by remember { mutableStateOf("") }
    var farText by remember { mutableStateOf("") }
    var samplingNear by remember { mutableStateOf(false) }
    var samplingFar by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }

    val near = nearText.trim().toIntOrNull()
    val far = farText.trim().toIntOrNull()
    val pairValid = near != null && far != null && near > far + 4
    val pairDelta: Int? = if (near != null && far != null) near - far else null
    val preview = if (near != null && far != null) {
        calculateCalibratedConfig(baseConfig, near, far)
    } else {
        null
    }

    fun startSample(nearSide: Boolean) {
        if (nearSide) samplingNear = true else samplingFar = true
        hint = "正在采集实时 btm_acl RSSI 样本（3 秒）…"
        scope.launch {
            val result = LynkRepository.sampleRssiWindow(3000L)
            val samples = result.getOrNull().orEmpty()
            // P2-03：至少 2 个有效样本才算采样成功，避免单点噪声直接当成标定值
            if (samples.size >= 2) {
                val median = samples.sorted()[samples.size / 2]
                if (nearSide) nearText = median.toString() else farText = median.toString()
                hint = "已采集 ${samples.size} 个有效样本，中位数 $median dBm"
            } else if (samples.size == 1) {
                hint = "有效样本不足（1/2）：请靠近车辆重试，或手动输入 / 点 +/- 微调"
            } else {
                hint = "3 秒内未采集到车辆 RSSI 样本（92 未运行或未连车），请手动输入或点 +/- 微调"
            }
            if (nearSide) samplingNear = false else samplingFar = false
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = LynkColors.Surface,
            border = BorderStroke(1.dp, LynkColors.BorderStrong),
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 580.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "实车两步 RSSI 标定",
                    color = LynkColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "贴门采样 → 离车采样 → 预览保存，约 1 分钟完成",
                    color = LynkColors.TextMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
                Text(
                    text = "标定只更新 5 项 RSSI 阈值，不会改动自动解 / 闭锁开关",
                    color = LynkColors.Cyan,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "步骤 $step / 3",
                        color = LynkColors.Cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.weight(1f))
                    MiniButton("取消", accent = LynkColors.TextSecondary, onClick = onDismiss)
                }
                DividerLine()

                when (step) {
                    1 -> {
                        Text(
                            text = "请携带手机站在领克 08 主驾门把手旁（约 0.5–1 米）",
                            color = LynkColors.TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Text(
                            text = "保持亮屏并靠近门把手，点击「开始 3 秒采样」；采样结果会自动取中位数。",
                            color = LynkColors.TextMuted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                        RssiEditor(
                            label = "贴门采样 RSSI",
                            value = nearText,
                            sampling = samplingNear,
                            onValueChange = { nearText = sanitizeRssiInput(it) },
                            onMinus = { nearText = adjustRssi(nearText, -1) },
                            onPlus = { nearText = adjustRssi(nearText, 1) },
                            onSample = { startSample(true) }
                        )
                    }

                    2 -> {
                        Text(
                            text = "请走到希望自动闭锁的距离（约 4–6 米）",
                            color = LynkColors.TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Text(
                            text = "建议与步骤 1 的采样点拉开至少 5 dB，点击「开始 3 秒采样」；同样支持手动微调。",
                            color = LynkColors.TextMuted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                        RssiEditor(
                            label = "离车采样 RSSI",
                            value = farText,
                            sampling = samplingFar,
                            onValueChange = { farText = sanitizeRssiInput(it) },
                            onMinus = { farText = adjustRssi(farText, -1) },
                            onPlus = { farText = adjustRssi(farText, 1) },
                            onSample = { startSample(false) }
                        )
                    }

                    else -> {
                        Text(
                            text = "预览并保存",
                            color = LynkColors.TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "预览仅更新 RSSI 阈值，自动解 / 闭锁开关保持原样；输入范围：贴门 -85..-45，离车 -105..-65。",
                            color = LynkColors.TextMuted,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                        if (preview != null) {
                            CheckRow(
                                label = "贴门瞬解（亮屏 1 次）",
                                value = "${preview.unlockRssiInstant} dBm",
                                level = HealthLevel.OK
                            )
                            CheckRow(
                                label = "手持解锁（连 2 次）",
                                value = "${preview.unlockRssiHand} dBm",
                                level = HealthLevel.OK
                            )
                            CheckRow(
                                label = "兜里 / 熄屏解锁",
                                value = "${preview.unlockRssiPocket} dBm",
                                level = HealthLevel.OK
                            )
                            CheckRow(
                                label = "离车闭锁",
                                value = "${preview.lockRssiThreshold} dBm",
                                detail = "已自动压低到安全闭锁线",
                                level = HealthLevel.OK
                            )
                            CheckRow(
                                label = "跃升预判",
                                value = "${preview.unlockEarlyRssi} dBm / +${preview.unlockEarlyDelta} dB",
                                detail = "逼近时提前秒开",
                                level = HealthLevel.OK
                            )
                        }
                        if (pairValid && pairDelta != null) {
                            Text(
                                text = "校验通过：贴门 $near dBm 比离车 $far dBm 高 $pairDelta dB（已按 ≥3 dBm 迟滞收紧）",
                                color = LynkColors.Ok,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp
                            )
                        } else {
                            Text(
                                text = "采样间距不足：贴门值需比离车值高至少 5 dB（near > far + 4），请返回上一步重新拉开距离采样。",
                                color = LynkColors.Error,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }

                if (hint.isNotBlank()) {
                    Text(
                        text = hint,
                        color = LynkColors.TextMuted,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }

                DividerLine()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (step > 1) {
                        SecondaryButton(
                            text = "上一步",
                            modifier = Modifier.weight(1f),
                            onClick = { step -= 1 }
                        )
                    }
                    when (step) {
                        1 -> PrimaryButton(
                            text = "下一步：离车采样",
                            modifier = Modifier.weight(1f),
                            enabled = near != null,
                            onClick = { step = 2 }
                        )

                        2 -> PrimaryButton(
                            text = "预览阈值",
                            modifier = Modifier.weight(1f),
                            enabled = far != null,
                            onClick = { step = 3 }
                        )

                        else -> PrimaryButton(
                            text = "应用并保存",
                            modifier = Modifier.weight(1f),
                            enabled = preview != null && pairValid,
                            onClick = { preview?.let(onApply) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RssiEditor(
    label: String,
    value: String,
    sampling: Boolean,
    onValueChange: (String) -> Unit,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onSample: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label) },
            suffix = { Text("dBm") },
            singleLine = true,
            textStyle = TextStyle(color = LynkColors.TextPrimary, fontSize = 15.sp)
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MiniButton("-1 dB", onClick = onMinus)
            MiniButton("+1 dB", onClick = onPlus)
            Spacer(Modifier.width(2.dp))
            TintedButton(
                text = if (sampling) "采样中…" else "开始 3 秒采样",
                accent = LynkColors.Cyan,
                modifier = Modifier.weight(1f),
                enabled = !sampling,
                onClick = onSample
            )
        }
    }
}

private fun sanitizeRssiInput(raw: String): String =
    raw.filter { it.isDigit() || it == '-' }.take(4)

private fun adjustRssi(text: String, delta: Int): String {
    val current = text.trim().toIntOrNull() ?: -75
    return (current + delta).coerceIn(-100, -30).toString()
}
