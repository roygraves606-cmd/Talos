package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Pure Monochrome Dark Mode Palette (Strictly Black, White & Neutral Grayscale)
val PureBlack = Color(0xFF000000)
val DarkSurfaceBase = Color(0xFF0A0A0A)
val DarkCardSurface = Color(0xFF111111)
val DarkCardElevated = Color(0xFF1A1A1A)
val DarkCardPressed = Color(0xFF222222)
val DarkHairline = Color(0xFF262626)
val PureWhite = Color(0xFFFFFFFF)
val DarkTextSecondary = Color(0xFFA1A1AA)
val DarkTextTertiary = Color(0xFF71717A)

// Minimal Editorial Light Mode Palette
val LightPaperBg = Color(0xFFFAFAFA)
val LightCardSurface = Color(0xFFFFFFFF)
val LightSurfaceMuted = Color(0xFFF4F4F5)
val LightSurfaceElevated = Color(0xFFE4E4E7)
val LightHairline = Color(0xFFE4E4E7)
val ObsidianInk = Color(0xFF09090B)
val LightTextSecondary = Color(0xFF52525B)
val LightTextTertiary = Color(0xFF71717A)

// Roleplay *action* / **action** Highlight Tokens
val ActionAmberDark = Color(0xFFFBBF24)
val ActionAmberLight = Color(0xFFB45309)
val ActionCyanDark = Color(0xFF38BDF8)
val ActionCyanLight = Color(0xFF0369A1)
val ActionVioletDark = Color(0xFFC084FC)
val ActionVioletLight = Color(0xFF7E22CE)
val ActionRoseDark = Color(0xFFFB7185)
val ActionRoseLight = Color(0xFFBE123C)
val ActionEmeraldDark = Color(0xFF34D399)
val ActionEmeraldLight = Color(0xFF047857)

enum class RoleplayActionColorPreset(
    val label: String,
    val darkColor: Color,
    val lightColor: Color
) {
    AMBER("Amber", ActionAmberDark, ActionAmberLight),
    CYAN("Cyan", ActionCyanDark, ActionCyanLight),
    VIOLET("Violet", ActionVioletDark, ActionVioletLight),
    ROSE("Rose", ActionRoseDark, ActionRoseLight),
    EMERALD("Emerald", ActionEmeraldDark, ActionEmeraldLight);

    fun colorForTheme(darkTheme: Boolean): Color = if (darkTheme) darkColor else lightColor
}

