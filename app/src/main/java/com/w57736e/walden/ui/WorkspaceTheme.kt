package com.w57736e.walden.ui

import androidx.compose.ui.unit.sp

import android.graphics.Typeface
import android.graphics.fonts.Font as AndroidFont
import android.graphics.fonts.FontFamily as AndroidFontFamily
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
import com.w57736e.walden.model.TerminalColorMode
import com.w57736e.walden.model.TerminalPalette
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.w57736e.walden.font.WorkspaceFont
import com.w57736e.walden.model.Appearance
import com.w57736e.walden.model.ThemeMode
import com.w57736e.walden.model.TerminalRenderer
import com.w57736e.walden.model.ThemePalette
import com.w57736e.walden.model.ThemeTone
import com.w57736e.walden.model.ThemeColorSpec
import com.materialkolor.dynamicColorScheme
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec

internal val LocalTerminalRenderer = staticCompositionLocalOf { TerminalRenderer.Canvas }
internal val LocalTerminalTypeface = staticCompositionLocalOf { Typeface.MONOSPACE }
internal val LocalTerminalPalette = staticCompositionLocalOf { TerminalPalette.Classic }
internal val LocalTerminalFontSize = staticCompositionLocalOf { 14.sp }

@Composable
internal fun WorkspaceTheme(appearance: Appearance, fonts: List<WorkspaceFont>, content: @Composable () -> Unit) {
    val interfaceFile = fonts.firstOrNull { it.id == appearance.interfaceFont }?.file
    val terminalFiles = remember(appearance.terminalFonts, fonts) {
        val installed = fonts.filter { it.monospace }.associateBy { it.id }
        appearance.terminalFonts.mapNotNull { installed[it]?.file }
    }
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
    val terminal = remember(terminalFiles) {
        val families = terminalFiles.mapNotNull { file ->
            runCatching { AndroidFontFamily.Builder(AndroidFont.Builder(file).build()).build() }.getOrNull()
        }
        families.firstOrNull()?.let {
            val builder = Typeface.CustomFallbackBuilder(it).setSystemFallback("monospace")
            families.drop(1).forEach(builder::addCustomFallback)
            builder.build()
        } ?: Typeface.MONOSPACE
    }
    val dark = useDarkTheme(appearance.mode)
    val colors = workspaceColors(appearance.palette, appearance.tone, appearance.colorSpec, dark)
    val terminalColors = when (appearance.terminalColors) {
        TerminalColorMode.Classic -> TerminalPalette.Classic
        TerminalColorMode.Custom -> appearance.selectedScheme()?.palette ?: TerminalPalette.Classic
        TerminalColorMode.Monet -> remember(colors, dark) { appTerminalPalette(colors, dark) }
    }
    MaterialExpressiveTheme(colorScheme = colors, typography = typography, motionScheme = MotionScheme.expressive()) {
        val size = appearance.terminalFontSizeSp.takeIf { it > 0 }?.sp ?: typography.bodyMedium.fontSize
        CompositionLocalProvider(LocalTerminalTypeface provides terminal, LocalTerminalPalette provides terminalColors,
            LocalTerminalFontSize provides size, LocalTerminalRenderer provides appearance.terminalRenderer, content = content)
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
