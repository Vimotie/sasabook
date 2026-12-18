package com.example.audiobook

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Light = lightColorScheme(
    primary = Color(0xFF8A5A2B), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDBC), onPrimaryContainer = Color(0xFF2D1600),
    background = Color(0xFFFFFBF7), surface = Color(0xFFFFFBF7))
private val Dark = darkColorScheme(
    primary = Color(0xFFEFB97F), onPrimary = Color(0xFF4A2800),
    primaryContainer = Color(0xFF6A4015), onPrimaryContainer = Color(0xFFFFDDBC),
    background = Color(0xFF17130F), surface = Color(0xFF17130F))

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
