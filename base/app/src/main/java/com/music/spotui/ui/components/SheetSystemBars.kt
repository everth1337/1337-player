package com.music.spotui.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/**
 * Dark system bars for a bottom sheet, called from its content. A sheet is a window of its own, so
 * the activity's settings (see the theme) do not reach it: with the phone in light mode and the
 * three-button navigation, Android laid its white scrim over the sheet's last rows.
 */
@Composable
fun SheetSystemBars() {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = generateSequence(view.parent) { it.parent }.plus(view)
            .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window ?: return@SideEffect
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.Transparent.toArgb()
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightNavigationBars = false
            isAppearanceLightStatusBars = false
        }
    }
}
