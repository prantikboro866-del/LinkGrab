package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LinkGrabDarkColorScheme =
  darkColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1D2952),
    onPrimaryContainer = TextPrimaryDark,
    secondary = BrandCyan,
    onSecondary = NavyVoid,
    secondaryContainer = Color(0xFF132E47),
    onSecondaryContainer = TextPrimaryDark,
    tertiary = BrandPink,
    onTertiary = Color.White,
    background = NavyVoid,
    onBackground = TextPrimaryDark,
    surface = NavySurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = NavySurfaceElevated,
    onSurfaceVariant = TextSecondaryDark,
    outline = NavyBorder,
    error = StatusError,
    onError = Color.White,
  )

private val LinkGrabLightColorScheme =
  lightColorScheme(
    primary = BrandIndigo,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = TextPrimaryLight,
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = TextPrimaryLight,
    tertiary = Color(0xFFDB2777),
    onTertiary = Color.White,
    background = LightVoid,
    onBackground = TextPrimaryLight,
    surface = LightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = LightSurfaceElevated,
    onSurfaceVariant = TextSecondaryLight,
    outline = LightBorder,
    error = Color(0xFFDC2626),
    onError = Color.White,
  )

private val LinkGrabShapes =
  Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
  )

object LinkGrabTheme {
  val colors: LinkGrabExtendedColors
    @Composable @ReadOnlyComposable get() = LocalLinkGrabColors.current
}

@Composable
fun LinkGrabTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) LinkGrabDarkColorScheme else LinkGrabLightColorScheme
  val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors

  CompositionLocalProvider(LocalLinkGrabColors provides extendedColors) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = LinkGrabTypography,
      shapes = LinkGrabShapes,
      content = content,
    )
  }
}
