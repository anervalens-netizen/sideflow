package eu.astancu.sideflow

import android.content.Context

/** Geometry values keep the original height and offset keys, including existing user adjustments. */
data class HandleSettings(
    val heightDp: Int = 115,
    val offsetDp: Int = 214,
    val widthDp: Int = 28,
    // Retained in storage/backups for compatibility; the visible bar now stays at the screen edge.
    val insetDp: Int = 0,
    val side: String = "right",
    val avoidKeyboard: Boolean = true,
    val transparencyPercent: Int = DEFAULT_TRANSPARENCY,
) {
    fun checked(): HandleSettings = apply {
        require(heightDp in 48..200) { "Invalid handle height" }
        require(offsetDp in -500..500) { "Invalid handle position" }
        require(widthDp in WIDTH_MIN..WIDTH_MAX) { "Invalid handle width" }
        require(insetDp in INSET_MIN..INSET_MAX) { "Invalid handle inset" }
        require(side == "left" || side == "right") { "Invalid handle side" }
        require(transparencyPercent in TRANSPARENCY_MIN..TRANSPARENCY_MAX) { "Transparența trebuie să fie între 0 și 90%." }
    }

    companion object {
        const val WIDTH_MIN = 16
        const val WIDTH_MAX = 40
        const val INSET_MIN = 0
        const val INSET_MAX = 24
        const val DEFAULT_TRANSPARENCY = 50
        const val TRANSPARENCY_MIN = 0
        const val TRANSPARENCY_MAX = 90
    }
}

class HandlePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("minimal_handle", Context.MODE_PRIVATE)

    var heightDp: Int
        get() = SidebarStyle.handleHeight(prefs.safeInt(KEY_HEIGHT, 115))
        set(value) { prefs.edit().putInt(KEY_HEIGHT, SidebarStyle.handleHeight(value)).apply() }

    var offsetDp: Int
        get() = SidebarStyle.desiredHandleOffset(prefs.safeInt(KEY_OFFSET, 214))
        set(value) { prefs.edit().putInt(KEY_OFFSET, SidebarStyle.desiredHandleOffset(value)).apply() }

    var widthDp: Int
        get() = prefs.safeInt(KEY_WIDTH, 28).coerceIn(HandleSettings.WIDTH_MIN, HandleSettings.WIDTH_MAX)
        set(value) { prefs.edit().putInt(KEY_WIDTH, value.coerceIn(HandleSettings.WIDTH_MIN, HandleSettings.WIDTH_MAX)).apply() }

    var insetDp: Int
        get() = prefs.safeInt(KEY_INSET, 0).coerceIn(HandleSettings.INSET_MIN, HandleSettings.INSET_MAX)
        set(value) { prefs.edit().putInt(KEY_INSET, value.coerceIn(HandleSettings.INSET_MIN, HandleSettings.INSET_MAX)).apply() }

    var side: String
        get() = prefs.safeString(KEY_SIDE, "right").takeIf { it == "left" || it == "right" } ?: "right"
        set(value) {
            require(value == "left" || value == "right") { "Invalid handle side" }
            prefs.edit().putString(KEY_SIDE, value).apply()
        }

    var avoidKeyboard: Boolean
        get() = prefs.safeBoolean(KEY_AVOID_KEYBOARD, true)
        set(value) { prefs.edit().putBoolean(KEY_AVOID_KEYBOARD, value).apply() }

    var transparencyPercent: Int
        get() = prefs.safeInt(KEY_TRANSPARENCY, HandleSettings.DEFAULT_TRANSPARENCY)
            .coerceIn(HandleSettings.TRANSPARENCY_MIN, HandleSettings.TRANSPARENCY_MAX)
        set(value) {
            require(value in HandleSettings.TRANSPARENCY_MIN..HandleSettings.TRANSPARENCY_MAX) { "Transparența trebuie să fie între 0 și 90%." }
            prefs.edit().putInt(KEY_TRANSPARENCY, value).apply()
        }

    fun snapshot() = HandleSettings(heightDp, offsetDp, widthDp, insetDp, side, avoidKeyboard, transparencyPercent)

    /** Commits a validated set in one write using the existing preference file and geometry keys. */
    fun apply(settings: HandleSettings): Boolean {
        settings.checked()
        return prefs.edit()
            .putInt(KEY_HEIGHT, settings.heightDp)
            .putInt(KEY_OFFSET, settings.offsetDp)
            .putInt(KEY_WIDTH, settings.widthDp)
            .putInt(KEY_INSET, settings.insetDp)
            .putString(KEY_SIDE, settings.side)
            .putBoolean(KEY_AVOID_KEYBOARD, settings.avoidKeyboard)
            .putInt(KEY_TRANSPARENCY, settings.transparencyPercent)
            .commit()
    }

    companion object {
        private const val KEY_HEIGHT = "height_dp"
        private const val KEY_OFFSET = "offset_dp"
        private const val KEY_WIDTH = "width_dp"
        private const val KEY_INSET = "inset_dp"
        private const val KEY_SIDE = "side"
        private const val KEY_AVOID_KEYBOARD = "avoid_keyboard"
        private const val KEY_TRANSPARENCY = "transparency_percent"
    }
}
