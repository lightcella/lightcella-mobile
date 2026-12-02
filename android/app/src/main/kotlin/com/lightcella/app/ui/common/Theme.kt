package com.lightcella.app.ui.common

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lightcella.app.R

// The web app's tokens (web/src/styles/tokens.css): petrol at night, ivory stone by day, gold kept for the one
// primary action, progress and what is on or selected.
private val Dark =
    darkColorScheme(
        background = Color(0xFF011216),
        onBackground = Color(0xFFF7F3EB),
        surface = Color(0xFF011216),
        onSurface = Color(0xFFF7F3EB),
        surfaceContainerLowest = Color(0xFF0D1427),
        surfaceContainerLow = Color(0xFF121A2A),
        surfaceContainer = Color(0xFF121A2A),
        surfaceContainerHigh = Color(0xFF182036),
        surfaceContainerHighest = Color(0xFF222A40),
        surfaceVariant = Color(0xFF121A2A),
        onSurfaceVariant = Color(0xFFD6D0C7),
        primary = Color(0xFFF2B92E),
        onPrimary = Color(0xFF011216),
        primaryContainer = Color(0xFF3F2D5F),
        onPrimaryContainer = Color(0xFFF7F3EB),
        secondary = Color(0xFFD6D0C7),
        onSecondary = Color(0xFF011216),
        secondaryContainer = Color(0xFF222A40),
        onSecondaryContainer = Color(0xFFF7F3EB),
        error = Color(0xFFE0714F),
        onError = Color(0xFF011216),
        errorContainer = Color(0xFF3A1A16),
        onErrorContainer = Color(0xFFF7F3EB),
        outline = Color(0xFF6E7590),
        outlineVariant = Color(0xFF293044),
    )

private val Light =
    lightColorScheme(
        background = Color(0xFFF7F3EB),
        onBackground = Color(0xFF121A2A),
        surface = Color(0xFFF7F3EB),
        onSurface = Color(0xFF121A2A),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFFFFFFF),
        surfaceContainerHigh = Color(0xFFEDE7DC),
        surfaceContainerHighest = Color(0xFFEBE4D8),
        surfaceVariant = Color(0xFFEDE7DC),
        onSurfaceVariant = Color(0xFF3D4050),
        primary = Color(0xFF80570B),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFBEFD0),
        onPrimaryContainer = Color(0xFF121A2A),
        secondary = Color(0xFF3D4050),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFEBE4D8),
        onSecondaryContainer = Color(0xFF121A2A),
        error = Color(0xFFB8300D),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFBE8E1),
        onErrorContainer = Color(0xFF121A2A),
        outline = Color(0xFF857E73),
        outlineVariant = Color(0xFFD6D0C7),
    )

private fun inter(weight: Int) =
    Font(R.font.inter, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

private val Inter = FontFamily(inter(400), inter(500), inter(600), inter(700))

private fun style(
    size: Int,
    weight: Int = 400,
    line: Int = size * 3 / 2,
) = TextStyle(fontFamily = Inter, fontSize = size.sp, fontWeight = FontWeight(weight), lineHeight = line.sp)

private val Type =
    Typography(
        headlineSmall = style(26, 600, 32),
        titleLarge = style(20, 600, 28),
        titleMedium = style(17, 600, 24),
        titleSmall = style(15, 600, 22),
        bodyLarge = style(16),
        bodyMedium = style(15),
        bodySmall = style(14),
        labelLarge = style(15, 600, 20),
        labelMedium = style(14, 500, 20),
        labelSmall = style(12, 500, 16),
        displaySmall = style(36, 600, 44),
    )

private val Shape =
    Shapes(
        extraSmall = RoundedCornerShape(4.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(8.dp),
        large = RoundedCornerShape(12.dp),
        extraLarge = RoundedCornerShape(12.dp),
    )

@Composable
fun LightcellaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = Type,
        shapes = Shape,
        content = content,
    )
}

internal val Success = Color(0xFF8DB363)
