package com.school.urokiband

import android.os.Looper
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LaunchTest {
    @Test fun mainActivityStartsAndSwitchesTabs() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val a = c.get()
        shadowOf(Looper.getMainLooper()).idle()
        a.findViewById<View>(R.id.tab_grades).performClick()
        a.findViewById<View>(R.id.tab_schedule).performClick()
        a.findViewById<View>(R.id.band_status).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        // Tapping the band line must start the separate-process service, not bind Notify here.
        val started = shadowOf(a).nextStartedService
        assertEquals(BandService::class.java.name, started.component?.className)
        c.pause().stop().destroy()
    }

    @Test fun crashReportIsShownOnceAndCleared() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        CrashLog.save(app, "app", IllegalStateException("test"))
        val report = CrashLog.take(app)
        assertTrue(report!!.contains("IllegalStateException: test"))
        assertEquals(null, CrashLog.take(app))
    }
}
