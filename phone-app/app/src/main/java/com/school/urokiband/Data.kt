package com.school.urokiband

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/** "8:30" / "08:30" -> LocalTime, or null if the text is not a valid time. */
fun parseTime(s: String): LocalTime? =
    runCatching { LocalTime.parse(s.trim().padStart(5, '0')) }.getOrNull()

/** [note]: "" for a normal lesson, [Lesson.CANCELLED], or "вместо: …" when it differs from last week. */
data class Lesson(
    val subject: String,
    val room: String,
    val start: String,
    val end: String,
    val note: String = "",
) {
    val startTime: LocalTime get() = parseTime(start) ?: LocalTime.MIDNIGHT
    val endTime: LocalTime get() = parseTime(end) ?: LocalTime.MIDNIGHT
    val cancelled: Boolean get() = note == CANCELLED

    fun toJson() = JSONArray(listOf(subject, room, start, end).let { if (note.isEmpty()) it else it + note })

    companion object {
        const val CANCELLED = "отменён"
        fun fromJson(a: JSONArray) = Lesson(a.getString(0), a.optString(1), a.getString(2), a.getString(3), a.optString(4))
    }
}

/** [date] is ISO yyyy-MM-dd. [value] is usually "2".."5" but may be "Н", "зач" etc. */
data class Grade(val subject: String, val value: String, val date: String)

/** Homework from the diary; [due] is the ISO date of the lesson it is for. */
data class Homework(val subject: String, val text: String, val due: String)

/**
 * Everything the app knows. The same compact JSON is stored on the phone
 * and sent to the Mi Band app, so keep the format in sync with band-app.
 *
 * {"v":1,"u":<updated ms>,
 *  "d":{"1":[[subject,room,start,end(,note)],...]},          weekly template, 1 = Monday
 *  "dd":{"2026-12-03":[[...]]}, "dr":["2026-11-23","2026-12-13"], real lessons by date (diary)
 *  "g":[[subject,value,date]], "h":[[subject,text,due]], "ab":{"Физика":2}}
 */
data class SchoolData(
    val days: Map<Int, List<Lesson>> = emptyMap(),
    val grades: List<Grade> = emptyList(),
    val updated: Long = 0L,
    /** Real lessons per ISO date, for the dates in [datedFrom]..[datedTo] (from the diary). */
    val dated: Map<String, List<Lesson>> = emptyMap(),
    val datedFrom: String = "",
    val datedTo: String = "",
    val homework: List<Homework> = emptyList(),
    /** Missed lessons per subject (from the diary). */
    val absences: Map<String, Int> = emptyMap(),
) {
    /** The weekly template (what the user typed, or the diary's typical week). */
    fun lessonsOn(dayOfWeek: Int): List<Lesson> =
        days[dayOfWeek].orEmpty().sortedBy { it.startTime }

    private fun inDatedRange(date: LocalDate): Boolean {
        val iso = date.toString()
        return datedFrom.isNotEmpty() && iso >= datedFrom && iso <= datedTo
    }

    /** Everything on that date, cancelled lessons included (for lists). */
    fun lessonsForAll(date: LocalDate): List<Lesson> =
        (if (inDatedRange(date)) dated[date.toString()].orEmpty() else lessonsOn(date.dayOfWeek.value))
            .sortedBy { it.startTime }

    /** Lessons that will actually happen on that date (for countdowns, alarms, widgets). */
    fun lessonsFor(date: LocalDate): List<Lesson> = lessonsForAll(date).filter { !it.cancelled }

    fun homeworkFor(subject: String, date: LocalDate): List<Homework> =
        homework.filter { it.subject == subject && it.due == date.toString() }

    val subjects: List<String>
        get() = (days.values.flatten().map { it.subject } + grades.map { it.subject })
            .filter { it.isNotBlank() }.distinct().sorted()

    fun toJson(): JSONObject = JSONObject().apply {
        put("v", 1)
        put("u", updated)
        put("d", JSONObject().also { d ->
            days.toSortedMap().forEach { (day, list) ->
                if (list.isNotEmpty()) d.put(day.toString(), JSONArray(list.sortedBy { it.startTime }.map { it.toJson() }))
            }
        })
        if (datedFrom.isNotEmpty()) {
            put("dd", JSONObject().also { dd ->
                dated.toSortedMap().forEach { (date, list) -> dd.put(date, JSONArray(list.map { it.toJson() })) }
            })
            put("dr", JSONArray(listOf(datedFrom, datedTo)))
        }
        put("g", JSONArray(grades.map { JSONArray(listOf(it.subject, it.value, it.date)) }))
        if (homework.isNotEmpty()) put("h", JSONArray(homework.map { JSONArray(listOf(it.subject, it.text, it.due)) }))
        if (absences.isNotEmpty()) put("ab", JSONObject(absences))
    }

    /** What goes to the watch: only the next [days] of dated lessons/homework, the newest marks. */
    fun forBand(today: LocalDate, days: Long = 8, maxGrades: Int = 25): SchoolData {
        val until = today.plusDays(days).toString()
        val from = today.toString()
        return copy(
            grades = grades.sortedByDescending { it.date }.take(maxGrades),
            dated = dated.filterKeys { it in from..until },
            datedFrom = if (datedFrom.isEmpty()) "" else maxOf(datedFrom, from),
            datedTo = if (datedTo.isEmpty()) "" else minOf(datedTo, until),
            homework = homework.filter { it.due in from..until }.map { it.copy(text = it.text.take(140)) },
            absences = emptyMap(),
        )
    }

    companion object {
        fun fromJson(o: JSONObject): SchoolData {
            fun lessons(arr: JSONArray) = (0 until arr.length()).map { Lesson.fromJson(arr.getJSONArray(it)) }
            val d = o.optJSONObject("d") ?: JSONObject()
            val days = mutableMapOf<Int, List<Lesson>>()
            for (key in d.keys()) days[key.toInt()] = lessons(d.getJSONArray(key))
            val dd = o.optJSONObject("dd") ?: JSONObject()
            val dated = mutableMapOf<String, List<Lesson>>()
            for (key in dd.keys()) dated[key] = lessons(dd.getJSONArray(key))
            val dr = o.optJSONArray("dr")
            val g = o.optJSONArray("g") ?: JSONArray()
            val grades = (0 until g.length()).map {
                val a = g.getJSONArray(it)
                Grade(a.getString(0), a.getString(1), a.optString(2))
            }
            val h = o.optJSONArray("h") ?: JSONArray()
            val hw = (0 until h.length()).map {
                val a = h.getJSONArray(it)
                Homework(a.getString(0), a.optString(1), a.optString(2))
            }
            val ab = o.optJSONObject("ab")
            val absences = ab?.keys()?.asSequence()?.associateWith { ab.optInt(it) }.orEmpty()
            return SchoolData(
                days, grades, o.optLong("u"), dated,
                dr?.optString(0).orEmpty(), dr?.optString(1).orEmpty(), hw, absences,
            )
        }
    }
}

/** Loads and saves [SchoolData]; every save refreshes the widget. */
object Repo {
    private const val FILE = "school.json"

    @Volatile
    private var cache: SchoolData? = null

    /** [fresh] = re-read the file (needed in the ":band" process, which has its own cache). */
    fun load(ctx: Context, fresh: Boolean = false): SchoolData {
        if (!fresh) cache?.let { return it }
        val f = File(ctx.filesDir, FILE)
        val data = if (f.exists()) {
            runCatching { SchoolData.fromJson(JSONObject(f.readText())) }.getOrElse { SchoolData() }
        } else SchoolData()
        cache = data
        return data
    }

    /** Forget the cached copy (another process may have written the file). */
    fun invalidate() {
        cache = null
    }

    fun save(ctx: Context, data: SchoolData) {
        val stamped = data.copy(updated = System.currentTimeMillis())
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        tmp.writeText(stamped.toJson().toString())
        tmp.renameTo(File(ctx.filesDir, FILE))
        cache = stamped
        WidgetUpdater.updateAll(ctx)
        AfterLesson.schedule(ctx)
        BandService.request(ctx, interactive = false)
    }
}
