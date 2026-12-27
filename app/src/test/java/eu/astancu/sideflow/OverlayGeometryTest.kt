package eu.astancu.sideflow

import org.junit.Assert.*
import org.junit.Test

class OverlayGeometryTest {
    private val portrait = OverlayGeometry.Space(480, 1040, top = 32, bottom = 24)

    @Test fun barKeepsExistingPositionAndAllowsCaseInsetOnEitherSide() {
        val right = OverlayGeometry.handle(portrait, 28, 87, 6, 83, false, true)
        val left = OverlayGeometry.handle(portrait, 28, 87, 6, 83, true, true)
        assertEquals(446, right.x)
        assertEquals(6, left.x)
        assertEquals(563, right.y)
        assertEquals(right.y, left.y)
        assertEquals(28, right.width)
    }

    @Test fun keyboardMovesOnlyOverlappingHandleAndKeepsPanelAboveKeys() {
        val keyboard = portrait.copy(imeBottom = 440, imeVisible = true)
        val normal = OverlayGeometry.handle(portrait, 28, 87, 6, 83, false, true)
        val moved = OverlayGeometry.handle(keyboard, 28, 87, 6, 83, false, true)
        assertEquals(513, moved.y)
        assertEquals(normal, OverlayGeometry.handle(keyboard, 28, 87, 6, 83, false, false))
        val high = OverlayGeometry.handle(portrait, 28, 87, 6, -200, false, true)
        assertEquals(high, OverlayGeometry.handle(keyboard, 28, 87, 6, -200, false, true))
        val panel = OverlayGeometry.panel(keyboard, 200, 760, 6, false)
        assertEquals(32, panel.y)
        assertEquals(600, panel.y + panel.height)
    }

    @Test fun reservesComposerSpaceOnlyForDockedKeyboard() {
        val keyboard = portrait.copy(imeBottom = 440, imeVisible = true)
        val closed = OverlayGeometry.handle(portrait, 28, 87, 0, 83, false, true, 64)
        val moved = OverlayGeometry.handle(keyboard, 28, 87, 0, 83, false, true, 64)
        assertEquals(536, moved.y + moved.height)
        assertEquals(closed.copy(y = moved.y), moved)
        assertEquals(closed, OverlayGeometry.handle(keyboard.copy(imeVisible = false), 28, 87, 0, 83, false, true, 64))
        assertEquals(closed, OverlayGeometry.handle(keyboard.copy(imeBottom = 0), 28, 87, 0, 83, false, true, 64))
        assertEquals(closed, OverlayGeometry.handle(keyboard, 28, 87, 0, 83, false, false, 64))
    }

    @Test fun composerGapClampsWithoutShrinkingHandleAndDoesNotMoveAHighHandle() {
        val keyboard = portrait.copy(imeBottom = 440, imeVisible = true)
        val high = OverlayGeometry.handle(portrait, 28, 87, 0, -200, true, true, 64)
        assertEquals(high, OverlayGeometry.handle(keyboard, 28, 87, 0, -200, true, true, 64))
        val tight = keyboard.copy(imeBottom = 900)
        val placed = OverlayGeometry.handle(tight, 28, 87, 0, 83, true, true, 64)
        assertEquals(tight.top, placed.y)
        assertEquals(87, placed.height)
    }

    @Test fun landscapeHonorsCutoutAndDoesNotApplyInsetsTwice() {
        val landscape = OverlayGeometry.Space(1040, 480, left = 40, top = 12, right = 24, bottom = 20)
        val left = OverlayGeometry.panel(landscape, 200, 760, 6, true)
        val right = OverlayGeometry.panel(landscape, 200, 760, 6, false)
        assertEquals(46, left.x)
        assertEquals(810, right.x)
        assertEquals(12, right.y)
        assertEquals(448, right.height)
    }

    @Test fun hostileOrTinyBoundsAlwaysProduceValidWindows() {
        val tiny = OverlayGeometry.Space(0, 0, left = 999, top = 999, bottom = 999, imeBottom = 999, imeVisible = true)
        val handle = OverlayGeometry.handle(tiny, 200, 200, 999, Int.MAX_VALUE, false, true)
        val panel = OverlayGeometry.panel(tiny, 280, 760, 999, true)
        assertEquals(OverlayGeometry.Placement(0, 0, 1, 1), handle)
        assertEquals(handle, panel)
    }

    @Test fun floatingKeyboardDoesNotInventAnInset() {
        val floating = portrait.copy(imeVisible = true, imeBottom = 0)
        assertEquals(portrait.safe(true), floating.safe(true))
    }
}
