package local.workspace.ui

import android.graphics.Typeface
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import local.workspace.font.WorkspaceFont
import local.workspace.model.Appearance
import local.workspace.model.ThemeMode
import local.workspace.model.ThemePalette
import local.workspace.model.ThemeTone

private val LightWorkspace = lightColorScheme(
    primary = Color(0xFF4155A6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDEE4FF),
    onPrimaryContainer = Color(0xFF1A2864),
    secondary = Color(0xFF526080),
    secondaryContainer = Color(0xFFE1E8FA),
    onSecondaryContainer = Color(0xFF25334F),
    tertiary = Color(0xFF176960),
    tertiaryContainer = Color(0xFFB6F1E4),
    onTertiaryContainer = Color(0xFF053C36),
    background = Color(0xFFF6F7FC),
    onBackground = Color(0xFF1A2030),
    surface = Color(0xFFF6F7FC),
    onSurface = Color(0xFF1A2030),
    onSurfaceVariant = Color(0xFF4A5268),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF0F2FA),
    surfaceContainer = Color(0xFFE9EDFA),
    surfaceContainerHigh = Color(0xFFE2E7F4),
    surfaceContainerHighest = Color(0xFFDAE1F1),
    outline = Color(0xFF737E98),
    outlineVariant = Color(0xFFCBD3E5),
)

private val DarkWorkspace = darkColorScheme(
    primary = Color(0xFFBBC7FF),
    onPrimary = Color(0xFF202E69),
    primaryContainer = Color(0xFF344486),
    onPrimaryContainer = Color(0xFFE2E7FF),
    secondary = Color(0xFFB8C5E5),
    secondaryContainer = Color(0xFF303C58),
    onSecondaryContainer = Color(0xFFDCE5FB),
    tertiary = Color(0xFF91D8CB),
    tertiaryContainer = Color(0xFF114E48),
    onTertiaryContainer = Color(0xFFC2F4EA),
    background = Color(0xFF131722),
    onBackground = Color(0xFFE5E9F6),
    surface = Color(0xFF131722),
    onSurface = Color(0xFFE5E9F6),
    onSurfaceVariant = Color(0xFFB9C3D9),
    surfaceContainerLowest = Color(0xFF0F131D),
    surfaceContainerLow = Color(0xFF191E2D),
    surfaceContainer = Color(0xFF202639),
    surfaceContainerHigh = Color(0xFF282F45),
    surfaceContainerHighest = Color(0xFF333C54),
    outline = Color(0xFF858FAA),
    outlineVariant = Color(0xFF46516C),
)

internal val LocalTerminalTypeface = staticCompositionLocalOf { Typeface.MONOSPACE }

@Composable
internal fun WorkspaceTheme(appearance: Appearance, fonts: List<WorkspaceFont>, content: @Composable () -> Unit) {
    val interfaceFile = fonts.firstOrNull { it.id == appearance.interfaceFont }?.file
    val terminalFile = fonts.firstOrNull { it.id == appearance.terminalFont && it.monospace }?.file
    val typography = remember(appearance.interfaceFont, interfaceFile) {
        val family = when (appearance.interfaceFont) {
            "serif" -> FontFamily.Serif
            "monospace" -> FontFamily.Monospace
            else -> interfaceFile?.let { file -> FontFamily(Font(file)) } ?: FontFamily.Default
        }
        val base = Typography()
        base.copy(
            displayLarge = base.displayLarge.copy(fontFamily = family),
            displayMedium = base.displayMedium.copy(fontFamily = family),
            displaySmall = base.displaySmall.copy(fontFamily = family),
            headlineLarge = base.headlineLarge.copy(fontFamily = family),
            headlineMedium = base.headlineMedium.copy(fontFamily = family),
            headlineSmall = base.headlineSmall.copy(fontFamily = family),
            titleLarge = base.titleLarge.copy(fontFamily = family),
            titleMedium = base.titleMedium.copy(fontFamily = family),
            titleSmall = base.titleSmall.copy(fontFamily = family),
            bodyLarge = base.bodyLarge.copy(fontFamily = family),
            bodyMedium = base.bodyMedium.copy(fontFamily = family),
            bodySmall = base.bodySmall.copy(fontFamily = family),
            labelLarge = base.labelLarge.copy(fontFamily = family),
            labelMedium = base.labelMedium.copy(fontFamily = family),
            labelSmall = base.labelSmall.copy(fontFamily = family),
        )
    }
    val terminal = remember(terminalFile) {
        terminalFile?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() } ?: Typeface.MONOSPACE
    }
    val dark = useDarkTheme(appearance.mode)
    val colors = workspaceColors(appearance.palette, appearance.tone, dark)
    MaterialExpressiveTheme(colorScheme = colors, typography = typography, motionScheme = MotionScheme.expressive()) {
        CompositionLocalProvider(LocalTerminalTypeface provides terminal, content = content)
    }
}

@Composable
internal fun useDarkTheme(mode: ThemeMode) = when (mode) {
    ThemeMode.Auto -> isSystemInDarkTheme()
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
}

@Composable
internal fun workspaceColors(palette: ThemePalette, tone: ThemeTone, dark: Boolean): ColorScheme {
    val context = LocalContext.current
    val base = if (dark) DarkWorkspace else LightWorkspace
    val colors = when (palette) {
        ThemePalette.Workspace -> base
        ThemePalette.Wallpaper -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        ThemePalette.Indigo -> accentScheme(base, 247f, dark)
        ThemePalette.Teal -> accentScheme(base, 172f, dark)
        ThemePalette.Ochre -> accentScheme(base, 34f, dark)
        ThemePalette.Rose -> accentScheme(base, 335f, dark)
    }
    return when (tone) {
        ThemeTone.Balanced -> colors
        ThemeTone.Soft -> colors.copy(
            primary = lerp(colors.primary, colors.onSurface, .16f),
            primaryContainer = lerp(colors.primaryContainer, colors.surfaceContainer, .36f),
            secondaryContainer = lerp(colors.secondaryContainer, colors.surfaceContainer, .24f),
            tertiaryContainer = lerp(colors.tertiaryContainer, colors.surfaceContainer, .24f),
        )
        ThemeTone.Vivid -> colors.copy(
            primaryContainer = lerp(colors.primaryContainer, colors.primary, if (dark) .18f else .12f),
            secondaryContainer = lerp(colors.secondaryContainer, colors.secondary, .10f),
            tertiaryContainer = lerp(colors.tertiaryContainer, colors.tertiary, .10f),
            surfaceContainerHigh = lerp(colors.surfaceContainerHigh, colors.primaryContainer, .12f),
            surfaceContainerHighest = lerp(colors.surfaceContainerHighest, colors.primaryContainer, .16f),
        )
    }
}

private fun accentScheme(base: ColorScheme, hue: Float, dark: Boolean): ColorScheme {
    fun accent(shift: Float, chroma: Float, light: Float) = Color.hsl((hue + shift) % 360f, chroma, light)
    val neutral = accent(0f, .13f, if (dark) .10f else .975f)
    val ink = accent(0f, .20f, if (dark) .915f else .12f)
    val primary = accent(0f, .61f, if (dark) .77f else .285f)
    val secondary = accent(13f, .28f, if (dark) .75f else .29f)
    val tertiary = accent(55f, .45f, if (dark) .75f else .29f)
    fun container(shift: Float, chroma: Float) = accent(shift, chroma, if (dark) .26f else .91f)
    fun onContainer(shift: Float) = accent(shift, .44f, if (dark) .92f else .14f)
    return base.copy(
        primary = primary, onPrimary = if (dark) accent(0f, .37f, .14f) else Color.White,
        secondary = secondary, onSecondary = if (dark) accent(13f, .31f, .14f) else Color.White,
        tertiary = tertiary, onTertiary = if (dark) accent(55f, .35f, .14f) else Color.White,
        primaryContainer = container(0f, .48f), onPrimaryContainer = onContainer(0f),
        secondaryContainer = container(13f, .23f), onSecondaryContainer = onContainer(13f),
        tertiaryContainer = container(55f, .32f), onTertiaryContainer = onContainer(55f),
        inversePrimary = accent(0f, .57f, if (dark) .35f else .77f),
        surfaceTint = primary,
        background = neutral, surface = neutral, onSurface = ink, onBackground = ink,
        surfaceContainerLowest = accent(0f, .13f, if (dark) .07f else .995f),
        surfaceContainerLow = accent(0f, .14f, if (dark) .13f else .958f),
        surfaceContainer = accent(0f, .14f, if (dark) .16f else .931f),
        surfaceContainerHigh = accent(0f, .16f, if (dark) .20f else .903f),
        surfaceContainerHighest = accent(0f, .16f, if (dark) .25f else .873f),
        onSurfaceVariant = accent(0f, .17f, if (dark) .78f else .32f),
        outline = accent(0f, .14f, if (dark) .60f else .46f),
        outlineVariant = accent(0f, .15f, if (dark) .34f else .78f),
    )
}
