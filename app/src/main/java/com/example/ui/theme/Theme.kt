package com.example.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.model.AppThemeMode

private val StudioShapes =
  Shapes(
    extraSmall = RoundedCornerShape(3.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(12.dp),
  )

private val DarkColorScheme =
  darkColorScheme(
    primary = StudioLavender,
    onPrimary = StudioObsidianDeep,
    primaryContainer = StudioLavenderContainer,
    onPrimaryContainer = Color(0xFFEDE3FF),
    secondary = StudioCream,
    onSecondary = StudioObsidianSurface,
    secondaryContainer = StudioWarmCreamContainer,
    onSecondaryContainer = StudioCream,
    tertiary = StudioPeriwinkle,
    onTertiary = StudioObsidianDeep,
    tertiaryContainer = StudioPeriwinkleContainer,
    onTertiaryContainer = StudioLavenderSoft,
    background = StudioObsidianBg,
    onBackground = StudioCream,
    surface = StudioObsidianSurface,
    onSurface = StudioCream,
    surfaceVariant = StudioObsidianElevated,
    onSurfaceVariant = StudioTextMuted,
    outline = StudioObsidianBorder,
    error = StudioError,
    onError = Color(0xFF2B0710),
  )

private val LightColorScheme =
  lightColorScheme(
    primary = LavenderPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE9DFFF),
    onPrimaryContainer = Color(0xFF2A1459),
    secondary = InkSecondaryLight,
    onSecondary = StudioCream,
    secondaryContainer = Color(0xFFE7E2EE),
    onSecondaryContainer = StudioObsidianSurface,
    tertiary = SlateTertiaryLight,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEAE4F5),
    onTertiaryContainer = Color(0xFF2E224A),
    background = LightBg,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightElevated,
    onSurfaceVariant = LightTextMuted,
    outline = LightBorder,
    error = Color(0xFFDC2626),
    onError = Color.White,
  )

@Composable
fun PanelRipTheme(
  themeMode: AppThemeMode = AppThemeMode.LOGO_DARK,
  dynamicColor: Boolean = false,
  content: @Composable () -> Unit,
) {
  val useDarkTheme =
    when (themeMode) {
      AppThemeMode.LOGO_DARK -> true
      AppThemeMode.LIGHT -> false
      AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

  val colorScheme =
    when {
      dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
        val context = LocalContext.current
        if (useDarkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
      }
      useDarkTheme -> DarkColorScheme
      else -> LightColorScheme
    }

  val view = LocalView.current
  if (!view.isInEditMode) {
    SideEffect {
      val window = (view.context as? Activity)?.window ?: return@SideEffect
      val controller = WindowCompat.getInsetsController(window, view)
      controller.isAppearanceLightStatusBars = !useDarkTheme
      controller.isAppearanceLightNavigationBars = !useDarkTheme
    }
  }

  MaterialTheme(
    colorScheme = colorScheme,
    typography = Typography,
    shapes = StudioShapes,
    content = content,
  )
}
