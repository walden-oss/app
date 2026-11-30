package local.workspace.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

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

@Composable
internal fun workspaceColors() = if (isSystemInDarkTheme()) DarkWorkspace else LightWorkspace
