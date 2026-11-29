package eu.astancu.sideflow

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Window
import androidx.annotation.RequiresApi
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat

/** Opaque surfaces avoid accidental low-contrast text over the application below the sidebar. */
data class ThemePalette(
    val background: Int,
    val panel: Int,
    val card: Int,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val onAccent: Int,
    val input: Int,
    val border: Int,
    val isDark: Boolean,
) {
    @Suppress("DEPRECATION")
    fun applyTo(window: Window) {
        window.setBackgroundDrawable(ColorDrawable(background))
        window.statusBarColor = background
        val supportsDarkNavigationIcons = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1
        window.navigationBarColor = if (!supportsDarkNavigationIcons && !isDark) {
            window.context.getColor(R.color.sideflow_background_dark)
        } else background
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = supportsDarkNavigationIcons && !isDark
        }
    }

    private fun readable(): ThemePalette {
        val surfaces = intArrayOf(background, panel, card, input)
        return copy(
            text = readableOn(text, surfaces),
            muted = readableOn(muted, surfaces),
            accent = readableOn(accent, surfaces),
            onAccent = readableOn(onAccent, intArrayOf(readableOn(accent, surfaces))),
        )
    }

    companion object {
        fun activityTheme(context: Context): Int =
            if (dark(context, UiPreferences(context).themeMode)) R.style.Theme_SideFlow_Dark else R.style.Theme_SideFlow

        fun resolve(context: Context): ThemePalette {
            val mode = UiPreferences(context).themeMode
            val isDark = dark(context, mode)
            val base = if (Build.VERSION.SDK_INT >= 31) dynamic(context, isDark) else fallback(isDark)
            return if (mode == "oled") {
                base.copy(
                    background = Color.BLACK,
                    panel = 0xFF090909.toInt(),
                    card = 0xFF1B1917.toInt(),
                    input = 0xFF28231F.toInt(),
                    border = 0xFF514942.toInt(),
                ).readable()
            } else base.readable()
        }

        private fun dark(context: Context, mode: String): Boolean = when (mode) {
            "dark", "oled" -> true
            "light" -> false
            else -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }

        @RequiresApi(31)
        private fun dynamic(context: Context, dark: Boolean): ThemePalette {
            fun color(id: Int) = ColorUtils.setAlphaComponent(context.getColor(id), 255)
            return if (dark) ThemePalette(
                background = color(android.R.color.system_neutral1_1000),
                panel = color(android.R.color.system_neutral1_900),
                card = color(android.R.color.system_neutral2_800),
                text = color(android.R.color.system_neutral1_50),
                muted = color(android.R.color.system_neutral2_200),
                accent = color(android.R.color.system_accent1_200),
                onAccent = color(android.R.color.system_accent1_800),
                input = color(android.R.color.system_neutral2_700),
                border = color(android.R.color.system_neutral2_600),
                isDark = true,
            ) else ThemePalette(
                background = color(android.R.color.system_neutral1_50),
                panel = color(android.R.color.system_neutral1_10),
                card = color(android.R.color.system_neutral2_100),
                text = color(android.R.color.system_neutral1_900),
                muted = color(android.R.color.system_neutral2_700),
                accent = color(android.R.color.system_accent1_700),
                onAccent = color(android.R.color.system_accent1_0),
                input = color(android.R.color.system_neutral2_100),
                border = color(android.R.color.system_neutral2_400),
                isDark = false,
            )
        }

        private fun fallback(dark: Boolean): ThemePalette = if (dark) ThemePalette(
            background = 0xFF171210.toInt(), panel = 0xFF281F1B.toInt(), card = 0xFF382A24.toInt(),
            text = 0xFFF8EADF.toInt(), muted = 0xFFD1BFB1.toInt(), accent = 0xFFF1C4A7.toInt(),
            onAccent = 0xFF452B1D.toInt(), input = 0xFF4A352A.toInt(), border = 0xFF716055.toInt(), isDark = true,
        ) else ThemePalette(
            background = 0xFFFFF4EA.toInt(), panel = 0xFFFFF8F2.toInt(), card = 0xFFF1E0D2.toInt(),
            text = 0xFF2C1C13.toInt(), muted = 0xFF655044.toInt(), accent = 0xFF825236.toInt(),
            onAccent = 0xFFFFF8F2.toInt(), input = 0xFFF1E0D2.toInt(), border = 0xFFB19988.toInt(), isDark = false,
        )

        /** Keep all text roles readable if an OEM supplies unusually tinted system resources. */
        private fun readableOn(candidate: Int, surfaces: IntArray): Int {
            fun minimum(color: Int) = surfaces.minOf { ColorUtils.calculateContrast(color, it) }
            if (minimum(candidate) >= 4.5) return candidate
            return if (minimum(Color.WHITE) >= minimum(Color.BLACK)) Color.WHITE else Color.BLACK
        }
    }
}
