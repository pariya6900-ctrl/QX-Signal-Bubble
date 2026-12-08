package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val QxDarkColorScheme = darkColorScheme(
    primary = QxCyan,
    onPrimary = QxNavyDeep,
    primaryContainer = QxNavyElevated,
    onPrimaryContainer = QxCyan,
    secondary = QxGreen,
    onSecondary = QxNavyDeep,
    secondaryContainer = QxNavyCard,
    onSecondaryContainer = QxGreen,
    tertiary = QxAmber,
    onTertiary = QxNavyDeep,
    error = QxRed,
    onError = QxTextPrimary,
    background = QxNavyDeep,
    onBackground = QxTextPrimary,
    surface = QxNavySurface,
    onSurface = QxTextPrimary,
    surfaceVariant = QxNavyCard,
    onSurfaceVariant = QxTextSecondary,
    outline = QxBorderSubtle,
)

@Composable
fun QXSignalBubbleTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = QxDarkColorScheme,
        typography = Typography,
        content = content,
    )
}
