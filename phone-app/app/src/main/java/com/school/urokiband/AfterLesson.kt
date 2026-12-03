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
    val DELAYS_MIN = listOf(1L, 5L)

    /** The next "lesson end + 1/5 min" moment strictly after [now], up to a week ahead. Pure. */
    fun nextRefresh(data: SchoolData, now: LocalDateTime): LocalDateTime? {
        for (d in 0L..7L) {
            val date = now.toLocalDate().plusDays(d)
            val times = data.lessonsOn(date.dayOfWeek.value)
                .flatMap { l -> DELAYS_MIN.map { date.atTime(l.endTime).plusMinutes(it) } }
                .filter { it.isAfter(now) }
            times.minOrNull()?.let { return it }
        }
        return null
    }

    /** (Re)arm the alarm. Cheap and idempotent: call it on app start, boot, after syncs. */
    fun schedule(ctx: Context) = runCatching {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return@runCatching
        val pi = PendingIntent.getBroadcast(
            ctx, 3, Intent(ctx, AfterLessonReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val at = if (MySchool.isConnected(ctx)) nextRefresh(Repo.load(ctx, fresh = true), LocalDateTime.now()) else null
        if (at == null) {
            am.cancel(pi); return@runCatching
        }
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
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
        SyncJob.runNow(ctx) // network work goes to a job; a receiver must return quickly
        AfterLesson.schedule(ctx)
    }
}
