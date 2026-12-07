package com.school.urokiband

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What is happening right now and what comes next. */
data class DayStatus(
    val current: Lesson?,
    val next: Lesson?,
    /** Date of [next] when it is not today; null when [next] is today. */
    val nextDate: LocalDate?,
    val today: List<Lesson>,
    /** The moment this status stops being correct (lesson start/end or midnight). */
    val validUntil: LocalDateTime,
)

fun computeStatus(data: SchoolData, now: LocalDateTime = LocalDateTime.now()): DayStatus {
    val date = now.toLocalDate()
    val t = now.toLocalTime()
    val today = data.lessonsFor(date)
    val current = today.firstOrNull { t >= it.startTime && t < it.endTime }
    var next = today.firstOrNull { it.startTime > t }
    var nextDate: LocalDate? = null
    if (next == null) {
        for (i in 1L..7L) {
            val d = date.plusDays(i)
            val first = data.lessonsFor(d).firstOrNull()
            if (first != null) {
                next = first; nextDate = d; break
            }
        }
    }
    val changes = buildList {
        current?.let { add(date.atTime(it.endTime)) }
        if (nextDate == null) next?.let { add(date.atTime(it.startTime)) }
        add(date.plusDays(1).atStartOfDay())
    }
    return DayStatus(current, next, nextDate, today, changes.min())
}

private val DAY_SHORT = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")
val DAY_TITLES = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

fun dayLabel(date: LocalDate, today: LocalDate = LocalDate.now()): String = when (date) {
    today -> "сегодня"
    today.plusDays(1) -> "завтра"
    else -> "в " + DAY_SHORT[date.dayOfWeek.value - 1]
}

fun shortSubject(s: String): String = if (s.length <= 7) s else s.take(4).trimEnd() + "."

/** 1 урок, 2 урока, 5 уроков */
fun plural(n: Int, one: String, few: String, many: String): String {
    val a = n % 100
    val b = n % 10
    return when {
        a in 11..14 -> many
        b == 1 -> one
        b in 2..4 -> few
        else -> many
    }
}

fun lessonsWord(n: Int) = "$n " + plural(n, "урок", "урока", "уроков")

/** The school's rule: 5 from 4.51, 4 from 3.51, 3 from 2.51 (so 4.50 is still a 4). */
fun levelOf(avg: Double): Int = when {
    avg >= 4.51 -> 5
    avg >= 3.51 -> 4
    avg >= 2.51 -> 3
    else -> 2
}

/** How many more 5s lift the average to [level] (0 = already there). Integer maths, no rounding traps. */
fun fivesNeeded(marks: List<Int>, level: Int): Int {
    val t = when (level) { 5 -> 451; 4 -> 351; 3 -> 251; else -> return 0 }
    val sum = marks.sum()
    val cnt = marks.size
    var n = 0
    while ((sum + 5 * n) * 100 < t * (cnt + n)) {
        n++
        if (n > 500) break
    }
    return n
}

fun fivesWord(n: Int) = "$n " + plural(n, "пятёрка", "пятёрки", "пятёрок")

/** Widget bottom-right: what the list on the left does NOT say — when the day ends. */
data class DaySummary(val label: String, val value: String, val sub: String)

fun daySummary(data: SchoolData, st: DayStatus, now: LocalDateTime = LocalDateTime.now()): DaySummary {
    val today = now.toLocalDate()
    val inProgress = st.current != null || (st.next != null && st.nextDate == null)
    if (inProgress && st.today.isNotEmpty()) {
        val t = now.toLocalTime()
        val left = st.today.count { it.endTime > t }
        val started = st.today.any { it.startTime <= t }
        val sub = when {
            !started -> lessonsWord(st.today.size) + " сегодня"
            left <= 1 -> "это последний урок"
            else -> "осталось " + lessonsWord(left)
        }
        return DaySummary("Домой в", st.today.maxOf { it.endTime }.format(HH_MM), sub)
    }
    val (day, lessons) = shownDay(data, st, today)
    if (lessons.isEmpty()) return DaySummary("Расписание", "Пусто", "добавь уроки в приложении")
    return DaySummary(
        dayLabel(day, today).replaceFirstChar { it.uppercase() },
        "${lessons.first().start}–${lessons.maxOf { it.endTime }.format(HH_MM)}",
        lessonsWord(lessons.size),
    )
}

private val HH_MM = DateTimeFormatter.ofPattern("HH:mm")

/**
 * The big "hero" block (widget right column, app header card, band top):
 * a countdown to the next bell, the lesson progress and what comes next.
 */
data class Hero(
    val label: String,
    /** Countdown target; null means show [bigText] instead of a timer. */
    val target: LocalDateTime?,
    val bigText: String,
    /** 0..1 progress of the current lesson, null outside lessons. */
    val progress: Float?,
    val nextLabel: String,
    val nextTitle: String,
    val nextSub: String,
)

fun lessonSub(l: Lesson): String =
    listOfNotNull(l.room.takeIf { it.isNotBlank() }?.let { "каб. $it" }, "${l.start}–${l.end}")
        .joinToString(" · ")

fun hero(st: DayStatus, now: LocalDateTime = LocalDateTime.now()): Hero {
    val date = now.toLocalDate()
    val cur = st.current
    val next = st.next
    if (cur != null) {
        val s = date.atTime(cur.startTime)
        val e = date.atTime(cur.endTime)
        val total = Duration.between(s, e).toMillis().coerceAtLeast(1)
        val p = (Duration.between(s, now).toMillis().toFloat() / total).coerceIn(0f, 1f)
        return if (next != null && st.nextDate == null)
            Hero("До звонка", e, "", p, "Дальше", next.subject, lessonSub(next))
        else Hero("До звонка", e, "", p, "Потом", "Домой", "это последний урок")
    }
    if (next != null && st.nextDate == null) {
        val first = st.today.none { it.endTime <= next.startTime }
        return Hero(
            if (first) "До первого урока" else "До урока", date.atTime(next.startTime), "", null,
            if (first) "Первый" else "Следующий", next.subject, lessonSub(next),
        )
    }
    val label = if (st.today.isNotEmpty()) "Уроки закончились" else "Сегодня уроков нет"
    if (next == null) return Hero(label, null, "Пусто", null, "Расписание", "Пока пусто", "добавь уроки в приложении")
    val big = if (st.today.isNotEmpty()) "Всё" else "Отдых"
    val day = dayLabel(st.nextDate ?: date, date).replaceFirstChar { it.uppercase() }
    return Hero(label, null, big, null, day, next.subject, lessonSub(next))
}

/** The day whose lessons are listed: today, or the next school day once today is over. */
fun shownDay(data: SchoolData, st: DayStatus, today: LocalDate): Pair<LocalDate, List<Lesson>> {
    val nd = st.nextDate
    return if (nd != null && st.current == null) nd to data.lessonsFor(nd)
    else today to st.today
}

private val RU = Locale("ru")
private val LONG = DateTimeFormatter.ofPattern("EEEE, d MMMM", RU)
private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMMM", RU)

fun longDate(d: LocalDate, today: LocalDate = LocalDate.now()): String = when (d) {
    today.plusDays(1) -> "Завтра, " + d.format(DAY_MONTH)
    else -> d.format(LONG).replaceFirstChar { it.uppercase() }
}

private val DATE_IN = DateTimeFormatter.ISO_LOCAL_DATE
private val DATE_OUT = DateTimeFormatter.ofPattern("dd.MM")
fun shortDate(iso: String): String =
    runCatching { LocalDate.parse(iso, DATE_IN).format(DATE_OUT) }.getOrDefault(iso)

/**
 * Everything the home-screen widget shows ("day ribbon" design): the lesson in focus,
 * a countdown, one ribbon segment per lesson today, and one line about what follows.
 */
data class WidgetModel(
    val dateLine: String,
    val step: String,
    val label: String,
    val title: String,
    val sub: String,
    /** Countdown target; null -> show [bigText]. */
    val target: LocalDateTime?,
    val bigText: String,
    val cdLabel: String,
    /** Fill 0..1 per lesson today; empty -> no ribbon. */
    val rail: List<Float>,
    /** Index of the segment being filled right now, or -1. */
    val railNow: Int,
    val railStart: String,
    val railEnd: String,
    val nextLine: String,
    /** Right column: "ДАЛЬШЕ" (rest of today) or "ЗАВТРА"/"В ПН" (the next school day). */
    val upcomingTitle: String = "",
    val upcoming: List<Lesson> = emptyList(),
    /** Open (not ticked) homework for the lesson in focus ("" if none). */
    val hw: String = "",
    /** The lesson in focus is a test. */
    val test: Boolean = false,
    /** The date of the lesson in focus and of [upcoming]. */
    val focusDate: LocalDate? = null,
)

private val WIDGET_DATE = DateTimeFormatter.ofPattern("EEE · d MMMM", Locale("ru"))

fun widgetModel(data: SchoolData, st: DayStatus, now: LocalDateTime = LocalDateTime.now()): WidgetModel {
    val m = widgetModelBase(data, st, now)
    val focus = st.current ?: st.next ?: return m
    val focusDate = if (st.current == null) st.nextDate ?: now.toLocalDate() else now.toLocalDate()
    return m.copy(
        hw = data.homeworkFor(focus.subject, focusDate).filter { !it.done }.joinToString("; ") { it.text },
        test = data.isTest(focus.subject, focusDate),
        focusDate = focusDate,
    )
}

private fun widgetModelBase(data: SchoolData, st: DayStatus, now: LocalDateTime): WidgetModel {
    val date = now.toLocalDate()
    val t = now.toLocalTime()
    val lessons = st.today
    val n = lessons.size
    val dateLine = now.format(WIDGET_DATE).uppercase().replace(".", "")
    val h = hero(st, now)
    val rail = lessons.map {
        when {
            it.endTime <= t -> 1f
            it == st.current -> h.progress ?: 0f
            else -> 0f
        }
    }
    val railStart = lessons.firstOrNull()?.start.orEmpty()
    val railEnd = lessons.maxOfOrNull { it.endTime }?.format(HH_MM).orEmpty()
    fun where(l: Lesson, time: String) =
        listOfNotNull(l.room.takeIf { it.isNotBlank() }?.let { "каб. $it" }, time).joinToString(" · ")

    val cur = st.current
    val next = st.next
    if (cur != null) {
        val rest = lessons.filter { it.startTime > cur.startTime }
        return WidgetModel(
            dateLine, "урок ${lessons.indexOf(cur) + 1} из $n", "Сейчас", cur.subject, where(cur, "до ${cur.end}"),
            date.atTime(cur.endTime), "", "до звонка", rail, lessons.indexOf(cur), railStart, railEnd,
            "домой в $railEnd", "Дальше", rest,
        )
    }
    if (next != null && st.nextDate == null) {
        val i = lessons.indexOf(next)
        val first = i == 0
        return WidgetModel(
            dateLine, if (first) lessonsWord(n) + " сегодня" else "перемена",
            if (first) "Первый урок" else "Дальше", next.subject, where(next, "${next.start}–${next.end}"),
            date.atTime(next.startTime), "", if (first) "до первого урока" else "до урока",
            rail, -1, railStart, railEnd,
            "домой в $railEnd", "Потом", lessons.drop(i + 1),
        )
    }
    if (next != null) {
        val nd = st.nextDate ?: date
        val ndLessons = data.lessonsFor(nd)
        return WidgetModel(
            dateLine, if (n > 0) lessonsWord(n) + " позади" else "",
            dayLabel(nd, date).replaceFirstChar { it.uppercase() }, next.subject, where(next, next.start),
            null, if (n > 0) "Всё" else "Отдых", if (n > 0) "на сегодня" else "уроков нет",
            rail, -1, railStart, railEnd,
            "${lessonsWord(ndLessons.size)} · до ${ndLessons.maxOf { it.endTime }.format(HH_MM)}",
            "Потом", ndLessons.drop(1),
        )
    }
    return WidgetModel(
        dateLine, "", "Расписание", "Пока пусто", "добавь уроки в приложении",
        null, "нет", "", emptyList(), -1, "", "", "нажми на заголовок, чтобы открыть «Уроки»",
    )
}
