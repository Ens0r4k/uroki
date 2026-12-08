package com.school.urokiband

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Renders the real screens to PNG files (build/screens) to check the design. Not an assertion test. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    private val out = File("build/screens").apply { mkdirs() }
    private val hhmm = DateTimeFormatter.ofPattern("HH:mm")

    private fun seed() {
        val now = LocalDateTime.now()
        val names = listOf("Алгебра" to "301", "Русский язык" to "112", "Физика" to "214",
            "История" to "", "Английский" to "305", "Геометрия" to "301")
        // put "now" in the middle of the 3rd lesson so every state is visible
        var t = now.toLocalTime().minusMinutes(2 * 55 + 20)
        val today = names.map { (s, r) -> Lesson(s, r, t.format(hhmm), t.plusMinutes(45).format(hhmm)).also { t = t.plusMinutes(55) } }
        val d = LocalDate.now()
        val grades = listOf(
            Grade("Алгебра", "5", d.toString()), Grade("Физика", "4", d.minusDays(1).toString()),
            Grade("Русский язык", "3", d.minusDays(2).toString()), Grade("Алгебра", "4", d.minusDays(3).toString()),
            Grade("История", "5", d.minusDays(4).toString()), Grade("Физика", "5", d.minusDays(5).toString()),
            Grade("Английский", "2", d.minusDays(6).toString()),
        )
        // diary extras: a changed lesson, homework for the next one, absences
        val dated = today.mapIndexed { i, l -> if (i == 4) l.copy(note = "вместо: Музыка") else l }
        Repo.save(RuntimeEnvironment.getApplication(), SchoolData(
            days = mapOf(d.dayOfWeek.value to today), grades = grades,
            dated = mapOf(d.toString() to dated), datedFrom = d.toString(), datedTo = d.toString(),
            homework = listOf(
                Homework("История", "§14, вопросы 1–3 письменно", d.toString()),
                Homework("Физика", "повторить §5–7 к контрольной", d.plusDays(1).toString()),
                Homework("Алгебра", "№ 312, 315", d.plusDays(1).toString(), done = true),
                Homework("Химия", "выучить таблицу растворимости", d.plusDays(2).toString(), own = true),
            ),
            absences = mapOf("Физика" to 2, "Английский" to 1),
            goals = mapOf("Физика" to 5),
        ))
    }

    private fun shoot(v: View, name: String, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).also { it.drawColor(0xFF000000.toInt()); v.draw(it) }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun screens() {
        seed()
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        val a = c.get()
        val root = a.window.decorView
        shoot(root, "app_schedule", root.width.coerceAtLeast(1233), root.height.coerceAtLeast(2673))
        a.findViewById<View>(R.id.tab_grades).performClick()
        shoot(root, "app_grades", root.width.coerceAtLeast(1233), root.height.coerceAtLeast(2673))
        a.findViewById<View>(R.id.tab_hw).performClick()
        shoot(root, "app_hw", root.width.coerceAtLeast(1233), root.height.coerceAtLeast(2673))

        val ctx = RuntimeEnvironment.getApplication()
        val data = Repo.load(ctx)
        val now = LocalDateTime.now()
        val dens = ctx.resources.displayMetrics.density
        for ((name, hdp) in listOf("widget_4x2" to 182, "widget_4x3" to 260, "widget_4x2_h161" to 161, "widget_4x2_h146" to 146, "widget_4x2_h140" to 140, "widget_4x2_h125" to 125, "widget_4x2_h100" to 100)) {
            val rv = WidgetUpdater.buildViews(ctx, data, computeStatus(data, now), now, hdp)
            val host = FrameLayout(ctx)
            val v = rv.apply(ctx, host)
            host.addView(v)
            shoot(host, name, (360 * dens).toInt(), (hdp * dens).toInt())
        }
        // the same widget in the evening: today's lessons are over, it shows the next school day
        val lastEnd = data.lessonsFor(now.toLocalDate()).maxOfOrNull { it.endTime }
        if (lastEnd != null) {
            val eve = now.toLocalDate().atTime(lastEnd).plusMinutes(20)
            val rv = WidgetUpdater.buildViews(ctx, data, computeStatus(data, eve), eve, 185)
            val host = FrameLayout(ctx)
            host.addView(rv.apply(ctx, host))
            shoot(host, "widget_4x2_evening", (360 * dens).toInt(), (185 * dens).toInt())
        }
        for ((name, hdp) in listOf("widget_2x2" to 170, "widget_2x2_h110" to 110, "widget_2x2_h135" to 135, "widget_2x3" to 260, "widget_2x4" to 360)) {
            val sv = WidgetUpdater.buildSmall(ctx, data, computeStatus(data, now), now, hdp)
            val sh = FrameLayout(ctx)
            sh.addView(sv.apply(ctx, sh))
            shoot(sh, name, (170 * dens).toInt(), (hdp * dens).toInt())
        }
        val hv = HomeworkWidget.build(ctx, data, now.toLocalDate(), 185)
        val hh = FrameLayout(ctx)
        hh.addView(hv.apply(ctx, hh))
        shoot(hh, "widget_hw", (360 * dens).toInt(), (185 * dens).toInt())
        c.pause().stop().destroy()
    }
}
