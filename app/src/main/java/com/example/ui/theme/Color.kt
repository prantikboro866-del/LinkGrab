package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Brand & Surface Tokens matching LinkGrab visual specification
val NavyVoid = Color(0xFF050816)
val NavySurface = Color(0xFF0B1124)
val NavySurfaceElevated = Color(0xFF111831)
val NavyInputBg = Color(0xFF0E152B)
val NavyBorder = Color(0xFF232E4D)
val NavyBorderFocused = Color(0xFF4F8BFF)

val LightVoid = Color(0xFFF3F6FF)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceElevated = Color(0xFFE9EFFD)
val LightInputBg = Color(0xFFF8FAFF)
val LightBorder = Color(0xFFD5DFF5)
val LightBorderFocused = Color(0xFF3B6EF6)

val BrandBlue = Color(0xFF4F8BFF)
val BrandCyan = Color(0xFF38BDF8)
val BrandIndigo = Color(0xFF4F46E5)
val BrandTeal = Color(0xFF0D9488)
val BrandPurple = Color(0xFF8B5CF6)
val BrandPink = Color(0xFFEC4899)
val SunGold = Color(0xFFFACC15)

val TextPrimaryDark = Color(0xFFF1F5F9)
val TextSecondaryDark = Color(0xFF94A3B8)
val TextMutedDark = Color(0xFF64748B)

val TextPrimaryLight = Color(0xFF0F172A)
val TextSecondaryLight = Color(0xFF475569)
val TextMutedLight = Color(0xFF64748B)

val StatusSuccess = Color(0xFF22C55E)
val StatusWarning = Color(0xFFF59E0B)
val StatusError = Color(0xFFEF4444)

@Immutable
data class LinkGrabExtendedColors(
  val isDark: Boolean,
  val canvasBg: Color,
  val glassCardBg: Color,
  val glassCardBorder: Color,
  val inputFieldBg: Color,
  val inputFieldBorder: Color,
  val textPrimary: Color,
  val textSecondary: Color,
  val textMuted: Color,
  val pillBg: Color,
  val pillBorder: Color,
  val radialGlowTop: Color,
  val radialGlowAccent: Color,
  val heroTextBrush: Brush,
  val logoBorderBrush: Brush,
  val primaryActionBrush: Brush,
  val disabledActionBrush: Brush,
  val shieldTint: Color,
  val helpTint: Color,
  val historyTint: Color,
  val themeIconTint: Color,
  val successTint: Color,
  val warningTint: Color,
  val errorTint: Color,
)

val DarkExtendedColors =
  LinkGrabExtendedColors(
    isDark = true,
    canvasBg = NavyVoid,
    glassCardBg = Color(0xCC0D1326),
    glassCardBorder = Color(0xFF1F2A48),
    inputFieldBg = Color(0xFF101830),
    inputFieldBorder = Color(0xFF273456),
    textPrimary = TextPrimaryDark,
    textSecondary = TextSecondaryDark,
    textMuted = TextMutedDark,
    pillBg = Color(0xFF17203A),
    pillBorder = Color(0xFF2A385C),
    radialGlowTop = Color(0x334F46E5),
    radialGlowAccent = Color(0x26EC4899),
    heroTextBrush = Brush.horizontalGradient(listOf(BrandBlue, BrandCyan, BrandPink)),
    logoBorderBrush = Brush.linearGradient(listOf(BrandBlue, BrandPurple, BrandPink)),
    primaryActionBrush = Brush.horizontalGradient(listOf(BrandIndigo, BrandTeal)),
    disabledActionBrush = Brush.horizontalGradient(listOf(Color(0xFF282B54), Color(0xFF1A4352))),
    shieldTint = Color(0xFF818CF8),
    helpTint = BrandPink,
    historyTint = BrandCyan,
    themeIconTint = SunGold,
    successTint = StatusSuccess,
    warningTint = StatusWarning,
    errorTint = StatusError,
  )

val LightExtendedColors =
  LinkGrabExtendedColors(
    isDark = false,
    canvasBg = LightVoid,
    glassCardBg = Color(0xEBFFFFFF),
    glassCardBorder = LightBorder,
    inputFieldBg = LightInputBg,
    inputFieldBorder = Color(0xFFC6D4F0),
    textPrimary = TextPrimaryLight,
    textSecondary = TextSecondaryLight,
    textMuted = TextMutedLight,
    pillBg = Color(0xFFE5ECFC),
    pillBorder = Color(0xFFC3D2F5),
    radialGlowTop = Color(0x264F8BFF),
    radialGlowAccent = Color(0x1CEC4899),
    heroTextBrush = Brush.horizontalGradient(listOf(BrandIndigo, Color(0xFF0284C7), BrandPink)),
    logoBorderBrush = Brush.linearGradient(listOf(BrandBlue, BrandPurple, BrandPink)),
    primaryActionBrush = Brush.horizontalGradient(listOf(BrandIndigo, BrandTeal)),
    disabledActionBrush = Brush.horizontalGradient(listOf(Color(0xFFA5B4FC), Color(0xFF99F6E4))),
    shieldTint = BrandIndigo,
    helpTint = Color(0xFFDB2777),
    historyTint = Color(0xFF0284C7),
    themeIconTint = BrandIndigo,
    successTint = Color(0xFF16A34A),
    warningTint = Color(0xFFD97706),
    errorTint = Color(0xFFDC2626),
  )

val LocalLinkGrabColors = staticCompositionLocalOf { DarkExtendedColors }
