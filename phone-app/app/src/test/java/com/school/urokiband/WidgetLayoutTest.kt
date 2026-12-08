package com.school.urokiband

import org.junit.Assert.assertEquals
import org.junit.Test

/** The big widget never shows a half-cut row: parts are dropped by height (1.8.2, clipped countdown on vivo). */
class WidgetLayoutTest {
    private fun l(h: Int) = WidgetUpdater.bigLayout(h)

    @Test fun partsByHeight() {
        assertEquals(WidgetUpdater.BigLayout(header = false, bottom = false, rows = 0), l(100))
        assertEquals(WidgetUpdater.BigLayout(header = false, bottom = true, rows = 0), l(125))
        assertEquals(WidgetUpdater.BigLayout(header = true, bottom = true, rows = 0), l(140))
        assertEquals(WidgetUpdater.BigLayout(header = false, bottom = true, rows = 1), l(146))
        assertEquals(WidgetUpdater.BigLayout(header = true, bottom = true, rows = 1), l(161))
        assertEquals(WidgetUpdater.BigLayout(header = true, bottom = true, rows = 2), l(182))
        assertEquals(6, l(600).rows)
    }

    @Test fun everyLayoutFitsItsHeight() {
        for (h in 100..400) {
            val x = l(h)
            val need = (if (x.bottom) 125 else 100) + (if (x.header) 15 else 0) + 21 * x.rows
            assert(need <= h) { "$h: $x needs $need" }
        }
    }
}
