package local.workspace.ui

import android.graphics.Typeface
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import local.workspace.model.TerminalColorMode
import local.workspace.model.TerminalPalette
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import local.workspace.font.WorkspaceFont
import local.workspace.model.Appearance
import local.workspace.model.ThemeMode
import local.workspace.model.ThemePalette
import local.workspace.model.ThemeTone
import local.workspace.model.ThemeColorSpec
import com.materialkolor.dynamicColorScheme
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec

internal val LocalTerminalTypeface = staticCompositionLocalOf { Typeface.MONOSPACE }
internal val LocalTerminalPalette = staticCompositionLocalOf { TerminalPalette.Classic }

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
    val colors = workspaceColors(appearance.palette, appearance.tone, appearance.colorSpec, dark)
    val terminalColors = when (appearance.terminalColors) {
        TerminalColorMode.Classic -> TerminalPalette.Classic
        TerminalColorMode.Custom -> appearance.customTerminalPalette ?: TerminalPalette.Classic
        TerminalColorMode.Monet -> {
            val monet = workspaceColors(ThemePalette.Wallpaper, appearance.tone, appearance.colorSpec, dark)
            remember(monet, dark) { monetTerminalPalette(monet, dark) }
        }
    }
    MaterialExpressiveTheme(colorScheme = colors, typography = typography, motionScheme = MotionScheme.expressive()) {
        CompositionLocalProvider(LocalTerminalTypeface provides terminal, LocalTerminalPalette provides terminalColors, content = content)
    }
}

@Composable
internal fun useDarkTheme(mode: ThemeMode) = when (mode) {
    ThemeMode.Auto -> isSystemInDarkTheme()
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
}

@Composable
internal fun workspaceColors(palette: ThemePalette, tone: ThemeTone, spec: ThemeColorSpec, dark: Boolean): ColorScheme {
    val context = LocalContext.current
    val seed = when (palette) {
        ThemePalette.Workspace -> Color(0xFF4155A6)
        ThemePalette.Wallpaper -> {
            val configuration = LocalConfiguration.current
            remember(context, configuration) { Color(context.getColor(android.R.color.system_accent1_500)) }
        }
        ThemePalette.Indigo -> Color(0xFF6653C0)
        ThemePalette.Teal -> Color(0xFF167D73)
        ThemePalette.Ochre -> Color(0xFF9A6017)
        ThemePalette.Rose -> Color(0xFFB44578)
    }
    return remember(seed, tone, spec, dark) {
        dynamicColorScheme(seedColor = seed, isDark = dark, style = PaletteStyle.valueOf(tone.name),
            specVersion = when (spec) {
                ThemeColorSpec.Material2021 -> ColorSpec.SpecVersion.SPEC_2021
                ThemeColorSpec.Material2025 -> ColorSpec.SpecVersion.SPEC_2025
            })
    }
}

private fun monetTerminalPalette(colors: ColorScheme, dark: Boolean): TerminalPalette {
    val background = colors.surface.toArgb()
    val foreground = colors.onSurface.toArgb()
    val accent = colors.primary.toArgb()
    val hues = listOf(0xd06269, 0x4d9a62, 0xbe8a3d, 0x5c83ce, 0xb276c3, 0x4595a2)
    fun accessible(color: Int): Int {
        val ratio = ColorUtils.calculateContrast(color, background)
        if (ratio >= 4.5) return color
        val fraction = (1..20).firstOrNull {
            ColorUtils.calculateContrast(ColorUtils.blendARGB(color, foreground, it / 20f), background) >= 4.5
        } ?: 20
        return ColorUtils.blendARGB(color, foreground, fraction / 20f)
    }
    fun semantic(hue: Int, bright: Boolean): Int {
        val color = ColorUtils.blendARGB(hue or 0xff000000.toInt(), accent, .18f)
        val target = if (dark == bright) 0xffffffff.toInt() else 0xff000000.toInt()
        return accessible(ColorUtils.blendARGB(color, target, .26f))
    }
    val normal = listOf(colors.surfaceContainerHighest.toArgb()) + hues.map { semantic(it, false) } + foreground
    val bright = listOf(accessible(colors.outline.toArgb())) + hues.map { semantic(it, true) } + foreground
    return TerminalPalette(foreground, background, accessible(accent), normal + bright)
}
