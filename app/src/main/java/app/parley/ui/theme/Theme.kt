package app.parley.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.parley.core.ThemeMode

/*
 * A call is two voices. Plum (primary) is always the user and moss (tertiary) is always the other party: in the bubbles,
 * in the player's timeline and in the app icon. Everything else stays neutral. Dynamic colour keeps the same roles.
 */
private val Light = lightColorScheme(
    primary = Color(0xFF7A2F62), onPrimary = Color.White,
    primaryContainer = Color(0xFFF6DFEB), onPrimaryContainer = Color(0xFF5F174A),
    inversePrimary = Color(0xFFF2B0D5),
    secondary = Color(0xFF695A63), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEFDFE8), onSecondaryContainer = Color(0xFF50434B),
    tertiary = Color(0xFF486524), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDDE8CB), onTertiaryContainer = Color(0xFF334C10),
    background = Color(0xFFFCF9FB), onBackground = Color(0xFF1D1B1D),
    surface = Color(0xFFFCF9FB), onSurface = Color(0xFF1D1B1D),
    surfaceVariant = Color(0xFFEAE1E6), onSurfaceVariant = Color(0xFF4C464A),
    surfaceTint = Color(0xFF7A2F62),
    inverseSurface = Color(0xFF322F32), inverseOnSurface = Color(0xFFF5EFF3),
    outline = Color(0xFF7D757A), outlineVariant = Color(0xFFCEC5CA),
    surfaceBright = Color(0xFFFCF9FB), surfaceDim = Color(0xFFDDD9DC),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF6F3F5),
    surfaceContainer = Color(0xFFF1EDEF), surfaceContainerHigh = Color(0xFFEBE7EA),
    surfaceContainerHighest = Color(0xFFE5E1E4),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFF2B0D5), onPrimary = Color(0xFF4B0F39),
    primaryContainer = Color(0xFF572B49), onPrimaryContainer = Color(0xFFFFD8EB),
    inversePrimary = Color(0xFF7A2F62),
    secondary = Color(0xFFD5C1CC), onSecondary = Color(0xFF392D35),
    secondaryContainer = Color(0xFF50434B), onSecondaryContainer = Color(0xFFF1DDE8),
    tertiary = Color(0xFFB4D18B), onTertiary = Color(0xFF203600),
    tertiaryContainer = Color(0xFF38472A), onTertiaryContainer = Color(0xFFDDE8CB),
    background = Color(0xFF151315), onBackground = Color(0xFFE7E1E5),
    surface = Color(0xFF151315), onSurface = Color(0xFFE7E1E5),
    surfaceVariant = Color(0xFF4C464A), onSurfaceVariant = Color(0xFFCEC5CA),
    surfaceTint = Color(0xFFF2B0D5),
    inverseSurface = Color(0xFFE7E1E5), inverseOnSurface = Color(0xFF322F32),
    outline = Color(0xFF978F94), outlineVariant = Color(0xFF4C464A),
    surfaceBright = Color(0xFF3B383B), surfaceDim = Color(0xFF151315),
    surfaceContainerLowest = Color(0xFF0F0D0F), surfaceContainerLow = Color(0xFF1D1B1D),
    surfaceContainer = Color(0xFF211F21), surfaceContainerHigh = Color(0xFF2C292C),
    surfaceContainerHighest = Color(0xFF373437),
)

/**
 * The device's own typeface, which draws Hebrew and Latin as one family. No tracking: it breaks up Hebrew words. The
 * emphasized styles are for what matters most on a screen: its title, a person's name, a number, the selected choice.
 */
private val Type = Typography().run {
    fun TextStyle.even() = copy(letterSpacing = 0.sp)
    fun TextStyle.strong(weight: FontWeight) = copy(letterSpacing = 0.sp, fontWeight = weight)
    copy(
        displayLarge = displayLarge.even(), displayMedium = displayMedium.even(), displaySmall = displaySmall.even(),
        titleMedium = titleMedium.even(), titleSmall = titleSmall.even(),
        bodyLarge = bodyLarge.even(), bodyMedium = bodyMedium.even(), bodySmall = bodySmall.even(),
        labelLarge = labelLarge.even(), labelMedium = labelMedium.even(), labelSmall = labelSmall.even(),
        displayLargeEmphasized = displayLargeEmphasized.strong(FontWeight.Bold),
        displayMediumEmphasized = displayMediumEmphasized.strong(FontWeight.Bold),
        displaySmallEmphasized = displaySmallEmphasized.strong(FontWeight.Bold),
        headlineLargeEmphasized = headlineLargeEmphasized.strong(FontWeight.Bold),
        headlineMediumEmphasized = headlineMediumEmphasized.strong(FontWeight.Bold),
        headlineSmallEmphasized = headlineSmallEmphasized.strong(FontWeight.Bold),
        titleLargeEmphasized = titleLargeEmphasized.strong(FontWeight.SemiBold),
        titleMediumEmphasized = titleMediumEmphasized.strong(FontWeight.SemiBold),
        titleSmallEmphasized = titleSmallEmphasized.strong(FontWeight.SemiBold),
        bodyLargeEmphasized = bodyLargeEmphasized.even(), bodyMediumEmphasized = bodyMediumEmphasized.even(),
        bodySmallEmphasized = bodySmallEmphasized.even(),
        labelLargeEmphasized = labelLargeEmphasized.strong(FontWeight.SemiBold),
        labelMediumEmphasized = labelMediumEmphasized.even(), labelSmallEmphasized = labelSmallEmphasized.even(),
    )
}

val ColorScheme.dark: Boolean get() = surface.luminance() < 0.5f

/** Behind lists: a step darker than the groups that lie on it. */
val ColorScheme.page: Color get() = if (dark) surface else surfaceContainer

/** A group of rows, or a card, on [page] or in a sheet. */
val ColorScheme.group: Color get() = if (dark) surfaceContainerHigh else surfaceBright

/** Behind a person's letter. In the dark the container colour alone would sink into the row. */
val ColorScheme.avatar: Color get() = if (dark) lerp(tertiaryContainer, tertiary, 0.2f) else tertiaryContainer

@Composable
fun isDark(mode: ThemeMode) = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun ParleyTheme(mode: ThemeMode = ThemeMode.SYSTEM, dynamicColor: Boolean = false, content: @Composable () -> Unit) {
    val dark = isDark(mode)
    val context = LocalContext.current
    val colors = when {
        dynamicColor && dark -> dynamicDarkColorScheme(context)
        dynamicColor -> dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialExpressiveTheme(colors, MotionScheme.expressive(), typography = Type, content = content)
}
