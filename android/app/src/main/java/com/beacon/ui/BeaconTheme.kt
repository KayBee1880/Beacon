package com.beacon.ui

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.beacon.R

// D-093: which theme the user picked on the You tab. SYSTEM follows the phone's own
// dark mode setting, and is the default.
enum class ThemeChoice { SYSTEM, LIGHT, DARK }

data class AvatarColors(val background: Color, val content: Color)

// D-088/D-093: the colors Material's ColorScheme has no role for, in a light and a dark
// set. Screens read them through BeaconColors below, never as raw values, so switching
// theme recolors everything at once.
@Immutable
data class BeaconPalette(
    val isDark: Boolean,
    val chatGround: Color,
    val dayChip: Color,
    val chip: Color,
    val faint: Color,
    val online: Color,
    val amber: Color,
    val danger: Color,
    val dangerTint: Color,
    val metaOnPrimary: Color,
    val avatars: List<AvatarColors>
)

private val LightPalette = BeaconPalette(
    isDark = false,
    chatGround = Color(0xFFF4F3FA),
    dayChip = Color(0xFFE7E5F2),
    chip = Color(0xFFF2F2F7),
    faint = Color(0xFF9C9CB0),
    online = Color(0xFF12B886),
    amber = Color(0xFFF59F00),
    danger = Color(0xFFD92D20),
    dangerTint = Color(0xFFFDECEA),
    metaOnPrimary = Color(0xFFE3DCFF),
    avatars = listOf(
        AvatarColors(Color(0xFFEDE8FF), Color(0xFF4523D6)),
        AvatarColors(Color(0xFFFFE9DC), Color(0xFF9A3C0B)),
        AvatarColors(Color(0xFFDFF6EC), Color(0xFF0B6B47)),
        AvatarColors(Color(0xFFE0F4FB), Color(0xFF0B5E7A)),
        AvatarColors(Color(0xFFFDE7EE), Color(0xFF9B1C4A)),
        AvatarColors(Color(0xFFF6EFD9), Color(0xFF6B4F00))
    )
)

private val DarkPalette = BeaconPalette(
    isDark = true,
    chatGround = Color(0xFF0B0B10),
    dayChip = Color(0xFF23232D),
    chip = Color(0xFF23232D),
    faint = Color(0xFF6E6E84),
    online = Color(0xFF20C997),
    amber = Color(0xFFFFB020),
    danger = Color(0xFFFF6B5E),
    dangerTint = Color(0xFF3A1B1A),
    metaOnPrimary = Color(0xFFE3DCFF),
    avatars = listOf(
        AvatarColors(Color(0xFF2A2150), Color(0xFFCFC3FF)),
        AvatarColors(Color(0xFF3A2418), Color(0xFFFFC9A8)),
        AvatarColors(Color(0xFF15322A), Color(0xFF8BE3C1)),
        AvatarColors(Color(0xFF14303A), Color(0xFF94DDF2)),
        AvatarColors(Color(0xFF3A1A27), Color(0xFFFFB3CB)),
        AvatarColors(Color(0xFF33291A), Color(0xFFF0D58A))
    )
)

val LocalBeaconPalette = staticCompositionLocalOf { LightPalette }

// D-088: one accent, violet, with a violet to cyan gradient kept for the few places that
// mean "in range right now" (avatar rings, the wordmark dot, the app icon). The same in
// both themes; everything else follows the current palette.
object BeaconColors {
    val Violet = Color(0xFF6C47FF)
    val Cyan = Color(0xFF22C3EE)
    val InRange: Brush = Brush.linearGradient(listOf(Violet, Cyan))

    val ChatGround: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.chatGround
    val DayChip: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.dayChip
    val Chip: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.chip
    val Faint: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.faint
    val Online: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.online
    val Amber: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.amber
    val Danger: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.danger
    val DangerTint: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.dangerTint
    val MetaOnPrimary: Color @Composable @ReadOnlyComposable get() = LocalBeaconPalette.current.metaOnPrimary
}

private val LightColorScheme = lightColorScheme(
    primary = BeaconColors.Violet,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE8FF),
    onPrimaryContainer = Color(0xFF4523D6),
    secondary = BeaconColors.Cyan,
    onSecondary = Color(0xFF0E0E16),
    background = Color.White,
    onBackground = Color(0xFF0E0E16),
    surface = Color.White,
    onSurface = Color(0xFF0E0E16),
    surfaceVariant = LightPalette.chatGround,
    onSurfaceVariant = Color(0xFF5B5B6E),
    surfaceContainer = LightPalette.chip,
    surfaceContainerHigh = LightPalette.chip,
    surfaceContainerHighest = LightPalette.chip,
    surfaceContainerLow = LightPalette.chatGround,
    surfaceContainerLowest = Color.White,
    outline = LightPalette.faint,
    outlineVariant = Color(0xFFEEEEF3),
    error = LightPalette.danger,
    onError = Color.White,
    errorContainer = LightPalette.dangerTint,
    onErrorContainer = LightPalette.danger
)

// Dark: near-black ground with slightly lighter surfaces on top (header, tab bar, incoming
// bubbles, cards), the same layering the light theme gets from its tinted ground and
// white surfaces. The violet stays the same, so your own bubbles look alike in both.
private val DarkColorScheme = darkColorScheme(
    primary = BeaconColors.Violet,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2A2150),
    onPrimaryContainer = Color(0xFFCFC3FF),
    secondary = BeaconColors.Cyan,
    onSecondary = Color(0xFF0E0E16),
    background = Color(0xFF121219),
    onBackground = Color(0xFFECECF3),
    surface = Color(0xFF17171F),
    onSurface = Color(0xFFECECF3),
    surfaceVariant = DarkPalette.chatGround,
    onSurfaceVariant = Color(0xFFA3A3B8),
    surfaceContainer = DarkPalette.chip,
    surfaceContainerHigh = DarkPalette.chip,
    surfaceContainerHighest = DarkPalette.chip,
    surfaceContainerLow = DarkPalette.chatGround,
    surfaceContainerLowest = Color(0xFF17171F),
    outline = DarkPalette.faint,
    outlineVariant = Color(0xFF26262F),
    error = DarkPalette.danger,
    onError = Color(0xFF1A0705),
    errorContainer = DarkPalette.dangerTint,
    onErrorContainer = DarkPalette.danger
)

// D-088: Plus Jakarta Sans, bundled (res/font), never downloaded at runtime: Beacon makes
// no network calls, and a downloadable font would need Google Play services and the
// internet. One variable font file covers every weight below.
@OptIn(ExperimentalTextApi::class)
private fun jakarta(weight: FontWeight) = Font(
    resId = R.font.plus_jakarta_sans,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight))
)

val PlusJakartaSans = FontFamily(
    jakarta(FontWeight.Normal),
    jakarta(FontWeight.Medium),
    jakarta(FontWeight.SemiBold),
    jakarta(FontWeight.Bold),
    jakarta(FontWeight.ExtraBold)
)

private fun style(size: Int, weight: FontWeight, lineHeight: Int, letterSpacing: Double = 0.0) = TextStyle(
    fontFamily = PlusJakartaSans,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = letterSpacing.sp
)

private val BeaconTypography = Typography(
    displaySmall = style(34, FontWeight.ExtraBold, 40, -0.8),
    headlineLarge = style(30, FontWeight.ExtraBold, 36, -0.7),
    headlineMedium = style(28, FontWeight.ExtraBold, 34, -0.6),
    headlineSmall = style(22, FontWeight.ExtraBold, 28, -0.3),
    titleLarge = style(20, FontWeight.ExtraBold, 26),
    titleMedium = style(17, FontWeight.ExtraBold, 22),
    titleSmall = style(15, FontWeight.Bold, 20),
    bodyLarge = style(16, FontWeight.Medium, 22),
    bodyMedium = style(15, FontWeight.Medium, 21),
    bodySmall = style(13, FontWeight.Medium, 18),
    labelLarge = style(14, FontWeight.Bold, 20),
    labelMedium = style(12, FontWeight.Bold, 16),
    labelSmall = style(11, FontWeight.SemiBold, 14)
)

@Composable
fun BeaconTheme(choice: ThemeChoice = ThemeChoice.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (choice) {
        ThemeChoice.SYSTEM -> isSystemInDarkTheme()
        ThemeChoice.LIGHT -> false
        ThemeChoice.DARK -> true
    }
    val colorScheme = if (dark) DarkColorScheme else LightColorScheme

    // D-093: the status and navigation bars follow the theme too: their color matches the
    // screen's top and bottom (the surface color), with light or dark icons to suit.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            window.statusBarColor = colorScheme.surface.toArgb()
            // Dark navigation bar icons need API 27; on 26 a light bar would hide its own
            // buttons, so it stays black there in the light theme.
            val lightNavIconsSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1
            window.navigationBarColor =
                if (dark || lightNavIconsSupported) colorScheme.surface.toArgb() else Color.Black.toArgb()
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !dark
            // Dark buttons only where the bar is light; on API 26 the bar above is black.
            insetsController.isAppearanceLightNavigationBars = !dark && lightNavIconsSupported
        }
    }

    CompositionLocalProvider(LocalBeaconPalette provides if (dark) DarkPalette else LightPalette) {
        MaterialTheme(colorScheme = colorScheme, typography = BeaconTypography, content = content)
    }
}
