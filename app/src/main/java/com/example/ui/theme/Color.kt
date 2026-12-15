package com.example.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Comic Hub Logo Palette (#1C1720 Obsidian Plum, #F5F1EB Editorial Cream, #B492EB Luminous Lavender, #75717A Halftone Slate)
val StudioObsidianBg = Color(0xFF141018)
val StudioObsidianSurface = Color(0xFF1C1720)
val StudioObsidianElevated = Color(0xFF272130)
val StudioObsidianBorder = Color(0xFF3A3147)
val StudioObsidianDeep = Color(0xFF110D15)
val StudioTerminalBg = Color(0xFF0E0B12)

val StudioCream = Color(0xFFF5F1EB)
val StudioTextMuted = Color(0xFFAEA5BA)

val StudioLavender = Color(0xFFB492EB)
val StudioLavenderDeep = Color(0xFF8C63D2)
val StudioLavenderSoft = Color(0xFFD6C2F7)
val StudioLavenderContainer = Color(0xFF312447)

val StudioPeriwinkle = Color(0xFF9F8BE0)
val StudioPeriwinkleContainer = Color(0xFF2B2542)

val StudioWarmCreamContainer = Color(0xFF332D3B)

val StudioSuccess = Color(0xFF4ADE80)
val StudioWarning = Color(0xFFFBBF24)
val StudioError = Color(0xFFFB7185)
val StudioInfoSky = Color(0xFF7DD3FC)

// Paper Light mode palette (harmonized with the logo's cream page & lavender pencil)
val LightBg = Color(0xFFF7F4EF)
val LightSurface = Color(0xFFFFFFFF)
val LightElevated = Color(0xFFEEEAF6)
val LightBorder = Color(0xFFD8D0E5)
val LightTextPrimary = Color(0xFF1C1720)
val LightTextMuted = Color(0xFF5D546B)
val LavenderPrimaryLight = Color(0xFF6D46C1)
val InkSecondaryLight = Color(0xFF2B2333)
val SlateTertiaryLight = Color(0xFF7B66A8)

// Backwards-compatible token aliases mapped to the new Comic Hub Logo Palette
val ComicInkBg = StudioObsidianBg
val ComicInkSurface = StudioObsidianSurface
val ComicInkElevated = StudioObsidianElevated
val ComicInkBorder = StudioObsidianBorder
val ComicInkDeep = StudioObsidianDeep
val ComicTerminalBg = StudioTerminalBg

val ComicTextPrimary = StudioCream
val ComicTextMuted = StudioTextMuted

val ComicCrimson = StudioLavender
val ComicCrimsonDeep = StudioLavenderDeep
val ComicCrimsonContainer = StudioLavenderContainer

val ComicYellow = StudioLavenderSoft
val ComicYellowContainer = StudioWarmCreamContainer

val ComicAmber = StudioPeriwinkle
val ComicAmberContainer = StudioPeriwinkleContainer

val ComicSuccess = StudioSuccess
val ComicError = StudioError
val ComicInfoSky = StudioInfoSky

// Shared Comic Hub Logo Palette Gradients
val ComicBrandGradient =
  Brush.horizontalGradient(listOf(StudioLavenderDeep, StudioLavender, StudioLavenderSoft))
val ComicAccentRuleGradient =
  Brush.horizontalGradient(listOf(StudioLavenderDeep, StudioLavender, StudioLavenderSoft, StudioCream.copy(alpha = 0.75f)))
val ComicPrimaryButtonGradient =
  Brush.horizontalGradient(listOf(StudioLavenderDeep, StudioLavender))
val ComicGoldButtonGradient =
  Brush.horizontalGradient(listOf(StudioLavender, StudioLavenderSoft))
val ComicSuccessGradient =
  Brush.horizontalGradient(listOf(StudioSuccess, StudioLavenderSoft))
val ComicHeaderAmbientGradient =
  Brush.verticalGradient(
    listOf(
      StudioLavender.copy(alpha = 0.16f),
      StudioPeriwinkle.copy(alpha = 0.05f),
      Color.Transparent,
    )
  )

// Translucent Glassmorphism Tokens & Brushes
val ComicGlassBgDark = StudioObsidianSurface.copy(alpha = 0.72f)
val ComicGlassBgElevated = StudioObsidianElevated.copy(alpha = 0.78f)
val ComicGlassBgSubtle = StudioObsidianBg.copy(alpha = 0.62f)
val ComicGlassSpecularBorder =
  Brush.linearGradient(
    listOf(
      StudioCream.copy(alpha = 0.22f),
      StudioLavender.copy(alpha = 0.28f),
      StudioPeriwinkle.copy(alpha = 0.18f),
      StudioCream.copy(alpha = 0.06f),
    )
  )
val ComicGlassFillBrush =
  Brush.verticalGradient(
    listOf(
      StudioObsidianElevated.copy(alpha = 0.74f),
      StudioObsidianSurface.copy(alpha = 0.56f),
    )
  )
val ComicBottomBarGradient =
  Brush.verticalGradient(
    listOf(
      StudioObsidianElevated.copy(alpha = 0.84f),
      StudioObsidianBg.copy(alpha = 0.92f),
    )
  )
val ComicReaderTopScrim =
  Brush.verticalGradient(
    listOf(
      Color.Black.copy(alpha = 0.86f),
      StudioObsidianDeep.copy(alpha = 0.66f),
    )
  )
val ComicReaderBottomScrim =
  Brush.verticalGradient(
    listOf(
      StudioObsidianDeep.copy(alpha = 0.68f),
      Color.Black.copy(alpha = 0.88f),
    )
  )
