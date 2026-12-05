package com.school.urokiband

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Everything that happens at a set time of the school day, on ONE alarm:
 *  SYNC       lesson end + 1 and + 5 min: refresh the diary (teachers put marks in after the bell)
 *  BREAK      the bell, when another lesson follows: "Дальше: Физика, каб. 214" on the watch
 *  PREBELL    2 min before the bell: a buzz on the watch
 *  SILENT_*   phone into vibrate at lesson start, back at the end
 *  EVENING    the evening before a school day: lessons, homework, tests
 *  WEEKLY     Sunday 18:00: the week in marks
 * When the alarm fires, every event that is due is handled and the next alarm is set.
 */
object AfterLesson {
    const val ACTION = "com.school.urokiband.AFTER_LESSON"
    const val EXTRA_KIND = "kind"
    val DELAYS_MIN = listOf(1L, 5L)
    const val PREBELL_MIN = 2L

    enum class Kind { BREAK, SYNC, PREBELL, SILENT_ON, SILENT_OFF, EVENING, WEEKLY }

    data class Flags(
        val sync: Boolean,
        val breaks: Boolean,
        val preBell: Boolean = false,
        val silent: Boolean = false,
        val evening: Boolean = false,
        val eveningAt: LocalTime = LocalTime.of(19, 0),
        val weekly: Boolean = false,
    )

    fun flags(ctx: Context) = Flags(
        sync = MySchool.isConnected(ctx),
        breaks = Settings.breakAlerts(ctx),
        preBell = Settings.preBell(ctx),
        silent = Settings.silentLessons(ctx),
        evening = Settings.evening(ctx),
        eveningAt = Settings.eveningAt(ctx),
        weekly = Settings.weekly(ctx),
    )

    /** All events from [from]'s day for [days] days, sorted. Pure. */
    fun events(data: SchoolData, from: LocalDateTime, f: Flags, days: Long = 8): List<Pair<LocalDateTime, Kind>> {
        val out = mutableListOf<Pair<LocalDateTime, Kind>>()
        for (d in 0L..days) {
            val date = from.toLocalDate().plusDays(d)
            val lessons = data.lessonsFor(date)
            lessons.forEachIndexed { i, l ->
                val start = date.atTime(l.startTime)
                val end = date.atTime(l.endTime)
                if (f.silent) {
                    out += start to Kind.SILENT_ON
                    out += end to Kind.SILENT_OFF
                }
                if (f.preBell && java.time.Duration.between(start, end).toMinutes() > PREBELL_MIN + 3)
                    out += end.minusMinutes(PREBELL_MIN) to Kind.PREBELL
                if (f.breaks && i < lessons.lastIndex) out += end to Kind.BREAK
                if (f.sync) DELAYS_MIN.forEach { out += end.plusMinutes(it) to Kind.SYNC }
            }
            if (f.evening && lessons.isNotEmpty()) out += date.minusDays(1).atTime(f.eveningAt) to Kind.EVENING
        }
        if (f.weekly) {
            var w = nextSunday(from.minusSeconds(1))
            while (w.isBefore(from.plusDays(days))) {
                out += w to Kind.WEEKLY; w = w.plusDays(7)
            }
        }
        return out.sortedWith(compareBy({ it.first }, { it.second.ordinal }))
    }

    /** The first event strictly after [now]. Pure. */
    fun nextEvent(data: SchoolData, now: LocalDateTime, f: Flags): Pair<LocalDateTime, Kind>? =
        events(data, now, f).firstOrNull { it.first.isAfter(now) }

    fun nextEvent(data: SchoolData, now: LocalDateTime, sync: Boolean, breaks: Boolean): Pair<LocalDateTime, Kind>? =
        nextEvent(data, now, Flags(sync, breaks))

    /** The next diary refresh only (kept for clarity in tests). */
    fun nextRefresh(data: SchoolData, now: LocalDateTime): LocalDateTime? = nextEvent(data, now, sync = true, breaks = false)?.first

    /** Events in (last, now + 45 s]: what an alarm firing at [now] has to do. Pure. */
    fun due(data: SchoolData, last: LocalDateTime, now: LocalDateTime, f: Flags): List<Pair<LocalDateTime, Kind>> =
        events(data, last.minusDays(1), f, days = 9)
            .filter { it.first.isAfter(last) && !it.first.isAfter(now.plusSeconds(45)) }

    private fun lastFile(ctx: Context) = File(ctx.filesDir, "planner_last.txt")

    fun lastFired(ctx: Context): LocalDateTime? =
        runCatching { LocalDateTime.parse(lastFile(ctx).readText().trim()) }.getOrNull()

    fun setLastFired(ctx: Context, t: LocalDateTime) = runCatching { lastFile(ctx).writeText(t.toString()) }

    /** (Re)arm the alarm. Cheap and idempotent: call it on app start, boot, after syncs and setting changes. */
    fun schedule(ctx: Context) = runCatching {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return@runCatching
        val now = LocalDateTime.now()
        val after = lastFired(ctx)?.takeIf { it.isAfter(now) } ?: now
        val next = nextEvent(Repo.load(ctx, fresh = true), after, flags(ctx))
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

    /** Handle what is due now. Notifications more than 15 min late are dropped (a stale buzz is worse than none). */
    fun fire(ctx: Context) {
        val now = LocalDateTime.now()
        val f = flags(ctx)
        val data = Repo.load(ctx, fresh = true)
        val last = lastFired(ctx)?.takeIf { it.isAfter(now.minusHours(12)) } ?: now.minusMinutes(10)
        val due = due(data, last, now, f)
        setLastFired(ctx, due.maxOfOrNull { it.first }?.let { maxOf(it, now) } ?: now)
        val late = now.minusMinutes(15)
        due.lastOrNull { it.second == Kind.SILENT_ON || it.second == Kind.SILENT_OFF }
            ?.let { Silence.set(ctx, it.second == Kind.SILENT_ON) }
        val kinds = due.filter { it.second == Kind.SYNC || it.first.isAfter(late) }.map { it.second }.toSet()
        if (Kind.SYNC in kinds) SyncJob.runNow(ctx, SyncJob.KIND_SYNC)
        if (Kind.BREAK in kinds) SyncJob.runNow(ctx, SyncJob.KIND_BREAK)
        if (Kind.PREBELL in kinds) SyncJob.runNow(ctx, SyncJob.KIND_PREBELL)
        if (Kind.EVENING in kinds) SyncJob.runNow(ctx, SyncJob.KIND_EVENING)
        if (Kind.WEEKLY in kinds) SyncJob.runNow(ctx, SyncJob.KIND_WEEKLY)
    }
}

/** The alarm: handle what is due, then arm the next one. */
class AfterLessonReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != AfterLesson.ACTION) return
        // the slow work goes to jobs (in the :band process); a receiver must return quickly
        runCatching { AfterLesson.fire(ctx) }.onFailure { CrashLog.save(ctx, "alarm", it) }
        AfterLesson.schedule(ctx)
    }
}

/**
 * Vibrate mode during lessons. Only undoes what it did itself: if the student changed
 * the sound mode by hand in the meantime, that choice stays.
 */
object Silence {
    private fun flag(ctx: Context) = File(ctx.filesDir, "silenced")

    fun set(ctx: Context, on: Boolean) = runCatching {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return@runCatching
        if (on) {
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                flag(ctx).writeText("1")
            }
        } else if (flag(ctx).exists()) {
            flag(ctx).delete()
            if (am.ringerMode == AudioManager.RINGER_MODE_VIBRATE) am.ringerMode = AudioManager.RINGER_MODE_NORMAL
        }
    }.onFailure { CrashLog.save(ctx, "silent mode", it) }
}
