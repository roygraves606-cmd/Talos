package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

val LocalRoleplayActionColor = compositionLocalOf<Color> { ActionAmberDark }
val LocalRoleplayDarkTheme = compositionLocalOf<Boolean> { true }

private val LocalMindDarkColorScheme = darkColorScheme(
    primary = PureWhite,
    onPrimary = PureBlack,
    primaryContainer = DarkCardElevated,
    onPrimaryContainer = PureWhite,
    secondary = DarkTextSecondary,
    onSecondary = PureBlack,
    secondaryContainer = DarkCardSurface,
    onSecondaryContainer = PureWhite,
    tertiary = DarkTextTertiary,
    onTertiary = PureBlack,
    tertiaryContainer = DarkCardElevated,
    onTertiaryContainer = PureWhite,
    error = PureWhite,
    onError = PureBlack,
    errorContainer = DarkCardElevated,
    onErrorContainer = PureWhite,
    background = PureBlack,
    onBackground = PureWhite,
    surface = PureBlack,
    onSurface = PureWhite,
    surfaceVariant = DarkCardSurface,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLowest = PureBlack,
    surfaceContainerLow = DarkSurfaceBase,
    surfaceContainer = DarkCardSurface,
    surfaceContainerHigh = DarkCardElevated,
    surfaceContainerHighest = DarkCardPressed,
    outline = DarkHairline,
    outlineVariant = DarkCardElevated
)

private val LocalMindLightColorScheme = lightColorScheme(
    primary = ObsidianInk,
    onPrimary = PureWhite,
    primaryContainer = LightSurfaceElevated,
    onPrimaryContainer = ObsidianInk,
    secondary = LightTextSecondary,
    onSecondary = PureWhite,
    secondaryContainer = LightSurfaceMuted,
    onSecondaryContainer = ObsidianInk,
    tertiary = LightTextTertiary,
    onTertiary = PureWhite,
    tertiaryContainer = LightSurfaceMuted,
    onTertiaryContainer = ObsidianInk,
    error = ObsidianInk,
    onError = PureWhite,
    errorContainer = LightSurfaceElevated,
    onErrorContainer = ObsidianInk,
    background = LightPaperBg,
    onBackground = ObsidianInk,
    surface = LightCardSurface,
    onSurface = ObsidianInk,
    surfaceVariant = LightSurfaceMuted,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLowest = LightCardSurface,
    surfaceContainerLow = LightPaperBg,
    surfaceContainer = LightCardSurface,
    surfaceContainerHigh = LightSurfaceMuted,
    surfaceContainerHighest = LightSurfaceElevated,
    outline = LightHairline,
    outlineVariant = LightSurfaceMuted
)

val LocalMindShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

@Composable
fun LocalMindTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    roleplayActionColorPreset: RoleplayActionColorPreset = RoleplayActionColorPreset.AMBER,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> LocalMindDarkColorScheme
        else -> LocalMindLightColorScheme
    }

    val resolvedActionColor = roleplayActionColorPreset.colorForTheme(darkTheme)

    CompositionLocalProvider(
        LocalRoleplayActionColor provides resolvedActionColor,
        LocalRoleplayDarkTheme provides darkTheme
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = LocalMindTypography,
            shapes = LocalMindShapes,
            content = content
        )
    }
}
