package com.haebi.fitpartner.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF171717),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE7E7E7),
    onPrimaryContainer = Color(0xFF171717),
    secondary = Color(0xFF525252),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDEDED),
    onSecondaryContainer = Color(0xFF171717),
    background = Color.White,
    onBackground = Color(0xFF171717),
    surface = Color.White,
    onSurface = Color(0xFF171717),
    surfaceVariant = Color(0xFFF2F2F2),
    onSurfaceVariant = Color(0xFF525252),
    outline = Color(0xFF767676),
    outlineVariant = Color(0xFFD6D6D6),
    error = Color(0xFFB3261E),
    onError = Color.White,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFF1F1F1),
    onPrimary = Color(0xFF171717),
    primaryContainer = Color(0xFF404040),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFFD0D0D0),
    onSecondary = Color(0xFF242424),
    secondaryContainer = Color(0xFF343434),
    onSecondaryContainer = Color.White,
    background = Color(0xFF171717),
    onBackground = Color(0xFFF1F1F1),
    surface = Color(0xFF171717),
    onSurface = Color(0xFFF1F1F1),
    surfaceVariant = Color(0xFF292929),
    onSurfaceVariant = Color(0xFFCCCCCC),
    outline = Color(0xFF9B9B9B),
    outlineVariant = Color(0xFF484848),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

@Composable
fun FitPartnerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        content = content,
    )
}
