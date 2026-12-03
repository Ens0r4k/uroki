package com.school.urokiband

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.IsoFields
import kotlin.concurrent.thread

/**
 * Federal "Моя школа" through Госуслуги (unofficial, same API as OpenSchool-Bridge):
 *  GET  https://www.gosuslugi.ru/api/myschool/v2/auth/student?role=student
 *  POST https://www.gosuslugi.ru/api/myschool/v1/datamart  [{interval_id, obj_type, student_id}]
 * The session is the Госуслуги cookies captured after the user logs in inside LoginActivity.
 * The password is never seen or stored by this app.
 */
object MySchool {
    const val BASE = "https://www.gosuslugi.ru"
    const val LOGIN_URL = "$BASE/school/feed"

    /** Session missing or expired: the user has to log in again. */
    class AuthException(msg: String) : Exception(msg)

    private fun sessionFile(ctx: Context) = File(ctx.filesDir, "ms_session.txt")

    fun isConnected(ctx: Context) = sessionFile(ctx).exists()

    fun saveSession(ctx: Context, cookieHeader: String) = sessionFile(ctx).writeText(cookieHeader)

    fun forget(ctx: Context) {
        sessionFile(ctx).delete()
    }

    private fun cookies(ctx: Context): String =
        runCatching { sessionFile(ctx).readText() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: throw AuthException("нет входа")

    /** Keep the session fresh: apply Set-Cookie headers to the stored cookie string. */
    private fun mergeSetCookies(ctx: Context, headers: List<String>?) {
        if (headers.isNullOrEmpty()) return
        val jar = LinkedHashMap<String, String>()
        cookies(ctx).split(";").map { it.trim() }.filter { "=" in it }
            .forEach { jar[it.substringBefore("=")] = it.substringAfter("=") }
        headers.forEach { h ->
            val pair = h.substringBefore(";").trim()
            if ("=" in pair) jar[pair.substringBefore("=")] = pair.substringAfter("=")
        }
        saveSession(ctx, jar.entries.joinToString("; ") { "${it.key}=${it.value}" })
    }

    private fun http(ctx: Context, method: String, path: String, body: String? = null): String {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false // a redirect means "go log in", never data
            c.connectTimeout = 15_000
            c.readTimeout = 25_000
            c.requestMethod = method
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "Uroki/${BuildConfig.VERSION_NAME} (Android)")
            c.setRequestProperty("Cookie", cookies(ctx))
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            mergeSetCookies(ctx, c.headerFields["Set-Cookie"] ?: c.headerFields["set-cookie"])
            if (code == 401 || code == 403 || code in 300..399) throw AuthException("HTTP $code")
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("сервер ответил $code")
            if (text.trimStart().startsWith("<")) throw AuthException("вместо данных пришла страница входа")
            return text
        } finally {
            c.disconnect()
        }
    }

    /** Throws [AuthException] when the session is not valid. */
    fun studentId(ctx: Context): String {
        val arr = JSONArray(http(ctx, "GET", "/api/myschool/v2/auth/student?role=student"))
        if (arr.length() == 0) throw IOException("в «Моей школе» не найден ученик")
        return arr.getJSONObject(0).optString("student_id").ifBlank {
            throw IOException("в ответе нет student_id")
        }
    }

    fun interval(d: LocalDate) =
        "${d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}${d.get(IsoFields.WEEK_BASED_YEAR)}"

    /**
     * Lessons for the last 10 weeks + next week (dated schedule, changes, absences),
     * marks for the last 10 weeks, homework for this and next week.
     */
    fun fetch(ctx: Context, today: LocalDate = LocalDate.now()): Fetched {
        val sid = studentId(ctx)
        val q = JSONArray()
        fun add(type: String, d: LocalDate) =
            q.put(JSONObject().put("interval_id", interval(d)).put("obj_type", type).put("student_id", sid))
        for (w in -9L..1L) add("student_lessons", today.plusWeeks(w))
        for (w in 0L until 10L) add("student_marks", today.minusWeeks(w))
        add("student_homeworks_materials", today)
        add("student_homeworks_materials", today.plusWeeks(1))
        val resp = JSONArray(http(ctx, "POST", "/api/myschool/v1/datamart", q.toString()))
        return parseDatamart(resp, today)
    }

    /** [report] is a short, privacy-safe description of what came back (for diagnosis). */
    data class Fetched(
        val days: Map<Int, List<Lesson>>,
        val grades: List<Grade>,
        val report: String = "",
        val dated: Map<String, List<Lesson>> = emptyMap(),
        val datedFrom: String = "",
        val datedTo: String = "",
        val homework: List<Homework> = emptyList(),
        val absences: Map<String, Int> = emptyMap(),
        /** false when the diary sent no lesson blocks at all (then keep the old dated schedule) */
        val hasLessons: Boolean = days.isNotEmpty(),
        val hasHomework: Boolean = false,
    )

    private val DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val DT_NO_SEC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val HHMM = DateTimeFormatter.ofPattern("HH:mm")

    private fun pick(o: JSONObject, vararg keys: String): String {
        for (k in keys) {
            val v = o.optString(k).trim()
            if (v.isNotEmpty() && v != "null") return v
        }
        return ""
    }

    /** "2026-12-03 08:30:00.0", "2026-12-03T08:30:00+03:00", "...Z", "2026-12-03 08:30", epoch s/ms. */
    fun dateTime(raw: String): LocalDateTime? {
        val t = raw.trim()
        if (t.isEmpty() || t == "null") return null
        t.toLongOrNull()?.let { n ->
            val ms = if (n < 100_000_000_000L) n * 1000 else n
            return Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime()
        }
        runCatching {
            return OffsetDateTime.parse(t.replace(' ', 'T'))
                .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
        }
        val core = t.replace('T', ' ').substringBefore('.').take(19)
        runCatching { return LocalDateTime.parse(core, DT) }
        runCatching { return LocalDateTime.parse(core.take(16), DT_NO_SEC) }
        return null
    }

    private val START_DT = arrayOf("start_datetime", "start_date_time", "begin_datetime", "starts_at", "start_at", "datetime_from", "start")
    private val END_DT = arrayOf("end_datetime", "end_date_time", "finish_datetime", "ends_at", "end_at", "datetime_to", "end")
    private val DATE = arrayOf("lesson_date", "date", "day", "schedule_date")
    private val START_T = arrayOf("start_time", "begin_time", "time_start", "time_from")
    private val END_T = arrayOf("end_time", "finish_time", "time_end", "time_to")

    /** A full date-time field, or a date field + a time field. */
    private fun moment(o: JSONObject, dtKeys: Array<String>, timeKeys: Array<String>): LocalDateTime? {
        dateTime(pick(o, *dtKeys))?.let { return it }
        val d = runCatching { LocalDate.parse(pick(o, *DATE).take(10)) }.getOrNull() ?: return null
        val tm = parseTime(pick(o, *timeKeys).take(5)) ?: return null
        return d.atTime(tm)
    }

    // Keys whose values may go into the report: never names of people, ids or comments.
    private val SAFE = Regex("date|time|start|end|begin|finish|room|cabinet|subject|type|from|to", RegexOption.IGNORE_CASE)
    private val PERSONAL = Regex("name|first|last|patronymic|teacher|comment|id$|oid|theme|description", RegexOption.IGNORE_CASE)

    private fun describe(o: JSONObject): String {
        val keys = o.keys().asSequence().toList()
        val shown = keys.filter { SAFE.containsMatchIn(it) && (!PERSONAL.containsMatchIn(it) || it == "subject_name") }
            .joinToString(", ") { "$it=${o.optString(it).take(32)}" }
        return "поля: ${keys.joinToString(",")}\nпример: $shown"
    }

    /** "2026-12-03", "2026-12-03 00:00:00", "03.12.2026" -> "2026-12-03". */
    fun isoDate(raw: String): String {
        val t = raw.trim()
        Regex("""^(\d{2})\.(\d{2})\.(\d{4})""").find(t)?.let { m ->
            val (d, mo, y) = m.destructured
            return "$y-$mo-$d"
        }
        return t.take(10)
    }

    /** Pure: datamart response -> weekly template + grades. Unit-tested. */
    fun parseDatamart(resp: JSONArray, today: LocalDate): Fetched {
        val lessons = mutableListOf<Pair<LocalDate, Lesson>>()
        val absences = mutableMapOf<String, Int>()
        var withSkipField = 0
        val homework = mutableListOf<Homework>()
        val seenHw = HashSet<String>()
        var hwBlocks = 0
        var lessonBlocks = 0
        val grades = mutableListOf<Grade>()
        val seenMarks = HashSet<String>()
        val seenLessons = HashSet<String>()
        val report = StringBuilder()
        var lessonSample: JSONObject? = null
        var markSample: JSONObject? = null
        var skipped = 0
        var skippedMarks = 0
        for (i in 0 until resp.length()) {
            val block = resp.optJSONObject(i) ?: continue
            val type = block.optString("obj_type")
            val items = block.optJSONArray("data")
            report.append("$type ${block.optString("interval_id")}: ${items?.length() ?: "нет data"}\n")
            if (items == null) continue
            if (type.contains("lesson", true)) lessonBlocks++
            when {
                type.contains("homework", true) -> {
                    hwBlocks++
                    for (j in 0 until items.length()) {
                        val o = items.optJSONObject(j) ?: continue
                        val subject = pick(o, "subject_name", "subject")
                        val text = pick(o, "description", "text", "homework", "title").replace(Regex("\\s+"), " ")
                        val due = isoDate(pick(o, "plan_ready_date", "ready_date", "due_date", "date_to", "date"))
                        if (subject.isEmpty() || text.isEmpty() || due.isEmpty()) continue
                        if (!seenHw.add(pick(o, "homeworks_id", "id") + "|$subject|$due|$text")) continue
                        homework += Homework(subject, text, due)
                    }
                }
                type.contains("lesson", true) || type.contains("schedule", true) -> for (j in 0 until items.length()) {
                    val o = items.optJSONObject(j) ?: continue
                    if (lessonSample == null) lessonSample = o
                    val st = moment(o, START_DT, START_T)
                    val subject = pick(o, "subject_name", "subject", "discipline_name", "subject_title")
                    if (st == null || subject.isEmpty()) {
                        skipped++; continue
                    }
                    val en = moment(o, END_DT, END_T)?.takeIf { it.isAfter(st) } ?: st.plusMinutes(45)
                    val key = pick(o, "lesson_id", "id", "schedule_item_id").ifBlank { "$subject$st" }
                    if (!seenLessons.add(key)) continue
                    val room = pick(o, "room", "room_name", "room_number", "cabinet", "place")
                        .let { if (it == "-") "" else it }
                    lessons += st.toLocalDate() to Lesson(subject, room, st.format(HHMM), en.format(HHMM))
                    // a missed lesson carries a skipping record
                    val skip = pick(o, "skipping_id", "absence_id", "skipping", "absence_reason_id")
                    if (o.has("skipping_id") || o.has("absence_id")) withSkipField++
                    if (skip.isNotEmpty() && skip != "0" && skip != "false" && !st.toLocalDate().isAfter(today)) {
                        absences[subject] = (absences[subject] ?: 0) + 1
                    }
                }
                type.contains("mark", true) -> for (j in 0 until items.length()) {
                    val o = items.optJSONObject(j) ?: continue
                    val subject = pick(o, "subject_name", "subject", "discipline_name")
                    val date = isoDate(pick(o, "mark_date", "date", "lesson_date"))
                    // a double mark ("3/2") comes as value1 + value2; other shapes use other names
                    var values = listOf("mark_value1", "mark_value2").map { pick(o, it) }.filter { it.isNotEmpty() }
                    if (values.isEmpty()) values = listOf(pick(o, "mark_value", "value", "mark", "grade", "mark_name"))
                        .filter { it.isNotEmpty() }
                    if (subject.isEmpty() || values.isEmpty()) {
                        skippedMarks++
                        if (markSample == null) markSample = o
                        continue
                    }
                    // the same mark comes once per week it falls in: dedupe on what it IS, not only its id,
                    // so two different marks that happen to share an id are both kept
                    val key = pick(o, "marks_id", "mark_id", "id") + "|$subject|$date|" + values.joinToString("/")
                    if (!seenMarks.add(key)) continue
                    values.forEach { grades += Grade(subject, it, date) }
                }
            }
        }
        // Real lessons are per date; the app thinks in weekdays. For every weekday take the
        // nearest upcoming date that has lessons (or, if none, the most recent one).
        val byDate = lessons.groupBy({ it.first }, { it.second })
        val days = (1..7).mapNotNull { dow ->
            val dates = byDate.keys.filter { it.dayOfWeek.value == dow }
            val pick = dates.filter { !it.isBefore(today) }.minOrNull() ?: dates.maxOrNull() ?: return@mapNotNull null
            dow to byDate.getValue(pick).sortedBy { it.startTime }
        }.toMap()
        // ---- the real schedule by date around today, with changes against the same day last week
        val from = today.with(java.time.DayOfWeek.MONDAY).minusWeeks(1)
        val to = today.with(java.time.DayOfWeek.SUNDAY).plusWeeks(1)
        val dated = byDate.filterKeys { !it.isBefore(from.minusWeeks(1)) && !it.isAfter(to) }
        val datedOut = mutableMapOf<String, List<Lesson>>()
        var d = from
        while (!d.isAfter(to)) {
            val now = dated[d].orEmpty().sortedBy { it.startTime }
            val before = dated[d.minusWeeks(1)].orEmpty()
            datedOut[d.toString()] = if (now.isEmpty() || before.isEmpty()) now else markChanges(now, before)
            d = d.plusDays(1)
        }
        val datedFinal = datedOut.filterValues { it.isNotEmpty() }

        report.append("уроков разобрано: ${lessons.size}, пропущено: $skipped, оценок: ${grades.size}, пропущено оценок: $skippedMarks\n")
        report.append("ДЗ: ${homework.size}, пропусков: ${absences.values.sum()} (уроков с полем пропуска: $withSkipField)\n")
        // marks of the last week, so a "missing" one can be checked against the diary
        val week = today.minusDays(7).toString()
        val recent = grades.filter { it.date >= week }.sortedByDescending { it.date }
        report.append("оценки за 7 дней: " + recent.joinToString(", ") { "${shortDate(it.date)} ${it.subject.take(4)} ${it.value}" }.ifEmpty { "нет" } + "\n")
        lessonSample?.let { report.append("урок: " + describe(it) + "\n") }
        markSample?.let { report.append("пропущенная оценка: " + describe(it) + "\n") }
        return Fetched(
            days, grades.sortedByDescending { it.date }, report.toString(),
            datedFinal, from.toString(), to.toString(), homework.sortedBy { it.due }, absences,
            hasLessons = lessonBlocks > 0 && lessons.isNotEmpty(), hasHomework = hwBlocks > 0,
        )
    }

    /**
     * Compare a day with the same weekday a week earlier, lesson by lesson (by start time):
     * a different subject -> note "вместо: …"; a lesson that was there and is gone -> a cancelled entry.
     * Only a hint (schedules may alternate weekly), so the wording stays neutral.
     */
    fun markChanges(now: List<Lesson>, before: List<Lesson>): List<Lesson> {
        val prevAt = before.associateBy { it.start }
        val marked = now.map { l ->
            val was = prevAt[l.start]
            if (was != null && was.subject != l.subject) l.copy(note = "вместо: ${was.subject}") else l
        }
        val nowStarts = now.map { it.start }.toSet()
        val gone = before.filter { it.start !in nowStarts && it.startTime < now.last().endTime }
            .map { it.copy(note = Lesson.CANCELLED) }
        return (marked + gone).sortedBy { it.startTime }
    }
}

/** Privacy-safe description of the last download, so the user can send it for diagnosis. */
object SchoolReport {
    private fun file(ctx: Context) = File(ctx.filesDir, "ms_report.txt")
    fun write(ctx: Context, text: String) = runCatching { file(ctx).writeText(text) }
    fun read(ctx: Context): String = runCatching { file(ctx).readText() }.getOrDefault("Отчёта пока нет")
}

/** Last sync result, in a file so both processes see it. */
object SchoolStatus {
    enum class State { NONE, SYNCING, OK, AUTH, ERROR }

    private fun file(ctx: Context) = File(ctx.filesDir, "ms_status.txt")

    fun write(ctx: Context, s: State, detail: String = "") = runCatching {
        file(ctx).writeText("${s.name}\n${System.currentTimeMillis()}\n$detail")
    }

    fun state(ctx: Context): Pair<State, Long> {
        val p = runCatching { file(ctx).readText().split("\n", limit = 3) }.getOrNull()
        val s = p?.getOrNull(0)?.let { runCatching { State.valueOf(it) }.getOrNull() } ?: State.NONE
        return s to (p?.getOrNull(1)?.toLongOrNull() ?: 0L)
    }

    fun line(ctx: Context): String {
        if (!MySchool.isConnected(ctx)) return "Моя школа: подключить дневник"
        val p = runCatching { file(ctx).readText().split("\n", limit = 3) }.getOrNull()
        val (s, at) = state(ctx)
        val time = if (at > 0) java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale("ru")).format(at) else ""
        return when (s) {
            State.NONE -> "Моя школа: подключено, нажми чтобы обновить"
            State.SYNCING -> "Моя школа: обновляю…"
            State.OK -> if (p?.getOrNull(2) == "L=0")
                "Моя школа: оценки обновлены $time, но расписание не пришло. Зажми строку → «Отчёт»"
            else "Моя школа: обновлено $time · нажми чтобы обновить"
            State.AUTH -> "Моя школа: вход устарел, нажми чтобы войти снова"
            State.ERROR -> "Моя школа: ошибка ($time): ${p?.getOrNull(2).orEmpty()}"
        }
    }
}

object SchoolSync {
    /** Blocking: call off the main thread. Returns true when new data was saved. */
    fun run(ctx: Context): Boolean {
        if (!MySchool.isConnected(ctx)) return false
        SchoolStatus.write(ctx, SchoolStatus.State.SYNCING)
        return try {
            val f = MySchool.fetch(ctx)
            SchoolReport.write(ctx, "Уроки ${BuildConfig.VERSION_NAME}, ${LocalDateTime.now().withNano(0)}\n${f.report}")
            val data = Repo.load(ctx, fresh = true)
            if (f.grades.isNotEmpty()) GradeInbox.record(ctx, data.grades, f.grades)
            // Holidays / start of term come back empty: keep what we had rather than wipe it.
            Repo.save(ctx, data.copy(
                days = f.days.ifEmpty { data.days },
                grades = f.grades.ifEmpty { data.grades },
                dated = if (f.hasLessons) f.dated else data.dated,
                datedFrom = if (f.hasLessons) f.datedFrom else data.datedFrom,
                datedTo = if (f.hasLessons) f.datedTo else data.datedTo,
                homework = if (f.hasHomework) f.homework else data.homework,
                absences = if (f.hasLessons) f.absences else data.absences,
            ))
            SchoolStatus.write(ctx, SchoolStatus.State.OK, "L=${f.days.values.sumOf { it.size }}")
            AfterLesson.schedule(ctx)
            true
        } catch (e: MySchool.AuthException) {
            SchoolStatus.write(ctx, SchoolStatus.State.AUTH, e.message.orEmpty())
            false
        } catch (e: Throwable) {
            SchoolStatus.write(ctx, SchoolStatus.State.ERROR, e.message ?: e.javaClass.simpleName)
            CrashLog.save(ctx, "school sync", e)
            false
        }
    }
}

/**
 * Background refresh every ~2 hours when online. Runs in the ":band" process so it can
 * hand fresh data straight to the band; it never touches WebView/CookieManager there.
 */
class SyncJob : JobService() {
    override fun onCreate() {
        super.onCreate()
        installQuietCrashHandler(this) // never pop "app has stopped" from the background
    }

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.extras.getString(EXTRA_KIND) == KIND_BREAK) {
            BandSync.notifyBreak(this) { runCatching { jobFinished(params, false) } }
            return true
        }
        thread(name = "school-sync") {
            try {
                if (SchoolSync.run(this)) BandSync.sync(this, interactive = false)
                // give the band message a moment to go out before the process may be cached
                Thread.sleep(5_000)
            } catch (e: Throwable) {
                CrashLog.save(this, "background sync", e)
            }
            runCatching { jobFinished(params, false) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val ID = 4207

        fun schedule(ctx: Context) {
            runCatching { scheduleUnsafe(ctx) }.onFailure { CrashLog.save(ctx, "job schedule", it) }
        }

        private fun scheduleUnsafe(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(ID) != null) return
            js.schedule(
                JobInfo.Builder(ID, ComponentName(ctx, SyncJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(2 * 60 * 60 * 1000L)
                    .setPersisted(true)
                    .build()
            )
        }

        fun cancel(ctx: Context) {
            ctx.getSystemService(JobScheduler::class.java)?.cancel(ID)
        }

        private const val ID_NOW = 4208
        private const val ID_BREAK = 4209
        const val EXTRA_KIND = "kind"
        const val KIND_SYNC = "sync"
        const val KIND_BREAK = "break"

        /**
         * Do it right now: refresh the diary (1 and 5 minutes after a lesson) or announce the
         * break on the watch. Expedited where Android allows it.
         */
        fun runNow(ctx: Context, kind: String = KIND_SYNC) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            val extras = android.os.PersistableBundle().apply { putString(EXTRA_KIND, kind) }
            fun builder() = JobInfo.Builder(if (kind == KIND_BREAK) ID_BREAK else ID_NOW, ComponentName(ctx, SyncJob::class.java))
                .setExtras(extras)
                .apply { if (kind == KIND_SYNC) setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY) }
            val expedited = Build.VERSION.SDK_INT >= 31 &&
                runCatching { js.schedule(builder().setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS }
                    .getOrDefault(false)
            if (!expedited) runCatching { js.schedule(builder().build()) }
                .onFailure { CrashLog.save(ctx, "job now", it) }
        }
    }
}
