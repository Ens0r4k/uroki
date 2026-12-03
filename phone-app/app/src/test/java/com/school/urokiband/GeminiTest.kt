package com.school.urokiband

import android.app.Activity
import android.content.Intent
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GeminiTest {
    // FileProvider matches paths with '/', which Windows test JVMs don't use; Android always does.
    @org.junit.Before fun fakeUri() {
        OpenGeminiActivity.photoUri = { android.net.Uri.parse("content://com.school.urokiband.files/shots/gemini.jpg") }
    }

    @Test fun fallsBackToPlainGeminiWhenNoPhotoUri() {
        OpenGeminiActivity.photoUri = { throw IllegalArgumentException("no root") }
        val a = Robolectric.buildActivity(OpenGeminiActivity::class.java).setup().get()
        val started = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action) // no Gemini app in the test -> the web version
        assertTrue(a.isFinishing)
    }

    @Test fun tapOpensCameraThenSharesPhotoToGemini() {
        val c = Robolectric.buildActivity(OpenGeminiActivity::class.java).setup()
        val a = c.get()
        val camera = shadowOf(a).nextStartedActivityForResult
        assertNotNull(camera)
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, camera.intent.action)
        val out = camera.intent.getParcelableExtra<android.net.Uri>(MediaStore.EXTRA_OUTPUT)
        assertTrue(out.toString().startsWith("content://com.school.urokiband.files/"))

        shadowOf(a).receiveResult(camera.intent, Activity.RESULT_OK, Intent())
        val share = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_SEND, share.action)
        assertEquals(OpenGeminiActivity.GEMINI_PACKAGE, share.`package`)
        assertEquals(out, share.getParcelableExtra(Intent.EXTRA_STREAM))
        assertTrue(a.isFinishing)
    }

    @Test fun cancellingTheCameraJustCloses() {
        val a = Robolectric.buildActivity(OpenGeminiActivity::class.java).setup().get()
        val camera = shadowOf(a).nextStartedActivityForResult
        shadowOf(a).receiveResult(camera.intent, Activity.RESULT_CANCELED, null)
        val after = generateSequence { shadowOf(a).nextStartedActivity }.toList()
        assertTrue("nothing may be shared after a cancelled shot", after.none { it.action == Intent.ACTION_SEND })
        assertTrue(a.isFinishing)
    }
}
