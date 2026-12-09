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
import java.time.LocalDate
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
                if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
                    BandService.ensureRunning(ctx)
                    SessionClock.schedule(ctx) // alarms do not survive a reboot
                }
            }
        }
    }
}

/** Mark colour on the beige widgets (the app's [gradeColorRes] is for the dark slate). */
fun widgetGradeColorRes(v: String) = when (v) {
    "5" -> R.color.w_grade5
    "4" -> R.color.w_grade4
    "3" -> R.color.w_grade3
    "2", "1" -> R.color.w_grade2
    else -> R.color.w_dim
}

fun gradeColorRes(v: String) = when (v) {
    "5" -> R.color.grade5
    "4" -> R.color.grade4
    "3" -> R.color.grade3
    "2", "1" -> R.color.grade2
    else -> R.color.dim
}

/** "ДЗ на завтра: 3" / "ДЗ в пн: 2" / "ДЗ на завтра сделано" for the next day after [today] with homework; "" if none. Pure. */
fun widgetHomeworkLine(data: SchoolData, today: LocalDate): String {
    val first = data.homework.filter { it.due > today.toString() }.minByOrNull { it.due } ?: return ""
    val day = data.homework.filter { it.due == first.due }
    val label = runCatching { dayLabel(LocalDate.parse(first.due), today) }.getOrDefault(first.due)
        .let { if (it == "завтра") "на завтра" else it }
    val open = day.count { !it.done }
    return if (open == 0) "ДЗ $label сделано" else "ДЗ $label: $open"
}

/** Chronometer base (elapsedRealtime clock) for a countdown that reaches 0:00 at [target]. */
fun countdownBase(target: LocalDateTime, now: LocalDateTime = LocalDateTime.now()): Long {
    val ms = target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() -
        now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return SystemClock.elapsedRealtime() + ms
}

/** 2x2: the lesson in focus + countdown; taller: plus the next lessons, marks and homework. Shares the update/alarm logic with [LessonWidget]. */
class LessonWidgetSmall : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = WidgetUpdater.updateAll(ctx)
    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) =
        WidgetUpdater.updateAll(ctx) // stretched to 2x3 / 2x4: show the lessons, marks and homework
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
        for (id in ids) mgr.updateAppWidget(id, sized(mgr, id, 180, BIG_HEIGHTS) { h -> buildViews(ctx, data, st, now, h, fresh) })
        for (id in small) mgr.updateAppWidget(id, sized(mgr, id, 110, SMALL_HEIGHTS) { h -> buildSmall(ctx, data, st, now, h, fresh) })
        for (id in hw) mgr.updateAppWidget(id, sized(mgr, id, 180, BIG_HEIGHTS) { h -> HomeworkWidget.build(ctx, data, now.toLocalDate(), h) })
        schedule(ctx, st, ids.isNotEmpty() || small.isNotEmpty() || hw.isNotEmpty())
    }

    /** Heights (dp) a layout is prepared for; the launcher shows the largest one that fits the widget. */
    private val BIG_HEIGHTS = listOf(100, 125, 140, 146, 161, 182, 203, 224, 245, 266, 300, 360)
    private val SMALL_HEIGHTS = listOf(100, 125, 150, 170, 230, 251, 272, 293, 320, 360, 420, 480)

    /**
     * Android 12+: one layout per height and the launcher picks the one for the real size on screen
     * (the reported max height can be larger than what is shown, which clipped the countdown on vivo).
     * Older Android: one layout for the reported max height.
     */
    private fun sized(mgr: AppWidgetManager, id: Int, fallback: Int, heights: List<Int>, build: (Int) -> RemoteViews): RemoteViews {
        if (Build.VERSION.SDK_INT >= 31) {
            return RemoteViews(heights.associate { android.util.SizeF(100f, it.toFloat()) to build(it) })
        }
        val h = mgr.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        return build(if (h > 0) h else fallback)
    }

    /** "" when the diary is fresh (or not connected), else "войди в дневник" / "5 ч назад". */
    fun freshness(ctx: Context, data: SchoolData): String {
        if (!MySchool.isConnected(ctx)) return ""
        when (SchoolStatus.state(ctx).first) {
            SchoolStatus.State.AUTH -> return "войди в дневник"
            SchoolStatus.State.REFUSED -> if (data.updated <= 0) return "дневник не отдал данные"
            else -> {}
        }
        return staleLabel(data.updated, System.currentTimeMillis())
    }

    /** "Фон виджета" setting -> background drawable. */
    fun background(ctx: Context) = when (Settings.widgetBg(ctx)) {
        1 -> R.drawable.widget_glow_70
        2 -> R.drawable.widget_glow_40
        3 -> R.drawable.widget_clear
        else -> R.drawable.widget_glow
    }

    /** From this height (dp) the narrow widget shows the date, the next lessons, marks and homework. */
    const val SMALL_TALL_DP = 230

    fun buildSmall(ctx: Context, data: SchoolData, st: DayStatus, now: LocalDateTime, heightDp: Int = 110, fresh: String = ""): RemoteViews {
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

        // low 2x2 cells (some launchers give ~110 dp): drop the room line, then the "до звонка" caption
        v.setViewVisibility(R.id.s_sub, if (heightDp >= 150) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.s_cd_label, if (heightDp >= 125) View.VISIBLE else View.GONE)
        v.setInt(R.id.s_title, "setMaxLines", if (heightDp >= 150) 2 else 1)

        val tall = heightDp >= SMALL_TALL_DP
        // 2x3 has no room for the date; 2x4 and up show it
        val withDate = heightDp >= 300
        v.setViewVisibility(R.id.s_date, if (tall && withDate) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.s_more, if (tall) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.s_space, if (tall) View.GONE else View.VISIBLE)
        if (tall) {
            v.setTextViewText(R.id.s_date, if (fresh.isEmpty()) m.dateLine else m.dateLine + "  ·  " + fresh)
            v.setTextColor(R.id.s_date, ctx.getColor(if (fresh.isEmpty()) R.color.w_dim else R.color.w_grade3))
            v.setViewVisibility(R.id.s_progress, if (p != null) View.VISIBLE else View.INVISIBLE)
            // measured on renders: ~222 dp of fixed parts (+22 with the date, +24 if the title wraps), 21 dp a row
            val fixed = 222 + (if (withDate) 22 else 0) + (if (m.title.length > 11) 24 else 0)
            upcomingRows(ctx, v, R.id.s_up, data, m, ((heightDp - fixed) / 21).coerceIn(1, 8))
            v.setTextViewText(R.id.s_marks, marksText(ctx, data, 5))
            val hw = widgetHomeworkLine(data, now.toLocalDate())
            v.setViewVisibility(R.id.s_hw, if (hw.isEmpty()) View.GONE else View.VISIBLE)
            v.setTextViewText(R.id.s_hw, hw)
            v.setTextViewText(R.id.s_next, m.nextLine)
        }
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

        // what fits into this height (see bigLayout)
        val lay = bigLayout(heightDp)
        v.setViewVisibility(R.id.w_header, if (lay.header) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.w_rule, if (lay.bottom) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.w_bottom, if (lay.bottom) View.VISIBLE else View.GONE)

        // the diary is old: say so where the eye goes first
        v.setTextViewText(R.id.w_date, if (fresh.isEmpty()) m.dateLine else m.dateLine + "  ·  " + fresh)
        v.setTextColor(R.id.w_date, ctx.getColor(if (fresh.isEmpty()) R.color.w_dim else R.color.w_grade3))
        v.setTextViewText(R.id.w_label, m.label.replaceFirstChar { it.uppercase() } + if (m.test) "  ·  контрольная" else "")
        v.setTextViewText(R.id.w_title, m.title)
        // no header: the "log in again" / stale-diary note moves under the lesson
        v.setTextViewText(R.id.w_sub, if (lay.header || fresh.isEmpty()) m.sub else m.sub + "  ·  " + fresh)

        // countdown (ticks by itself); after school there is nothing to count down, so the
        // corner stays empty instead of saying "Всё на сегодня" and the lesson name gets the room
        v.setViewVisibility(R.id.w_cd_box, if (m.target != null) View.VISIBLE else View.GONE)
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

        // one thin line under the lesson: how far into it we are (only during a lesson)
        val p = m.rail.getOrNull(m.railNow)
        v.setViewVisibility(R.id.w_progress, if (p != null) View.VISIBLE else View.INVISIBLE)
        if (p != null) v.setProgressBar(R.id.w_progress, 1000, (p * 1000).toInt(), false)
        // header, right: "домой в 14:50" / "6 уроков · до 14:50"
        v.setTextViewText(R.id.w_next, m.nextLine)

        // the next lessons as a timetable: time, subject, room
        // (the empty row box stays: it keeps the bottom line at the bottom)
        if (lay.rows > 0) upcomingRows(ctx, v, R.id.w_up, data, m, lay.rows) else v.removeAllViews(R.id.w_up)

        // bottom: latest marks as bare digits (only a 3 or a 2 in colour) | homework for the next day
        v.setTextViewText(R.id.w_marks, marksText(ctx, data, 6))
        val hw = widgetHomeworkLine(data, now.toLocalDate())
        v.setViewVisibility(R.id.w_hw, if (hw.isEmpty()) View.GONE else View.VISIBLE)
        v.setTextViewText(R.id.w_hw, hw)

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

    data class BigLayout(val header: Boolean, val bottom: Boolean, val rows: Int)

    /**
     * Which parts of the big widget fit into [h] dp. Pure. Measured on renders: the lesson block with
     * padding and the progress line takes 100, the bottom line (rule, marks, homework) 25 more,
     * the header 15, each timetable row 21. A next lesson goes in before the header does.
     */
    fun bigLayout(h: Int): BigLayout {
        val withBottom = h >= 125
        val rest = h - (if (withBottom) 125 else 100)
        return when {
            rest >= 21 + 15 -> BigLayout(true, withBottom, ((rest - 15) / 21).coerceAtMost(6))
            rest >= 21 -> BigLayout(false, withBottom, 1)
            else -> BigLayout(rest >= 15, withBottom, 0)
        }
    }

    /** Lessons after the one in focus, as rows of [container]; the last row says "ещё N" if they don't all fit. */
    private fun upcomingRows(ctx: Context, v: RemoteViews, container: Int, data: SchoolData, m: WidgetModel, maxUp: Int) {
        v.removeAllViews(container)
        if (m.upcoming.isEmpty()) {
            v.addView(container, upRow(ctx, "", if (m.rail.isNotEmpty()) "это последний урок" else "уроков нет", "", R.color.w_dim))
            return
        }
        val shown = m.upcoming.take(maxUp)
        val more = m.upcoming.size - shown.size
        shown.forEachIndexed { i, l ->
            val test = m.focusDate != null && data.isTest(l.subject, m.focusDate)
            val subj = l.subject + (if (test) ", контрольная" else "")
            val room = if (i == shown.lastIndex && more > 0) "ещё $more" else l.room
            v.addView(container, upRow(ctx, l.start, subj, room, if (test) R.color.w_grade2 else R.color.w_text))
        }
    }

    /** "оценки  5 4 3 …": the latest [n] marks as digits, only a 3 or a 2 in colour. */
    private fun marksText(ctx: Context, data: SchoolData, n: Int): CharSequence {
        val marks = data.grades.sortedByDescending { it.date }.take(n)
        if (marks.isEmpty()) return "оценок пока нет"
        return android.text.SpannableStringBuilder("оценки ").apply {
            marks.forEach { g ->
                append("  ")
                val from = length
                append(g.value)
                val f = android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                setSpan(android.text.style.ForegroundColorSpan(ctx.getColor(widgetGradeColorRes(g.value))), from, length, f)
                setSpan(android.text.style.AbsoluteSizeSpan(15, true), from, length, f)
                setSpan(android.text.style.TypefaceSpan("sans-serif-medium"), from, length, f)
            }
        }
    }

    private fun upRow(ctx: Context, time: String, subject: String, room: String, color: Int) =
        RemoteViews(ctx.packageName, R.layout.widget_next_row).apply {
            setTextViewText(R.id.n_time, time)
            setTextViewText(R.id.n_subj, subject)
            setTextColor(R.id.n_subj, ctx.getColor(color))
            setTextViewText(R.id.n_room, room)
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
