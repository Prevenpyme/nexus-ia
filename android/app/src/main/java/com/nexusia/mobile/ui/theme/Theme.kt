package com.nexusia.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object NexusColors {
    val DeepSpace = Color(0xFF070A16)
    val SurfaceDark = Color(0xFF10162B)
    val SurfaceElevated = Color(0xFF18203D)
    val BorderSubtle = Color(0xFF28345E)
    val VioletPrimary = Color(0xFF8B5CF6)
    val VioletBright = Color(0xFFA855F7)
    val ElectricBlue = Color(0xFF38BDF8)
    val ElectricBlueDeep = Color(0xFF2563EB)
    val TextPrimary = Color(0xFFF1F5FF)
    val TextMuted = Color(0xFF94A3C8)
    val SuccessGreen = Color(0xFF22C55E)
    val WarningAmber = Color(0xFFF59E0B)
    val DangerRed = Color(0xFFEF4444)
    val CodeBg = Color(0xFF050812)
}

private val NexusDarkColorScheme = darkColorScheme(
    primary = NexusColors.VioletPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2E1065),
    onPrimaryContainer = Color(0xFFEDE9FE),
    secondary = NexusColors.ElectricBlue,
    onSecondary = Color(0xFF041426),
    secondaryContainer = Color(0xFF0C2D57),
    onSecondaryContainer = Color(0xFFE0F2FE),
    background = NexusColors.DeepSpace,
    onBackground = NexusColors.TextPrimary,
    surface = NexusColors.SurfaceDark,
    onSurface = NexusColors.TextPrimary,
    surfaceVariant = NexusColors.SurfaceElevated,
    onSurfaceVariant = NexusColors.TextMuted,
    outline = NexusColors.BorderSubtle,
    error = NexusColors.DangerRed,
    onError = Color.White,
)

private val NexusTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        letterSpacing = 0.2.sp,
        color = NexusColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        color = NexusColors.TextPrimary,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = NexusColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = NexusColors.TextPrimary,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        color = NexusColors.TextMuted,
    ),
)

@Composable
fun NexusIATheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NexusDarkColorScheme,
        typography = NexusTypography,
        content = content,
    )
}
