package com.local.bambi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R

/*
 * 设计令牌 v5
 *
 * 主题是我们自己的：色情可爱 —— 腮红粉底、泡泡糖主色、饱满圆角。
 * 从 Obedience 学的是「柔和」的手法，不是它的红黑金：
 *   1. 层次靠色阶 + 大留白，不靠边框。硬描边会让界面显得干、显得"工具"
 *   2. 圆角给足（卡片 22 / 控件 16 / 胶囊全圆），形状饱满才可爱
 *   3. 主色只承担"指路"，不铺大块
 *   4. 字体统一 Figtree（SIL OFL 开源，可合法内置）
 */

// ---------------- 字体 ----------------

val Figtree = FontFamily(
    Font(R.font.figtree_light, FontWeight.Light),
    Font(R.font.figtree_regular, FontWeight.Normal),
    Font(R.font.figtree_medium, FontWeight.Medium),
    Font(R.font.figtree_semibold, FontWeight.SemiBold),
    Font(R.font.figtree_bold, FontWeight.Bold),
)

// ---------------- 颜色 ----------------

private val LightScheme = lightColorScheme(
    primary = Color(0xFFFF4D94),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE0EC),
    onPrimaryContainer = Color(0xFF5A0A2C),
    secondary = Color(0xFFC77DB0),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFAE6F4),
    onSecondaryContainer = Color(0xFF3C1130),
    tertiary = Color(0xFFFF8FB0),
    onTertiary = Color(0xFF4A0A22),
    tertiaryContainer = Color(0xFFFFE6EF),
    onTertiaryContainer = Color(0xFF4A0A22),
    // 底色是腮红粉，卡片是纯白 —— 层次来自这一点点暖色差，不用边框
    background = Color(0xFFFFF5F8),
    onBackground = Color(0xFF2E1520),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF2E1520),
    surfaceVariant = Color(0xFFFDEBF2),
    onSurfaceVariant = Color(0xFF8A6273),
    outline = Color(0xFFC9A0B0),
    outlineVariant = Color(0xFFF7D6E2),
    error = Color(0xFFD6336C),
    onError = Color.White,
    errorContainer = Color(0xFFFFE0E8),
    onErrorContainer = Color(0xFF5A0A22),
    scrim = Color(0x8C2E1520),
    surfaceDim = Color(0xFFFBEAF0),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFAFC),
    surfaceContainer = Color(0xFFFDEFF5),
    surfaceContainerHigh = Color(0xFFFBE8F0),
    surfaceContainerHighest = Color(0xFFF8E0EA),
    inverseSurface = Color(0xFF3A2230),
    inverseOnSurface = Color(0xFFFDEFF5),
    inversePrimary = Color(0xFFFF8FB0),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFFF7EB6),
    onPrimary = Color(0xFF4A0F2A),
    primaryContainer = Color(0xFF4A1730),
    onPrimaryContainer = Color(0xFFFFD9E8),
    secondary = Color(0xFFD9A6C8),
    onSecondary = Color(0xFF3A1B2E),
    secondaryContainer = Color(0xFF3E2236),
    onSecondaryContainer = Color(0xFFF5DEEB),
    tertiary = Color(0xFFFFB3CE),
    onTertiary = Color(0xFF4A0A22),
    tertiaryContainer = Color(0xFF4A1B2E),
    onTertiaryContainer = Color(0xFFFFDCE9),
    background = Color(0xFF170E13),
    onBackground = Color(0xFFF7E6EE),
    surface = Color(0xFF211620),
    onSurface = Color(0xFFF7E6EE),
    surfaceVariant = Color(0xFF2C1D28),
    onSurfaceVariant = Color(0xFFC9A3B4),
    outline = Color(0xFF8A6273),
    outlineVariant = Color(0xFF3D2A38),
    error = Color(0xFFFF8FB0),
    onError = Color(0xFF4A0A22),
    errorContainer = Color(0xFF4A1B2E),
    onErrorContainer = Color(0xFFFFDCE9),
    scrim = Color(0x99000000),
    surfaceDim = Color(0xFF170E13),
    surfaceBright = Color(0xFF3A2230),
    surfaceContainerLowest = Color(0xFF120A0F),
    surfaceContainerLow = Color(0xFF1D131B),
    surfaceContainer = Color(0xFF241721),
    surfaceContainerHigh = Color(0xFF2E1E2A),
    surfaceContainerHighest = Color(0xFF382534),
    inverseSurface = Color(0xFFF7E6EE),
    inverseOnSurface = Color(0xFF241721),
    inversePrimary = Color(0xFFFF4D94),
)

// ---------------- 排版 ----------------
// 全部走 Figtree。字重比常规 App 稍轻，圆润一点更可爱。

private fun figtree(
    size: Int,
    lineHeight: Int,
    weight: FontWeight,
    tracking: Double = 0.0,
) = TextStyle(
    fontFamily = Figtree,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    fontWeight = weight,
    letterSpacing = tracking.sp,
)

private val Typography = Typography(
    displaySmall = figtree(36, 42, FontWeight.Bold, -0.8),
    titleLarge = figtree(23, 29, FontWeight.SemiBold, -0.3),
    titleMedium = figtree(19, 26, FontWeight.SemiBold, -0.2),
    titleSmall = figtree(16, 23, FontWeight.Medium),
    bodyLarge = figtree(15, 24, FontWeight.Normal),
    bodyMedium = figtree(15, 24, FontWeight.Normal),
    bodySmall = figtree(13, 21, FontWeight.Normal),
    labelLarge = figtree(14, 18, FontWeight.Medium, 0.2),
    labelMedium = figtree(13, 17, FontWeight.Medium, 0.3),
    labelSmall = figtree(12, 16, FontWeight.Medium, 0.4),
)

// ---------------- 形状 ----------------
// 圆角给足才有"饱满"感：卡片 22 / 控件 16 / 小元素 12 / 胶囊全圆

private val Shapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun BambiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = Typography,
        shapes = Shapes,
        content = content,
    )
}
