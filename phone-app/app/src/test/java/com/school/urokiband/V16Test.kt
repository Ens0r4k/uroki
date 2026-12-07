package com.school.urokiband

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

private val THU = LocalDate.of(2026, 12, 3)
private fun at(t: String, d: LocalDate = THU): LocalDateTime = d.atTime(parseTime(t)!!)

private val WEEK = SchoolData(
    days = mapOf(
        4 to listOf(
            Lesson("Алгебра", "301", "08:30", "09:15"),
            Lesson("Физика", "214", "09:25", "10:10"),
            Lesson("История", "", "10:20", "11:05"),
        ),
        5 to listOf(Lesson("Химия", "5", "08:30", "09:15"), Lesson("Физика", "214", "09:25", "10:10")),
    ),
)

class BellsTest {
    @Test fun normalBellsFixWrongDiaryTimes() {
        val d = WEEK.copy(bells = Bells(normal = listOf("08:00" to "08:40", "08:50" to "09:30", "09:45" to "10:25")))
        assertEquals(listOf("08:00", "08:50", "09:45"), d.lessonsFor(THU).map { it.start })
    }

    @Test fun shortDayOnlyOnChosenDates() {
        val d = WEEK.copy(bells = Bells(short = listOf("08:30" to "09:00", "09:10" to "09:40", "09:50" to "10:20"), shortDays = setOf("2026-12-03")))
        assertEquals(listOf("09:00", "09:40", "10:20"), d.lessonsFor(THU).map { it.end })
        assertEquals("09:15", d.lessonsFor(THU.plusDays(1)).first().end)
    }

    @Test fun dayStartingWithSecondLessonKeepsItsSlot() {
        val b = Bells(
            normal = listOf("08:30" to "09:15", "09:25" to "10:10", "10:20" to "11:05"),
            short = listOf("08:30" to "09:00", "09:10" to "09:40", "09:50" to "10:20"),
            shortDays = setOf("2026-12-04"),
        )
        // Friday's first lesson is at 09:25 = the 2nd bell
        val d = WEEK.copy(days = mapOf(5 to listOf(Lesson("Химия", "", "09:25", "10:10"))), bells = b)
        assertEquals("09:10", d.lessonsFor(THU.plusDays(1)).first().start)
    }

    @Test fun bellsSurviveJson() {
        val d = WEEK.copy(bells = Bells(listOf("08:00" to "08:40"), listOf("08:00" to "08:30"), setOf("2026-12-03")),
            terms = listOf(Term("2026-09-01", "2026-10-24")), goals = mapOf("Физика" to 5), tests = listOf("Физика" to "2026-12-03"))
        val back = SchoolData.fromJson(JSONObject(d.toJson().toString()))
        assertEquals(d.bells, back.bells)
        assertEquals(d.terms, back.terms)
        assertEquals(d.goals, back.goals)
        assertEquals(d.tests, back.tests)
    }
}

class HomeworkTest {
    @Test fun flagsSurviveJsonAndOldFormatStillReads() {
        val d = WEEK.copy(homework = listOf(Homework("Физика", "§5", "2026-12-04", done = true), Homework("Химия", "сам", "2026-12-04", own = true)))
        assertEquals(d.homework, SchoolData.fromJson(JSONObject(d.toJson().toString())).homework)
        val old = SchoolData.fromJson(JSONObject("""{"v":1,"d":{},"g":[],"h":[["Физика","§5","2026-12-04"]]}"""))
        assertEquals(Homework("Физика", "§5", "2026-12-04"), old.homework.single())
    }

    @Test fun diaryRefreshKeepsTicksAndOwnTasks() {
        val old = listOf(Homework("Физика", "§5", "2026-12-04", done = true), Homework("Химия", "выучить", "2026-12-04", own = true))
        val fresh = listOf(Homework("Физика", "§5", "2026-12-04"), Homework("История", "§9", "2026-12-07"))
        val m = mergeHomework(old, fresh, THU)
        assertTrue(m.first { it.subject == "Физика" }.done)
        assertTrue(m.any { it.own && it.subject == "Химия" })
        assertEquals(3, m.size)
    }

    @Test fun testsAreFoundInHomeworkText() {
        assertTrue(looksLikeTest("Подготовиться к контрольной работе"))
        assertTrue(looksLikeTest("с/р по теме «Дроби»"))
        assertTrue(looksLikeTest("Тест №3"))
        assertFalse(looksLikeTest("§14, вопросы 1–3"))
        val d = WEEK.copy(homework = listOf(Homework("Физика", "повторить к контрольной", "2026-12-04")))
        assertTrue(d.isTest("Физика", THU.plusDays(1)))
        assertEquals(listOf("Физика" to "2026-12-04"), d.forBand(THU).tests)
    }

    @Test fun dictatedHomework() {
        val subjects = listOf("Алгебра", "Физика", "История", "Русский язык", "Химия")
        assertEquals("История" to "Параграф 14", parseSpoken("по истории параграф 14", subjects))
        assertEquals("Русский язык" to "Упражнение 120", parseSpoken("по русскому упражнение 120", subjects))
        assertEquals("Физика" to "Задачи 3 и 4", parseSpoken("задали по физике задачи 3 и 4", subjects))
        assertEquals(null to "выучить стих", parseSpoken("выучить стих", subjects))
    }

    @Test fun dueDateIsTheNextLessonOfThatSubject() {
        assertEquals(THU, nextLessonDate(WEEK, "Физика", at("08:00")))
        assertEquals(THU.plusDays(1), nextLessonDate(WEEK, "Физика", at("09:30")))
        assertEquals(THU.plusDays(7), nextLessonDate(WEEK, "История", at("12:00")))
    }

    @Test fun widgetListAndHeader() {
        val d = WEEK.copy(homework = listOf(
            Homework("Физика", "§5", "2026-12-04", done = true), Homework("Химия", "§2", "2026-12-04"),
            Homework("История", "старое", "2026-12-01"),
        ))
        val l = upcomingHomework(d, THU)
        assertEquals(listOf("Химия", "Физика"), l.map { it.subject })
        assertEquals("ДЗ завтра · осталось 1 из 2", homeworkHeader(l, THU))
    }
}

class ChangesTest {
    private val before = SchoolData(
        dated = mapOf("2026-12-04" to listOf(
            Lesson("Химия", "5", "08:30", "09:15"), Lesson("Физика", "214", "09:25", "10:10"), Lesson("История", "", "10:20", "11:05"),
        )),
        datedFrom = "2026-11-30", datedTo = "2026-12-06",
    )

    @Test fun cancelledReplacedAndRoomChangeAreAnnounced() {
        val after = before.copy(dated = mapOf("2026-12-04" to listOf(
            Lesson("Химия", "7", "08:30", "09:15"), Lesson("География", "", "09:25", "10:10"),
        )))
        val ch = scheduleChanges(before, after, at("18:00"))
        assertEquals(1, ch.size)
        assertEquals("Завтра: изменения в расписании", ch[0].first)
        assertTrue(ch[0].second, ch[0].second.contains("каб. 7 вместо 5"))
        assertTrue(ch[0].second, ch[0].second.contains("2-й урок: вместо «Физика» будет География"))
        assertTrue(ch[0].second, ch[0].second.contains("отменён урок: История"))
    }

    @Test fun firstDownloadAndNoChangeAreSilent() {
        assertTrue(scheduleChanges(SchoolData(), before, at("18:00")).isEmpty())
        assertTrue(scheduleChanges(before, before, at("18:00")).isEmpty())
    }
}

class TermsTest {
    private val terms = defaultTerms(THU)

    @Test fun holidayCountdown() {
        assertEquals("до каникул 25 дней", holidayLine(terms, THU))
        assertEquals("последний день четверти", holidayLine(terms, LocalDate.of(2026, 12, 27)))
        assertEquals("каникулы, ещё 3 дня", holidayLine(terms, LocalDate.of(2027, 1, 9)))
        assertEquals(1, termIndex(terms, THU))
    }

    @Test fun termsTypedByHand() {
        val t = parseTermsText("01.09.2026 – 25.10.2026\n5.11–28.12\nчушь", THU)
        assertEquals(listOf(Term("2026-09-01", "2026-10-25"), Term("2026-11-05", "2026-12-28")), t)
        assertEquals(t, parseTermsText(termsText(t), THU))
    }

    @Test fun bellsTypedByHand() {
        assertEquals(listOf("08:30" to "09:15", "09:25" to "10:10"), parseBellsText("8.30-9.15\n09:25 – 10:10\nxx"))
    }

    @Test fun marksSinceSeptember() {
        assertEquals(14L, MySchool.marksWeeks(THU))
        assertEquals(10L, MySchool.marksWeeks(LocalDate.of(2026, 9, 10)))
    }
}

class GoalsAndSummaryTest {
    @Test fun goalNeedsAndWarns() {
        val ok = goalState(listOf(5, 4), 5, 10)
        assertFalse(ok.reached)
        assertEquals("цель 5: ещё 1 пятёрка · уроков до конца четверти: 10", ok.text)
        val late = goalState(listOf(2, 2, 3), 5, 2)
        assertTrue(late.warn)
        assertTrue(goalState(listOf(5, 5, 4), 5, 0).reached)
    }

    @Test fun lessonsLeftCountsOnlyThatSubject() {
        assertEquals(1, lessonsLeft(WEEK, "Физика", at("09:30"), THU.plusDays(1)))
        assertEquals(2, lessonsLeft(WEEK, "Физика", at("08:00"), THU.plusDays(1)))
    }

    @Test fun eveningReminderMentionsHomeworkAndTests() {
        val d = WEEK.copy(homework = listOf(
            Homework("Химия", "§2", "2026-12-04"), Homework("Физика", "к контрольной", "2026-12-04", done = true),
        ))
        val (title, text) = eveningReminder(d, at("19:00"))!!
        assertEquals("Завтра 2 урока, с 08:30", title)
        assertEquals("контрольная: Физика · ДЗ не сделано: Химия · первый: Химия, каб. 5", text)
        assertNull(eveningReminder(WEEK, at("19:00", THU.plusDays(1)))) // Saturday: no lessons
    }

    @Test fun preBellAndBreak() {
        assertEquals("Звонок через 2 мин" to "дальше: Физика, каб. 214", preBellText(WEEK, at("09:13")))
        assertEquals("Звонок через 2 мин" to "это последний урок", preBellText(WEEK, at("11:03")))
        assertEquals("Дальше: Физика" to "каб. 214 · 09:25", breakText(WEEK, at("09:15:30")))
    }

    @Test fun weeklySummary() {
        val d = WEEK.copy(grades = listOf(
            Grade("Алгебра", "5", "2026-12-02"), Grade("Алгебра", "5", "2026-12-01"),
            Grade("Физика", "2", "2026-12-03"), Grade("Физика", "5", "2026-11-10"), Grade("Физика", "5", "2026-11-11"),
        ))
        val (title, text) = weeklySummary(d, at("18:00"))!!
        assertTrue(title, title.startsWith("Неделя: 3 оценки"))
        assertTrue(text, text.contains("лучше всего: Алгебра"))
        assertTrue(text, text.contains("просел: Физика"))
    }

    @Test fun staleness() {
        val h = 3_600_000L
        assertEquals("", staleLabel(0, 10 * h))
        assertEquals("", staleLabel(9 * h, 10 * h))
        assertEquals("5 ч назад", staleLabel(5 * h, 10 * h))
        assertEquals("2 дн назад", staleLabel(0 + 1, 50 * h))
    }
}

class PlannerTest {
    private val all = AfterLesson.Flags(sync = true, breaks = true, preBell = true, silent = true, evening = true, weekly = true)

    @Test fun lessonDayEventsInOrder() {
        val ev = AfterLesson.events(WEEK, at("08:00"), all, days = 0).filter { it.first.toLocalDate() == THU }
        val first = ev.take(6).map { it.first.toLocalTime().toString() to it.second }
        assertEquals(listOf(
            "08:30" to AfterLesson.Kind.SILENT_ON,
            "09:13" to AfterLesson.Kind.PREBELL,
            "09:15" to AfterLesson.Kind.BREAK,
            "09:15" to AfterLesson.Kind.SILENT_OFF,
            "09:16" to AfterLesson.Kind.SYNC,
            "09:20" to AfterLesson.Kind.SYNC,
        ), first)
    }

    @Test fun eveningBeforeSchoolDaysAndSundaySummary() {
        val f = AfterLesson.Flags(sync = false, breaks = false, evening = true, weekly = true)
        assertEquals(at("19:00") to AfterLesson.Kind.EVENING, AfterLesson.nextEvent(WEEK, at("12:00"), f))
        // Friday evening: no lessons on Saturday -> the next is Sunday's summary, then Wednesday evening
        val fri = THU.plusDays(1)
        assertEquals(fri.plusDays(2).atTime(18, 0) to AfterLesson.Kind.WEEKLY, AfterLesson.nextEvent(WEEK, at("12:00", fri), f))
    }

    @Test fun dueCatchesEverythingSinceTheLastAlarm() {
        val due = AfterLesson.due(WEEK, at("09:12"), at("09:15"), all).map { it.second }
        assertEquals(listOf(AfterLesson.Kind.PREBELL, AfterLesson.Kind.BREAK, AfterLesson.Kind.SILENT_OFF), due)
        assertTrue(AfterLesson.due(WEEK, at("09:15"), at("09:15:10"), all).isEmpty())
    }

    @Test fun nothingWhenAllOff() {
        assertNull(AfterLesson.nextEvent(WEEK, at("08:00"), AfterLesson.Flags(false, false)))
        assertNotNull(AfterLesson.nextEvent(WEEK, at("08:00"), AfterLesson.Flags(false, false, preBell = true)))
    }
}

class NotesTest {
    @Test fun photoGoesToTheRightLesson() {
        assertEquals("Алгебра", Notes.subjectAt(WEEK, at("08:50")))
        assertEquals("Алгебра", Notes.subjectAt(WEEK, at("09:20"))) // just after the bell
        assertEquals("Алгебра", Notes.subjectAt(WEEK, at("08:25"))) // about to start
        assertEquals(null, Notes.subjectAt(WEEK, at("13:00")))
    }
}
