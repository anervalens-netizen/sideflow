package eu.astancu.sideflow

import org.junit.Assert.*
import org.junit.Test

class SettingsValidationTest {
    @Test fun importedSettingsRejectUnknownModesAndUnsafeGeometry() {
        val invalidUi = listOf(
            UiSettings(themeMode = "automatic"), UiSettings(panelWidthDp = 159),
            UiSettings(panelWidthDp = Int.MAX_VALUE), UiSettings(iconSizeDp = 39), UiSettings(iconSizeDp = 65),
        )
        invalidUi.forEach { assertThrows(IllegalArgumentException::class.java) { it.checked() } }
        val invalidHandles = listOf(
            HandleSettings(heightDp = 47), HandleSettings(heightDp = 201),
            HandleSettings(offsetDp = Int.MIN_VALUE), HandleSettings(offsetDp = 501),
            HandleSettings(widthDp = 15), HandleSettings(widthDp = 41),
            HandleSettings(insetDp = -1), HandleSettings(insetDp = 25), HandleSettings(side = "bottom"),
            HandleSettings(transparencyPercent = -1), HandleSettings(transparencyPercent = 91),
        )
        invalidHandles.forEach { assertThrows(IllegalArgumentException::class.java) { it.checked() } }
    }

    @Test fun validBackupValuesRemainExact() {
        val appearance = UiSettings("oled", 280, 40, compact = true, haptics = false)
        val handle = HandleSettings(72, 82, 32, 12, "left", avoidKeyboard = true, transparencyPercent = 75)
        assertEquals(appearance, appearance.checked())
        assertEquals(handle, handle.checked())
    }

    @Test fun newDefaultsKeepBarAtEdgeAndHalfTransparent() {
        assertEquals(0, HandleSettings().insetDp)
        assertEquals(50, HandleSettings().transparencyPercent)
    }
}
