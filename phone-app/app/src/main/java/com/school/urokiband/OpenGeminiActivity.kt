package com.school.urokiband

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/**
 * Widget tap: camera first, then the photo goes straight into Gemini.
 *
 * Gemini has no public "open Live with camera" entry point (the hidden guided-vision
 * shortcut is switched off for most users), so: take the picture with the phone camera
 * and share it to Gemini — Gemini opens with the photo attached, ready for a question.
 * Without a camera app → plain Gemini. Without Gemini → the system share sheet.
 */
class OpenGeminiActivity : Activity() {
    private var photo: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        photo = savedInstanceState?.getParcelable(KEY_PHOTO)
        if (savedInstanceState != null) return // coming back from the camera after a config change

        val uri = runCatching { photoUri(this) }.getOrNull()
        if (uri == null) {
            openGeminiPlain()
            finish()
            return
        }
        photo = uri
        val capture = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!tryStart(capture, REQ_CAMERA)) {
            openGeminiPlain()
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(KEY_PHOTO, photo)
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = photo
        if (requestCode == REQ_CAMERA && resultCode == RESULT_OK && uri != null) {
            // a photo of the board during (or right after) a lesson also goes to that subject's notes
            if (Settings.saveShots(this)) runCatching {
                val subject = Notes.subjectAt(Repo.load(this, fresh = true), java.time.LocalDateTime.now())
                if (subject != null && Notes.keepCopy(this, subject, File(File(cacheDir, "shots"), "gemini.jpg")))
                    Toast.makeText(this, "Фото сохранено в конспект: $subject", Toast.LENGTH_SHORT).show()
            }
            val share = Intent(Intent.ACTION_SEND)
                .setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val toGemini = Intent(share).setPackage(GEMINI_PACKAGE)
            if (!tryStart(toGemini) && !tryStart(Intent.createChooser(share, "Отправить фото"))) {
                Toast.makeText(this, "Gemini не найден на телефоне", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    private fun openGeminiPlain() {
        val opened = listOfNotNull(
            packageManager.getLaunchIntentForPackage(GEMINI_PACKAGE),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://gemini.google.com/app")),
        ).any { tryStart(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        if (!opened) Toast.makeText(this, "Gemini не найден на телефоне", Toast.LENGTH_SHORT).show()
    }

    private fun tryStart(intent: Intent, request: Int = -1): Boolean = runCatching {
        if (request >= 0) startActivityForResult(intent, request) else startActivity(intent)
        true
    }.getOrDefault(false)

    companion object {
        const val GEMINI_PACKAGE = "com.google.android.apps.bard"

        /** Where the camera writes the photo (a FileProvider URI into the app cache). Swappable in tests. */
        internal var photoUri: (Activity) -> Uri = { a ->
            val file = File(File(a.cacheDir, "shots").apply { mkdirs() }, "gemini.jpg")
            FileProvider.getUriForFile(a, "${a.packageName}.files", file)
        }
        private const val REQ_CAMERA = 31
        private const val KEY_PHOTO = "photo"
    }
}
