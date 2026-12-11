package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = ForestGreen,
    onPrimary = Color.White,
    primaryContainer = MintWash,
    onPrimaryContainer = ForestGreenDark,
    secondary = Terracotta,
    onSecondary = Color.White,
    secondaryContainer = TerracottaLight,
    onSecondaryContainer = Color(0xFF7C2D12),
    tertiary = AmberDeal,
    onTertiary = Color.White,
    tertiaryContainer = AmberDealContainer,
    onTertiaryContainer = Color(0xFF78350F),
    background = WarmCream,
    onBackground = EspressoInk,
    surface = WarmCream,
    onSurface = EspressoInk,
    surfaceVariant = SoftParchment,
    onSurfaceVariant = OliveMuted,
    surfaceContainerLow = PureCard,
    surfaceContainer = SoftParchment,
    surfaceContainerHigh = SoftSageContainer,
    outline = WarmOutline,
    outlineVariant = Color(0xFFE5E0D5)
)

private val DarkColorScheme = darkColorScheme(
    primary = MintAccent,
    onPrimary = Color(0xFF0A2E1A),
    primaryContainer = ForestGreenDark,
    onPrimaryContainer = MintWash,
    secondary = PeachDeal,
    onSecondary = Color(0xFF4A1804),
    secondaryContainer = Color(0xFF5D2711),
    onSecondaryContainer = TerracottaLight,
    tertiary = Color(0xFFFBBF24),
    onTertiary = Color(0xFF451A03),
    tertiaryContainer = Color(0xFF583406),
    onTertiaryContainer = AmberDealContainer,
    background = DarkBg,
    onBackground = DarkText,
    surface = DarkSurface,
    onSurface = DarkText,
    surfaceVariant = DarkCard,
    onSurfaceVariant = DarkMuted,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkCard,
    surfaceContainerHigh = Color(0xFF2A3D30),
    outline = Color(0xFF3A4E41),
    outlineVariant = Color(0xFF29382E)
)

val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun SpesaVicinoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content
    )
}
