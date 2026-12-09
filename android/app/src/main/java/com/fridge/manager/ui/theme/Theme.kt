package com.fridge.manager.ui.theme

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Minimal Modern White v2 (Toss / Karrot inspired) Design Tokens.
 * - Pure white elevated surfaces on a soft cool-neutral canvas (#F2F4F6)
 * - Crisp charcoal ink hierarchy (#191F28 / #4E5968 / #5F6B78)
 * - Restrained modern blue primary accent (#1B64DA) & hairline borders (#E5E8EB)
 * - Phase 31: every text color meets WCAG AA (4.5:1) on its background.
 *   기준 문서: docs/04-guides/05-ui-design-guidelines.md 3절, android/DESIGN.md
 */
object FreshKitchenColors {
    // Primary Modern Blue Accent (Restrained, high-clarity consumer app palette)
    val Primary = Color(0xFF1B64DA)             // Primary CTA & active accent (white text 5.4:1)
    val PrimaryPressed = Color(0xFF174FB0)      // Pressed / deep accent
    val PrimaryDark = Color(0xFF191F28)         // Ink charcoal for dark pills & emphasis
    val PrimarySoft = Color(0xFFE8F3FF)         // Soft blue container tint
    val PrimaryHighlight = Color(0xFFC9E2FF)         // Subtle accent highlight
    val AccentSurface = Color(0xFFF5F9FF)            // Barely-there accent surface
    val AccentBorder = Color(0xFFD6E6FF)          // Soft accent border
    val TipBannerBg = Color(0xFFF2F4F6)         // Neutral soft banner background

    // Surfaces & Ink Hierarchy
    val CanvasBackground = Color(0xFFF2F4F6)    // Soft neutral canvas so white cards pop cleanly
    val SurfaceWhite = Color(0xFFFFFFFF)        // Pure white card surface
    val SurfaceMuted = Color(0xFFF2F4F6)        // Soft grey input / pill fill (= canvas: use only on white surfaces)
    val SurfaceSubtle = Color(0xFFF9FAFB)       // Subtle tinted row / header surface
    val BorderSubtle = Color(0xFFE5E8EB)        // Crisp hairline divider
    val NeutralTrack = Color(0xFFD1D6DB)        // Switch track / drag handle
    val TextPrimary = Color(0xFF191F28)         // Deep charcoal primary ink
    val TextSecondary = Color(0xFF4E5968)       // Secondary body ink
    val TextMuted = Color(0xFF5F6B78)           // Muted metadata / caption ink (white 5.4:1, canvas 4.9:1)

    // D-Day & Status Semantic Badges (Clean, high-legibility modern tones)
    val ExpiredBg = Color(0xFFFFEEEE)
    val ExpiredText = Color(0xFFC9252F)
    val TodayBg = Color(0xFFFFF3E0)
    val TodayText = Color(0xFFC2410C)
    val ExpiringBg = Color(0xFFFFF8E1)
    val ExpiringText = Color(0xFFB45309)
    val SafeBg = Color(0xFFE8FAF0)
    val SafeText = Color(0xFF047857)
    val NoneBg = Color(0xFFF2F4F6)
    val NoneText = Color(0xFF5F6B78)
}

object FreshKitchenShapes {
    val Card = RoundedCornerShape(20.dp)
    val Control = RoundedCornerShape(14.dp)
    val Pill = RoundedCornerShape(999.dp)
    val Sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
}

object FreshKitchenMotion {
    const val FastMs = 140
    const val StandardMs = 200
    val EnterEasing: Easing = FastOutSlowInEasing
}

private val LightColors = lightColorScheme(
    primary = FreshKitchenColors.Primary,
    onPrimary = Color.White,
    primaryContainer = FreshKitchenColors.PrimarySoft,
    onPrimaryContainer = FreshKitchenColors.PrimaryPressed,
    secondary = FreshKitchenColors.PrimaryDark,
    onSecondary = Color.White,
    background = FreshKitchenColors.CanvasBackground,
    onBackground = FreshKitchenColors.TextPrimary,
    surface = FreshKitchenColors.SurfaceWhite,
    onSurface = FreshKitchenColors.TextPrimary,
    surfaceVariant = FreshKitchenColors.SurfaceMuted,
    onSurfaceVariant = FreshKitchenColors.TextMuted,
    outline = FreshKitchenColors.BorderSubtle,
    outlineVariant = FreshKitchenColors.BorderSubtle,
    error = FreshKitchenColors.ExpiredText,
)

private val BaseTypography = Typography()

private val FreshTypography = BaseTypography.copy(
    headlineMedium = BaseTypography.headlineMedium.copy(
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    titleLarge = BaseTypography.titleLarge.copy(
        fontSize = 21.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.3).sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    titleMedium = BaseTypography.titleMedium.copy(
        fontSize = 16.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.2).sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    titleSmall = BaseTypography.titleSmall.copy(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
    bodyMedium = BaseTypography.bodyMedium.copy(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    ),
    bodySmall = BaseTypography.bodySmall.copy(
        fontSize = 12.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    ),
    labelLarge = BaseTypography.labelLarge.copy(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = BaseTypography.labelMedium.copy(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = BaseTypography.labelSmall.copy(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
)

private val FreshShapes = Shapes(
    small = FreshKitchenShapes.Control,
    medium = FreshKitchenShapes.Card,
    large = FreshKitchenShapes.Card,
)

@Composable
fun FridgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = FreshTypography,
        shapes = FreshShapes,
        content = content,
    )
}
