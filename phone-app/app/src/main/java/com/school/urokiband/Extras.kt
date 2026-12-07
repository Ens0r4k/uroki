package com.school.urokiband

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

// Pure logic for 1.6.0 (no Android here, everything unit-tested):
// tests, dictated homework, schedule changes, terms and holidays, goals, reminders, summaries.

// ---------------------------------------------------------------- tests (контрольные)

// Java's \b does not treat Cyrillic letters as word characters, so word edges are spelled out
private const val NB = "(?<![а-яёa-z])"
private const val NA = "(?![а-яёa-z])"
private val TEST_WORDS = Regex(
    "контрольн|самостоятельн|проверочн|тестир|${NB}тест|диктант|зач[её]т|${NB}впр$NA|${NB}к/р$NA|${NB}с/р$NA|${NB}кр$NA",
    RegexOption.IGNORE_CASE,
)

/** "Подготовиться к контрольной", "с/р по теме", "тест №3" … */
fun looksLikeTest(text: String): Boolean = TEST_WORDS.containsMatchIn(text)

// ---------------------------------------------------------------- homework

/** The date of the next lesson of [subject] after [now] (today's counts if it has not started), or null. */
fun nextLessonDate(data: SchoolData, subject: String, now: LocalDateTime, days: Long = 14): LocalDate? {
    for (d in 0L..days) {
        val date = now.toLocalDate().plusDays(d)
        val hit = data.lessonsFor(date).any { it.subject == subject && (d > 0 || it.startTime > now.toLocalTime()) }
        if (hit) return date
    }
    return null
}

/** "история" -> "истор": enough of the word to survive Russian case endings ("по истории"). */
private fun stem(word: String): String {
    val w = word.lowercase(Locale("ru"))
    return w.take(maxOf(4, minOf(w.length - 2, 6)))
}

/**
 * Dictated homework: "по истории параграф 14" -> ("История", "параграф 14").
 * The subject is looked up among [subjects] by the stem of its first word; null if none matched.
 */
fun parseSpoken(text: String, subjects: List<String>): Pair<String?, String> {
    val low = text.lowercase(Locale("ru"))
    var best: String? = null
    var bestAt = -1
    var bestLen = 0
    for (s in subjects.sortedByDescending { it.length }) {
        val first = s.split(' ').first()
        if (first.length < 3) continue
        val m = Regex("(^|[^а-яё])(" + Regex.escape(stem(first)) + "[а-яё]*)").find(low) ?: continue
        val at = m.groups[2]!!.range.first
        if (best == null || at < bestAt) {
            best = s; bestAt = at; bestLen = m.groups[2]!!.value.length
        }
    }
    if (best == null) return null to text.trim()
    // cut "(по|на) <subject word>" and the filler around it
    var rest = text.removeRange(bestAt, bestAt + bestLen)
    rest = rest.replace(Regex("(?i)(^|\\s)(по|на|к|в)\\s+(?=\\s|$)"), " ")
    rest = rest.replace(Regex("(?i)^\\s*(задали|домашка|домашнее задание|дз)(?![а-яё])[:,]?"), " ")
    rest = rest.replace(Regex("\\s+"), " ").trim().trim(',', '.', ':', '-', '—').trim()
    return best to rest.replaceFirstChar { it.uppercase() }
}

/** Diary homework replaces the old list; ticks and the student's own tasks are kept. */
fun mergeHomework(old: List<Homework>, fresh: List<Homework>, today: LocalDate): List<Homework> {
    val done = old.filter { it.done }
    val merged = fresh.map { f -> if (done.any { it.sameTask(f) }) f.copy(done = true) else f }
    val keepOwn = old.filter { it.own && it.due >= today.minusDays(30).toString() && merged.none { m -> m.sameTask(it) } }
    return (merged + keepOwn).sortedBy { it.due }
}

// ---------------------------------------------------------------- schedule changes (notifications)

private fun dayWord(d: LocalDate, today: LocalDate) = when (d) {
    today -> "Сегодня"
    today.plusDays(1) -> "Завтра"
    else -> DAY_TITLES[d.dayOfWeek.value - 1]
}

/**
 * What changed in the diary for today and tomorrow between two downloads, one notice per day:
 * "Завтра: изменения" / "Отменён: Физика · 3-й урок: вместо История — География".
 * Only days the old download already covered (the first download stays silent).
 */
fun scheduleChanges(old: SchoolData, new: SchoolData, now: LocalDateTime): List<Pair<String, String>> {
    val today = now.toLocalDate()
    val out = mutableListOf<Pair<String, String>>()
    for (d in listOf(today, today.plusDays(1))) {
        val iso = d.toString()
        if (old.datedFrom.isEmpty() || iso < old.datedFrom || iso > old.datedTo) continue
        if (new.datedFrom.isEmpty() || iso < new.datedFrom || iso > new.datedTo) continue
        val was = old.dated[iso].orEmpty().filter { !it.cancelled }
        val nowL = new.dated[iso].orEmpty().sortedBy { it.startTime }
        val live = nowL.filter { !it.cancelled }
        val notStarted = { l: Lesson -> d != today || l.startTime > now.toLocalTime() }
        val parts = mutableListOf<String>()
        was.filter(notStarted).forEach { w ->
            val same = live.firstOrNull { it.start == w.start }
            when {
                same == null && live.none { it.subject == w.subject } -> parts += "отменён урок: ${w.subject}"
                same != null && same.subject != w.subject -> {
                    val n = live.indexOf(same) + 1
                    parts += "$n-й урок: вместо «${w.subject}» будет ${same.subject}"
                }
                same != null && same.room != w.room && same.room.isNotBlank() ->
                    parts += "${same.subject}: каб. ${same.room}" + if (w.room.isNotBlank()) " вместо ${w.room}" else ""
            }
        }
        live.filter(notStarted).filter { n -> was.none { it.start == n.start } && was.none { it.subject == n.subject } }
            .forEach { parts += "добавлен урок: ${it.subject} в ${it.start}" }
        if (parts.isNotEmpty()) {
            out += "${dayWord(d, today)}: изменения в расписании" to
                parts.joinToString(" · ").replaceFirstChar { it.uppercase() }
        }
    }
    return out
}

// ---------------------------------------------------------------- freshness

/** "" while fresh (or [syncedAt] unknown), else "5 ч назад" / "2 дн назад". */
fun staleLabel(syncedAt: Long, nowMs: Long, freshHours: Long = 3): String {
    if (syncedAt <= 0) return ""
    val h = (nowMs - syncedAt) / 3_600_000
    return when {
        h < freshHours -> ""
        h < 48 -> "$h ч назад"
        else -> "${h / 24} дн назад"
    }
}

// ---------------------------------------------------------------- terms and holidays

/**
 * Typical Russian school year (four terms). Schools and regions differ by a few days,
 * so the student can correct these in the settings.
 */
fun defaultTerms(today: LocalDate): List<Term> {
    val y = if (today.monthValue >= 8) today.year else today.year - 1
    return listOf(
        Term("$y-09-01", "$y-10-24"),
        Term("$y-11-05", "$y-12-27"),
        Term("${y + 1}-01-12", "${y + 1}-03-20"),
        Term("${y + 1}-03-30", "${y + 1}-05-26"),
    )
}

/** Index of the term [today] is in; during holidays the term that just ended; -1 before the first. */
fun termIndex(terms: List<Term>, today: LocalDate): Int {
    val iso = today.toString()
    return terms.indexOfLast { it.from <= iso }
}

private fun days(n: Long) = "$n " + plural(n.toInt(), "день", "дня", "дней")

/** "до каникул 23 дня", "каникулы, ещё 5 дней", "последний день четверти", or "". */
fun holidayLine(terms: List<Term>, today: LocalDate): String {
    val iso = today.toString()
    val i = termIndex(terms, today)
    if (i < 0) return ""
    val t = terms[i]
    if (iso <= t.to) {
        val left = ChronoUnit.DAYS.between(today, LocalDate.parse(t.to))
        return when {
            left == 0L -> "последний день четверти"
            i == terms.lastIndex -> "до лета ${days(left + 1)}"
            else -> "до каникул ${days(left + 1)}"
        }
    }
    val next = terms.getOrNull(i + 1) ?: return "лето"
    val left = ChronoUnit.DAYS.between(today, LocalDate.parse(next.from))
    return "каникулы, ещё ${days(left)}"
}

/** "01.09–24.10" lines <-> terms. Lines that don't parse are skipped. */
fun parseTermsText(text: String, today: LocalDate): List<Term> {
    val y = if (today.monthValue >= 8) today.year else today.year - 1
    return text.lines().mapNotNull { line ->
        val m = Regex("""(\d{1,2})\.(\d{1,2})(?:\.(\d{4}))?\s*[-–—]\s*(\d{1,2})\.(\d{1,2})(?:\.(\d{4}))?""").find(line)
            ?: return@mapNotNull null
        val g = m.groupValues
        fun date(d: String, mo: String, yy: String): LocalDate? = runCatching {
            val month = mo.toInt()
            LocalDate.of(yy.toIntOrNull() ?: if (month >= 8) y else y + 1, month, d.toInt())
        }.getOrNull()
        val a = date(g[1], g[2], g[3]) ?: return@mapNotNull null
        val b = date(g[4], g[5], g[6]) ?: return@mapNotNull null
        if (b.isBefore(a)) null else Term(a.toString(), b.toString())
    }.sortedBy { it.from }
}

fun termsText(terms: List<Term>): String = terms.joinToString("\n") {
    shortDate(it.from) + "." + it.from.take(4) + " – " + shortDate(it.to) + "." + it.to.take(4)
}

/** "08:30-09:15" lines <-> bell pairs. */
fun parseBellsText(text: String): List<Pair<String, String>> = text.lines().mapNotNull { line ->
    val m = Regex("""(\d{1,2})[:.](\d{2})\s*[-–—]\s*(\d{1,2})[:.](\d{2})""").find(line) ?: return@mapNotNull null
    val (h1, m1, h2, m2) = m.destructured
    val s = parseTime("$h1:$m1") ?: return@mapNotNull null
    val e = parseTime("$h2:$m2") ?: return@mapNotNull null
    if (!e.isAfter(s)) null else String.format("%02d:%02d", s.hour, s.minute) to String.format("%02d:%02d", e.hour, e.minute)
}

fun bellsText(pairs: List<Pair<String, String>>) = pairs.joinToString("\n") { "${it.first}–${it.second}" }

// ---------------------------------------------------------------- goals and "what if"

fun marksOf(grades: List<Grade>): List<Int> = grades.mapNotNull { it.value.toIntOrNull() }.filter { it in 1..5 }

fun gradesInTerm(grades: List<Grade>, term: Term?): List<Grade> =
    if (term == null) grades else grades.filter { it.date >= term.from && it.date <= term.to }

/** Lessons of [subject] still ahead from [now] up to [until] (inclusive). */
fun lessonsLeft(data: SchoolData, subject: String, now: LocalDateTime, until: LocalDate): Int {
    var n = 0
    var d = now.toLocalDate()
    while (!d.isAfter(until)) {
        n += data.lessonsFor(d).count { it.subject == subject && (d != now.toLocalDate() || it.startTime > now.toLocalTime()) }
        d = d.plusDays(1)
    }
    return n
}

/** What a goal needs. [warn] = it can no longer be reached with fives alone in the lessons left. */
data class GoalState(val text: String, val reached: Boolean, val warn: Boolean)

fun goalState(marks: List<Int>, goal: Int, left: Int): GoalState {
    if (marks.isNotEmpty() && levelOf(marks.average()) >= goal) return GoalState("цель $goal: выходит", true, false)
    val need = fivesNeeded(marks, goal)
    val warn = need > left
    val text = if (warn) "цель $goal: нужно ${fivesWord(need)}, а уроков осталось $left, без исправления двоек не успеть"
    else "цель $goal: ещё ${fivesWord(need)} · уроков до конца четверти: $left"
    return GoalState(text, false, warn)
}

fun avgText(a: Double) = String.format(Locale.US, "%.2f", a)

// ---------------------------------------------------------------- reminders (watch / phone)

private fun hwWord(n: Int) = "$n " + plural(n, "задание", "задания", "заданий")

/** The evening before a school day: "Завтра 6 уроков, с 08:30" / "ДЗ не сделано: 2 · контрольная: Физика". */
fun eveningReminder(data: SchoolData, now: LocalDateTime): Pair<String, String>? {
    val day = now.toLocalDate().plusDays(1)
    val lessons = data.lessonsFor(day)
    if (lessons.isEmpty()) return null
    val subjects = lessons.map { it.subject }.toSet()
    val hw = data.homework.filter { it.due == day.toString() && it.subject in subjects }
    val open = hw.filter { !it.done }
    val tests = subjects.filter { data.isTest(it, day) }
    val first = lessons.first()
    val title = "Завтра ${lessonsWord(lessons.size)}, с ${first.start}"
    val parts = buildList {
        tests.forEach { add("контрольная: $it") }
        when {
            hw.isEmpty() -> add("ДЗ не задано")
            open.isEmpty() -> add("всё ДЗ сделано")
            else -> add("ДЗ не сделано: " + open.map { it.subject }.distinct().joinToString(", "))
        }
        add("первый: ${first.subject}" + if (first.room.isNotBlank()) ", каб. ${first.room}" else "")
    }
    return title to parts.joinToString(" · ")
}

/** Two minutes before the bell: "Звонок через 2 мин" / "дальше: Физика, каб. 214". */
fun preBellText(data: SchoolData, now: LocalDateTime): Pair<String, String>? {
    val st = computeStatus(data, now)
    val cur = st.current ?: return null
    val next = st.next?.takeIf { st.nextDate == null }
    val text = if (next == null) "это последний урок" else
        "дальше: ${next.subject}" + if (next.room.isNotBlank()) ", каб. ${next.room}" else ""
    val mins = java.time.Duration.between(now.toLocalTime(), cur.endTime).toMinutes().coerceAtLeast(1)
    return "Звонок через $mins мин" to text
}

/** The bell rang: "Дальше: Физика" / "каб. 214 · 09:25 · есть ДЗ · контрольная". */
fun breakText(data: SchoolData, now: LocalDateTime): Pair<String, String>? {
    val st = computeStatus(data, now)
    val next = st.next?.takeIf { st.nextDate == null && st.current == null } ?: return null
    val date = now.toLocalDate()
    val text = listOfNotNull(
        next.room.takeIf { it.isNotBlank() }?.let { "каб. $it" },
        next.start,
        "есть ДЗ".takeIf { data.homeworkFor(next.subject, date).any { !it.done } },
        "контрольная".takeIf { data.isTest(next.subject, date) },
    ).joinToString(" · ")
    return "Дальше: ${next.subject}" to text
}

/**
 * Sunday evening: "Неделя: 7 оценок, средний 4.29 (+0.12)" /
 * "лучше всего — Алгебра · просел — Русский язык · цель 5 по Физике под угрозой".
 */
fun weeklySummary(data: SchoolData, now: LocalDateTime): Pair<String, String>? {
    val today = now.toLocalDate()
    val from = today.minusDays(6).toString()
    val week = data.grades.filter { it.date >= from && it.date <= today.toString() }
    val before = data.grades.filter { it.date < from }
    val wm = marksOf(week)
    val parts = mutableListOf<String>()
    val title = if (wm.isEmpty()) "Неделя: новых оценок нет" else {
        val avg = wm.average()
        val all = marksOf(data.grades).average()
        val prev = marksOf(before).takeIf { it.isNotEmpty() }?.average()
        val delta = if (prev == null) "" else {
            val d = all - prev
            " (" + (if (d >= 0) "+" else "−") + String.format(Locale.US, "%.2f", Math.abs(d)) + ")"
        }
        "Неделя: ${wm.size} " + plural(wm.size, "оценка", "оценки", "оценок") + ", за неделю ${avgText(avg)}" +
            if (prev == null) "" else ", средний ${avgText(all)}$delta"
    }
    val bySubject = week.groupBy { it.subject }.mapValues { marksOf(it.value) }.filterValues { it.isNotEmpty() }
    bySubject.maxByOrNull { it.value.average() }?.let { parts += "лучше всего: ${it.key}" }
    // "просел": the subject whose average fell the most because of this week's marks
    val drops = bySubject.keys.mapNotNull { s ->
        val old = marksOf(before.filter { it.subject == s }).takeIf { it.isNotEmpty() }?.average() ?: return@mapNotNull null
        val new = marksOf(data.grades.filter { it.subject == s }).average()
        (s to new - old).takeIf { it.second < -0.05 }
    }
    drops.minByOrNull { it.second }?.let { parts += "просел: ${it.first}" }
    // goals in danger
    val terms = data.termsOrDefault(today)
    val term = terms.getOrNull(termIndex(terms, today))
    if (term != null && today.toString() <= term.to) {
        data.goals.forEach { (s, g) ->
            val marks = marksOf(gradesInTerm(data.grades.filter { it.subject == s }, term))
            val st = goalState(marks, g, lessonsLeft(data, s, now, LocalDate.parse(term.to)))
            if (st.warn) parts += "цель $g по предмету «$s» под угрозой"
        }
    }
    val hw = data.homework.count { !it.done && it.due > today.toString() && it.due <= today.plusDays(7).toString() }
    if (hw > 0) parts += "на неделю ${hwWord(hw)}"
    if (wm.isEmpty() && parts.isEmpty()) return null
    return title to parts.joinToString(" · ").ifEmpty { "хорошей недели!" }
}

/** For the weekly summary event: the next Sunday 18:00 strictly after [from]. */
fun nextSunday(from: LocalDateTime, hour: Int = 18): LocalDateTime {
    var d = from.toLocalDate()
    while (d.dayOfWeek != DayOfWeek.SUNDAY || !d.atTime(hour, 0).isAfter(from)) d = d.plusDays(1)
    return d.atTime(hour, 0)
}
