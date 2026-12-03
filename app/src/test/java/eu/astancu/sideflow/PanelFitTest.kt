package eu.astancu.sideflow

import org.junit.Assert.*
import org.junit.Test

class PanelFitTest {
    @Test fun current15AppsFitAtPreferredSizeWithEnoughSpace() {
        val fit = PanelFit.calculate(880, listOf(2, 1, 6, 6), 30, 8, 34, 52, 40)
        assertEquals(52, fit.icon)
        assertEquals(816, fit.height)
        assertFalse(fit.scroll)
    }

    @Test fun current15AppsFitAtReducedIconSizeOnShorterDisplay() {
        val fit = PanelFit.calculate(760, listOf(2, 1, 6, 6), 30, 8, 34, 52, 40)
        assertEquals(45, fit.icon)
        assertEquals(760, fit.height)
        assertFalse(fit.scroll)
    }

    @Test fun limitedSpaceKeepsReadableIconsAndScrolls() {
        val fit = PanelFit.calculate(320, listOf(2, 1, 6, 6), 30, 8, 34, 52, 40)
        assertEquals(40, fit.icon)
        assertEquals(320, fit.height)
        assertTrue(fit.scroll)
    }
}
