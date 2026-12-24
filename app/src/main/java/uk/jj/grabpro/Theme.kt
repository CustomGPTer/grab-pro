package uk.jj.grabpro

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.view.WindowCompat

/**
 * Grab Pro's look: deep charcoal (or soft white) surfaces, Grab red for anything that downloads,
 * and gold for the Pro touches. Follows the phone's dark/light setting unless the user picks one.
 */

val Manrope = FontFamily(
    Font(R.font.manrope_regular, FontWeight.Normal),
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
    Font(R.font.manrope_extrabold, FontWeight.ExtraBold),
)

object Brand {
    val Red = Color(0xFFFF3B55)
    val RedDeep = Color(0xFFD3123A)
    val Gold = Color(0xFFE8B85A)
    val GoldDeep = Color(0xFFB07A1E)
    val GoldLight = Color(0xFFF7DB8A)
    val Ink = Color(0xFF0A0A0D)
    val Success = Color(0xFF2FCB8B)
    val Warning = Color(0xFFFFB020)

    val redGradient = Brush.linearGradient(listOf(Color(0xFFFF5A6E), Color(0xFFD3123A)))
    val goldGradient = Brush.linearGradient(listOf(GoldLight, Gold, GoldDeep))
    val goldSweep = listOf(GoldDeep, GoldLight, Gold, GoldDeep)
}

/** Extra colours Material doesn't name: gold for Pro marks, success green, and the subtle card border. */
@Immutable
data class ProColours(
    val gold: Color,
    val onGold: Color,
    val goldSoft: Color,
    val success: Color,
    val warning: Color,
    val hairline: Color,
    val heroTop: Color,
    val heroBottom: Color,
    val dark: Boolean,
)

val LocalPro = staticCompositionLocalOf {
    ProColours(Brand.Gold, Color(0xFF2A1E00), Color(0x33E8B85A), Brand.Success, Brand.Warning, Color(0x1FFFFFFF), Color(0xFF2A0C14), Color(0xFF0A0A0D), true)
}

private val DarkScheme = darkColorScheme(
    primary = Brand.Red,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF3A0F18),
    onPrimaryContainer = Color(0xFFFFD9DE),
    secondary = Brand.Gold,
    onSecondary = Color(0xFF2A1E00),
    secondaryContainer = Color(0xFF33270B),
    onSecondaryContainer = Color(0xFFF6DFAE),
    tertiary = Color(0xFF4FD8C4),
    onTertiary = Color(0xFF00201C),
    background = Color(0xFF0A0A0D),
    onBackground = Color(0xFFF4F4F6),
    surface = Color(0xFF0F0F13),
    onSurface = Color(0xFFF4F4F6),
    surfaceVariant = Color(0xFF24242C),
    onSurfaceVariant = Color(0xFFA6A6B2),
    surfaceContainerLowest = Color(0xFF08080A),
    surfaceContainerLow = Color(0xFF131318),
    surfaceContainer = Color(0xFF17171D),
    surfaceContainerHigh = Color(0xFF1E1E25),
    surfaceContainerHighest = Color(0xFF26262E),
    surfaceBright = Color(0xFF2C2C35),
    inverseSurface = Color(0xFFF4F4F6),
    inverseOnSurface = Color(0xFF17171D),
    outline = Color(0xFF45454F),
    outlineVariant = Color(0xFF2B2B34),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF3B0000),
    errorContainer = Color(0xFF4A1015),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val LightScheme = lightColorScheme(
    primary = Brand.RedDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE1E6),
    onPrimaryContainer = Color(0xFF3E0010),
    secondary = Color(0xFF9A6C0C),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFCEBC4),
    onSecondaryContainer = Color(0xFF3A2800),
    tertiary = Color(0xFF00796B),
    background = Color(0xFFF6F5F8),
    onBackground = Color(0xFF16141A),
    surface = Color(0xFFF6F5F8),
    onSurface = Color(0xFF16141A),
    surfaceVariant = Color(0xFFE7E4EA),
    onSurfaceVariant = Color(0xFF5D5964),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFCFBFD),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF0EEF3),
    surfaceContainerHighest = Color(0xFFE9E7EC),
    surfaceBright = Color.White,
    inverseSurface = Color(0xFF1E1D22),
    inverseOnSurface = Color(0xFFF4F2F6),
    outline = Color(0xFF9C98A3),
    outlineVariant = Color(0xFFE0DCE4),
    error = Color(0xFFC62828),
)

private fun type(): Typography {
    val base = Typography()
    fun TextStyle.m(w: FontWeight? = null, ls: Float? = null) =
        copy(fontFamily = Manrope, fontWeight = w ?: fontWeight, letterSpacing = ls?.sp ?: letterSpacing)
    return Typography(
        displayLarge = base.displayLarge.m(FontWeight.ExtraBold, -1f),
        displayMedium = base.displayMedium.m(FontWeight.ExtraBold, -0.8f),
        displaySmall = base.displaySmall.m(FontWeight.ExtraBold, -0.5f),
        headlineLarge = base.headlineLarge.m(FontWeight.ExtraBold, -0.5f),
        headlineMedium = base.headlineMedium.m(FontWeight.ExtraBold, -0.4f),
        headlineSmall = base.headlineSmall.m(FontWeight.Bold, -0.2f),
        titleLarge = base.titleLarge.m(FontWeight.ExtraBold, -0.2f),
        titleMedium = base.titleMedium.m(FontWeight.Bold, 0f),
        titleSmall = base.titleSmall.m(FontWeight.Bold, 0f),
        bodyLarge = base.bodyLarge.m(FontWeight.Medium, 0f),
        bodyMedium = base.bodyMedium.m(FontWeight.Medium, 0f),
        bodySmall = base.bodySmall.m(FontWeight.Medium, 0.1f),
        labelLarge = base.labelLarge.m(FontWeight.Bold, 0.1f),
        labelMedium = base.labelMedium.m(FontWeight.Bold, 0.2f),
        labelSmall = base.labelSmall.m(FontWeight.Bold, 0.4f),
    )
}

private val ProShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

@Composable
fun isDarkNow(): Boolean {
    val choice by Prefs.theme.flow.collectAsStateWithLifecycle()
    return when (choice) {
        Prefs.THEME_DARK -> true
        Prefs.THEME_LIGHT -> false
        else -> isSystemInDarkTheme()
    }
}

@Composable
fun GrabProTheme(content: @Composable () -> Unit) {
    val dark = isDarkNow()
    val scheme: ColorScheme = if (dark) DarkScheme else LightScheme
    val pro = if (dark) ProColours(
        gold = Brand.Gold, onGold = Color(0xFF2A1E00), goldSoft = Color(0x2EE8B85A), success = Brand.Success, warning = Brand.Warning,
        hairline = Color(0x17FFFFFF), heroTop = Color(0xFF2B0A13), heroBottom = Color(0xFF0A0A0D), dark = true,
    ) else ProColours(
        gold = Color(0xFFB8860B), onGold = Color.White, goldSoft = Color(0x26B8860B), success = Color(0xFF15935F), warning = Color(0xFFB26A00),
        hairline = Color(0x14000000), heroTop = Color(0xFFFFE3E8), heroBottom = Color(0xFFF6F5F8), dark = false,
    )
    // The clock and battery at the top are drawn to suit the colours in use, also when they change while Grab Pro is open.
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        var c = view.context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        (c as? android.app.Activity)?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
    CompositionLocalProvider(LocalPro provides pro) {
        MaterialTheme(colorScheme = scheme, typography = type(), shapes = ProShapes, content = content)
    }
}
