package com.xq55.mybox

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Light or dark as chosen in the store, or whatever the phone uses. */
enum class Look { PHONE, LIGHT, DARK }

/** Android 12 and later make colours from the phone's wallpaper. */
internal val hasPhoneColors = Build.VERSION.SDK_INT >= 31

/** Android 12+: the opening screen, drawn before the app starts, uses the chosen look too. */
internal fun tellSystemTheLook(context: Context) {
    if (Build.VERSION.SDK_INT < 31) return
    context.getSystemService(UiModeManager::class.java).setApplicationNightMode(
        when (Settings.look(context).value) {
            Look.LIGHT -> UiModeManager.MODE_NIGHT_NO
            Look.DARK -> UiModeManager.MODE_NIGHT_YES
            Look.PHONE -> UiModeManager.MODE_NIGHT_AUTO // for one app this means: as the phone
        }
    )
}

/** The window's colours before the store is drawn: the phone's, or XQ55's when chosen and before Android 12. */
internal fun openingTheme(context: Context): Int =
    if (Settings.xq55Colors(context).value) R.style.Theme_XQ55Apps_Brand else R.style.Theme_XQ55Apps_Phone

/** Android 12+: the opening screen of the next start is in the chosen colours too. The system remembers it. */
internal fun tellSystemTheColours(activity: Activity?) {
    if (Build.VERSION.SDK_INT >= 31) activity?.splashScreen?.setSplashScreenTheme(openingTheme(activity))
}

/** Saves the look and redraws the store in it. Installs under way are not touched. */
internal fun chooseLook(activity: Activity?, context: Context, look: Look) {
    if (Settings.look(context).value == look) return
    Settings.setLook(context, look)
    // On Android 12+ the system redraws the screen when told; before it, ask for that here.
    if (Build.VERSION.SDK_INT >= 31) tellSystemTheLook(context) else activity?.recreate()
}

/** The header's colours. [brand]: the site's black and gold, the same in light and dark. */
data class HeaderColors(
    val brand: Boolean,
    val background: Color, val text: Color, val accent: Color, val glow: Color,
    val goldLight: Color, val goldMid: Color, val goldDark: Color,
)

internal val LocalHeaderColors = staticCompositionLocalOf<HeaderColors> { error("StoreTheme missing") }

/**
 * XQ55's own colours, from res/values/colors.xml (light) and res/values-night/colors.xml (dark),
 * where each background has its own text colour.
 */
@Composable
private fun xq55ColorScheme(dark: Boolean): ColorScheme {
    val surface = colorResource(R.color.bg_surface)
    val onSurface = colorResource(R.color.text_on_surface)
    val onSurfaceVariant = colorResource(R.color.text_on_surface_variant)
    val muted = colorResource(R.color.bg_muted)
    val elevated = colorResource(R.color.bg_elevated)
    val primary = colorResource(R.color.bg_primary)
    val onPrimary = colorResource(R.color.text_on_primary)
    val secondary = colorResource(R.color.bg_secondary)
    val onSecondary = colorResource(R.color.text_on_secondary)
    val danger = colorResource(R.color.bg_danger)
    val onDanger = colorResource(R.color.text_on_danger)
    val outline = colorResource(R.color.outline)
    val outlineVariant = colorResource(R.color.outline_variant)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary, onPrimary = onPrimary,
        primaryContainer = secondary, onPrimaryContainer = onSecondary,
        secondary = primary, onSecondary = onPrimary,
        secondaryContainer = secondary, onSecondaryContainer = onSecondary,
        tertiary = primary, onTertiary = onPrimary,
        tertiaryContainer = secondary, onTertiaryContainer = onSecondary,
        background = surface, onBackground = onSurface,
        surface = surface, onSurface = onSurface,
        surfaceVariant = muted, onSurfaceVariant = onSurfaceVariant,
        surfaceTint = primary, inverseSurface = onSurface, inverseOnSurface = surface,
        inversePrimary = secondary,
        error = danger, onError = onDanger, errorContainer = danger, onErrorContainer = onDanger,
        outline = outline, outlineVariant = outlineVariant,
        surfaceBright = elevated, surfaceDim = surface,
        surfaceContainerLowest = surface, surfaceContainerLow = elevated,
        surfaceContainer = elevated, surfaceContainerHigh = elevated,
        surfaceContainerHighest = muted,
        scrim = colorResource(R.color.bg_header),
    )
}

/** Emphasized text is bold: Arabic fonts on many phones have no medium weight, so it would look plain. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val StoreTypography = Typography().run {
    copy(
        titleLargeEmphasized = titleLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        titleMediumEmphasized = titleMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        labelMediumEmphasized = labelMediumEmphasized.copy(fontWeight = FontWeight.Bold),
    )
}

/**
 * Material 3 Expressive with its standard shapes and springy motion, in the phone's colours,
 * or in XQ55's when chosen in the menu and before Android 12. [phone]: other phone colours, for tests.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StoreTheme(phone: ColorScheme? = null, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val brand = !hasPhoneColors || Settings.xq55Colors(context).collectAsStateWithLifecycle().value
    val scheme = when {
        brand -> xq55ColorScheme(dark)
        phone != null -> phone
        dark -> dynamicDarkColorScheme(context)
        else -> dynamicLightColorScheme(context)
    }
    val header = HeaderColors(
        brand = brand,
        background = if (brand) colorResource(R.color.bg_header) else scheme.surface,
        text = if (brand) colorResource(R.color.text_on_header) else scheme.onSurface,
        accent = if (brand) colorResource(R.color.accent_on_header) else scheme.primary,
        glow = colorResource(R.color.header_glow),
        goldLight = colorResource(R.color.brand_gold_light),
        goldMid = colorResource(R.color.brand_gold_mid),
        goldDark = colorResource(R.color.brand_gold_dark),
    )
    SystemBars(header.background, scheme.surface, darkIcons = !brand && !dark)
    CompositionLocalProvider(LocalHeaderColors provides header) {
        MaterialExpressiveTheme(
            colorScheme = scheme, motionScheme = MotionScheme.expressive(), typography = StoreTypography, content = content,
        )
    }
}

/** The status bar continues the header, with icons that can be read on it. */
@Composable
private fun SystemBars(status: Color, navigation: Color, darkIcons: Boolean) {
    val window = LocalActivity.current?.window ?: return
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = darkIcons
        // Android 15 and later draw the app behind the bars. Before Android 12 the theme's colours are right.
        if (Build.VERSION.SDK_INT in 31..34) @Suppress("DEPRECATION") {
            window.statusBarColor = status.toArgb()
            window.navigationBarColor = navigation.toArgb()
        }
    }
}
