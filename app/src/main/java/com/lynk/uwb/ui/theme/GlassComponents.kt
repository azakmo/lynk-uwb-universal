package com.lynk.uwb.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ------------------------------------------------------------------ *
 * 领克uwb UI Kit v2
 * 纯色钛黑：无渐变、无高光、无玻璃叠层；卡片 + 细边框 + 语义状态灯。
 * ------------------------------------------------------------------ */

@Composable
fun AuroraBackground(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize().background(LynkColors.Bg))
}

/** 标准内容卡片。accentBorder 只在需要表达"这条有问题"时使用。 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    accentBorder: Color? = null,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = LynkColors.Surface,
        border = BorderStroke(1.dp, accentBorder?.copy(alpha = 0.55f) ?: LynkColors.Border),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

/** 页面顶部：大标题 + 灰色副标题 + 右侧图标/状态操作。 */
@Composable
fun PageHeader(
    title: String,
    subtitle: String,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = LynkColors.TextPrimary,
                fontFamily = TitleFontFamily,
                fontSize = 26.sp,
                lineHeight = 31.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp,
            )
            Spacer(Modifier.height(2.dp))
            Text(text = subtitle, color = LynkColors.TextMuted, fontSize = 11.5.sp, lineHeight = 15.sp)
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                content = trailing,
            )
        }
    }
}

/** 顶栏图标按钮（可带文字），统一 36dp 高度、12dp 圆角。 */
@Composable
fun IconChip(
    icon: ImageVector,
    label: String? = null,
    tint: Color = LynkColors.TextPrimary,
    loading: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(LynkColors.Surface2)
            .border(1.dp, LynkColors.Border, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (label == null) 9.dp else 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = tint,
            )
        } else {
            Icon(icon, contentDescription = label ?: "操作", tint = tint, modifier = Modifier.size(16.dp))
        }
        if (label != null) {
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                color = LynkColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

enum class HealthLevel { OK, WARN, ERROR, MUTED }

@Composable
@ReadOnlyComposable
fun HealthLevel.toColor(): Color = when (this) {
    HealthLevel.OK -> LynkColors.Ok
    HealthLevel.WARN -> LynkColors.Warn
    HealthLevel.ERROR -> LynkColors.Error
    HealthLevel.MUTED -> LynkColors.TextMuted
}

/** 状态胶囊：只有小圆点 + 文字，不再是发光的渐变胶囊。 */
@Composable
fun StatusPill(text: String, level: HealthLevel, modifier: Modifier = Modifier) {
    val color = level.toColor()
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.22f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = color,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun SourceBadge(label: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 检查项：左标签（可带说明），右数值 + 状态点。 */
@Composable
fun CheckRow(
    label: String,
    value: String,
    level: HealthLevel = HealthLevel.OK,
    detail: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = LynkColors.TextSecondary, fontSize = 12.5.sp, lineHeight = 17.sp)
            if (!detail.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(detail, color = LynkColors.TextMuted, fontSize = 10.5.sp, lineHeight = 15.sp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.End) {
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(level.toColor())
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = value,
                style = NumericStyle,
                color = LynkColors.TextPrimary,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SectionTitle(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(top = 6.dp, bottom = 0.dp)) {
        Text(title, color = LynkColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(subtitle, color = LynkColors.TextMuted, fontSize = 11.5.sp, lineHeight = 15.sp)
        }
    }
}

/** 卡片内的分节标题：图标方块 + 标题 + （状态胶囊 + 副标题）同排，右侧可挂开关。 */
@Composable
fun CardHeader(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    pillText: String? = null,
    level: HealthLevel = HealthLevel.MUTED,
    accent: Color = LynkColors.TextSecondary,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(LynkColors.Surface2),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = title, tint = accent, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                color = LynkColors.TextPrimary,
                fontSize = 14.5.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (pillText != null || !subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (pillText != null) {
                        StatusPill(text = pillText, level = level)
                        Spacer(Modifier.width(6.dp))
                    }
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            subtitle,
                            color = LynkColors.TextMuted,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

/** 卡片内的指标小块。 */
@Composable
fun MetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = LynkColors.TextPrimary,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(LynkColors.Surface2)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, color = LynkColors.TextMuted, fontSize = 10.5.sp, maxLines = 1)
        Text(
            text = value,
            style = NumericStyle,
            color = valueColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 主操作：白底黑字，一个页面只出现一次重点动作。 */
@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .height(46.dp)
            .clip(shape)
            .background(if (enabled) LynkColors.TextPrimary else LynkColors.Surface3)
            .clickable(enabled = enabled && !loading, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = if (enabled) LynkColors.TextInverse else LynkColors.TextMuted
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = fg)
        } else if (icon != null) {
            Icon(icon, contentDescription = text, tint = fg, modifier = Modifier.size(18.dp))
        }
        if (loading || icon != null) Spacer(Modifier.width(8.dp))
        Text(text, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

/** 次操作：描边透明底。 */
@Composable
fun SecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .height(46.dp)
            .clip(shape)
            .border(1.dp, LynkColors.BorderStrong, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = if (enabled) LynkColors.TextPrimary else LynkColors.TextMuted
        if (icon != null) {
            Icon(icon, contentDescription = text, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}

/** 语义操作：底色取状态色 12%，只有修复/告警这类动作才用。 */
@Composable
fun TintedButton(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val alpha = if (enabled) 1f else 0.45f
    Row(
        modifier = modifier
            .height(46.dp)
            .clip(shape)
            .background(accent.copy(alpha = 0.12f * alpha))
            .border(1.dp, accent.copy(alpha = 0.30f * alpha), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = text, tint = accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

/** 行内小按钮（增删类动作），高度 32dp，不抢主操作视觉。 */
@Composable
fun MiniButton(
    text: String,
    modifier: Modifier = Modifier,
    accent: Color = LynkColors.TextSecondary,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(shape)
            .background(accent.copy(alpha = 0.10f))
            .border(1.dp, accent.copy(alpha = 0.22f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (enabled) accent else LynkColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 开关行：标题 + 说明 + 右侧开关。 */
@Composable
fun SwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                color = if (enabled) LynkColors.TextPrimary else LynkColors.TextMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 18.sp,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = LynkColors.TextMuted, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = LynkColors.Ok,
                uncheckedThumbColor = LynkColors.TextSecondary,
                uncheckedTrackColor = LynkColors.Surface3,
                uncheckedBorderColor = LynkColors.BorderStrong,
            ),
        )
    }
}

/** 筛选胶囊：选中 = 白底黑字（iOS 分段控件观感），未选中 = 透明描边。 */
@Composable
fun ChipButton(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) LynkColors.TextPrimary else Color.Transparent)
            .then(if (selected) Modifier else Modifier.border(1.dp, LynkColors.BorderStrong, RoundedCornerShape(10.dp)))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            text = text,
            color = if (selected) LynkColors.TextInverse else LynkColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun DividerLine(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(LynkColors.Border))
}

@Composable
fun EmptyPanel(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = title, tint = LynkColors.TextMuted, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(10.dp))
        Text(title, color = LynkColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Text(
            text = message,
            color = LynkColors.TextMuted,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** 等宽文本块（日志 / 异常堆栈）。 */
@Composable
fun CodeBlock(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 16,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(LynkColors.Bg)
            .border(1.dp, LynkColors.Border, RoundedCornerShape(12.dp))
            .padding(10.dp),
    ) {
        Text(
            text = text,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = LynkColors.TextSecondary,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 滑块行：左标签、右数值、下方滑轨。locked=true 时禁用拖动，点击触发 onLockedTap 弹窗确认防误触。 */
@Composable
fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = LynkColors.Blue,
    locked: Boolean = false,
    onLockedTap: (() -> Unit)? = null,
) {
    Column(modifier = modifier.padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                color = LynkColors.TextSecondary,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = valueText,
                style = NumericStyle,
                color = LynkColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.5.sp,
            )
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            Slider(
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = { if (!locked) onValueChange(it) },
                enabled = !locked,
                valueRange = range,
                colors = SliderDefaults.colors(
                    thumbColor = LynkColors.TextPrimary,
                    activeTrackColor = accent,
                    inactiveTrackColor = LynkColors.Surface3,
                    disabledThumbColor = LynkColors.TextSecondary,
                    disabledActiveTrackColor = accent.copy(alpha = 0.45f),
                    disabledInactiveTrackColor = LynkColors.Surface3.copy(alpha = 0.7f),
                ),
            )
            if (locked && onLockedTap != null) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(onClick = onLockedTap),
                )
            }
        }
    }
}
