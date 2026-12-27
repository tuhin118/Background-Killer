package com.example.backgroundkiller

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemeMode(val title: String, val subtitle: String) {
    DEVELOPER("Developer Mode", "Deep Navy/Black with Neon Cyber HUD"),
    DARK("Dark Mode", "Clean modern dark interface"),
    LIGHT("Light Mode", "Clean high-contrast light interface")
}

enum class AppFontScale(val title: String, val scale: Float) {
    SMALL("Small (0.85x)", 0.85f),
    COMPACT("Compact Default (0.92x)", 0.92f),
    MEDIUM("Medium (1.00x)", 1.00f),
    LARGE("Large (1.15x)", 1.15f)
}

data class AppSettingsState(
    val themeMode: AppThemeMode = AppThemeMode.DEVELOPER,
    val fontScale: AppFontScale = AppFontScale.COMPACT,
    val terminalEnabled: Boolean = false
)

data class AppPalette(
    val mode: AppThemeMode,
    val isLight: Boolean,
    val isDeveloper: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val borderSubtle: Color,
    val accentGreen: Color,
    val onAccentGreen: Color,
    val accentCyan: Color,
    val onAccentCyan: Color,
    val accentRed: Color,
    val onAccentRed: Color,
    val accentPurple: Color,
    val accentOrange: Color,
    val accentBlue: Color,
    val fontFamily: FontFamily,
    val cardCorner: Dp
)

private val DeveloperPalette = AppPalette(
    mode = AppThemeMode.DEVELOPER,
    isLight = false,
    isDeveloper = true,
    background = Color(0xFF060913),
    surface = Color(0xFF0D1322),
    surfaceAlt = Color(0xFF090D18),
    textPrimary = Color(0xFFE6F1FF),
    textSecondary = Color(0xFF94A3B8),
    borderSubtle = Color(0xFF1E293B),
    accentGreen = Color(0xFF39FF14),
    onAccentGreen = Color.Black,
    accentCyan = Color(0xFF00FFFF),
    onAccentCyan = Color.Black,
    accentRed = Color(0xFFFF3131),
    onAccentRed = Color.White,
    accentPurple = Color(0xFFBF00FF),
    accentOrange = Color(0xFFFFA500),
    accentBlue = Color(0xFF1E90FF),
    fontFamily = FontFamily.Monospace,
    cardCorner = 8.dp
)

private val DarkPalette = AppPalette(
    mode = AppThemeMode.DARK,
    isLight = false,
    isDeveloper = false,
    background = Color(0xFF121212),
    surface = Color(0xFF1E1E1E),
    surfaceAlt = Color(0xFF161616),
    textPrimary = Color(0xFFECECEC),
    textSecondary = Color(0xFFA8A8A8),
    borderSubtle = Color(0xFF323232),
    accentGreen = Color(0xFF4ADE80),
    onAccentGreen = Color.Black,
    accentCyan = Color(0xFF38BDF8),
    onAccentCyan = Color.Black,
    accentRed = Color(0xFFF87171),
    onAccentRed = Color.Black,
    accentPurple = Color(0xFFC084FC),
    accentOrange = Color(0xFFFB923C),
    accentBlue = Color(0xFF60A5FA),
    fontFamily = FontFamily.SansSerif,
    cardCorner = 12.dp
)

private val LightPalette = AppPalette(
    mode = AppThemeMode.LIGHT,
    isLight = true,
    isDeveloper = false,
    background = Color(0xFFF4F6F9),
    surface = Color(0xFFFFFFFF),
    surfaceAlt = Color(0xFFE9EEF5),
    textPrimary = Color(0xFF111827),
    textSecondary = Color(0xFF4B5563),
    borderSubtle = Color(0xFFCBD5E1),
    accentGreen = Color(0xFF15803D),
    onAccentGreen = Color.White,
    accentCyan = Color(0xFF0369A1),
    onAccentCyan = Color.White,
    accentRed = Color(0xFFDC2626),
    onAccentRed = Color.White,
    accentPurple = Color(0xFF7E22CE),
    accentOrange = Color(0xFFC2410C),
    accentBlue = Color(0xFF1D4ED8),
    fontFamily = FontFamily.SansSerif,
    cardCorner = 12.dp
)

val LocalAppPalette = staticCompositionLocalOf { DeveloperPalette }

object SettingsRepository {

    private const val PREF_NAME = "AppSettingsPrefs"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_FONT_SCALE = "font_scale"
    private const val KEY_TERMINAL_ENABLED = "terminal_enabled"

    @Volatile
    private var initialized = false

    private val _state = MutableStateFlow(AppSettingsState())
    val state: StateFlow<AppSettingsState> = _state.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val savedTheme = prefs.getString(KEY_THEME_MODE, AppThemeMode.DEVELOPER.name)
            val savedScale = prefs.getString(KEY_FONT_SCALE, AppFontScale.COMPACT.name)
            val terminalOn = prefs.getBoolean(KEY_TERMINAL_ENABLED, false)

            val theme = try {
                AppThemeMode.valueOf(savedTheme ?: AppThemeMode.DEVELOPER.name)
            } catch (_: Throwable) {
                AppThemeMode.DEVELOPER
            }
            val scale = try {
                AppFontScale.valueOf(savedScale ?: AppFontScale.COMPACT.name)
            } catch (_: Throwable) {
                AppFontScale.COMPACT
            }
            _state.value = AppSettingsState(
                themeMode = theme,
                fontScale = scale,
                terminalEnabled = terminalOn
            )
            initialized = true
        }
    }

    fun setThemeMode(context: Context, mode: AppThemeMode) {
        init(context)
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.name)
            .apply()
        _state.value = _state.value.copy(themeMode = mode)
    }

    fun setFontScale(context: Context, fontScale: AppFontScale) {
        init(context)
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_FONT_SCALE, fontScale.name)
            .apply()
        _state.value = _state.value.copy(fontScale = fontScale)
    }

    fun setTerminalEnabled(context: Context, enabled: Boolean) {
        init(context)
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TERMINAL_ENABLED, enabled)
            .apply()
        _state.value = _state.value.copy(terminalEnabled = enabled)
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

@Composable
fun BackgroundKillerTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    SettingsRepository.init(context)
    val settings by SettingsRepository.state.collectAsState()

    val palette = remember(settings.themeMode) {
        when (settings.themeMode) {
            AppThemeMode.DEVELOPER -> DeveloperPalette
            AppThemeMode.DARK -> DarkPalette
            AppThemeMode.LIGHT -> LightPalette
        }
    }

    val materialScheme = remember(palette) {
        if (palette.isLight) {
            lightColorScheme(
                primary = palette.accentCyan,
                onPrimary = palette.onAccentCyan,
                secondary = palette.accentGreen,
                onSecondary = palette.onAccentGreen,
                background = palette.background,
                onBackground = palette.textPrimary,
                surface = palette.surface,
                onSurface = palette.textPrimary,
                error = palette.accentRed,
                onError = palette.onAccentRed
            )
        } else {
            darkColorScheme(
                primary = palette.accentCyan,
                onPrimary = palette.onAccentCyan,
                secondary = palette.accentGreen,
                onSecondary = palette.onAccentGreen,
                background = palette.background,
                onBackground = palette.textPrimary,
                surface = palette.surface,
                onSurface = palette.textPrimary,
                error = palette.accentRed,
                onError = palette.onAccentRed
            )
        }
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = palette.isLight
            }
        }
    }

    val baseDensity = LocalDensity.current
    val scaledDensity = remember(baseDensity, settings.fontScale) {
        Density(
            density = baseDensity.density,
            fontScale = baseDensity.fontScale * settings.fontScale.scale
        )
    }

    CompositionLocalProvider(
        LocalAppPalette provides palette,
        LocalDensity provides scaledDensity
    ) {
        MaterialTheme(
            colorScheme = materialScheme,
            content = content
        )
    }
}
