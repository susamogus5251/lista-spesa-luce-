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
    secondary = SageLeaf,
    onSecondary = Color.White,
    secondaryContainer = SoftSageContainer,
    onSecondaryContainer = ForestGreenDark,
    tertiary = CitrusCoral,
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
    surfaceContainerHighest = Color(0xFFE4E9E5),
    outline = WarmOutline,
    outlineVariant = WarmHairline
)

private val DarkColorScheme = darkColorScheme(
    primary = MintAccent,
    onPrimary = Color(0xFF082917),
    primaryContainer = MintDarkContainer,
    onPrimaryContainer = MintLightText,
    secondary = MintAccent,
    onSecondary = Color(0xFF082917),
    secondaryContainer = Color(0xFF1E3A2B),
    onSecondaryContainer = MintLightText,
    tertiary = AmberDark,
    onTertiary = Color(0xFF3F1D02),
    tertiaryContainer = AmberDarkContainer,
    onTertiaryContainer = AmberDealContainer,
    background = DarkBg,
    onBackground = DarkText,
    surface = DarkSurface,
    onSurface = DarkText,
    surfaceVariant = DarkCard,
    onSurfaceVariant = DarkMuted,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkCard,
    surfaceContainerHigh = DarkElevated,
    surfaceContainerHighest = Color(0xFF2D4035),
    outline = DarkOutline,
    outlineVariant = DarkHairline
)

val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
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
