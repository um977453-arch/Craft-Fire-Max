package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val LeagueMaxColorScheme =
  darkColorScheme(
    primary = BlazeGold,
    onPrimary = TacticalNavyDeep,
    secondary = BlazeOrange,
    onSecondary = TextPrimary,
    tertiary = CyberCyan,
    background = TacticalNavyDeep,
    onBackground = TextPrimary,
    surface = TacticalNavySurface,
    onSurface = TextPrimary,
    surfaceVariant = TacticalNavyElevated,
    onSurfaceVariant = TextMuted,
    error = AlertCrimson,
    onError = TextPrimary,
  )

@Composable
fun MyApplicationTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = LeagueMaxColorScheme,
    typography = Typography,
    content = content,
  )
}
