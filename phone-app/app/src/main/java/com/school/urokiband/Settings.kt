package com.school.urokiband

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.time.LocalTime

/**
 * User settings. A tiny JSON file rather than SharedPreferences, because the main process
 * and the ":band" process both read it and must always see the latest value.
 */
object Settings {
    private fun file(ctx: Context) = File(ctx.filesDir, "settings.json")

    private fun read(ctx: Context): JSONObject =
        runCatching { JSONObject(file(ctx).readText()) }.getOrDefault(JSONObject())

    @Synchronized
    private fun write(ctx: Context, change: JSONObject.() -> Unit) {
        val o = read(ctx).apply(change)
        runCatching { file(ctx).writeText(o.toString()) }
    }

    /** Everything, for the backup file. */
    fun all(ctx: Context): JSONObject = read(ctx)

    fun restore(ctx: Context, o: JSONObject) = runCatching { file(ctx).writeText(o.toString()) }

    /** Keep the watch link alive as a foreground service (watch can always reach the phone). */
    fun keepLink(ctx: Context) = read(ctx).optBoolean("keepLink", true)
    fun setKeepLink(ctx: Context, v: Boolean) = write(ctx) { put("keepLink", v) }

    /** At the end of each lesson: "Дальше: Физика, каб. 214" on the watch. */
    fun breakAlerts(ctx: Context) = read(ctx).optBoolean("breakAlerts", true)
    fun setBreakAlerts(ctx: Context, v: Boolean) = write(ctx) { put("breakAlerts", v) }

    /** "Новая оценка: 5 · Алгебра" on the watch. */
    fun gradeAlerts(ctx: Context) = read(ctx).optBoolean("gradeAlerts", true)
    fun setGradeAlerts(ctx: Context, v: Boolean) = write(ctx) { put("gradeAlerts", v) }

    /** Widget background: 0 = solid, 1 = 70 %, 2 = 40 %, 3 = none. */
    fun widgetBg(ctx: Context) = read(ctx).optInt("widgetBg", 0).coerceIn(0, 3)
    fun setWidgetBg(ctx: Context, v: Int) = write(ctx) { put("widgetBg", v.coerceIn(0, 3)) }

    /** A buzz on the watch 2 minutes before the bell. */
    fun preBell(ctx: Context) = read(ctx).optBoolean("preBell", true)
    fun setPreBell(ctx: Context, v: Boolean) = write(ctx) { put("preBell", v) }

    /** Phone in vibrate mode during lessons. Off by default: it changes a phone setting. */
    fun silentLessons(ctx: Context) = read(ctx).optBoolean("silent", false)
    fun setSilentLessons(ctx: Context, v: Boolean) = write(ctx) { put("silent", v) }

    /** The evening before a school day: lessons, homework, tests. */
    fun evening(ctx: Context) = read(ctx).optBoolean("evening", true)
    fun setEvening(ctx: Context, v: Boolean) = write(ctx) { put("evening", v) }
    fun eveningAt(ctx: Context): LocalTime = parseTime(read(ctx).optString("eveningAt", "19:00")) ?: LocalTime.of(19, 0)
    fun setEveningAt(ctx: Context, t: LocalTime) = write(ctx) { put("eveningAt", String.format("%02d:%02d", t.hour, t.minute)) }

    /** Sunday 18:00: the week in marks. */
    fun weekly(ctx: Context) = read(ctx).optBoolean("weekly", true)
    fun setWeekly(ctx: Context, v: Boolean) = write(ctx) { put("weekly", v) }

    /** "Завтра физика отменена" when the diary changes. */
    fun changeAlerts(ctx: Context) = read(ctx).optBoolean("changes", true)
    fun setChangeAlerts(ctx: Context, v: Boolean) = write(ctx) { put("changes", v) }

    /** Photos taken from the widget also go to that lesson's notes. */
    fun saveShots(ctx: Context) = read(ctx).optBoolean("saveShots", true)
    fun setSaveShots(ctx: Context, v: Boolean) = write(ctx) { put("saveShots", v) }
}
