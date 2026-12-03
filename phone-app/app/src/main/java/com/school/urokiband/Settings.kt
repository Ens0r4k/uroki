package com.school.urokiband

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * User settings. A tiny JSON file rather than SharedPreferences, because the main process
 * and the ":band" process both read it and must always see the latest value.
 */
object Settings {
    private fun file(ctx: Context) = File(ctx.filesDir, "settings.json")

    private fun read(ctx: Context): JSONObject =
        runCatching { JSONObject(file(ctx).readText()) }.getOrDefault(JSONObject())

    private fun write(ctx: Context, change: JSONObject.() -> Unit) {
        val o = read(ctx).apply(change)
        runCatching { file(ctx).writeText(o.toString()) }
    }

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
}
