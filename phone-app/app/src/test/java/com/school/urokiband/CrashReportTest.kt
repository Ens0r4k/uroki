package com.school.urokiband

import android.os.Looper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashReportTest {
    @Test fun previousCrashIsShownAtStartAndAppStaysOpen() {
        val app = RuntimeEnvironment.getApplication()
        CrashLog.save(app, "render", IllegalStateException("boom"))
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        assertTrue(shadowOf(dialog).message.toString().contains("IllegalStateException: boom"))
        assertFalse(c.get().isFinishing)
    }
}
