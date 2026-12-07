package com.school.urokiband

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Chronometer
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : Activity() {
    internal var tab = TAB_SCHEDULE
    private var day = LocalDate.now().dayOfWeek.value.let { if (it == 7) 1 else it }

    private lateinit var dateLine: TextView
    private lateinit var heroLabel: TextView
    private lateinit var heroCd: Chronometer
    private lateinit var heroBig: TextView
    private lateinit var heroProgress: ProgressBar
    private lateinit var heroNextLabel: TextView
    private lateinit var heroNext: TextView
    private lateinit var heroNextSub: TextView
    private lateinit var bandStatus: TextView
    private lateinit var schoolStatus: TextView
    private lateinit var tabSchedule: TextView
    private lateinit var tabGrades: TextView
    private lateinit var tabHw: TextView

    /** Grades tab: which term is shown (-1 = the current one, 4 = the whole year). */
    internal var gradeTerm = -1
    /** Waiting for a result from another screen (camera, voice, file picker). */
    internal var pending: ((Intent?) -> Unit)? = null
    internal lateinit var dayBarScroll: HorizontalScrollView
    private lateinit var dayBar: LinearLayout
    internal lateinit var list: LinearLayout
    internal lateinit var addButton: TextView

    private val bandReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = showBandStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // A report from the previous crash comes first, before anything else can fail.
        CrashLog.take(this)?.let { showCrash(it) }
        dateLine = findViewById(R.id.date_line)
        heroLabel = findViewById(R.id.hero_label)
        heroCd = findViewById(R.id.hero_cd)
        heroBig = findViewById(R.id.hero_big)
        heroProgress = findViewById(R.id.hero_progress)
        heroNextLabel = findViewById(R.id.hero_next_label)
        heroNext = findViewById(R.id.hero_next)
        heroNextSub = findViewById(R.id.hero_next_sub)
        bandStatus = findViewById(R.id.band_status)
        schoolStatus = findViewById(R.id.school_status)
        findViewById<View>(R.id.settings_button).setOnClickListener { safely("settings") { showSettings() } }
        tabSchedule = findViewById(R.id.tab_schedule)
        tabGrades = findViewById(R.id.tab_grades)
        tabHw = findViewById(R.id.tab_hw)
        dayBarScroll = findViewById(R.id.day_bar_scroll)
        dayBar = findViewById(R.id.day_bar)
        list = findViewById(R.id.list)
        addButton = findViewById(R.id.add_button)

        tabSchedule.setOnClickListener { tab = TAB_SCHEDULE; render() }
        tabGrades.setOnClickListener { tab = TAB_GRADES; render() }
        tabHw.setOnClickListener { tab = TAB_HW; render() }
        addButton.setOnClickListener {
            safely("add") {
                when (tab) {
                    TAB_SCHEDULE -> editLesson(null)
                    TAB_HW -> addHomework()
                    else -> addGrade()
                }
            }
        }
        handleIntent(intent)
        bandStatus.setOnClickListener {
            bandStatus.text = "●  Браслет: подключение…"
            BandService.request(this, interactive = true)
        }
        schoolStatus.setOnClickListener {
            safely("school tap") {
                if (MySchool.isConnected(this) && SchoolStatus.state(this).first != SchoolStatus.State.AUTH) syncSchool()
                else startActivityForResult(Intent(this, LoginActivity::class.java), REQ_LOGIN)
            }
        }
        schoolStatus.setOnLongClickListener {
            if (MySchool.isConnected(this)) schoolMenu()
            true
        }
        // When the countdown hits zero the bell rang: recompute everything.
        heroCd.setOnChronometerTickListener {
            if (!rendering && it.base <= SystemClock.elapsedRealtime()) safely("tick") { render() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** From a notification ("войди снова") or the homework widget (open on the ДЗ tab). */
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (i.getStringExtra(EXTRA_TAB) == "hw") tab = TAB_HW
        if (i.getBooleanExtra(PhoneNotify.EXTRA_LOGIN, false)) {
            i.removeExtra(PhoneNotify.EXTRA_LOGIN)
            safely("login") { startActivityForResult(Intent(this, LoginActivity::class.java), REQ_LOGIN) }
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(bandReceiver, IntentFilter(BandStatus.ACTION), RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(bandReceiver, IntentFilter(BandStatus.ACTION))
        }
        // Every step is guarded: a failure shows its report instead of closing the app.
        safely("band status") { showBandStatus() }
        BandService.ensureRunning(this)
        BandService.request(this, interactive = false)
        Repo.invalidate() // the background sync may have written new data
        safely("render") { render() }
        safely("school status") { showSchoolStatus() }
        if (MySchool.isConnected(this)) {
            safely("job") { SyncJob.schedule(this) }
            safely("after-lesson") { AfterLesson.schedule(this) }
            askNotificationsOnce()
            safely("auto sync") {
                val (state, at) = SchoolStatus.state(this)
                val stale = System.currentTimeMillis() - at > 30 * 60_000
                // refresh on open if the last attempt is older than 30 min (and the login is still valid)
                if (state != SchoolStatus.State.AUTH && stale) syncSchool()
                // login expired and nobody tried the quiet way yet: try it before asking for the password
                if (state == SchoolStatus.State.AUTH && !ReloginState.tried(this)) quietLogin()
            }
        }
    }

    private fun quietLogin() {
        schoolStatus.text = "Моя школа: обновляю вход…"
        SilentLogin.run(this) { ok ->
            ReloginState.markTried(this)
            if (isFinishing || isDestroyed) return@run
            if (ok) {
                SchoolStatus.write(this, SchoolStatus.State.NONE)
                safely("sync") { syncSchool() }
            } else safely("school status") { showSchoolStatus() }
        }
    }

    /** New-mark alerts fall back to a phone notification, which needs this on Android 13+. */
    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 9)
    }

    internal var rendering = false
    private var crashShown = false

    internal fun safely(where: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            CrashLog.save(this, where, e)
            CrashLog.take(this)?.let { showCrash(it) }
        }
    }

    override fun onPause() {
        super.onPause()
        heroCd.stop()
        unregisterReceiver(bandReceiver)
    }

    internal fun showCrash(report: String) {
        if (crashShown || isFinishing) return
        crashShown = true
        AlertDialog.Builder(this)
            .setTitle("В прошлый раз была ошибка")
            .setMessage("Скопируй этот текст и пришли его, чтобы её исправить.\n\n$report")
            .setPositiveButton("Копировать") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Уроки: ошибка", report))
                toast("Скопировано")
            }
            .setNegativeButton("Закрыть", null)
            .setOnDismissListener { crashShown = false }
            .show()
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_LOGIN && resultCode == RESULT_OK) safely("sync") { syncSchool() }
        if (requestCode == REQ_OTHER) {
            val p = pending
            pending = null
            if (p != null) safely("result") { p(if (resultCode == RESULT_OK) data ?: Intent() else null) }
        }
    }

    internal fun syncSchool() {
        SchoolStatus.write(this, SchoolStatus.State.SYNCING)
        showSchoolStatus()
        val app = applicationContext
        kotlin.concurrent.thread(name = "school-sync") {
            try {
                SchoolSync.run(app)
            } catch (e: Throwable) {
                CrashLog.save(app, "school sync", e)
                SchoolStatus.write(app, SchoolStatus.State.ERROR, e.javaClass.simpleName)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                Repo.invalidate()
                safely("render") { render() }
                safely("school status") { showSchoolStatus() }
                CrashLog.take(this)?.let { showCrash(it) }
            }
        }
    }

    private fun showSchoolStatus() {
        val state = SchoolStatus.state(this).first
        val dotColor = getColor(
            when {
                !MySchool.isConnected(this) -> R.color.faint
                state == SchoolStatus.State.OK -> R.color.grade5
                state == SchoolStatus.State.SYNCING || state == SchoolStatus.State.NONE -> R.color.grade3
                else -> R.color.grade2
            }
        )
        schoolStatus.text = SpannableStringBuilder().apply {
            append("●", ForegroundColorSpan(dotColor), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("  ")
            append(SchoolStatus.line(this@MainActivity))
        }
    }

    /** Watch link, alerts and widget background in one place. */
    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(4))
        }
        fun toggle(title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit) {
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(title, 16f, R.color.chalk, MEDIUM))
                    addView(text(sub, 13f, R.color.dim, null))
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(android.widget.Switch(context).apply {
                    isChecked = value
                    setOnCheckedChangeListener { _, on -> onChange(on) }
                })
            })
        }
        toggle("Постоянная связь с часами", "часы всегда могут обновить дневник; значок в шторке",
            Settings.keepLink(this)) { Settings.setKeepLink(this, it); BandService.ensureRunning(this) }
        toggle("На перемене: куда идти", "в звонок на часах: «Дальше: Физика, каб. 214»",
            Settings.breakAlerts(this)) { Settings.setBreakAlerts(this, it); AfterLesson.schedule(this) }
        toggle("Новые оценки на часах", "«Новая оценка: 5 · Алгебра» после обновления дневника",
            Settings.gradeAlerts(this)) { Settings.setGradeAlerts(this, it) }
        toggle("Вибрация до звонка", "за 2 минуты до конца урока часы тихо напомнят",
            Settings.preBell(this)) { Settings.setPreBell(this, it); AfterLesson.schedule(this) }
        toggle("Изменения в расписании", "«Завтра: отменён урок физики» сразу после обновления дневника",
            Settings.changeAlerts(this)) { Settings.setChangeAlerts(this, it) }
        toggle("Вечером: что завтра", "в ${Settings.eveningAt(this).format(HHMM)}: уроки, несделанное ДЗ, контрольные. Время — в пункте ниже",
            Settings.evening(this)) { Settings.setEvening(this, it); AfterLesson.schedule(this) }
        toggle("Сводка за неделю", "в воскресенье в 18:00: оценки, средний, что просело",
            Settings.weekly(this)) { Settings.setWeekly(this, it); AfterLesson.schedule(this) }
        toggle("Беззвучный на уроках", "телефон сам включает вибрацию на урок и звук на перемену",
            Settings.silentLessons(this)) {
            Settings.setSilentLessons(this, it)
            if (!it) Silence.set(this, false)
            AfterLesson.schedule(this)
        }
        toggle("Фото с виджета — в конспект", "снимок доски на уроке сохраняется к этому предмету",
            Settings.saveShots(this)) { Settings.setSaveShots(this, it) }

        box.addView(label("Ещё"))
        fun link(title: String, sub: String, action: () -> Unit) {
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(9), 0, dp(9))
                setOnClickListener { safely(title) { action() } }
                addView(text(title, 16f, R.color.chalk, MEDIUM))
                addView(text(sub, 13f, R.color.dim, null))
            })
        }
        link("Время вечернего напоминания", Settings.eveningAt(this).format(HHMM)) {
            val t = Settings.eveningAt(this)
            TimePickerDialog(this, { _, h, m ->
                Settings.setEveningAt(this, LocalTime.of(h, m)); AfterLesson.schedule(this); toast("Напомню в %02d:%02d".format(h, m))
            }, t.hour, t.minute, true).show()
        }
        link("Звонки", "своё время уроков и сокращённый день") { bellsDialog() }
        link("Четверти и каникулы", "для средних по четвертям и «до каникул»") { termsDialog() }
        link("Надёжная работа в фоне", "батарея, автозапуск — чтобы всё приходило вовремя") { reliabilityDialog() }
        link("Сохранить резервную копию", "расписание, оценки, ДЗ, настройки и заметки — в файл") { exportBackup() }
        link("Восстановить из копии", "заменит данные в приложении данными из файла") { importBackup() }

        box.addView(label("Фон виджетов"))
        val names = listOf("Плотный", "70 %", "40 %", "Нет")
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = names.mapIndexed { i, n ->
            TextView(this).apply {
                text = n
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
            }
        }
        fun paint() = chips.forEachIndexed { i, c ->
            val on = i == Settings.widgetBg(this)
            c.setBackgroundResource(if (on) R.drawable.chip_selected else R.drawable.chip)
            c.setTextColor(getColor(if (on) R.color.on_accent else R.color.dim))
        }
        chips.forEachIndexed { i, c ->
            c.setOnClickListener { Settings.setWidgetBg(this, i); paint(); WidgetUpdater.updateAll(this) }
            bar.addView(c, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i < 3) marginEnd = dp(6) })
        }
        paint()
        box.addView(bar)
        box.addView(text("Версия ${BuildConfig.VERSION_NAME}", 12f, R.color.faint, null).apply {
            setPadding(0, dp(16), 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("Настройки")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Готово", null)
            .show()
    }

    private fun schoolMenu() {
        AlertDialog.Builder(this)
            .setTitle("Моя школа")
            .setItems(arrayOf("Отчёт о загрузке (скопировать)", "Обновить сейчас", "Отключить")) { _, which ->
                when (which) {
                    0 -> {
                        val report = SchoolReport.read(this) + "\n\n" + SessionLog.report(this)
                        getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Уроки: отчёт", report))
                        AlertDialog.Builder(this)
                            .setTitle("Отчёт скопирован")
                            .setMessage("В нём нет имён и паролей, только как выглядят данные. Вставь его в чат.\n\n$report")
                            .setPositiveButton("Ок", null)
                            .show()
                    }
                    1 -> safely("sync") { syncSchool() }
                    2 -> confirmLogout()
                }
            }
            .show()
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle("Отключить «Мою школу»?")
            .setMessage("Приложение забудет вход в Госуслуги. Расписание и оценки, которые уже загружены, останутся.")
            .setPositiveButton("Отключить") { _, _ ->
                MySchool.forget(this)
                SyncJob.cancel(this)
                SchoolStatus.write(this, SchoolStatus.State.NONE)
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                showSchoolStatus()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showBandStatus() {
        val dotColor = getColor(
            when (BandStatus.state(this)) {
                BandStatus.State.DELIVERED -> R.color.grade5
                BandStatus.State.SENT -> R.color.grade4
                BandStatus.State.CONNECTING, BandStatus.State.IDLE -> R.color.grade3
                else -> R.color.grade2
            }
        )
        bandStatus.text = SpannableStringBuilder().apply {
            append("●", ForegroundColorSpan(dotColor), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("  ")
            append(BandStatus.line(this@MainActivity))
        }
    }

    // ---------------------------------------------------------------- rendering

    internal fun render() {
        if (rendering) return
        rendering = true
        try {
            renderInner()
        } finally {
            rendering = false
        }
    }

    private fun renderInner() {
        val data = Repo.load(this)
        val now = LocalDateTime.now()
        val st = computeStatus(data, now)
        val holidays = holidayLine(data.termsOrDefault(now.toLocalDate()), now.toLocalDate())
        dateLine.text = now.toLocalDate().format(LONG_DATE).replaceFirstChar { it.uppercase() } +
            if (holidays.isNotEmpty()) "  ·  $holidays" else ""
        renderHero(hero(st, now), now)

        styleTab(tabSchedule, tab == TAB_SCHEDULE)
        styleTab(tabGrades, tab == TAB_GRADES)
        styleTab(tabHw, tab == TAB_HW)
        list.removeAllViews()
        batteryBanner()
        when (tab) {
            TAB_SCHEDULE -> renderSchedule(data, st, now)
            TAB_HW -> renderHomework(data, now)
            else -> renderGrades(data, now)
        }
    }

    private fun renderHero(h: Hero, now: LocalDateTime) {
        heroLabel.text = h.label.uppercase()
        if (h.target != null) {
            heroCd.visibility = View.VISIBLE
            heroBig.visibility = View.GONE
            heroCd.base = countdownBase(h.target, now)
            heroCd.isCountDown = true
            heroCd.start()
        } else {
            heroCd.stop()
            heroCd.visibility = View.GONE
            heroBig.visibility = View.VISIBLE
            heroBig.text = h.bigText
        }
        heroProgress.visibility = if (h.progress != null) View.VISIBLE else View.GONE
        heroProgress.progress = ((h.progress ?: 0f) * 1000).toInt()
        heroNextLabel.text = h.nextLabel.uppercase()
        heroNext.text = h.nextTitle
        heroNextSub.text = h.nextSub
    }

    private fun styleTab(v: TextView, selected: Boolean) {
        if (selected) v.setBackgroundResource(R.drawable.seg_on) else v.background = null
        v.setTextColor(getColor(if (selected) R.color.chalk else R.color.dim))
    }

    private fun renderSchedule(data: SchoolData, st: DayStatus, now: LocalDateTime) {
        dayBarScroll.visibility = View.VISIBLE
        dayBar.removeAllViews()
        val todayDow = now.dayOfWeek.value
        for (d in 1..7) {
            val count = data.lessonsFor(dateOf(d, now.toLocalDate())).size
            val selected = d == day
            val chip = TextView(this).apply {
                // "Пн" + how many lessons that day, so empty days are visible at a glance
                text = SpannableStringBuilder(DAY_TITLES[d - 1]).apply {
                    append('\n')
                    val from = length
                    append(if (count == 0) "–" else count.toString())
                    setSpan(android.text.style.RelativeSizeSpan(0.78f), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(ForegroundColorSpan(
                        if (selected) (getColor(R.color.on_accent) and 0x00FFFFFF) or 0x99000000.toInt()
                        else getColor(R.color.faint)
                    ), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                setLineSpacing(0f, 0.9f)
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                minWidth = dp(48)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener { day = d; render() }
                when {
                    d == day -> {
                        setBackgroundResource(R.drawable.chip_selected)
                        setTextColor(getColor(R.color.on_accent))
                    }
                    else -> {
                        setBackgroundResource(R.drawable.chip)
                        setTextColor(getColor(if (d == todayDow) R.color.accent else R.color.dim))
                    }
                }
            }
            dayBar.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
        }

        addButton.text = "Добавить урок · ${DAY_TITLES[day - 1]}"
        // the real lessons of the next such date (diary), or the typed weekly template
        val date = dateOf(day, now.toLocalDate())
        val lessons = data.lessonsForAll(date)
        val fromDiary = data.dated.containsKey(date.toString())
        list.addView(dayHeader(data, date, fromDiary))
        if (lessons.isEmpty()) {
            list.addView(hint("В этот день уроков нет", "Нажми «Добавить урок» внизу"))
            return
        }
        val isToday = date == now.toLocalDate()
        val t = now.toLocalTime()
        var n = 0
        lessons.forEachIndexed { i, l ->
            val state = when {
                l.cancelled -> LessonState.PAST
                !isToday -> LessonState.FUTURE
                l == st.current -> LessonState.NOW
                l.endTime <= t -> LessonState.PAST
                else -> LessonState.FUTURE
            }
            val number = if (l.cancelled) 0 else ++n
            list.addView(timelineRow(number, l, state, i == 0, i == lessons.lastIndex, now,
                data.homeworkFor(l.subject, date), fromDiary, !l.cancelled && data.isTest(l.subject, date)))
        }
    }

    /** The next date (today included) that falls on [dow] (1 = Monday). */
    private fun dateOf(dow: Int, today: LocalDate): LocalDate =
        today.plusDays(((dow - today.dayOfWeek.value + 7) % 7).toLong())

    /** A diary lesson: show it in full (homework included) instead of the edit form. */
    private fun lessonInfo(l: Lesson, hw: List<Homework>) {
        val msg = buildString {
            append("${l.start}–${l.end}")
            if (l.room.isNotBlank()) append("  ·  каб. ${l.room}")
            if (l.note.isNotEmpty()) append("\n").append(l.note.replaceFirstChar { it.uppercase() })
            append("\n\n")
            if (hw.isEmpty()) append("Домашнего задания нет")
            else hw.forEach { append(if (it.done) "✓ " else "ДЗ: ").append(it.text).append("\n") }
        }
        val photos = Notes.photos(this, l.subject).size
        AlertDialog.Builder(this).setTitle(l.subject).setMessage(msg.trim())
            .setPositiveButton("Ок", null)
            .setNeutralButton(if (photos > 0) "Конспект · $photos фото" else "Конспект") { _, _ -> safely("notes") { subjectSheet(l.subject) } }
            .show()
    }

    private enum class LessonState { PAST, NOW, FUTURE }

    /** time | rail with a dot | lesson card */
    private fun timelineRow(
        index: Int, l: Lesson, state: LessonState, first: Boolean, last: Boolean, now: LocalDateTime,
        hw: List<Homework> = emptyList(), fromDiary: Boolean = false, test: Boolean = false,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            alpha = if (state == LessonState.PAST) 0.45f else 1f
            setOnClickListener { if (fromDiary) lessonInfo(l, hw) else editLesson(l) }
        }

        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
            addView(text(l.start, 16f, if (state == LessonState.NOW) R.color.accent else R.color.chalk, CONDENSED_BOLD))
            addView(text(l.end, 12f, R.color.faint, CONDENSED))
        }, LinearLayout.LayoutParams(dp(50), WRAP_CONTENT))

        // the rail: a hairline running through all rows, with a dot per lesson
        row.addView(FrameLayout(this).apply {
            addView(View(context).apply { setBackgroundResource(R.drawable.line_v) },
                FrameLayout.LayoutParams(dp(2), MATCH_PARENT, Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = if (first) dp(18) else 0
                    bottomMargin = if (last) dp(40) else 0
                })
            val (dot, size) = when (state) {
                LessonState.NOW -> R.drawable.dot_now to 14
                LessonState.FUTURE -> R.drawable.dot_next to 10
                LessonState.PAST -> R.drawable.dot_past to 8
            }
            addView(View(context).apply { setBackgroundResource(dot) },
                FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = dp(18) - dp(size) / 2 + dp(5)
                })
        }, LinearLayout.LayoutParams(dp(26), MATCH_PARENT))

        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(if (state == LessonState.NOW) R.drawable.row_now else R.drawable.row_bg)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(text(l.subject, 16f, R.color.chalk, MEDIUM).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    if (l.cancelled) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (index > 0) addView(text("$index", 13f, R.color.faint, CONDENSED_BOLD))
            })
            val sub = buildList {
                if (l.room.isNotBlank()) add("каб. ${l.room}")
                add("${Duration.between(l.startTime, l.endTime).toMinutes()} мин")
            }.joinToString(" · ")
            addView(text(sub, 13f, R.color.dim, null))
            if (l.note.isNotEmpty()) {
                addView(text(if (l.cancelled) "урок отменён" else l.note, 12f, R.color.grade3, MEDIUM).apply {
                    setPadding(0, dp(4), 0, 0)
                })
            }
            if (test) addView(testBadge())
            // homework: tap the line to tick it off
            hw.forEach { h -> addView(homeworkLine(h)) }
            if (state == LessonState.NOW) {
                val left = Duration.between(now.toLocalTime(), l.endTime).toMinutes() + 1
                addView(text("идёт сейчас · ещё $left мин", 12f, R.color.accent, MEDIUM).apply {
                    setPadding(0, dp(6), 0, 0)
                })
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { bottomMargin = dp(8) })
        return row
    }

    private fun renderGrades(data: SchoolData, now: LocalDateTime) {
        dayBarScroll.visibility = View.GONE
        addButton.text = "Добавить оценку"
        if (data.grades.isEmpty()) {
            list.addView(hint("Оценок пока нет", "Получил оценку — добавь её, браслет покажет"))
            return
        }

        val recent = data.grades.sortedByDescending { it.date }

        // first thing on the tab: the newest marks, as a strip you swipe sideways
        list.addView(header("Недавние"))
        list.addView(recentStrip(recent.take(RECENT_STRIP)))

        weeklyCard(data, now)?.let { list.addView(it) }

        // which term: chips 1 · 2 · 3 · 4 · год
        val today = now.toLocalDate()
        val terms = data.termsOrDefault(today)
        val current = termIndex(terms, today).coerceAtLeast(0)
        val shown = if (gradeTerm < 0) current else gradeTerm
        val term = terms.getOrNull(shown)
        list.addView(termChips(terms.size, shown))
        val inTerm = gradesInTerm(data.grades, term)

        list.addView(gradeSummary(inTerm))

        list.addView(header(if (term == null) "По предметам · год" else "По предметам · ${shown + 1} четверть"))
        if (inTerm.isEmpty()) list.addView(text("В этой четверти оценок нет", 14f, R.color.dim, null).apply { setPadding(dp(4), 0, 0, dp(8)) })
        val ahead = term != null && today.toString() <= term.to
        inTerm.groupBy { it.subject }.toSortedMap().forEach { (subject, grades) ->
            val goal = data.goals[subject]?.takeIf { ahead }?.let { g ->
                goalState(marksOf(grades), g, lessonsLeft(data, subject, now, LocalDate.parse(term!!.to)))
            }
            list.addView(averageCard(subject, grades, data.absences[subject] ?: 0, goal).apply {
                setOnClickListener { safely("subject") { subjectSheet(subject) } }
            })
        }

        if (data.absences.isNotEmpty()) {
            val total = data.absences.values.sum()
            list.addView(header("Пропуски · $total"))
            data.absences.entries.sortedByDescending { it.value }.forEach { (subject, n) ->
                list.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setBackgroundResource(R.drawable.row_bg)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
                    addView(text(subject, 15f, R.color.chalk, null), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(text("$n", 18f, R.color.grade3, CONDENSED_BOLD))
                })
            }
        }

        list.addView(header("Все оценки"))
        recent.take(RECENT_LIMIT).forEach { g -> list.addView(gradeRow(g)) }
        if (recent.size > RECENT_LIMIT) {
            list.addView(text("и ещё ${recent.size - RECENT_LIMIT} — все они учтены в средних", 13f, R.color.faint, null).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(16))
            })
        }
    }

    /**
     * Newest marks as tinted cards: the digit is the hero, the card takes its colour.
     * Today's marks get a highlighter dot. Tap a card to delete that mark.
     */
    private fun recentStrip(grades: List<Grade>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, dp(8), 0)
        }
        val today = LocalDate.now()
        grades.forEach { g ->
            val color = getColor(gradeColorRes(g.value))
            val date = runCatching { LocalDate.parse(g.date) }.getOrNull()
            val fresh = date != null && !date.isBefore(today.minusDays(1))
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(12), dp(14))
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf((color and 0x00FFFFFF) or 0x2E000000, (color and 0x00FFFFFF) or 0x0A000000),
                ).apply {
                    cornerRadius = dp(22).toFloat()
                    setStroke(dp(1), (color and 0x00FFFFFF) or 0x40000000)
                }
                setOnClickListener { deleteGrade(g) }

                addView(TextView(context).apply {
                    textSize = 12f
                    text = SpannableStringBuilder().apply {
                        if (fresh) append("●  ", ForegroundColorSpan(getColor(R.color.accent)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        append(relativeDay(date, today))
                    }
                    setTextColor(getColor(R.color.dim))
                })
                addView(text(g.value, 46f, R.color.chalk, CONDENSED_BOLD).apply {
                    setTextColor(color)
                    includeFontPadding = false
                    setPadding(0, dp(6), 0, dp(4))
                })
                addView(text(g.subject, 13f, R.color.chalk, MEDIUM).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }, LinearLayout.LayoutParams(dp(108), dp(140)).apply { marginEnd = dp(8) })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(row)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
    }

    /** "сегодня", "вчера", "в пн", "12 нояб." */
    private fun relativeDay(d: LocalDate?, today: LocalDate): String = when {
        d == null -> ""
        d == today -> "сегодня"
        d == today.minusDays(1) -> "вчера"
        d.isAfter(today.minusDays(7)) -> DAY_TITLES[d.dayOfWeek.value - 1].lowercase()
        else -> d.format(SHORT_DAY_MONTH)
    }

    /** Overall average + how the marks split into 5/4/3/2, as one segmented bar. */
    private fun gradeSummary(grades: List<Grade>): View {
        val nums = grades.mapNotNull { it.value.toIntOrNull() }.filter { it in 1..5 }
        val avg = if (nums.isEmpty()) null else nums.average()
        val avgColor = getColor(avg?.let { gradeColorRes(levelOf(it).toString()) } ?: R.color.dim)
        val counts = listOf(5, 4, 3, 2).associateWith { v -> nums.count { if (v == 2) it <= 2 else it == v } }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }

            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                addView(text(avg?.let { String.format(Locale.US, "%.2f", it) } ?: "—", 44f, R.color.chalk, CONDENSED_BOLD).apply {
                    setTextColor(avgColor)
                    includeFontPadding = false
                })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, dp(4))
                    addView(text("СРЕДНИЙ БАЛЛ", 11f, R.color.dim, MEDIUM).apply { letterSpacing = 0.1f })
                    addView(text(nums.size.let { "$it " + plural(it, "оценка", "оценки", "оценок") }, 13f, R.color.faint, null))
                })
            })

            // segmented bar: widths proportional to how many 5s, 4s, 3s, 2s
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                counts.filterValues { it > 0 }.forEach { (v, n) ->
                    addView(View(context).apply {
                        background = GradientDrawable().apply {
                            cornerRadius = dp(3).toFloat()
                            setColor(getColor(gradeColorRes(v.toString())))
                        }
                    }, LinearLayout.LayoutParams(0, dp(6), n.toFloat()).apply { marginEnd = dp(3) })
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(6)).apply { topMargin = dp(14) })

            // legend: 5 × 21   4 × 15 ...
            addView(TextView(context).apply {
                textSize = 13f
                setPadding(0, dp(8), 0, 0)
                text = SpannableStringBuilder().apply {
                    counts.forEach { (v, n) ->
                        append(v.toString(), ForegroundColorSpan(getColor(gradeColorRes(v.toString()))), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        append(" × $n", ForegroundColorSpan(getColor(R.color.dim)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        append("     ")
                    }
                }
                typeface = CONDENSED_BOLD
            })
        }
    }

    private fun averageCard(subject: String, grades: List<Grade>, missed: Int = 0, goal: GoalState? = null): View {
        val nums = grades.mapNotNull { it.value.toIntOrNull() }.filter { it in 1..5 }
        val avg = if (nums.isEmpty()) null else nums.average()
        val level = avg?.let { levelOf(it) }
        val color = getColor(level?.let { gradeColorRes(it.toString()) } ?: R.color.dim)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.row_bg)
            setPadding(dp(16), dp(12), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }

            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(subject, 16f, R.color.chalk, MEDIUM))
                    // last grades as coloured digits: 5 4 5 3
                    addView(TextView(context).apply {
                        textSize = 14f
                        typeface = CONDENSED_BOLD
                        text = SpannableStringBuilder().apply {
                            grades.sortedBy { it.date }.takeLast(12).forEach { g ->
                                append(g.value, ForegroundColorSpan(getColor(gradeColorRes(g.value))),
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                append("  ")
                            }
                        }
                    })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(TextView(context).apply {
                    text = avg?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
                    textSize = 30f
                    typeface = CONDENSED_BOLD
                    setTextColor(color)
                })
            })
            addView(ProgressBar(context, null, 0, android.R.style.Widget_ProgressBar_Horizontal).apply {
                progressDrawable = getDrawable(R.drawable.progress_bar)
                max = 1000
                progress = (((avg ?: 0.0) / 5.0) * 1000).toInt()
                progressTintList = ColorStateList.valueOf(color)
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply { topMargin = dp(10) })

            // what it takes: 5 from 4.51, 4 from 3.51
            if (level != null) addView(TextView(context).apply {
                textSize = 13f
                setPadding(0, dp(8), 0, 0)
                text = SpannableStringBuilder().apply {
                    if (level == 5) {
                        append("выходит 5", ForegroundColorSpan(getColor(R.color.grade5)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    } else {
                        append("до 5: ещё ${fivesWord(fivesNeeded(nums, 5))}",
                            ForegroundColorSpan(getColor(R.color.chalk)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (level <= 3) append("   ·   до 4: ещё ${fivesWord(fivesNeeded(nums, 4))}",
                            ForegroundColorSpan(getColor(R.color.dim)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (missed > 0) append("   ·   пропусков: $missed",
                        ForegroundColorSpan(getColor(R.color.grade3)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            })
            if (goal != null) addView(text((if (goal.warn) "⚠ " else "◎ ") + goal.text, 13f,
                if (goal.reached) R.color.grade5 else if (goal.warn) R.color.grade2 else R.color.accent, MEDIUM).apply {
                setPadding(0, dp(6), 0, 0)
            })
        }
    }

    private fun gradeRow(g: Grade): View {
        val color = getColor(gradeColorRes(g.value))
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.row_bg)
            setPadding(dp(10), dp(10), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
            setOnClickListener { deleteGrade(g) }

            addView(TextView(context).apply {
                text = g.value
                textSize = 22f
                typeface = CONDENSED_BOLD
                gravity = Gravity.CENTER
                setTextColor(color)
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor((color and 0x00FFFFFF) or 0x24000000)
                }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, 0, 0)
                addView(text(g.subject, 16f, R.color.chalk, MEDIUM))
                addView(text(longDateShort(g.date), 13f, R.color.dim, null))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    internal fun longDateShort(iso: String): String =
        runCatching { LocalDate.parse(iso).format(DAY_MONTH) }.getOrDefault(iso)

    internal fun text(s: String, size: Float, color: Int, face: Typeface?) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(getColor(color))
        if (face != null) typeface = face
    }

    internal fun header(s: String) = text(s.uppercase(), 11f, R.color.dim, MEDIUM).apply {
        letterSpacing = 0.1f
        setPadding(dp(4), dp(14), dp(4), dp(10))
    }

    internal fun hint(title: String, sub: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(16), dp(48), dp(16), dp(16))
        addView(text(title, 17f, R.color.chalk, MEDIUM).apply { gravity = Gravity.CENTER })
        addView(text(sub, 14f, R.color.dim, null).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) })
    }

    // ---------------------------------------------------------------- lessons

    private fun editLesson(old: Lesson?) {
        val data = Repo.load(this)
        val dayLessons = data.lessonsOn(day)
        val startDefault = old?.startTime
            ?: dayLessons.lastOrNull()?.endTime?.plusMinutes(10)
            ?: LocalTime.of(8, 30)
        val endDefault = old?.endTime ?: startDefault.plusMinutes(45)

        val subject = subjectField(data, old?.subject ?: "")
        val room = EditText(this).apply {
            hint = "Кабинет (необязательно)"
            setText(old?.room ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val start = timeField(startDefault)
        val end = timeField(endDefault)
        val times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("Начало")); addView(start)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("Конец")); addView(end)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val form = form(subject, room, times)

        val builder = AlertDialog.Builder(this)
            .setTitle((if (old == null) "Новый урок" else "Урок") + " · " + DAY_TITLES[day - 1])
            .setView(form)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
        if (old != null) builder.setNeutralButton("Удалить") { _, _ ->
            saveDay(dayLessons.toMutableList().apply { remove(old) })
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val s = subject.text.toString().trim()
                val st = parseTime(start.text.toString())
                val en = parseTime(end.text.toString())
                when {
                    s.isEmpty() -> subject.error = "Напиши предмет"
                    st == null || en == null || !en.isAfter(st) -> toast("Конец урока должен быть позже начала")
                    else -> {
                        val lesson = Lesson(s, room.text.toString().trim(), st.format(HHMM), en.format(HHMM))
                        saveDay(dayLessons.toMutableList().apply { remove(old); add(lesson) })
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun saveDay(lessons: List<Lesson>) {
        val data = Repo.load(this)
        Repo.save(this, data.copy(days = data.days + (day to lessons.sortedBy { it.startTime })))
        render()
    }

    // ---------------------------------------------------------------- grades

    private fun addGrade() {
        val data = Repo.load(this)
        val st = computeStatus(data)
        // Most likely subject: the lesson going on now, else the one that just ended.
        val guess = st.current?.subject
            ?: st.today.lastOrNull { it.endTime <= LocalTime.now() }?.subject ?: ""
        val subject = subjectField(data, guess)

        var value = "5"
        val values = listOf("5", "4", "3", "2", "Н")
        val valueBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = values.map { v ->
            TextView(this).apply {
                text = v
                textSize = 20f
                typeface = CONDENSED_BOLD
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(10))
            }
        }
        fun refresh() = chips.forEachIndexed { i, c ->
            val on = values[i] == value
            c.setBackgroundResource(if (on) R.drawable.chip_selected else R.drawable.chip)
            c.setTextColor(getColor(if (on) R.color.on_accent else gradeColorRes(values[i])))
        }
        chips.forEachIndexed { i, c ->
            c.setOnClickListener { value = values[i]; refresh() }
            valueBar.addView(c, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (i < values.lastIndex) marginEnd = dp(6)
            })
        }
        refresh()

        var date = LocalDate.now()
        val dateField = pickerField(date.format(DMY)) { tv ->
            DatePickerDialog(this, { _, y, m, d ->
                date = LocalDate.of(y, m + 1, d); tv.text = date.format(DMY)
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Новая оценка")
            .setView(form(subject, label("Оценка"), valueBar, label("Дата"), dateField))
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val s = subject.text.toString().trim()
                if (s.isEmpty()) {
                    subject.error = "Напиши предмет"; return@setOnClickListener
                }
                Repo.save(this, data.copy(grades = data.grades + Grade(s, value, date.toString())))
                render()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun deleteGrade(g: Grade) {
        AlertDialog.Builder(this)
            .setMessage("Удалить оценку ${g.value} по предмету «${g.subject}» за ${shortDate(g.date)}?")
            .setPositiveButton("Удалить") { _, _ ->
                val data = Repo.load(this)
                Repo.save(this, data.copy(grades = data.grades.toMutableList().apply { remove(g) }))
                render()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ---------------------------------------------------------------- form helpers

    internal fun subjectField(data: SchoolData, initial: String) = AutoCompleteTextView(this).apply {
        hint = "Предмет"
        setText(initial)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        threshold = 1
        setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, data.subjects))
    }

    internal fun timeField(initial: LocalTime) = pickerField(initial.format(HHMM)) { tv ->
        val t = parseTime(tv.text.toString()) ?: initial
        TimePickerDialog(this, { _, h, m -> tv.text = LocalTime.of(h, m).format(HHMM) }, t.hour, t.minute, true).show()
    }

    internal fun pickerField(initial: String, onClick: (TextView) -> Unit) = TextView(this).apply {
        text = initial
        textSize = 20f
        typeface = CONDENSED_BOLD
        gravity = Gravity.CENTER
        setTextColor(getColor(R.color.chalk))
        setBackgroundResource(R.drawable.chip)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setOnClickListener { onClick(this) }
    }

    internal fun label(text: String) = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 11f
        letterSpacing = 0.1f
        typeface = MEDIUM
        setTextColor(getColor(R.color.dim))
        setPadding(0, dp(14), 0, dp(6))
    }

    internal fun form(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(22), dp(8), dp(22), 0)
        views.forEach { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
    }

    internal fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        internal const val TAB_SCHEDULE = 0
        internal const val TAB_GRADES = 1
        internal const val TAB_HW = 2
        const val EXTRA_TAB = "tab"
        private const val REQ_LOGIN = 7
        internal const val REQ_OTHER = 11
        private const val RECENT_LIMIT = 40
        private const val RECENT_STRIP = 12
        internal val SHORT_DAY_MONTH = DateTimeFormatter.ofPattern("d MMM", Locale("ru"))
        internal val HHMM = DateTimeFormatter.ofPattern("HH:mm")
        internal val DMY = DateTimeFormatter.ofPattern("dd.MM.yyyy")
        private val DAY_LONG = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale("ru"))
        private val LONG_DATE = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale("ru"))
        private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMMM, EEEE", Locale("ru"))
        internal val CONDENSED: Typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        internal val CONDENSED_BOLD: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        internal val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
