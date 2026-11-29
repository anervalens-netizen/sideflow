package eu.astancu.sideflow

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PreferencesInstrumentedTest {
    private fun isolated(check: (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "settings_test_${UUID.randomUUID()}_"
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences(prefix + name, mode)
        }
        try { check(context) } finally {
            base.deleteSharedPreferences(prefix + "minimal_handle")
            base.deleteSharedPreferences(prefix + "minimal_appearance")
        }
    }

    @Test fun upgradePreservesAdjustedHeightPositionAndLegacyInset() = isolated { context ->
        val raw = context.getSharedPreferences("minimal_handle", Context.MODE_PRIVATE)
        assertTrue(raw.edit().putInt("height_dp", 72).putInt("offset_dp", 82).putInt("inset_dp", 6).commit())
        val preferences = HandlePreferences(context)
        assertEquals(HandleSettings(72, 82, 28, 6, "right", true, 50), preferences.snapshot())
        assertFalse("Reading defaults must not migrate or reset preferences", raw.contains("transparency_percent"))
        preferences.transparencyPercent = 75
        assertEquals(HandleSettings(72, 82, 28, 6, "right", true, 75), HandlePreferences(context).snapshot())
        assertThrows(IllegalArgumentException::class.java) { preferences.transparencyPercent = 91 }
        assertEquals(75, preferences.transparencyPercent)
    }

    @Test fun newHandleDefaultsHaveZeroInsetAndHalfTransparency() = isolated { context ->
        assertEquals(HandleSettings(insetDp = 0, transparencyPercent = 50), HandlePreferences(context).snapshot())
    }

    @Test fun restoreIsDurableAndInvalidRestoreDoesNotPartlyChangePreferences() = isolated { context ->
        val handle = HandleSettings(72, 82, 32, 12, "left", true, 75)
        val appearance = UiSettings("oled", 240, 48, true, false)
        assertTrue(HandlePreferences(context).apply(handle))
        assertTrue(UiPreferences(context).apply(appearance))
        assertEquals(handle, HandlePreferences(context).snapshot())
        assertEquals(appearance, UiPreferences(context).snapshot())
        assertThrows(IllegalArgumentException::class.java) {
            HandlePreferences(context).apply(handle.copy(heightDp = 48, widthDp = 400))
        }
        assertThrows(IllegalArgumentException::class.java) {
            HandlePreferences(context).apply(handle.copy(heightDp = 48, transparencyPercent = 91))
        }
        assertThrows(IllegalArgumentException::class.java) {
            UiPreferences(context).apply(appearance.copy(themeMode = "light", panelWidthDp = -1))
        }
        assertEquals(handle, HandlePreferences(context).snapshot())
        assertEquals(appearance, UiPreferences(context).snapshot())
    }

    @Test fun malformedStoredTypesFallBackWithoutBlockingSettings() = isolated { context ->
        context.getSharedPreferences("minimal_handle", Context.MODE_PRIVATE).edit()
            .putString("height_dp", "bad").putInt("width_dp", Int.MAX_VALUE)
            .putInt("side", 1).putString("avoid_keyboard", "bad").putString("transparency_percent", "bad").commit()
        context.getSharedPreferences("minimal_appearance", Context.MODE_PRIVATE).edit()
            .putInt("theme_mode", 1).putString("icon_size_dp", "bad")
            .putInt("panel_width_dp", -100).putInt("haptics", 1).commit()
        assertEquals(HandleSettings(115, 214, 40, 0, "right", true, 50), HandlePreferences(context).snapshot())
        assertEquals(UiSettings("system", 160, 52, false, true), UiPreferences(context).snapshot())
    }

    @Test fun everyThemeKeepsTextReadableOnItsSurfaces() = isolated { context ->
        for (mode in UiSettings.THEME_MODES) {
            assertTrue(UiPreferences(context).apply(UiSettings(themeMode = mode)))
            val palette = ThemePalette.resolve(context)
            for (surface in listOf(palette.background, palette.panel, palette.card, palette.input)) {
                for (foreground in listOf(palette.text, palette.muted, palette.accent)) {
                    assertTrue("$mode contrast", ColorUtils.calculateContrast(foreground, surface) >= 4.5)
                }
            }
            assertTrue(ColorUtils.calculateContrast(palette.onAccent, palette.accent) >= 4.5)
            if (mode == "oled") assertEquals(0xFF000000.toInt(), palette.background)
        }
    }
}
