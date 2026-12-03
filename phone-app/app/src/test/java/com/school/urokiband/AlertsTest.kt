package com.school.urokiband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime

class AfterLessonTest {
    private val thu = LocalDate.of(2026, 12, 3) // Thursday
    private val data = SchoolData(days = mapOf(
        4 to listOf(Lesson("Алгебра", "", "08:30", "09:15"), Lesson("Физика", "", "09:25", "10:10")),
        1 to listOf(Lesson("История", "", "08:30", "09:15")), // Monday
    ))
    private fun at(t: String) = thu.atTime(LocalTime.parse(t))

    @Test fun oneAndFiveMinutesAfterEachLesson() {
        assertEquals(at("09:16"), AfterLesson.nextRefresh(data, at("08:40")))
        assertEquals(at("09:20"), AfterLesson.nextRefresh(data, at("09:16")))
        assertEquals(at("10:11"), AfterLesson.nextRefresh(data, at("09:20")))
        assertEquals(at("10:15"), AfterLesson.nextRefresh(data, at("10:11:30")))
    }

    @Test fun afterTheLastLessonGoesToTheNextSchoolDay() {
        // Thursday 10:15 was the last; Fri/Sat/Sun have no lessons -> Monday 09:16
        assertEquals(thu.plusDays(4).atTime(9, 16), AfterLesson.nextRefresh(data, at("10:16")))
    }

    @Test fun noLessonsNoAlarm() {
        assertEquals(null, AfterLesson.nextRefresh(SchoolData(), at("10:00")))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GradeInboxTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val two = Grade("Физика", "2", "2026-12-03")
    private val five = Grade("Алгебра", "5", "2026-12-03")

    @Test fun firstDownloadNeverAnnounces() {
        GradeInbox.record(ctx, emptyList(), listOf(two, five))
        assertEquals(emptyList<Grade>(), GradeInbox.peek(ctx))
    }

    @Test fun onlyNewMarksAreAnnounced() {
        GradeInbox.record(ctx, emptyList(), listOf(two)) // first sync
        GradeInbox.record(ctx, listOf(two), listOf(two, five))
        assertEquals(listOf(five), GradeInbox.peek(ctx))
        assertEquals("Новая оценка: 5" to "Алгебра", GradeInbox.text(GradeInbox.peek(ctx)))
    }

    @Test fun aSecondEqualMarkSameDayIsNew() {
        assertEquals(listOf(five), GradeInbox.diff(listOf(five), listOf(five, five)))
        assertEquals(emptyList<Grade>(), GradeInbox.diff(listOf(five, two), listOf(two, five)))
    }

    @Test fun severalMarksInOneNotification() {
        val (title, text) = GradeInbox.text(listOf(five, two))
        assertEquals("Новые оценки: 5, 2", title)
        assertTrue(text, text.contains("Алгебра 5") && text.contains("Физика 2"))
    }

    @Test fun clearForgets() {
        GradeInbox.record(ctx, emptyList(), listOf(two))
        GradeInbox.record(ctx, listOf(two), listOf(two, five))
        GradeInbox.clear(ctx)
        assertEquals(emptyList<Grade>(), GradeInbox.peek(ctx))
    }
}
