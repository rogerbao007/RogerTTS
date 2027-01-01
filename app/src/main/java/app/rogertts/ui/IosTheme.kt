package app.rogertts.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * iOS-style design tokens (Apple HIG system colours and text styles). Every screen reads
 * these through the components in IosComponents.kt, never raw Material colours, so a token
 * change lands everywhere at once.
 */
@Immutable
data class IosColors(
    val canvas: Color,
    val layer: Color,
    val layerAlt: Color,
    val stroke: Color,
    val strokeSubtle: Color,
    val text: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val disabled: Color,
    val brand: Color,
    val brandHover: Color,
    val onBrand: Color,
    val accent: Color,
    val brandSubtle: Color,
    val onBrandSubtle: Color,
    val danger: Color,
    val dangerSubtle: Color,
    val fill: Color,
)

@Immutable
data class IosType(
    val largeTitle: TextStyle,
    val title: TextStyle,
    val subtitle: TextStyle,
    val body: TextStyle,
    val bodyStrong: TextStyle,
    val bodySmall: TextStyle,
    /** [bodySmall] at semibold: the compact button label, a constant so 700 rows do not copy styles. */
    val bodySmallStrong: TextStyle,
    val caption: TextStyle,
)

object Ios {
    val radiusControl = 10.dp
    val radiusCard = 12.dp
    val radiusPill = 999.dp
    val buttonHeight = 36.dp
    val controlHeight = 40.dp
}

private val LightIosColors = IosColors(
    canvas = Color(0xFFF2F2F7),        // systemGroupedBackground
    layer = Color(0xFFFFFFFF),          // secondarySystemGroupedBackground
    layerAlt = Color(0xFFF2F2F7),
    stroke = Color(0xFFC6C6C8),         // opaqueSeparator
    strokeSubtle = Color(0x363C3C43),   // separator (22% alpha)
    text = Color(0xFF000000),           // label
    textSecondary = Color(0x993C3C43),  // secondaryLabel (60%)
    textTertiary = Color(0x4D3C3C43),   // tertiaryLabel (30%)
    disabled = Color(0x663C3C43),
    brand = Color(0xFF007AFF),          // systemBlue
    brandHover = Color(0xFF0060DF),
    onBrand = Color(0xFFFFFFFF),
    accent = Color(0xFF007AFF),
    brandSubtle = Color(0x1F007AFF),    // systemBlue 12%
    onBrandSubtle = Color(0xFF0062CC),
    danger = Color(0xFFFF3B30),         // systemRed
    dangerSubtle = Color(0x1FFF3B30),
    fill = Color(0x1F767680),           // tertiarySystemFill
)

private val DarkIosColors = IosColors(
    canvas = Color(0xFF000000),         // systemGroupedBackground
    layer = Color(0xFF1C1C1E),          // secondarySystemGroupedBackground
    layerAlt = Color(0xFF1C1C1E),
    stroke = Color(0xFF38383A),         // opaqueSeparator
    strokeSubtle = Color(0x99545458),   // separator
    text = Color(0xFFFFFFFF),
    textSecondary = Color(0x99EBEBF5),
    textTertiary = Color(0x4DEBEBF5),
    disabled = Color(0x66EBEBF5),
    brand = Color(0xFF0A84FF),          // systemBlue dark
    brandHover = Color(0xFF409CFF),
    onBrand = Color(0xFFFFFFFF),
    accent = Color(0xFF0A84FF),
    brandSubtle = Color(0x1F0A84FF),
    onBrandSubtle = Color(0xFF64D2FF),
    danger = Color(0xFFFF453A),         // systemRed dark
    dangerSubtle = Color(0x1FFF453A),
    fill = Color(0x1F767680),
)

private val IosTypeRamp = IosType(
    largeTitle = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
    title = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
    subtitle = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
    body = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.3).sp),
    bodyStrong = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.1).sp),
    bodySmallStrong = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
    caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
)

val LocalIosColors = staticCompositionLocalOf { LightIosColors }
val LocalIosType = staticCompositionLocalOf { IosTypeRamp }

/** The app's only theme: iOS-style tokens on top of a matching MD3 colour scheme. */
@Composable
fun IosTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val c = if (dark) DarkIosColors else LightIosColors
    // One ColorScheme per light/dark switch instead of a fresh one (and ~30 Colors) per recomposition.
    val scheme = remember(dark) { materialScheme(c, dark) }
    CompositionLocalProvider(LocalIosColors provides c, LocalIosType provides IosTypeRamp) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

private fun materialScheme(c: IosColors, dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = c.accent,
        onPrimary = c.onBrand,
        primaryContainer = c.brandSubtle,
        onPrimaryContainer = c.onBrandSubtle,
        background = c.canvas,
        onBackground = c.text,
        surface = c.layer,
        onSurface = c.text,
        surfaceVariant = c.layerAlt,
        onSurfaceVariant = c.textSecondary,
        outline = c.stroke,
        outlineVariant = c.strokeSubtle,
        error = c.danger,
    )
} else {
    lightColorScheme(
        primary = c.accent,
        onPrimary = c.onBrand,
        primaryContainer = c.brandSubtle,
        onPrimaryContainer = c.onBrandSubtle,
        background = c.canvas,
        onBackground = c.text,
        surface = c.layer,
        onSurface = c.text,
        surfaceVariant = c.layerAlt,
        onSurfaceVariant = c.textSecondary,
        outline = c.stroke,
        outlineVariant = c.strokeSubtle,
        error = c.danger,
    )
}
