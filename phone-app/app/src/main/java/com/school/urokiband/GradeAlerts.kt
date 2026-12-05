package com.school.urokiband

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import java.io.File

/**
 * New marks waiting to be announced. SchoolSync adds them (only marks that were not there
 * before); BandSync takes them and shows a notification on the watch.
 * A file, because the sync and the band link may run in different processes.
 */
object GradeInbox {
    private fun file(ctx: Context) = File(ctx.filesDir, "new_grades.json")
    private fun firstSyncFlag(ctx: Context) = File(ctx.filesDir, "ms_synced_once")

    /** Marks in [after] that are not in [before] (as a multiset: a second "5" in Algebra on the same day counts). */
    fun diff(before: List<Grade>, after: List<Grade>): List<Grade> {
        val left = before.groupingBy { it }.eachCount().toMutableMap()
        return after.filter { g ->
            val n = left[g] ?: 0
            if (n > 0) {
                left[g] = n - 1; false
            } else true
        }
    }

    /** Called after every diary download. The very first download only records, never announces. */
    @Synchronized
    fun record(ctx: Context, before: List<Grade>, after: List<Grade>, data: SchoolData? = null) {
        val first = !firstSyncFlag(ctx).exists()
        runCatching { firstSyncFlag(ctx).writeText("1") }
        if (first || !Settings.gradeAlerts(ctx)) return
        val fresh = diff(before, after)
        if (fresh.isEmpty()) return
        val all = peek(ctx) + fresh
        runCatching { file(ctx).writeText(JSONArray(all.map { JSONArray(listOf(it.subject, it.value, it.date)) }).toString()) }
        // the mark for a test the student was waiting for gets its own line
        if (data != null) fresh.filter { g -> runCatching { data.isTest(g.subject, java.time.LocalDate.parse(g.date)) }.getOrDefault(false) }
            .forEach { Notices.add(ctx, "За контрольную: ${it.value}", it.subject) }
    }

    @Synchronized
    fun peek(ctx: Context): List<Grade> = runCatching {
        val a = JSONArray(file(ctx).readText())
        (0 until a.length()).map { a.getJSONArray(it).let { g -> Grade(g.getString(0), g.getString(1), g.optString(2)) } }
    }.getOrDefault(emptyList())

    @Synchronized
    fun clear(ctx: Context) {
        file(ctx).delete()
    }

    /** "Новая оценка: 5" / "Алгебра", or for several: "Новые оценки: 5, 2" / "Алгебра 5 · Физика 2". */
    fun text(grades: List<Grade>): Pair<String, String> =
        if (grades.size == 1) {
            "Новая оценка: ${grades[0].value}" to grades[0].subject
        } else {
            "Новые оценки: " + grades.take(5).joinToString(", ") { it.value } to
                grades.take(5).joinToString(" · ") { "${shortSubject(it.subject)} ${it.value}" }
        }
}

/**
 * Other things to say on the watch (schedule changes, "log in again", the mark for a test).
 * Same file-inbox idea as [GradeInbox]; BandSync takes them.
 */
object Notices {
    private fun file(ctx: Context) = File(ctx.filesDir, "notices.json")

    @Synchronized
    fun add(ctx: Context, title: String, text: String) {
        val all = (peek(ctx) + (title to text)).takeLast(10)
        runCatching { file(ctx).writeText(JSONArray(all.map { JSONArray(listOf(it.first, it.second)) }).toString()) }
    }

    @Synchronized
    fun peek(ctx: Context): List<Pair<String, String>> = runCatching {
        val a = JSONArray(file(ctx).readText())
        (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } }
    }.getOrDefault(emptyList())

    /** Take everything (and empty the inbox). */
    @Synchronized
    fun take(ctx: Context): List<Pair<String, String>> = peek(ctx).also { file(ctx).delete() }
}

/** Fallback when the watch can't be reached: a normal phone notification (Notify may still forward it). */
object PhoneNotify {
    private const val CHANNEL = "grades"
    const val CHANNEL_SCHOOL = "school"
    const val EXTRA_LOGIN = "login"

    fun show(ctx: Context, title: String, text: String, channel: String = CHANNEL, login: Boolean = false) = runCatching {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return@runCatching
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return@runCatching
        nm.createNotificationChannel(NotificationChannel(
            channel, if (channel == CHANNEL) "Новые оценки" else "Дневник и напоминания", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            ctx, if (login) 8 else 5, Intent(ctx, MainActivity::class.java).putExtra(EXTRA_LOGIN, login),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = android.app.Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(title.hashCode(), n)
    }
}
