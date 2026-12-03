package com.school.urokiband

import android.os.Looper
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime

/** Diary-like awkward data: overlapping groups, duplicates, zero-length, midnight, odd marks, many grades. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SweepTest {
    private fun ugly(): SchoolData {
        val day = listOf(
            Lesson("Разговоры о важном", "", "08:00", "08:30"),
            Lesson("Алгебра и начала математического анализа", "301", "08:30", "09:15"),
            Lesson("Английский язык (гр. 1)", "305", "09:25", "10:10"),
            Lesson("Английский язык (гр. 2)", "306", "09:25", "10:10"),
            Lesson("Физика", "-", "10:20", "10:20"),
            Lesson("Физика", "214", "10:20", "11:05"),
            Lesson("Физика", "214", "10:20", "11:05"),
            Lesson("ОБЗР", "", "11:00", "11:50"),
            Lesson("Внеурочка", "", "23:00", "00:00"),
            Lesson("Ночь", "", "00:00", "00:45"),
        )
        val d = LocalDate.now()
        val marks = listOf("5", "4", "3", "2", "1", "Н", "зач", "5/4", "", " ", "4+", "10")
        val grades = (0 until 300).map { Grade(day[it % day.size].subject, marks[it % marks.size], d.minusDays((it % 70).toLong()).toString()) } +
            Grade("Без даты", "5", "") + Grade("", "4", "2026-13-45")
        return SchoolData(days = (1..7).associateWith { if (it == 6) emptyList() else day }, grades = grades)
    }

    @Test fun pureLogicEveryMinuteOfAWeek() {
        val data = ugly()
        val start = LocalDate.now().atStartOfDay()
        var t = start
        val ctx = RuntimeEnvironment.getApplication()
        while (t.isBefore(start.plusDays(7))) {
            try {
                val st = computeStatus(data, t)
                hero(st, t); daySummary(data, st, t); shownDay(data, st, t.toLocalDate())
                if (t.minute % 30 == 0) WidgetUpdater.buildViews(ctx, data, st, t, 260)
            } catch (e: Throwable) {
                throw AssertionError("fails at $t", e)
            }
            t = t.plusMinutes(1)
        }
    }

    @Test fun activityWithUglyDataBothTabs() {
        Repo.save(RuntimeEnvironment.getApplication(), ugly())
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        c.get().findViewById<android.view.View>(R.id.tab_grades).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        c.pause().resume()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun activityWhenMySchoolConnected() {
        val app = RuntimeEnvironment.getApplication()
        Repo.save(app, ugly())
        MySchool.saveSession(app, "a=b")
        SchoolStatus.write(app, SchoolStatus.State.OK)
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        c.pause().resume()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun activityWhenSessionStatusStale() {
        val app = RuntimeEnvironment.getApplication()
        MySchool.saveSession(app, "a=b")
        java.io.File(app.filesDir, "ms_status.txt").writeText("ERROR\n0\n")
        Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
    }
}
