package cyou.rime.telemetry.collector.ui

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** The panel's dark palette. */
private val Dark = darkColorScheme(
    primary = Color(0xFFEEEEEB),
    onPrimary = Color(0xFF111213),
    primaryContainer = Color(0xFF242628),
    onPrimaryContainer = Color(0xFFEEEEEB),
    secondary = Color(0xFFAAA9A4),
    onSecondary = Color(0xFF111213),
    secondaryContainer = Color(0xFF242628),
    onSecondaryContainer = Color(0xFFEEEEEB),
    tertiary = Color(0xFF2F8F5B),
    onTertiary = Color(0xFFEEEEEB),
    background = Color(0xFF111213),
    onBackground = Color(0xFFEEEEEB),
    surface = Color(0xFF111213),
    onSurface = Color(0xFFEEEEEB),
    surfaceVariant = Color(0xFF242628),
    onSurfaceVariant = Color(0xFFAAA9A4),
    surfaceContainerLowest = Color(0xFF111213),
    surfaceContainerLow = Color(0xFF191A1B),
    surfaceContainer = Color(0xFF191A1B),
    surfaceContainerHigh = Color(0xFF242628),
    surfaceContainerHighest = Color(0xFF2C2F31),
    inverseSurface = Color(0xFFEEEEEB),
    inverseOnSurface = Color(0xFF111213),
    outline = Color(0xFF454647),
    outlineVariant = Color(0xFF2C2F31),
)

/** The panel's light palette. */
private val Light = lightColorScheme(
    primary = Color(0xFF181918),
    onPrimary = Color(0xFFF5F5F2),
    primaryContainer = Color(0xFFE9EAE5),
    onPrimaryContainer = Color(0xFF181918),
    secondary = Color(0xFF63645F),
    onSecondary = Color(0xFFF5F5F2),
    secondaryContainer = Color(0xFFE9EAE5),
    onSecondaryContainer = Color(0xFF181918),
    tertiary = Color(0xFF2F8F5B),
    onTertiary = Color(0xFFF5F5F2),
    background = Color(0xFFF5F5F2),
    onBackground = Color(0xFF181918),
    surface = Color(0xFFF5F5F2),
    onSurface = Color(0xFF181918),
    surfaceVariant = Color(0xFFE9EAE5),
    onSurfaceVariant = Color(0xFF63645F),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFE9EAE5),
    surfaceContainerHighest = Color(0xFFDFE0DA),
    inverseSurface = Color(0xFF181918),
    inverseOnSurface = Color(0xFFF5F5F2),
    outline = Color(0xFFC4C5BF),
    outlineVariant = Color(0xFFDFE0DA),
)

private val PanelMono = FontFamily.Monospace

private fun TextStyle.mono(size: Float? = null, bold: Boolean = false, spacing: Float? = null): TextStyle = copy(
    fontFamily = PanelMono,
    fontSize = size?.sp ?: fontSize,
    lineHeight = size?.let { (it * 1.35f).sp } ?: lineHeight,
    fontWeight = if (bold) FontWeight.Bold else fontWeight,
    letterSpacing = spacing?.em ?: letterSpacing,
)

/**
 * The panel's type (web/src/lib/panel.css): monospace throughout, 16px body,
 * bold titles drawn tight, small bold labels spaced out.
 */
private val PanelType = Typography().let { base ->
    Typography(
        displayLarge = base.displayLarge.mono(),
        displayMedium = base.displayMedium.mono(),
        displaySmall = base.displaySmall.mono(),
        headlineLarge = base.headlineLarge.mono(bold = true, spacing = -0.04f),
        headlineMedium = base.headlineMedium.mono(bold = true, spacing = -0.04f),
        headlineSmall = base.headlineSmall.mono(23f, bold = true, spacing = -0.04f),
        // The top bar's title: the panel's page title.
        titleLarge = base.titleLarge.mono(23f, bold = true, spacing = -0.04f),
        titleMedium = base.titleMedium.mono(15f, bold = true),
        // A card's label.
        titleSmall = base.titleSmall.mono(12.5f, bold = true, spacing = 0.06f),
        bodyLarge = base.bodyLarge.mono(16f),
        bodyMedium = base.bodyMedium.mono(14f),
        bodySmall = base.bodySmall.mono(12.5f),
        labelLarge = base.labelLarge.mono(13.5f, bold = true),
        labelMedium = base.labelMedium.mono(11.5f, bold = true, spacing = 0.08f),
        labelSmall = base.labelSmall.mono(10.5f, bold = true, spacing = 0.06f),
    )
}

/** Square corners everywhere, as the panel's boxes. */
private val Square = RoundedCornerShape(0.dp)
private val PanelShapes = Shapes(extraSmall = Square, small = Square, medium = Square, large = Square, extraLarge = Square)

/** Which look is in force, for the parts whose defaults are not reached by the theme (button and segment corners). */
val LocalLook = staticCompositionLocalOf { LookStyle.PANEL }
private val LocalPanelColors = staticCompositionLocalOf { PanelDark }

/**
 * The app's look, as chosen in Settings → Look: the panel's palette, type
 * and square shapes on Material 3's components, or Material You with the
 * system's colours and Material 3 Expressive's type, shapes and motion. Light, dark or as the phone is set.
 */
@Composable
fun TelemetryTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val chosen by LookStore.flow(context).collectAsState()
    val look = chosen ?: LookStore.read(context)
    val dark = look.dark(isSystemInDarkTheme())
    SystemBars(dark)
    when (look.style) {
        LookStyle.PANEL -> CompositionLocalProvider(LocalLook provides LookStyle.PANEL, LocalPanelColors provides if (dark) PanelDark else PanelLight) {
            MaterialTheme(colorScheme = if (dark) Dark else Light, typography = PanelType, shapes = PanelShapes, content = content)
        }
        LookStyle.YOU -> {
            val scheme = when {
                Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                dark -> darkColorScheme()
                else -> expressiveLightColorScheme()
            }
            // Material 3 Expressive: the system's colours with its springy motion, shapes and type.
            CompositionLocalProvider(LocalLook provides LookStyle.YOU, LocalPanelColors provides youColors(scheme, dark)) {
                MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), shapes = Shapes(), typography = Typography(), content = content)
            }
        }
    }
}

/**
 * The look in force in its dark colours while [on], for a part drawn on a
 * dark page of its own (the welcome's first page); the bars' icons turn
 * light with it. Off, or in a dark look already, nothing changes.
 */
@Composable
fun DarkLook(on: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val current = MaterialTheme.colorScheme
    val currentColors = LocalPanelColors.current
    val dark = currentColors.bg.luminance() < 0.5f
    val panel = isPanel()
    val change = on && !dark
    val scheme = when {
        !change -> current
        panel -> Dark
        Build.VERSION.SDK_INT >= 31 -> dynamicDarkColorScheme(context)
        else -> darkColorScheme()
    }
    SystemBars(dark || on)
    CompositionLocalProvider(LocalPanelColors provides if (!change) currentColors else if (panel) PanelDark else youColors(scheme, true)) {
        MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes, content = content)
    }
}

/** The status and navigation bar icons follow the look, also when it differs from the phone's setting. */
@Composable
private fun SystemBars(dark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

/** The panel's own tokens (web/src/routes/+page.svelte), for the charts and grids the app draws itself. */
data class PanelColors(
    val bg: Color,
    val panel: Color,
    val fg: Color,
    val muted: Color,
    val line: Color,
    val soft: Color,
    val done: Color,
)

internal val PanelDark = PanelColors(
    bg = Color(0xFF111213), panel = Color(0xFF191A1B), fg = Color(0xFFEEEEEB), muted = Color(0xFFAAA9A4),
    line = Color(0xFF454647), soft = Color(0xFF242628), done = Color(0xFF2F8F5B),
)

internal val PanelLight = PanelColors(
    bg = Color(0xFFF5F5F2), panel = Color(0xFFFFFFFF), fg = Color(0xFF181918), muted = Color(0xFF63645F),
    line = Color(0xFFC4C5BF), soft = Color(0xFFE9EAE5), done = Color(0xFF2F8F5B),
)

/** The same tokens taken from a Material You scheme; done stays green, as habits are green everywhere. */
private fun youColors(scheme: ColorScheme, dark: Boolean) = PanelColors(
    bg = scheme.background,
    panel = scheme.surfaceContainer,
    fg = scheme.onSurface,
    muted = scheme.onSurfaceVariant,
    line = scheme.outlineVariant,
    soft = scheme.surfaceContainerHighest,
    done = if (dark) Color(0xFF3DA56C) else Color(0xFF2F8F5B),
)

/** The colours the charts and grids draw with, in the look in force. */
@Composable
fun panelColors(): PanelColors = LocalPanelColors.current

/** True while the panel's look is in force. */
@Composable
fun isPanel(): Boolean = LocalLook.current == LookStyle.PANEL
