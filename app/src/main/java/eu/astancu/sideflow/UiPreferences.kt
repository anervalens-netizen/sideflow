package eu.astancu.sideflow

import android.content.Context
import android.content.SharedPreferences

/** Portable appearance values. Imports are validated before any preference is written. */
data class UiSettings(
    val themeMode: String = "system",
    val panelWidthDp: Int = 200,
    val iconSizeDp: Int = 52,
    val compact: Boolean = false,
    val haptics: Boolean = true,
) {
    fun checked(): UiSettings = apply {
        require(themeMode in THEME_MODES) { "Unsupported theme" }
        require(panelWidthDp in PANEL_WIDTH_MIN..PANEL_WIDTH_MAX) { "Invalid panel width" }
        require(iconSizeDp in ICON_SIZE_MIN..ICON_SIZE_MAX) { "Invalid icon size" }
    }

    companion object {
        val THEME_MODES: Set<String> = setOf("system", "light", "dark", "oled")
        const val PANEL_WIDTH_MIN = 160
        const val PANEL_WIDTH_MAX = 280
        const val ICON_SIZE_MIN = 40
        const val ICON_SIZE_MAX = 64
    }
}

class UiPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var themeMode: String
        get() = prefs.safeString(KEY_THEME, "system").takeIf { it in UiSettings.THEME_MODES } ?: "system"
        set(value) {
            require(value in UiSettings.THEME_MODES) { "Unsupported theme" }
            prefs.edit().putString(KEY_THEME, value).apply()
        }

    var panelWidthDp: Int
        get() = prefs.safeInt(KEY_WIDTH, 200).coerceIn(UiSettings.PANEL_WIDTH_MIN, UiSettings.PANEL_WIDTH_MAX)
        set(value) { prefs.edit().putInt(KEY_WIDTH, value.coerceIn(UiSettings.PANEL_WIDTH_MIN, UiSettings.PANEL_WIDTH_MAX)).apply() }

    var iconSizeDp: Int
        get() = prefs.safeInt(KEY_ICON, 52).coerceIn(UiSettings.ICON_SIZE_MIN, UiSettings.ICON_SIZE_MAX)
        set(value) { prefs.edit().putInt(KEY_ICON, value.coerceIn(UiSettings.ICON_SIZE_MIN, UiSettings.ICON_SIZE_MAX)).apply() }

    var compact: Boolean
        get() = prefs.safeBoolean(KEY_COMPACT, false)
        set(value) { prefs.edit().putBoolean(KEY_COMPACT, value).apply() }

    var haptics: Boolean
        get() = prefs.safeBoolean(KEY_HAPTICS, true)
        set(value) { prefs.edit().putBoolean(KEY_HAPTICS, value).apply() }

    fun snapshot() = UiSettings(themeMode, panelWidthDp, iconSizeDp, compact, haptics)

    /** The caller runs durable restore operations off the main thread and checks this result. */
    fun apply(settings: UiSettings): Boolean {
        settings.checked()
        return prefs.edit()
            .putString(KEY_THEME, settings.themeMode)
            .putInt(KEY_WIDTH, settings.panelWidthDp)
            .putInt(KEY_ICON, settings.iconSizeDp)
            .putBoolean(KEY_COMPACT, settings.compact)
            .putBoolean(KEY_HAPTICS, settings.haptics)
            .commit()
    }

    companion object {
        private const val PREFS = "minimal_appearance"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_WIDTH = "panel_width_dp"
        private const val KEY_ICON = "icon_size_dp"
        private const val KEY_COMPACT = "compact"
        private const val KEY_HAPTICS = "haptics"
    }
}

// An old or manually restored preference with the wrong type must not prevent opening settings.
internal fun SharedPreferences.safeInt(key: String, fallback: Int): Int =
    try { getInt(key, fallback) } catch (_: ClassCastException) { fallback }

internal fun SharedPreferences.safeString(key: String, fallback: String): String =
    try { getString(key, fallback) ?: fallback } catch (_: ClassCastException) { fallback }

internal fun SharedPreferences.safeBoolean(key: String, fallback: Boolean): Boolean =
    try { getBoolean(key, fallback) } catch (_: ClassCastException) { fallback }
