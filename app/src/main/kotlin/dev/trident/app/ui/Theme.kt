package dev.trident.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object T {
    val bg = Color(0xFF060A0F)
    val bgDeep = Color(0xFF04070A)
    val card = Color(0xFF0F1720)
    val cardHi = Color(0xFF14202B)
    val line = Color(0xFF1E2E3C)
    val lineSoft = Color(0xFF16232E)
    val text = Color(0xFFE9F2F9)
    val muted = Color(0xFF7E94A6)
    val mutedDim = Color(0xFF54697A)
    val accent = Color(0xFF33E1C4)   // 主强调：IMU/融合
    val accent2 = Color(0xFFFFB64D)  // 视觉/优化
    val accent3 = Color(0xFF6FB4FF)  // GNSS
    val danger = Color(0xFFFF6B6B)
}

val numStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 13.sp,
    color = T.text,
    letterSpacing = (-0.2).sp
)

private val AppTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 40.sp, color = T.text),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, letterSpacing = 0.5.sp, color = T.text),
    titleMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, color = T.text),
    bodyMedium = TextStyle(fontSize = 13.sp, color = T.muted, lineHeight = 19.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.2.sp, color = T.mutedDim)
)

private val AppColors = darkColorScheme(
    primary = T.accent,
    onPrimary = Color(0xFF00201B),
    secondary = T.accent2,
    background = T.bg,
    onBackground = T.text,
    surface = T.card,
    onSurface = T.text,
    error = T.danger
)

@Composable
fun TridentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors, typography = AppTypography, content = content)
}
