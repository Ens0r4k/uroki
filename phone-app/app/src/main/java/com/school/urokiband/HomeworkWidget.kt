package com.school.urokiband

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate

/** Homework still ahead, oldest due first; within a day the open tasks before the ticked ones. Pure. */
fun upcomingHomework(data: SchoolData, today: LocalDate): List<Homework> =
    data.homework.filter { it.due >= today.toString() }
        .sortedWith(compareBy({ it.due }, { it.done }, { it.subject }))

/** "ДЗ · 3 из 5" -> open / all for the next school day that has any. */
fun homeworkHeader(list: List<Homework>, today: LocalDate): String {
    val first = list.firstOrNull() ?: return "ДЗ"
    val day = list.filter { it.due == first.due }
    val open = day.count { !it.done }
    val label = runCatching { dayLabel(LocalDate.parse(first.due), today) }.getOrDefault(first.due)
    return if (open == 0) "ДЗ $label · всё сделано" else "ДЗ $label · осталось $open из ${day.size}"
}

/** 4x2 homework list. Tap a task to tick it off; tap the header to open the app on the ДЗ tab. */
class HomeworkWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = WidgetUpdater.updateAll(ctx)
    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = WidgetUpdater.updateAll(ctx)

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action != ACTION_TICK_HW) return
        val s = intent.getStringExtra("s") ?: return
        val d = intent.getStringExtra("d") ?: return
        val x = intent.getStringExtra("x") ?: return
        Repo.update(ctx) { data ->
            val h = data.homework.firstOrNull { it.subject == s && it.due == d && it.text == x }
            if (h == null) data else data.withDone(h, !h.done)
        }
    }

    companion object {
        const val ACTION_TICK_HW = "com.school.urokiband.TICK_HW"

        fun build(ctx: Context, data: SchoolData, today: LocalDate, heightDp: Int): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_hw)
            v.setInt(R.id.h_root, "setBackgroundResource", WidgetUpdater.background(ctx))
            val list = upcomingHomework(data, today)
            v.setTextViewText(R.id.h_title, homeworkHeader(list, today))
            v.removeAllViews(R.id.h_list)
            val max = ((heightDp - 44) / 38).coerceIn(2, 8)
            if (list.isEmpty()) {
                v.setViewVisibility(R.id.h_empty, View.VISIBLE)
            } else {
                v.setViewVisibility(R.id.h_empty, View.GONE)
                list.take(max).forEachIndexed { i, h ->
                    val row = RemoteViews(ctx.packageName, R.layout.widget_hw_row)
                    val date = runCatching { LocalDate.parse(h.due) }.getOrNull()
                    val test = date != null && data.isTest(h.subject, date)
                    row.setTextViewText(R.id.r_subj, h.subject + (date?.let { " · " + dayLabel(it, today) } ?: "") + if (test) " · КР" else "")
                    row.setTextColor(R.id.r_subj, ctx.getColor(if (h.done) R.color.w_faint else if (test) R.color.w_grade2 else R.color.w_text))
                    // done = crossed out, as in a paper diary (no tick marks)
                    row.setTextViewText(R.id.r_text, if (!h.done) h.text else android.text.SpannableString(h.text).apply {
                        setSpan(android.text.style.StrikethroughSpan(), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    })
                    row.setTextColor(R.id.r_text, ctx.getColor(if (h.done) R.color.w_faint else R.color.w_dim))
                    val tick = Intent(ctx, HomeworkWidget::class.java).setAction(ACTION_TICK_HW)
                        .setData(Uri.parse("uroki://hw/$i/${h.hashCode()}"))
                        .putExtra("s", h.subject).putExtra("d", h.due).putExtra("x", h.text)
                    row.setOnClickPendingIntent(R.id.r_root, PendingIntent.getBroadcast(
                        ctx, 100 + i, tick, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                    v.addView(R.id.h_list, row)
                }
            }
            val open = PendingIntent.getActivity(
                ctx, 9, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "hw"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            v.setOnClickPendingIntent(R.id.h_header, open)
            v.setOnClickPendingIntent(R.id.h_empty, open)
            return v
        }
    }
}
