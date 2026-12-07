package com.school.urokiband

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDateTime
import java.time.ZoneId

class LessonWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        WidgetUpdater.updateAll(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) {
        WidgetUpdater.updateAll(ctx) // resized: show more or fewer rows
    }

    override fun onDisabled(ctx: Context) {
        WidgetUpdater.updateAll(ctx) // no widgets left -> cancels the alarm
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        when (intent.action) {
            WidgetUpdater.ACTION_TICK,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED -> {
                WidgetUpdater.updateAll(ctx)
                AfterLesson.schedule(ctx)
                if (intent.action == Intent.ACTION_BOOT_COMPLETED) BandService.ensureRunning(ctx)
            }
        }
    }
}

fun gradeColorRes(v: String) = when (v) {
    "5" -> R.color.grade5
    "4" -> R.color.grade4
    "3" -> R.color.grade3
    "2", "1" -> R.color.grade2
    else -> R.color.dim
}

/** Chronometer base (elapsedRealtime clock) for a countdown that reaches 0:00 at [target]. */
fun countdownBase(target: LocalDateTime, now: LocalDateTime = LocalDateTime.now()): Long {
    val ms = target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() -
        now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return SystemClock.elapsedRealtime() + ms
}

/** 2x2: the lesson in focus + countdown. Shares the update/alarm logic with [LessonWidget]. */
class LessonWidgetSmall : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = WidgetUpdater.updateAll(ctx)
    override fun onDisabled(ctx: Context) = WidgetUpdater.updateAll(ctx)
}

object WidgetUpdater {
    const val ACTION_TICK = "com.school.urokiband.TICK"

    fun updateAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, LessonWidget::class.java))
        val small = mgr.getAppWidgetIds(ComponentName(ctx, LessonWidgetSmall::class.java))
        val hw = mgr.getAppWidgetIds(ComponentName(ctx, HomeworkWidget::class.java))
        val data = Repo.load(ctx)
        val now = LocalDateTime.now()
        val st = computeStatus(data, now)
        val fresh = freshness(ctx, data)
        for (id in ids) {
            val h = mgr.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            mgr.updateAppWidget(id, buildViews(ctx, data, st, now, if (h > 0) h else 180, fresh))
        }
        if (small.isNotEmpty()) mgr.updateAppWidget(small, buildSmall(ctx, data, st, now))
        for (id in hw) {
            val h = mgr.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            mgr.updateAppWidget(id, HomeworkWidget.build(ctx, data, now.toLocalDate(), if (h > 0) h else 180))
        }
        schedule(ctx, st, ids.isNotEmpty() || small.isNotEmpty() || hw.isNotEmpty())
    }

    /** "" when the diary is fresh (or not connected), else "войди в дневник" / "5 ч назад". */
    fun freshness(ctx: Context, data: SchoolData): String {
        if (!MySchool.isConnected(ctx)) return ""
        if (SchoolStatus.state(ctx).first == SchoolStatus.State.AUTH) return "войди в дневник"
        return staleLabel(data.updated, System.currentTimeMillis())
    }

    /** "Фон виджета" setting -> background drawable. */
    fun background(ctx: Context) = when (Settings.widgetBg(ctx)) {
        1 -> R.drawable.widget_glow_70
        2 -> R.drawable.widget_glow_40
        3 -> R.drawable.widget_clear
        else -> R.drawable.widget_glow
    }

    fun buildSmall(ctx: Context, data: SchoolData, st: DayStatus, now: LocalDateTime): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.widget_small)
        val m = widgetModel(data, st, now)
        v.setInt(R.id.s_root, "setBackgroundResource", background(ctx))
        v.setTextViewText(R.id.s_label, m.label.replaceFirstChar { it.uppercase() })
        v.setTextViewText(R.id.s_title, m.title)
        v.setTextViewText(R.id.s_sub, m.sub)
        if (m.target != null) {
            v.setViewVisibility(R.id.s_cd, View.VISIBLE)
            v.setViewVisibility(R.id.s_cd_text, View.GONE)
            v.setChronometer(R.id.s_cd, countdownBase(m.target, now), null, true)
            v.setChronometerCountDown(R.id.s_cd, true)
        } else {
            v.setViewVisibility(R.id.s_cd, View.GONE)
            v.setViewVisibility(R.id.s_cd_text, View.VISIBLE)
            v.setTextViewText(R.id.s_cd_text, m.bigText)
        }
        v.setTextViewText(R.id.s_cd_label, m.cdLabel)
        val p = m.rail.getOrNull(m.railNow)
        v.setViewVisibility(R.id.s_progress, if (p != null) View.VISIBLE else View.GONE)
        if (p != null) v.setProgressBar(R.id.s_progress, 1000, (p * 1000).toInt(), false)
        v.setOnClickPendingIntent(R.id.s_root, PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        ))
        return v
    }

    fun buildViews(ctx: Context, data: SchoolData, st: DayStatus, now: LocalDateTime, heightDp: Int, fresh: String = ""): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.widget_lesson)
        val m = widgetModel(data, st, now)
        v.setInt(R.id.w_root, "setBackgroundResource", background(ctx))

        // the diary is old: say so where the eye goes first
        v.setTextViewText(R.id.w_date, if (fresh.isEmpty()) m.dateLine else m.dateLine + "  ·  " + fresh)
        v.setTextColor(R.id.w_date, ctx.getColor(if (fresh.isEmpty()) R.color.dim else R.color.grade3))
        v.setTextViewText(R.id.w_step, m.step)
        v.setTextViewText(R.id.w_label, m.label.replaceFirstChar { it.uppercase() } + if (m.test) "  ·  контрольная" else "")
        v.setTextViewText(R.id.w_title, m.title)
        v.setTextViewText(R.id.w_sub, m.sub)

        // countdown (ticks by itself) or a word ("Всё", "Отдых")
        if (m.target != null) {
            v.setViewVisibility(R.id.w_cd, View.VISIBLE)
            v.setViewVisibility(R.id.w_cd_text, View.GONE)
            v.setChronometer(R.id.w_cd, countdownBase(m.target, now), null, true)
            v.setChronometerCountDown(R.id.w_cd, true)
        } else {
            v.setViewVisibility(R.id.w_cd, View.GONE)
            v.setViewVisibility(R.id.w_cd_text, View.VISIBLE)
            v.setTextViewText(R.id.w_cd_text, m.bigText)
        }
        v.setTextViewText(R.id.w_cd_label, m.cdLabel)

        // the day ribbon: one segment per lesson; done = chalk, the current one fills in accent
        v.removeAllViews(R.id.w_rail)
        val hasRail = m.rail.isNotEmpty()
        v.setViewVisibility(R.id.w_rail, if (hasRail) View.VISIBLE else View.GONE)
        m.rail.forEachIndexed { i, fill ->
            val seg = RemoteViews(ctx.packageName, if (i == m.railNow || fill < 1f) R.layout.widget_seg_now else R.layout.widget_seg_done)
            seg.setProgressBar(R.id.seg, 1000, (fill * 1000).toInt(), false)
            v.addView(R.id.w_rail, seg)
        }
        v.setTextViewText(R.id.w_rail_start, m.railStart)
        v.setTextViewText(R.id.w_rail_end, m.railEnd)
        // under the ribbon: homework of the lesson in focus if there is any, else when the day ends
        if (m.hw.isNotEmpty()) {
            v.setTextViewText(R.id.w_next, "ДЗ: " + m.hw)
            v.setTextColor(R.id.w_next, ctx.getColor(R.color.accent))
        } else {
            v.setTextViewText(R.id.w_next, m.nextLine)
            v.setTextColor(R.id.w_next, ctx.getColor(R.color.dim))
        }

        // right column: what's after (rest of today, or the next school day)
        val maxUp = ((heightDp - 150) / 17).coerceIn(2, 7)
        val more = m.upcoming.size - maxUp
        v.setTextViewText(R.id.w_up_title, m.upcomingTitle.replaceFirstChar { it.uppercase() } + if (more > 0) "  ·  ещё $more" else "")
        v.removeAllViews(R.id.w_up)
        if (m.upcoming.isEmpty()) {
            v.addView(R.id.w_up, upRow(ctx, "", if (m.rail.isNotEmpty()) "это последний урок" else "уроков нет", R.color.dim))
        } else {
            m.upcoming.take(maxUp).forEach {
                val test = m.focusDate != null && data.isTest(it.subject, m.focusDate)
                v.addView(R.id.w_up, upRow(ctx, it.start, it.subject + if (test) " · КР" else "", if (test) R.color.grade2 else R.color.chalk))
            }
        }

        // latest marks: big coloured digit + 3-letter subject
        v.removeAllViews(R.id.w_marks)
        val marks = data.grades.sortedByDescending { it.date }.take(4)
        v.setViewVisibility(R.id.w_marks, if (marks.isEmpty()) View.GONE else View.VISIBLE)
        marks.forEach { g ->
            val chip = RemoteViews(ctx.packageName, R.layout.widget_mark)
            chip.setTextViewText(R.id.m_value, g.value)
            chip.setTextColor(R.id.m_value, ctx.getColor(gradeColorRes(g.value)))
            chip.setTextViewText(R.id.m_subj, g.subject.take(3))
            v.addView(R.id.w_marks, chip)
        }

        // Tap anywhere -> Gemini (camera if available); tap the header -> this app.
        val gemini = PendingIntent.getActivity(
            ctx, 2, Intent(ctx, OpenGeminiActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val app = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        v.setOnClickPendingIntent(R.id.w_root, gemini)
        v.setOnClickPendingIntent(R.id.w_header, app)
        return v
    }

    private fun upRow(ctx: Context, time: String, subject: String, color: Int) =
        RemoteViews(ctx.packageName, R.layout.widget_next_row).apply {
            setTextViewText(R.id.n_time, time)
            setTextViewText(R.id.n_subj, subject)
            setTextColor(R.id.n_subj, ctx.getColor(color))
        }

    /**
     * Wake up exactly at the bell so the countdown never runs past 0:00 into the minus.
     * The bell alarm and the 5-minute progress tick are two separate PendingIntents:
     * before 1.6.1 they shared one, so during a lesson the inexact tick replaced the exact
     * bell alarm, and when the system delivered the tick late the chronometer went negative.
     */
    internal fun schedule(ctx: Context, st: DayStatus, hasWidgets: Boolean) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val bell = tickIntent(ctx, 1)
        val progress = tickIntent(ctx, 3)
        if (!hasWidgets) {
            am.cancel(bell); am.cancel(progress); return
        }
        val at = st.validUntil.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() + 1_000
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, bell)
        } else {
            am.setWindow(AlarmManager.RTC_WAKEUP, at, 30_000, bell)
        }
        val progressTick = System.currentTimeMillis() + 5 * 60_000
        // During a lesson: cheap, inexact refresh so the progress bar moves (never near the bell).
        if (st.current != null && progressTick < at - 60_000) am.set(AlarmManager.RTC, progressTick, progress)
        else am.cancel(progress)
    }

    private fun tickIntent(ctx: Context, code: Int) = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, LessonWidget::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}
