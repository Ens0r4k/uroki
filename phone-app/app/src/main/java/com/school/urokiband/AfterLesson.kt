package com.school.urokiband

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Teachers often put the mark in right after the bell, so: refresh «Моя школа»
 * 1 and 5 minutes after every lesson ends. One alarm at a time — when it fires,
 * the next one is set (looking ahead to the next school day after the last lesson).
 */
object AfterLesson {
    const val ACTION = "com.school.urokiband.AFTER_LESSON"
    const val EXTRA_KIND = "kind"
    val DELAYS_MIN = listOf(1L, 5L)

    enum class Kind { BREAK, SYNC }

    /**
     * The next event strictly after [now], up to a week ahead. Pure.
     * SYNC: lesson end + 1 and + 5 min (refresh the diary). BREAK: the bell at a lesson's end,
     * when another lesson follows the same day ("Дальше: …, каб. …" on the watch).
     */
    fun nextEvent(data: SchoolData, now: LocalDateTime, sync: Boolean, breaks: Boolean): Pair<LocalDateTime, Kind>? {
        if (!sync && !breaks) return null
        for (d in 0L..7L) {
            val date = now.toLocalDate().plusDays(d)
            val lessons = data.lessonsFor(date)
            val events = buildList {
                lessons.forEachIndexed { i, l ->
                    val end = date.atTime(l.endTime)
                    if (breaks && i < lessons.lastIndex) add(end to Kind.BREAK)
                    if (sync) DELAYS_MIN.forEach { add(end.plusMinutes(it) to Kind.SYNC) }
                }
            }.filter { it.first.isAfter(now) }
            events.minByOrNull { it.first }?.let { return it }
        }
        return null
    }

    /** The next diary refresh only (kept for clarity in tests). */
    fun nextRefresh(data: SchoolData, now: LocalDateTime): LocalDateTime? = nextEvent(data, now, sync = true, breaks = false)?.first

    /** (Re)arm the alarm. Cheap and idempotent: call it on app start, boot, after syncs. */
    fun schedule(ctx: Context) = runCatching {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return@runCatching
        val next = nextEvent(
            Repo.load(ctx, fresh = true), LocalDateTime.now(),
            sync = MySchool.isConnected(ctx), breaks = Settings.breakAlerts(ctx),
        )
        val pi = PendingIntent.getBroadcast(
            ctx, 3,
            Intent(ctx, AfterLessonReceiver::class.java).setAction(ACTION).putExtra(EXTRA_KIND, next?.second?.name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        if (next == null) {
            am.cancel(pi); return@runCatching
        }
        val ms = next.first.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        } else {
            am.setWindow(AlarmManager.RTC_WAKEUP, ms, 60_000, pi)
        }
    }.onFailure { CrashLog.save(ctx, "after-lesson alarm", it) }
}

/** The bell rang a minute (or five) ago: refresh the diary now, then arm the next alarm. */
class AfterLessonReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != AfterLesson.ACTION) return
        // the work goes to a job (in the :band process); a receiver must return quickly
        if (intent.getStringExtra(AfterLesson.EXTRA_KIND) == AfterLesson.Kind.BREAK.name) SyncJob.runNow(ctx, SyncJob.KIND_BREAK)
        else SyncJob.runNow(ctx)
        AfterLesson.schedule(ctx)
    }
}
