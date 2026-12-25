package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.example.audio.AppThemeMode

private val LavaDarkColorScheme = darkColorScheme(
    primary = StudioPrimaryDark,
    onPrimary = StudioOnPrimaryDark,
    primaryContainer = StudioPrimaryContainerDark,
    onPrimaryContainer = StudioOnPrimaryContainerDark,
    secondary = StudioSecondaryDark,
    onSecondary = StudioOnSecondaryDark,
    tertiary = StudioTertiaryDark,
    onTertiary = StudioOnPrimaryDark,
    background = StudioBgDark,
    onBackground = StudioTextDark,
    surface = StudioSurfaceDark,
    onSurface = StudioTextDark,
    surfaceVariant = StudioSurfaceHighDark,
    onSurfaceVariant = StudioTextMutedDark,
    surfaceContainerLowest = StudioBgDark,
    surfaceContainerLow = StudioSurfaceDark,
    surfaceContainer = StudioSurfaceHighDark,
    surfaceContainerHigh = StudioSurfaceHighestDark,
    outline = StudioOutlineDark,
    outlineVariant = StudioOutlineDark.copy(alpha = 0.55f),
    error = StudioErrorDark
)

private val LavaLightColorScheme = lightColorScheme(
    primary = LabPrimaryLight,
    onPrimary = LabOnPrimaryLight,
    primaryContainer = LabPrimaryContainerLight,
    onPrimaryContainer = LabOnPrimaryContainerLight,
    secondary = LabSecondaryLight,
    onSecondary = LabOnSecondaryLight,
    tertiary = LabTertiaryLight,
    onTertiary = LabOnPrimaryLight,
    background = LabBgLight,
    onBackground = LabTextLight,
    surface = LabSurfaceLight,
    onSurface = LabTextLight,
    surfaceVariant = LabSurfaceHighLight,
    onSurfaceVariant = LabTextMutedLight,
    surfaceContainerLowest = LabSurfaceLight,
    surfaceContainerLow = LabBgLight,
    surfaceContainer = LabSurfaceHighLight,
    surfaceContainerHigh = LabSurfaceHighestLight,
    outline = LabOutlineLight,
    outlineVariant = LabOutlineLight.copy(alpha = 0.6f),
    error = LabErrorLight
)

private val LavaShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun LavaSRTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colors = if (useDark) LavaDarkColorScheme else LavaLightColorScheme

    MaterialTheme(
        colorScheme = colors,
        typography = AppTypography,
        shapes = LavaShapes,
        content = content
    )
}
