package com.example.pagecounter.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val CursorDarkScheme = darkColorScheme(
    primary = CursorAccent,
    onPrimary = CursorText,
    surface = CursorSurface,
    onSurface = CursorText,
    background = CursorBg,
    onBackground = CursorText,
    surfaceVariant = CursorSurfaceHi,
    onSurfaceVariant = CursorTextDim,
    outline = CursorBorder,
    error = CursorError,
    onError = CursorText
)

@Composable
fun PageCounterTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = CursorBg.toArgb()
            window.navigationBarColor = CursorBg.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }
    MaterialTheme(
        colorScheme = CursorDarkScheme,
        typography = Typography,
        content = content
    )
}
