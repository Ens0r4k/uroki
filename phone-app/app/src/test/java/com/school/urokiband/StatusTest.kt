package com.school.urokiband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class StatusTest {
    private val mon = LocalDate.of(2026, 11, 30) // Monday
    private val data = SchoolData(
        days = mapOf(
            1 to listOf(
                Lesson("Физика", "214", "09:25", "10:10"),
                Lesson("Алгебра", "301", "08:30", "09:15"),
            ),
            3 to listOf(Lesson("История", "", "08:30", "09:15"), Lesson("Химия", "5", "09:25", "10:10")),
        ),
        grades = listOf(Grade("Алгебра", "5", "2026-11-30"), Grade("Русский язык", "4", "2026-11-29")),
    )

    private fun at(d: LocalDate, t: String) = d.atTime(LocalTime.parse(t))

    @Test fun beforeSchool() {
        val now = at(mon, "07:00")
        val st = computeStatus(data, now)
        assertNull(st.current)
        assertEquals("Алгебра", st.next?.subject)
        assertEquals(at(mon, "08:30"), st.validUntil)
        val h = hero(st, now)
        assertEquals("До первого урока", h.label)
        assertEquals(at(mon, "08:30"), h.target)
        assertEquals(DaySummary("Домой в", "10:10", "2 урока сегодня"), daySummary(data, st, now))
    }

    @Test fun duringLesson() {
        val now = at(mon, "08:40")
        val st = computeStatus(data, now)
        assertEquals("Алгебра", st.current?.subject)
        assertEquals("Физика", st.next?.subject)
        assertEquals(at(mon, "09:15"), st.validUntil)
        val h = hero(st, now)
        assertEquals("До звонка", h.label)
        assertEquals("каб. 214 · 09:25–10:10", h.nextSub)
        assertEquals(10f / 45f, h.progress!!, 1e-4f)
        assertEquals("осталось 2 урока", daySummary(data, st, now).sub)
    }

    @Test fun lastLessonOfTheDay() {
        val now = at(mon, "09:30")
        val st = computeStatus(data, now)
        assertEquals("Домой", hero(st, now).nextTitle)
        assertEquals(DaySummary("Домой в", "10:10", "это последний урок"), daySummary(data, st, now))
    }

    @Test fun breakBetweenLessons() {
        val now = at(mon, "09:20")
        val st = computeStatus(data, now)
        assertNull(st.current)
        assertEquals("До урока", hero(st, now).label)
    }

    @Test fun afterSchoolLooksAhead() {
        val now = at(mon, "12:00")
        val st = computeStatus(data, now)
        assertEquals("История", st.next?.subject)
        assertEquals(mon.plusDays(2), st.nextDate)
        assertEquals(mon.plusDays(1).atStartOfDay(), st.validUntil)
        assertEquals("Всё", hero(st, now).bigText)
        // the widget lists Wednesday on the left, so the right side summarises it instead of repeating it
        assertEquals(DaySummary("В ср", "08:30–10:10", "2 урока"), daySummary(data, st, now))
    }

    @Test fun emptySchedule() {
        val st = computeStatus(SchoolData(), at(mon, "12:00"))
        assertEquals("Пусто", daySummary(SchoolData(), st, at(mon, "12:00")).value)
    }

    @Test fun plurals() {
        assertEquals(listOf("1 урок", "3 урока", "5 уроков", "11 уроков", "21 урок"),
            listOf(1, 3, 5, 11, 21).map { lessonsWord(it) })
    }

    @Test fun jsonRoundTrip() {
        val back = SchoolData.fromJson(org.json.JSONObject(data.toJson().toString()))
        assertEquals(data.lessonsOn(1), back.lessonsOn(1))
        assertEquals(data.grades, back.grades)
    }
}

class WidgetModelTest {
    private val mon = LocalDate.of(2026, 11, 30)
    private val data = SchoolData(days = mapOf(
        1 to listOf(Lesson("Алгебра", "301", "08:30", "09:15"), Lesson("Физика", "214", "09:25", "10:10"), Lesson("ИЗО", "", "10:20", "11:05")),
        2 to listOf(Lesson("История", "12", "08:30", "09:15")),
    ))
    private fun at(t: String) = mon.atTime(LocalTime.parse(t))
    private fun model(t: String) = widgetModel(data, computeStatus(data, at(t)), at(t))

    @Test fun duringLesson() {
        val m = model("09:40")
        assertEquals("ПН · 30 НОЯБРЯ", m.dateLine)
        assertEquals(listOf("урок 2 из 3", "Сейчас", "Физика", "каб. 214 · до 10:10"), listOf(m.step, m.label, m.title, m.sub))
        assertEquals(at("10:10"), m.target)
        assertEquals(1, m.railNow)
        assertEquals(listOf(1f, 15f / 45f, 0f).map { "%.3f".format(it) }, m.rail.map { "%.3f".format(it) })
        assertEquals("домой в 11:05", m.nextLine)
        assertEquals("Дальше", m.upcomingTitle)
        assertEquals(listOf("ИЗО"), m.upcoming.map { it.subject })
        assertEquals("08:30" to "11:05", m.railStart to m.railEnd)
    }

    @Test fun beforeSchool() {
        val m = model("07:50")
        assertEquals(listOf("3 урока сегодня", "Первый урок", "Алгебра", "до первого урока", "домой в 11:05"),
            listOf(m.step, m.label, m.title, m.cdLabel, m.nextLine))
        assertEquals(listOf("Физика", "ИЗО"), m.upcoming.map { it.subject })
        assertEquals(listOf(0f, 0f, 0f), m.rail)
    }

    @Test fun breakBeforeLastLesson() {
        val m = model("10:15")
        assertEquals(listOf("перемена", "Дальше", "ИЗО", "10:20–11:05", "домой в 11:05"),
            listOf(m.step, m.label, m.title, m.sub, m.nextLine))
        assertEquals(emptyList<Lesson>(), m.upcoming)
    }

    @Test fun afterSchool() {
        val m = model("15:00")
        assertEquals(null, m.target)
        assertEquals(listOf("Всё", "на сегодня", "Завтра", "История", "каб. 12 · 08:30", "3 урока позади", "1 урок · до 09:15"),
            listOf(m.bigText, m.cdLabel, m.label, m.title, m.sub, m.step, m.nextLine))
        assertEquals(listOf(1f, 1f, 1f), m.rail)
    }

    @Test fun empty() {
        val m = widgetModel(SchoolData(), computeStatus(SchoolData(), at("12:00")), at("12:00"))
        assertEquals("Пока пусто", m.title)
        assertEquals(emptyList<Float>(), m.rail)
    }
}
