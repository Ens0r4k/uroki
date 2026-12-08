package com.school.urokiband

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.school.urokiband.MainActivity.Companion.CONDENSED_BOLD
import com.school.urokiband.MainActivity.Companion.MEDIUM
import com.school.urokiband.MainActivity.Companion.SERIF
import com.school.urokiband.MainActivity.Companion.SERIF_BOLD
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

// The 1.6.0 parts of the main screen: the ДЗ tab, dictated homework, the subject sheet
// (trend, "what if", goal, notes), terms, bells, background reliability and backups.

// ---------------------------------------------------------------- small pieces

private fun MainActivity.chip(label: String, on: Boolean, onClick: () -> Unit) = TextView(this).apply {
    text = label
    textSize = 14f
    typeface = MEDIUM
    gravity = Gravity.CENTER
    setPadding(dp(8), dp(8), dp(8), dp(8))
    setBackgroundResource(if (on) R.drawable.chip_selected else R.drawable.chip)
    setTextColor(getColor(if (on) R.color.chalk else R.color.dim))
    setOnClickListener { onClick() }
}

private fun MainActivity.card(pad: Int = 16) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setBackgroundResource(R.drawable.row_bg)
    setPadding(dp(4), dp(12), dp(4), dp(12))
    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
}

/** Written in red pen, like a teacher's note in the diary margin. */
internal fun MainActivity.testBadge() = text("контрольная", 14f, R.color.grade2, SERIF_BOLD).apply {
    paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
    layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(6) }
}

/** One task. Tap crosses it out (done), like in a paper diary; long-press deletes your own task. */
internal fun MainActivity.homeworkLine(h: Homework): View = TextView(this).apply {
    textSize = 14f
    maxLines = 4
    ellipsize = TextUtils.TruncateAt.END
    setPadding(0, dp(6), 0, dp(2))
    text = SpannableStringBuilder().apply {
        val from = length
        append(h.text, ForegroundColorSpan(getColor(if (h.done) R.color.faint else R.color.chalk)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (h.done) setSpan(StrikethroughSpan(), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (h.own) append("  · своё", ForegroundColorSpan(getColor(R.color.faint)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    setOnClickListener {
        safely("tick") {
            Repo.update(context) { it.withDone(h, !h.done) }
            render()
        }
    }
    if (h.own) setOnLongClickListener {
        AlertDialog.Builder(context)
            .setMessage("Удалить своё задание по предмету «${h.subject}»?")
            .setPositiveButton("Удалить") { _, _ ->
                Repo.update(context) { d -> d.copy(homework = d.homework.filterNot { it.sameTask(h) }) }
                render()
            }
            .setNegativeButton("Отмена", null)
            .show()
        true
    }
}

/** Schedule tab: the date + "из дневника" + a switch for the shortened day (when short bells are set). */
internal fun MainActivity.dayHeader(data: SchoolData, date: LocalDate, fromDiary: Boolean): View =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), 0, 0, dp(10))
        val day = date.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM", java.util.Locale("ru")))
            .replaceFirstChar { it.uppercase() }
        addView(text(day + if (fromDiary) "  ·  из дневника" else "", 13f, R.color.dim, null),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (data.bells.short.isNotEmpty()) {
            val on = date.toString() in data.bells.shortDays
            addView(chip(if (on) "сокращённый" else "обычный", on) {
                safely("short day") {
                    Repo.update(context) { d ->
                        val days = if (on) d.bells.shortDays - date.toString() else d.bells.shortDays + date.toString()
                        d.copy(bells = d.bells.copy(shortDays = days))
                    }
                    render()
                }
            }.apply { textSize = 12f; setPadding(dp(10), dp(5), dp(10), dp(5)) })
        }
    }

// ---------------------------------------------------------------- the ДЗ tab

internal fun MainActivity.renderHomework(data: SchoolData, now: LocalDateTime) {
    dayBarScroll.visibility = View.GONE
    addButton.text = "Добавить своё ДЗ  ·  можно голосом"
    val today = now.toLocalDate()
    val items = upcomingHomework(data, today)
    if (items.isEmpty()) {
        list.addView(hint("Домашних заданий нет", "Из дневника они появятся сами. Своё можно добавить кнопкой внизу"))
        return
    }
    list.addView(text(homeworkHeader(items, today), 20f, R.color.chalk, SERIF_BOLD).apply { setPadding(dp(4), dp(4), 0, 0) })
    list.addView(text("нажми на задание, чтобы зачеркнуть", 13f, R.color.faint, null).apply { setPadding(dp(4), dp(2), 0, dp(4)) })
    items.groupBy { it.due }.forEach { (due, tasks) ->
        val date = runCatching { LocalDate.parse(due) }.getOrNull()
        list.addView(header(date?.let { longDate(it, today) } ?: due))
        tasks.groupBy { it.subject }.forEach { (subject, hs) ->
            list.addView(card().apply {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(text(subject, 17f, if (hs.all { it.done }) R.color.dim else R.color.chalk, SERIF_BOLD),
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    val photos = Notes.photos(context, subject).size
                    if (photos > 0) addView(text("фото: $photos", 12f, R.color.faint, null))
                })
                if (date != null && data.isTest(subject, date)) addView(testBadge())
                hs.forEach { addView(homeworkLine(it)) }
                setOnClickListener { safely("subject") { subjectSheet(subject) } }
            })
        }
    }
}

/** Ask Android's speech recognizer for one phrase. */
internal fun MainActivity.listen(onText: (String) -> Unit) {
    val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
        .putExtra(RecognizerIntent.EXTRA_PROMPT, "Например: «по истории параграф 14»")
    pending = { r -> r?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(onText) }
    try {
        startActivityForResult(i, MainActivity.REQ_OTHER)
    } catch (e: ActivityNotFoundException) {
        pending = null
        toast("Голосовой ввод не найден. Нажми микрофон на клавиатуре")
    }
}

/** Own homework: subject, text (typed or dictated), the day it is for (the next lesson by default). */
internal fun MainActivity.addHomework() {
    val data = Repo.load(this)
    val subject = subjectField(data, "")
    val task = EditText(this).apply {
        hint = "Что задали"
        minLines = 2
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }
    var due: LocalDate? = null
    var picked = false
    val dueField = pickerField("к следующему уроку") { tv ->
        val d = due ?: LocalDate.now().plusDays(1)
        DatePickerDialog(this, { _, y, m, dd ->
            due = LocalDate.of(y, m + 1, dd); picked = true
            tv.text = longDate(due!!)
        }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    }
    fun autoDue() {
        if (picked) return
        due = nextLessonDate(data, subject.text.toString().trim(), LocalDateTime.now())
        dueField.text = due?.let { "к уроку: " + longDate(it) } ?: "выбери день"
    }
    subject.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable?) = autoDue()
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    })
    val mic = chip("Сказать голосом", false) {
        listen { spoken ->
            val (s, rest) = parseSpoken(spoken, data.subjects)
            if (s != null) subject.setText(s)
            task.setText(rest)
            autoDue()
        }
    }.apply {
        setTextColor(getColor(R.color.chalk))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
    }
    val dialog = AlertDialog.Builder(this)
        .setTitle("Своё задание")
        .setView(ScrollView(this).apply {
            addView(form(label("Предмет"), subject, label("Задание"), task, mic, label("К какому дню"), dueField))
        })
        .setPositiveButton("Сохранить", null)
        .setNegativeButton("Отмена", null)
        .create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val s = subject.text.toString().trim()
            val t = task.text.toString().trim()
            when {
                s.isEmpty() -> subject.error = "Напиши предмет"
                t.isEmpty() -> task.error = "Напиши, что задали"
                else -> {
                    val d = due ?: LocalDate.now().plusDays(1)
                    Repo.update(this) { it.copy(homework = it.homework + Homework(s, t, d.toString(), own = true)) }
                    toast("Записал: $s, ${dayLabel(d)}")
                    render()
                    dialog.dismiss()
                }
            }
        }
    }
    dialog.show()
}

// ---------------------------------------------------------------- the grades tab

/** "ЗА НЕДЕЛЮ" card on the grades tab (the same text the watch gets on Sunday). */
internal fun MainActivity.weeklyCard(data: SchoolData, now: LocalDateTime): View? {
    val (title, body) = weeklySummary(data, now) ?: return null
    if (title.contains("нет")) return null
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.row_bg)
        setPadding(dp(4), dp(12), dp(4), dp(14))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
        addView(text("За неделю", 16f, R.color.dim, SERIF))
        addView(text(title.removePrefix("Неделя: ").replaceFirstChar { it.uppercase() }, 16f, R.color.chalk, MEDIUM).apply {
            setPadding(0, dp(4), 0, 0)
        })
        addView(text(body.replaceFirstChar { it.uppercase() }, 13f, R.color.dim, null).apply { setPadding(0, dp(4), 0, 0) })
    }
}

/** 1 ч · 2 ч · 3 ч · 4 ч · Год */
internal fun MainActivity.termChips(count: Int, shown: Int): View {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    for (i in 0..count) {
        val label = if (i == count) "Год" else "${i + 1} четв."
        row.addView(chip(label, i == shown) { gradeTerm = i; render() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
    }
    return HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(6) }
    }
}

/**
 * One subject in full: how the average moved, "what if I get a…", the goal for the term,
 * and the notes (photos of the board + a text note).
 */
internal fun MainActivity.subjectSheet(subject: String) {
    val data = Repo.load(this)
    val now = LocalDateTime.now()
    val today = now.toLocalDate()
    val terms = data.termsOrDefault(today)
    val term = terms.getOrNull(termIndex(terms, today))
    val all = data.grades.filter { it.subject == subject }.sortedBy { it.date }
    val inTerm = gradesInTerm(all, term)
    val marks = marksOf(inTerm.ifEmpty { all })
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(22), dp(6), dp(22), dp(8))
    }

    // ---- the average and its trend
    val scope = if (inTerm.isNotEmpty() && term != null) "${terms.indexOf(term) + 1} четверть" else "все оценки"
    if (marks.isEmpty()) {
        box.addView(text("Оценок пока нет", 15f, R.color.dim, null))
    } else {
        val avg = marks.average()
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            addView(text(avgText(avg), 40f, gradeColorRes(levelOf(avg).toString()), CONDENSED_BOLD).apply { includeFontPadding = false })
            addView(text("  выходит ${levelOf(avg)} · $scope · ${marks.size} " + plural(marks.size, "оценка", "оценки", "оценок"),
                13f, R.color.dim, null).apply { setPadding(0, 0, 0, dp(6)) })
        })
        box.addView(TrendView(this, marks), LinearLayout.LayoutParams(MATCH_PARENT, dp(120)).apply { topMargin = dp(10) })
        box.addView(text("как менялся средний после каждой оценки; линии: границы 5, 4 и 3", 12f, R.color.faint, null))
    }

    // ---- what if
    box.addView(label("Что если получу"))
    val extra = mutableListOf<Int>()
    val result = text("", 15f, R.color.chalk, MEDIUM)
    fun showWhatIf() {
        if (extra.isEmpty()) {
            result.text = "нажми оценки, чтобы посчитать"
            result.setTextColor(getColor(R.color.dim)); return
        }
        val nums = marks + extra
        val a = nums.average()
        result.text = "с ${extra.joinToString(" ")} будет ${avgText(a)}, выходит ${levelOf(a)}"
        result.setTextColor(getColor(gradeColorRes(levelOf(a).toString())))
    }
    box.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        listOf(5, 4, 3, 2).forEach { v ->
            addView(chip("+$v", false) { extra += v; showWhatIf() }.apply { setTextColor(getColor(gradeColorRes("$v"))) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        }
        addView(chip("×", false) { extra.clear(); showWhatIf() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    })
    box.addView(result.apply { setPadding(0, dp(8), 0, 0) })
    showWhatIf()

    // ---- goal for the term
    box.addView(label("Цель на четверть"))
    val goalLine = text("", 14f, R.color.dim, null)
    val goalRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun showGoal() {
        val g = Repo.load(this).goals[subject]
        goalRow.removeAllViews()
        listOf(0, 3, 4, 5).forEach { v ->
            goalRow.addView(chip(if (v == 0) "нет" else "$v", (g ?: 0) == v) {
                Repo.update(this) { d -> d.copy(goals = if (v == 0) d.goals - subject else d.goals + (subject to v)) }
                showGoal()
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        }
        if (g == null || term == null || today.toString() > term.to) {
            goalLine.text = if (g == null) "поставь цель, и приложение посчитает, сколько нужно пятёрок до конца четверти" else "четверть закончилась"
            goalLine.setTextColor(getColor(R.color.dim))
        } else {
            val st = goalState(marksOf(inTerm), g, lessonsLeft(data, subject, now, LocalDate.parse(term.to)))
            goalLine.text = st.text
            goalLine.setTextColor(getColor(if (st.reached) R.color.grade5 else if (st.warn) R.color.grade2 else R.color.accent))
        }
    }
    box.addView(goalRow)
    box.addView(goalLine.apply { setPadding(0, dp(8), 0, 0) })
    showGoal()

    // ---- notes: photos + text
    box.addView(label("Конспект"))
    val thumbs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun showThumbs() {
        thumbs.removeAllViews()
        thumbs.addView(chip("Сфотографировать", false) {
            val f = Notes.newPhoto(this, subject)
            val uri = Notes.uri(this, f)
            pending = { r -> if (r == null) f.delete(); showThumbs(); render() }
            val cam = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                startActivityForResult(cam, MainActivity.REQ_OTHER)
            } catch (e: ActivityNotFoundException) {
                pending = null; f.delete(); toast("Камера не найдена")
            }
        }.apply { setTextColor(getColor(R.color.chalk)) }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(84)).apply { marginEnd = dp(6) })
        Notes.photos(this, subject).take(20).forEach { f -> thumbs.addView(thumb(f) { showThumbs() }) }
    }
    box.addView(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(thumbs)
    })
    showThumbs()
    val note = EditText(this).apply {
        hint = "Заметка: формулы, что спросить, что повторить…"
        setText(Notes.text(this@subjectSheet, subject))
        minLines = 2
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }
    box.addView(note, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

    AlertDialog.Builder(this)
        .setTitle(subject)
        .setView(ScrollView(this).apply { addView(box) })
        .setPositiveButton("Готово", null)
        .setOnDismissListener {
            Notes.setText(this, subject, note.text.toString())
            render()
        }
        .show()
}

/** A small photo; tap to open it full size, long-press to delete. */
private fun MainActivity.thumb(f: File, changed: () -> Unit): View = ImageView(this).apply {
    scaleType = ImageView.ScaleType.CENTER_CROP
    setBackgroundColor(getColor(R.color.surface2))
    runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= 220 && o.outHeight / (s * 2) >= 220) s *= 2
        setImageBitmap(BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }))
    }
    layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply { marginEnd = dp(6) }
    setOnClickListener {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Notes.uri(context, f), "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { toast("Нечем открыть фото") }
    }
    setOnLongClickListener {
        AlertDialog.Builder(context).setMessage("Удалить это фото из конспекта?")
            .setPositiveButton("Удалить") { _, _ -> f.delete(); changed() }
            .setNegativeButton("Отмена", null).show()
        true
    }
}

/** The running average after each mark, with the 5/4/3 borders (4.51, 3.51, 2.51). */
class TrendView(ctx: Context, private val marks: List<Int>) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * d; color = ctx.getColor(R.color.chalk)
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * d; color = ctx.getColor(R.color.faint)
        pathEffect = DashPathEffect(floatArrayOf(4 * d, 4 * d), 0f)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10 * d; color = ctx.getColor(R.color.faint) }

    override fun onDraw(c: Canvas) {
        if (marks.isEmpty()) return
        val left = 4 * d
        val right = width - 18 * d
        val top = 8 * d
        val bottom = height - 8 * d
        fun y(v: Double) = (bottom - (v.coerceIn(2.0, 5.0) - 2.0) / 3.0 * (bottom - top)).toFloat()
        listOf(4.51 to "5", 3.51 to "4", 2.51 to "3").forEach { (v, s) ->
            c.drawLine(left, y(v), right, y(v), guide)
            c.drawText(s, right + 6 * d, y(v) + 4 * d, label)
        }
        var sum = 0.0
        val pts = marks.mapIndexed { i, m ->
            sum += m
            val x = if (marks.size == 1) (left + right) / 2 else left + (right - left) * i / (marks.size - 1)
            Triple(x, y(sum / (i + 1)), m)
        }
        val p = Path()
        pts.forEachIndexed { i, (x, yy, _) -> if (i == 0) p.moveTo(x, yy) else p.lineTo(x, yy) }
        c.drawPath(p, line)
        pts.forEachIndexed { i, (x, yy, m) ->
            dot.color = context.getColor(gradeColorRes(m.toString()))
            c.drawCircle(x, yy, (if (i == pts.lastIndex) 5f else 3.2f) * d, dot)
        }
    }
}

// ---------------------------------------------------------------- settings tools

/** Normal and shortened bell times, one "08:30–09:15" per line. */
internal fun MainActivity.bellsDialog() {
    val data = Repo.load(this)
    fun area(initial: String, hint: String) = EditText(this).apply {
        setText(initial)
        this.hint = hint
        minLines = 4
        typeface = android.graphics.Typeface.MONOSPACE
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    }
    val normal = area(bellsText(data.bells.normal), "08:30–09:15\n09:25–10:10\n…")
    val short = area(bellsText(data.bells.short), "08:30–09:00\n09:10–09:40\n…")
    val help = text("По строке на урок: «1-й урок» в первой строке. Обычные звонки исправляют время из дневника, " +
        "если оно там неверное (можно оставить пустым). Сокращённые включаются кнопкой «сокращённый?» над расписанием дня.",
        13f, R.color.dim, null)
    AlertDialog.Builder(this)
        .setTitle("Звонки")
        .setView(ScrollView(this).apply { addView(form(help, label("Обычные"), normal, label("Сокращённый день"), short)) })
        .setPositiveButton("Сохранить") { _, _ ->
            safely("bells") {
                Repo.update(this) { d ->
                    d.copy(bells = d.bells.copy(normal = parseBellsText(normal.text.toString()), short = parseBellsText(short.text.toString())))
                }
                render()
            }
        }
        .setNegativeButton("Отмена", null)
        .show()
}

/** Terms, one "01.09.2026 – 24.10.2026" per line; the gaps are holidays. */
internal fun MainActivity.termsDialog() {
    val data = Repo.load(this)
    val today = LocalDate.now()
    val area = EditText(this).apply {
        setText(termsText(data.termsOrDefault(today)))
        minLines = 4
        typeface = android.graphics.Typeface.MONOSPACE
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    }
    val help = text((if (data.terms.isEmpty()) "Сейчас стоят примерные даты, у твоей школы они могут отличаться на несколько дней. " else "") +
        "Одна строка на четверть. Между четвертями каникулы.", 13f, R.color.dim, null)
    AlertDialog.Builder(this)
        .setTitle("Четверти и каникулы")
        .setView(form(help, area))
        .setPositiveButton("Сохранить") { _, _ ->
            safely("terms") {
                val t = parseTermsText(area.text.toString(), today)
                if (t.isEmpty()) toast("Не понял даты. Пример: 01.09.2026 - 24.10.2026")
                else {
                    Repo.update(this) { it.copy(terms = t) }; gradeTerm = -1; render()
                }
            }
        }
        .setNeutralButton("Примерные даты") { _, _ -> Repo.update(this) { it.copy(terms = emptyList()) }; gradeTerm = -1; render() }
        .setNegativeButton("Отмена", null)
        .show()
}

/** What stands between the app and on-time notifications on OriginOS, with a button for each. */
internal fun MainActivity.reliabilityDialog() {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(22), dp(4), dp(22), dp(4))
    }
    box.addView(text("Vivo экономит батарею жёстко: без этих разрешений звонки, напоминания и оценки могут приходить с опозданием " +
        "или не приходить вовсе.", 13f, R.color.dim, null).apply { setPadding(0, 0, 0, dp(8)) })
    Reliability.checks(this).forEach { c ->
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            addView(text(when (c.ok) { true -> "в порядке"; false -> "надо"; null -> "проверь" }, 12f,
                when (c.ok) { true -> R.color.dim; false -> R.color.grade2; null -> R.color.grade3 }, MEDIUM),
                LinearLayout.LayoutParams(dp(68), WRAP_CONTENT))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(c.title, 15f, R.color.chalk, MEDIUM))
                addView(text(c.sub, 12f, R.color.dim, null))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (c.ok != true) addView(chip(c.button, false) { safely("open") { c.open(this@reliabilityDialog) } }
                .apply { textSize = 13f; setTextColor(getColor(R.color.accent)) })
        })
    }
    AlertDialog.Builder(this)
        .setTitle("Надёжная работа в фоне")
        .setView(ScrollView(this).apply { addView(box) })
        .setPositiveButton("Готово", null)
        .show()
}

/** A banner on top of the list while battery optimisation can still delay alarms. Long-press hides it for a week. */
internal fun MainActivity.batteryBanner() {
    if (Reliability.batteryOk(this)) return
    val prefs = getSharedPreferences("ui", Context.MODE_PRIVATE)
    if (System.currentTimeMillis() < prefs.getLong("banner_hidden_until", 0)) return
    list.addView(TextView(this).apply {
        textSize = 13f
        text = SpannableStringBuilder("Телефон может усыплять «Звонок», и звонки с оценками будут опаздывать. ").apply {
            setSpan(ForegroundColorSpan(getColor(R.color.grade3)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val from = length
            append("Настроить")
            setSpan(ForegroundColorSpan(getColor(R.color.chalk)), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.UnderlineSpan(), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        setPadding(dp(4), dp(10), dp(4), dp(12))
        setBackgroundResource(R.drawable.row_bg)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
        setOnClickListener { safely("reliability") { reliabilityDialog() } }
        setOnLongClickListener {
            prefs.edit().putLong("banner_hidden_until", System.currentTimeMillis() + 7 * 86_400_000L).apply()
            render(); true
        }
    })
}

internal fun MainActivity.exportBackup() {
    pending = { r ->
        val uri = r?.data
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { it.write(Backup.export(this).toByteArray(Charsets.UTF_8)) }
            toast("Копия сохранена")
        }
    }
    val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/json").putExtra(Intent.EXTRA_TITLE, "uroki-backup-${LocalDate.now()}.json")
    try {
        startActivityForResult(i, MainActivity.REQ_OTHER)
    } catch (e: ActivityNotFoundException) {
        pending = null; toast("Нет приложения для сохранения файлов")
    }
}

internal fun MainActivity.importBackup() {
    AlertDialog.Builder(this)
        .setTitle("Восстановить из копии?")
        .setMessage("Расписание, оценки, ДЗ, настройки и заметки в приложении заменятся данными из файла. Фото конспектов не затрагиваются.")
        .setPositiveButton("Выбрать файл") { _, _ ->
            pending = { r ->
                val uri = r?.data
                if (uri != null) {
                    val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                    val summary = runCatching { Backup.import(this, text) }
                    AlertDialog.Builder(this)
                        .setTitle(if (summary.isSuccess) "Восстановлено" else "Не получилось")
                        .setMessage(summary.getOrElse { it.message ?: "файл не подошёл" })
                        .setPositiveButton("Ок", null).show()
                    render()
                }
            }
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            try {
                startActivityForResult(i, MainActivity.REQ_OTHER)
            } catch (e: ActivityNotFoundException) {
                pending = null; toast("Нет приложения для выбора файлов")
            }
        }
        .setNegativeButton("Отмена", null)
        .show()
}
