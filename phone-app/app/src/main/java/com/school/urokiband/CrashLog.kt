package com.school.urokiband

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime

/** Saves crash reports so the app can show them on the next start (no adb needed). */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "crash.txt")

    fun save(ctx: Context, where: String, e: Throwable) {
        runCatching {
            val sw = StringWriter()
            e.printStackTrace(PrintWriter(sw))
            val head = "Звонок ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE} · " +
                "${Build.MANUFACTURER} ${Build.MODEL} · $where · ${LocalDateTime.now().withNano(0)}\n"
            file(ctx).writeText(head + sw.toString().take(6000))
        }
    }

    /** Returns the saved report once, then forgets it. */
    fun take(ctx: Context): String? {
        val f = file(ctx)
        if (!f.exists()) return null
        return runCatching { f.readText() }.getOrNull().also { f.delete() }
    }
}

class UrokiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            CrashLog.save(this, "app", e)
            previous?.uncaughtException(t, e)
        }
    }
}
