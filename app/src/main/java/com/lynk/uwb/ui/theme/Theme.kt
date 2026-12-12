package com.lynk.uwb.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.lynk.uwb.data.ThemeMode

/**
 * 领克uwb 设计系统 v3（钛黑 / 钛白 双主题）
 *
 * 原则：
 * 1. 两种主题共用同一套语义槽位，只换色值，不改布局与字号。
 * 2. 深色：纯黑底 + 单色卡片；浅色：分组灰底 + 纯白卡片。
 * 3. 语义色只表达状态（正常/警告/异常），浅色下自动降饱和以保证白底可读。
 * 4. 层级只靠字号、字色与留白区分，卡片内部不再套多层面板。
 */
data class LynkPalette(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val surface3: Color,
    val border: Color,
    val borderStrong: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val textInverse: Color,
    val blue: Color,
    val cyan: Color,
    val violet: Color,
    val ok: Color,
    val warn: Color,
    val error: Color,
)

val DarkPalette = LynkPalette(
    isDark = true,
    bg = Color(0xFF000000),
    surface = Color(0xFF141416),
    surface2 = Color(0xFF1C1C1E),
    surface3 = Color(0xFF26262A),
    border = Color(0x14FFFFFF),
    borderStrong = Color(0x26FFFFFF),
    textPrimary = Color(0xFFF5F5F7),
    textSecondary = Color(0xFFA1A1A6),
    textMuted = Color(0xFF6E6E73),
    textInverse = Color(0xFF0A0A0C),
    blue = Color(0xFF0A84FF),
    cyan = Color(0xFF64D2FF),
    violet = Color(0xFFBF5AF2),
    ok = Color(0xFF30D158),
    warn = Color(0xFFFF9F0A),
    error = Color(0xFFFF453A),
)

val LightPalette = LynkPalette(
    isDark = false,
    bg = Color(0xFFF2F2F7),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFF2F2F7),
    surface3 = Color(0xFFE6E6EB),
    border = Color(0x14000000),
    borderStrong = Color(0x26000000),
    textPrimary = Color(0xFF111114),
    textSecondary = Color(0xFF6B6B71),
    textMuted = Color(0xFF98989E),
    textInverse = Color(0xFFFFFFFF),
    blue = Color(0xFF007AFF),
    cyan = Color(0xFF00819E),
    violet = Color(0xFFA03FCF),
    ok = Color(0xFF17A34A),
    warn = Color(0xFFB26A00),
    error = Color(0xFFD70015),
)

val LocalLynkPalette = staticCompositionLocalOf { DarkPalette }

/** 主题色槽。用法与旧版一致（LynkColors.Xxx），但会随黑白主题切换。 */
object LynkColors {
    val Bg: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.bg

    val Surface: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.surface

    val Surface2: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.surface2

    val Surface3: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.surface3

    val Border: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.border

    val BorderStrong: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.borderStrong

    val TextPrimary: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.textPrimary

    val TextSecondary: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.textSecondary

    val TextMuted: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.textMuted

    val TextInverse: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.textInverse

    val Blue: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.blue

    val Cyan: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.cyan

    val Violet: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.violet

    val Ok: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.ok

    val Warn: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.warn

    val Error: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.error

    // 事件来源标识
    val BadgeUwb: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.ok

    val BadgeVolKey: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.cyan

    val BadgeManual: Color
        @Composable @ReadOnlyComposable get() = LocalLynkPalette.current.violet

    // 兼容旧命名
    val BgDeep: Color
        @Composable @ReadOnlyComposable get() = Bg
    val BgMid: Color
        @Composable @ReadOnlyComposable get() = Surface
    val GlassTop: Color
        @Composable @ReadOnlyComposable get() = Surface
    val GlassBottom: Color
        @Composable @ReadOnlyComposable get() = Surface2
    val GlassRim: Color
        @Composable @ReadOnlyComposable get() = Border
    val GlassSubtle: Color
        @Composable @ReadOnlyComposable get() = Surface2
    val AuroraTeal: Color
        @Composable @ReadOnlyComposable get() = TextPrimary
    val AuroraCyan: Color
        @Composable @ReadOnlyComposable get() = Blue
    val AuroraIndigo: Color
        @Composable @ReadOnlyComposable get() = Cyan
    val AuroraViolet: Color
        @Composable @ReadOnlyComposable get() = Violet
}

@Composable
fun lynkPalette(): LynkPalette = LocalLynkPalette.current

/** 解析「跟随系统 / 白天 / 夜间」到实际是否为深色。 */
@Composable
@ReadOnlyComposable
fun resolveLynkDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

private fun materialScheme(p: LynkPalette) = if (p.isDark) {
    darkColorScheme(
        primary = p.textPrimary,
        onPrimary = p.textInverse,
        secondary = p.blue,
        onSecondary = Color.White,
        tertiary = p.cyan,
        background = p.bg,
        onBackground = p.textPrimary,
        surface = p.surface,
        onSurface = p.textPrimary,
        surfaceVariant = p.surface2,
        onSurfaceVariant = p.textSecondary,
        outline = p.border,
        error = p.error,
    )
} else {
    lightColorScheme(
        primary = p.textPrimary,
        onPrimary = p.textInverse,
        secondary = p.blue,
        onSecondary = Color.White,
        tertiary = p.cyan,
        background = p.bg,
        onBackground = p.textPrimary,
        surface = p.surface,
        onSurface = p.textPrimary,
        surfaceVariant = p.surface2,
        onSurfaceVariant = p.textSecondary,
        outline = p.border,
        error = p.error,
    )
}

val TitleFontFamily = FontFamily.SansSerif
val NumericFontFamily = FontFamily.SansSerif

/** 数字等宽显示，避免 RSSI / 计时数字跳动时左右抖动。 */
val NumericStyle = TextStyle(
    fontFamily = NumericFontFamily,
    fontFeatureSettings = "tnum",
    letterSpacing = (-0.4).sp,
)

/** 字体层级不含颜色：颜色一律由组件按当前调色板显式指定，切主题时不用重建排版。 */
val LynkTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = TitleFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = TitleFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
    ),
)

@Composable
fun LynkUwbTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = resolveLynkDark(mode)
    val palette = if (dark) DarkPalette else LightPalette
    CompositionLocalProvider(LocalLynkPalette provides palette) {
        MaterialTheme(
            colorScheme = materialScheme(palette),
            typography = LynkTypography,
            content = content,
        )
    }
}
