package eu.astancu.sideflow

/** Screen coordinates, in physical pixels. Insets are removed exactly once, including their origin. */
internal object OverlayGeometry {
    data class Space(
        val width: Int, val height: Int,
        val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0,
        val imeBottom: Int = 0, val imeVisible: Boolean = false,
    ) {
        fun safe(avoidKeyboard: Boolean): Area {
            val screenWidth = width.coerceAtLeast(1)
            val screenHeight = height.coerceAtLeast(1)
            val x = left.coerceIn(0, screenWidth - 1)
            val y = top.coerceIn(0, screenHeight - 1)
            val endX = (screenWidth - right.coerceAtLeast(0)).coerceIn(x + 1, screenWidth)
            val lower = if (avoidKeyboard && imeVisible) maxOf(bottom, imeBottom) else bottom
            val endY = (screenHeight - lower.coerceAtLeast(0)).coerceIn(y + 1, screenHeight)
            return Area(x, y, endX - x, endY - y)
        }
    }
    data class Area(val x: Int, val y: Int, val width: Int, val height: Int)
    data class Placement(val x: Int, val y: Int, val width: Int, val height: Int)

    fun handle(
        space: Space, width: Int, height: Int, inset: Int, offset: Int,
        left: Boolean, avoidKeyboard: Boolean, keyboardComposerGap: Int = 0,
    ): Placement {
        val area = space.safe(avoidKeyboard)
        val full = space.safe(false)
        val w = width.coerceIn(1, area.width)
        val h = height.coerceIn(1, area.height)
        // With a docked IME, reserve room for the host app's composer above it.
        val gap = if (avoidKeyboard && space.imeVisible && space.imeBottom > space.bottom) {
            keyboardComposerGap.coerceIn(0, area.height - h)
        } else 0
        val margin = inset.coerceIn(0, area.width - w)
        val x = if (left) area.x + margin else area.x + area.width - w - margin
        // Preserve the familiar position unless the keyboard or the reserved composer area would be covered.
        val preferredY = full.y.toLong() + (full.height - h) / 2 + offset
        val y = preferredY.coerceIn(area.y.toLong(), (area.y + area.height - h - gap).toLong()).toInt()
        return Placement(x, y, w, h)
    }

    fun panel(space: Space, width: Int, height: Int, margin: Int, left: Boolean): Placement {
        val area = space.safe(true)
        val gap = margin.coerceIn(0, area.width - 1)
        val w = width.coerceIn(1, area.width - gap)
        val h = height.coerceIn(1, area.height)
        return Placement(if (left) area.x + gap else area.x + area.width - w - gap,
            area.y + (area.height - h) / 2, w, h)
    }
}
