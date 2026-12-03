package com.school.urokiband

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalTime

/** "8:30" / "08:30" -> LocalTime, or null if the text is not a valid time. */
fun parseTime(s: String): LocalTime? =
    runCatching { LocalTime.parse(s.trim().padStart(5, '0')) }.getOrNull()

data class Lesson(val subject: String, val room: String, val start: String, val end: String) {
    val startTime: LocalTime get() = parseTime(start) ?: LocalTime.MIDNIGHT
    val endTime: LocalTime get() = parseTime(end) ?: LocalTime.MIDNIGHT
}

/** [date] is ISO yyyy-MM-dd. [value] is usually "2".."5" but may be "Н", "зач" etc. */
data class Grade(val subject: String, val value: String, val date: String)

/**
 * Everything the app knows. The same compact JSON is stored on the phone
 * and sent to the Mi Band app, so keep the format in sync with band-app.
 *
 * {"v":1,"u":<updated ms>,"d":{"1":[[subject,room,start,end],...],...},"g":[[subject,value,date],...]}
 * Day keys: 1 = Monday ... 7 = Sunday.
 */
data class SchoolData(
    val days: Map<Int, List<Lesson>> = emptyMap(),
    val grades: List<Grade> = emptyList(),
    val updated: Long = 0L,
) {
    fun lessonsOn(dayOfWeek: Int): List<Lesson> =
        days[dayOfWeek].orEmpty().sortedBy { it.startTime }

    val subjects: List<String>
        get() = (days.values.flatten().map { it.subject } + grades.map { it.subject })
            .filter { it.isNotBlank() }.distinct().sorted()

    fun toJson(): JSONObject = JSONObject().apply {
        put("v", 1)
        put("u", updated)
        put("d", JSONObject().also { d ->
            days.toSortedMap().forEach { (day, list) ->
                if (list.isNotEmpty()) d.put(day.toString(), JSONArray(
                    list.sortedBy { it.startTime }
                        .map { JSONArray(listOf(it.subject, it.room, it.start, it.end)) }
                ))
            }
        })
        put("g", JSONArray(grades.map { JSONArray(listOf(it.subject, it.value, it.date)) }))
    }

    companion object {
        fun fromJson(o: JSONObject): SchoolData {
            val d = o.optJSONObject("d") ?: JSONObject()
            val days = mutableMapOf<Int, List<Lesson>>()
            for (key in d.keys()) {
                val arr = d.getJSONArray(key)
                days[key.toInt()] = (0 until arr.length()).map {
                    val a = arr.getJSONArray(it)
                    Lesson(a.getString(0), a.optString(1), a.getString(2), a.getString(3))
                }
            }
            val g = o.optJSONArray("g") ?: JSONArray()
            val grades = (0 until g.length()).map {
                val a = g.getJSONArray(it)
                Grade(a.getString(0), a.getString(1), a.optString(2))
            }
            return SchoolData(days, grades, o.optLong("u"))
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
