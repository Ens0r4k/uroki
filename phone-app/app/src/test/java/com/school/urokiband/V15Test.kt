package com.school.urokiband

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime

class DatedDataTest {
    private val thu = LocalDate.of(2026, 12, 3)
    private val data = SchoolData(
        days = mapOf(4 to listOf(Lesson("Алгебра", "301", "08:30", "09:15")), 5 to listOf(Lesson("ИЗО", "", "08:30", "09:15"))),
        dated = mapOf("2026-12-03" to listOf(
            Lesson("Химия", "5", "08:30", "09:15", "вместо: Алгебра"),
            Lesson("Физика", "214", "09:25", "10:10", Lesson.CANCELLED),
        )),
        datedFrom = "2026-11-30", datedTo = "2026-12-04",
        homework = listOf(Homework("Химия", "§12", "2026-12-03"), Homework("Химия", "старое", "2026-11-20")),
        absences = mapOf("Физика" to 2),
    )

    @Test fun diaryDayWinsAndCancelledIsNotCounted() {
        assertEquals(listOf("Химия"), data.lessonsFor(thu).map { it.subject })
        assertEquals(2, data.lessonsForAll(thu).size)
        // inside the diary range without lessons -> free day, not the template
        assertEquals(emptyList<Lesson>(), data.lessonsFor(thu.plusDays(1)))
        // outside the range -> the weekly template
        assertEquals(listOf("Алгебра"), data.lessonsFor(thu.plusDays(7)).map { it.subject })
    }

    @Test fun homeworkByDate() {
        assertEquals(listOf("§12"), data.homeworkFor("Химия", thu).map { it.text })
    }

    @Test fun jsonKeepsEverything() {
        val back = SchoolData.fromJson(JSONObject(data.toJson().toString()))
        assertEquals(data.dated, back.dated)
        assertEquals(data.homework, back.homework)
        assertEquals(data.absences, back.absences)
        assertEquals(data.datedFrom to data.datedTo, back.datedFrom to back.datedTo)
    }

    @Test fun watchGetsOnlyTheNextDays() {
        val b = data.forBand(thu)
        assertEquals(listOf("§12"), b.homework.map { it.text })
        assertEquals("2026-12-03", b.datedFrom)
        assertTrue(b.absences.isEmpty())
    }

    @Test fun statusSkipsCancelledLesson() {
        val st = computeStatus(data, thu.atTime(9, 20))
        assertEquals(null, st.next?.takeIf { st.nextDate == null })
    }
}

class SchoolRuleTest {
    @Test fun levels() {
        assertEquals(4, levelOf(4.50))
        assertEquals(5, levelOf(4.51))
        assertEquals(3, levelOf(3.50))
        assertEquals(4, levelOf(3.51))
    }

    @Test fun fivesNeededIsExact() {
        assertEquals(1, fivesNeeded(listOf(5, 4), 5))       // 4.50 + 5 -> 4.67
        assertEquals(0, fivesNeeded(listOf(5, 5, 4), 5))    // 4.67 already
        assertEquals(4, fivesNeeded(listOf(4, 4, 4), 5))    // +3 fives = 4.50 (still 4), +4 = 4.57
        assertEquals(1, fivesNeeded(listOf(3, 3), 4))       // (3+3+5)/3 = 3.67 >= 3.51
        assertEquals("1 пятёрка", fivesWord(1))
        assertEquals("4 пятёрки", fivesWord(4))
        assertEquals("7 пятёрок", fivesWord(7))
    }
}

class DiaryExtrasTest {
    private val today = LocalDate.of(2026, 12, 3)

    @Test fun changesAgainstLastWeek() {
        val before = listOf(Lesson("Алгебра", "", "08:30", "09:15"), Lesson("Физика", "", "09:25", "10:10"), Lesson("ИЗО", "", "10:20", "11:05"))
        val now = listOf(Lesson("Химия", "", "08:30", "09:15"), Lesson("ИЗО", "", "10:20", "11:05"))
        val m = MySchool.markChanges(now, before)
        assertEquals(listOf("вместо: Алгебра", Lesson.CANCELLED, ""), m.map { it.note })
        assertEquals("Физика", m[1].subject)
    }

    @Test fun homeworkAbsencesAndDatedRange() {
        val resp = JSONArray("""[
          {"obj_type":"student_lessons","data":[
            {"lesson_id":"1","subject_name":"Физика","start_datetime":"2026-12-01 08:30:00.0","end_datetime":"2026-12-01 09:15:00.0","skipping_id":"55"},
            {"lesson_id":"2","subject_name":"Физика","start_datetime":"2026-12-03 08:30:00.0","end_datetime":"2026-12-03 09:15:00.0","skipping_id":null},
            {"lesson_id":"3","subject_name":"Физика","start_datetime":"2026-12-10 08:30:00.0","end_datetime":"2026-12-10 09:15:00.0","skipping_id":"77"}
          ]},
          {"obj_type":"student_homeworks_materials","data":[
            {"homeworks_id":"h1","subject_name":"Физика","description":"§12,\n упр. 3","plan_ready_date":"2026-12-03"}
          ]}
        ]""")
        val f = MySchool.parseDatamart(resp, today)
        assertEquals(mapOf("Физика" to 1), f.absences)      // the future one is not a miss yet
        assertEquals(listOf(Homework("Физика", "§12, упр. 3", "2026-12-03")), f.homework)
        assertEquals("2026-11-23" to "2026-12-13", f.datedFrom to f.datedTo)
        assertEquals(listOf("2026-12-01", "2026-12-03", "2026-12-10"), f.dated.keys.sorted())
        assertTrue(f.hasHomework && f.hasLessons)
    }
}

class BreakEventsTest {
    private val thu = LocalDate.of(2026, 12, 3)
    private val data = SchoolData(days = mapOf(4 to listOf(
        Lesson("Алгебра", "", "08:30", "09:15"), Lesson("Физика", "", "09:25", "10:10"))))
    private fun at(t: String) = thu.atTime(LocalTime.parse(t))

    @Test fun bellThenRefreshes() {
        assertEquals(at("09:15") to AfterLesson.Kind.BREAK, AfterLesson.nextEvent(data, at("09:00"), sync = true, breaks = true))
        assertEquals(at("09:16") to AfterLesson.Kind.SYNC, AfterLesson.nextEvent(data, at("09:15"), sync = true, breaks = true))
        // no break after the last lesson
        assertEquals(at("10:11") to AfterLesson.Kind.SYNC, AfterLesson.nextEvent(data, at("09:30"), sync = true, breaks = true))
        assertEquals(null, AfterLesson.nextEvent(data, at("09:30"), sync = false, breaks = false))
        // breaks only (no diary connected)
        assertEquals(null, AfterLesson.nextEvent(data, at("09:30"), sync = false, breaks = true)?.takeIf { it.first.toLocalDate() == thu })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsAndSmallWidgetTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Test fun settingsPersist() {
        assertTrue(Settings.keepLink(ctx) && Settings.breakAlerts(ctx) && Settings.gradeAlerts(ctx))
        Settings.setBreakAlerts(ctx, false)
        Settings.setWidgetBg(ctx, 2)
        assertFalse(Settings.breakAlerts(ctx))
        assertEquals(2, Settings.widgetBg(ctx))
        assertEquals(R.drawable.widget_glow_40, WidgetUpdater.background(ctx))
    }

    @Test fun gradeAlertsOffQueuesNothing() {
        Settings.setGradeAlerts(ctx, false)
        GradeInbox.record(ctx, emptyList(), emptyList()) // first sync
        GradeInbox.record(ctx, emptyList(), listOf(Grade("Физика", "5", "2026-12-03")))
        assertTrue(GradeInbox.peek(ctx).isEmpty())
    }

    @Test fun smallWidgetBuilds() {
        val d = SchoolData(days = mapOf(LocalDate.now().dayOfWeek.value to listOf(Lesson("Физика", "214", "00:00", "23:59"))))
        val now = java.time.LocalDateTime.now()
        val v = WidgetUpdater.buildSmall(ctx, d, computeStatus(d, now), now)
        val host = android.widget.FrameLayout(ctx)
        val view = v.apply(ctx, host)
        val title = view.findViewById<android.widget.TextView>(R.id.s_title).text.toString()
        assertEquals("Физика", title)
    }
}
