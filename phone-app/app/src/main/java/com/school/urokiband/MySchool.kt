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

    /** Session missing or expired: the user has to log in again. [detail]: what came back, for the report. */
    class AuthException(msg: String, val detail: String = msg) : Exception(msg)

    /** The server answered, but not with data. [detail]: privacy-safe description for the report. */
    open class HttpException(msg: String, val detail: String) : IOException(msg)

    /**
     * The login works (the student was found a moment ago) but the diary refused the data request.
     * Not an expired login: logging in again gives the same answer (parent account, region
     * without «Моя школа», ...), so the user must not be sent to the login page in a loop.
     */
    class RefusedException(msg: String, detail: String) : HttpException(msg, detail)

    private const val STUDENT_PATH = "/api/myschool/v2/auth/student"
    private const val DATAMART_PATH = "/api/myschool/v1/datamart"

    private fun roleFile(ctx: Context) = File(ctx.filesDir, "ms_role.txt")

    /** The `role` that last gave data ("student" for a pupil; a parent account needs another). */
    fun savedRole(ctx: Context): String? =
        runCatching { roleFile(ctx).readText().trim() }.getOrNull()?.takeIf { safeRole(it) }

    private fun saveRole(ctx: Context, role: String) = runCatching { roleFile(ctx).writeText(role) }

    private fun childFile(ctx: Context) = File(ctx.filesDir, "ms_child.txt")

    /** The child whose diary last gave data (a parent may see several). Stays on the phone, never in a report. */
    private fun savedChild(ctx: Context): String? =
        runCatching { childFile(ctx).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun saveChild(ctx: Context, id: String) = runCatching { childFile(ctx).writeText(id) }

    /** A new login may be another account: forget which role and child worked. */
    fun forgetRole(ctx: Context) {
        roleFile(ctx).delete()
        childFile(ctx).delete()
    }

    internal fun safeRole(r: String) = r.length in 1..24 && r.all { it in 'a'..'z' || it == '_' }

    /**
     * Roles to ask with, best guess first: the one that worked last time, the one the diary page
     * itself used ([WebCapture]), then the pupil's and the parent's. The site sends
     * `role=student`; for a parent account that finds the child, but datamart answers 403.
     */
    internal fun rolesToTry(saved: String?, seen: String?): List<String> =
        listOfNotNull(saved, seen, "student", "parent").filter { safeRole(it) }.distinct()

    private fun sessionFile(ctx: Context) = File(ctx.filesDir, "ms_session.txt")

    fun isConnected(ctx: Context) = sessionFile(ctx).exists()

    fun saveSession(ctx: Context, cookieHeader: String) = sessionFile(ctx).writeText(cookieHeader)

    fun forget(ctx: Context) {
        sessionFile(ctx).delete()
    }

    fun session(ctx: Context): String? =
        runCatching { sessionFile(ctx).readText() }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun cookies(ctx: Context): String = session(ctx) ?: throw AuthException("нет входа")

    /** Keep the session fresh: apply Set-Cookie headers to the stored cookie string. */
    private fun mergeSetCookies(ctx: Context, headers: List<String>?) {
        if (headers.isNullOrEmpty()) return
        saveSession(ctx, mergeCookies(cookies(ctx), headers))
    }

    /** Cookie header + Set-Cookie lines -> new cookie header; deleted cookies (Max-Age=0, empty) go away. */
    internal fun mergeCookies(header: String, setCookies: List<String>): String {
        val jar = LinkedHashMap<String, String>()
        header.split(";").map { it.trim() }.filter { "=" in it }
            .forEach { jar[it.substringBefore("=")] = it.substringAfter("=") }
        setCookies.forEach { h ->
            val pair = h.substringBefore(";").trim()
            if ("=" !in pair) return@forEach
            val name = pair.substringBefore("=")
            val value = pair.substringAfter("=")
            val deleted = value.isEmpty() || Regex("(?i);\\s*max-age=(0|-\\d+)\\b").containsMatchIn(h)
            if (deleted) jar.remove(name) else jar[name] = value
        }
        return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun http(ctx: Context, method: String, path: String, body: String? = null): String {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false // a redirect means "go log in", never data
            c.connectTimeout = 15_000
            c.readTimeout = 25_000
            c.requestMethod = method
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "Zvonok/${BuildConfig.VERSION_NAME} (Android)")
            // what the diary page itself sends with its requests
            c.setRequestProperty("Origin", BASE)
            c.setRequestProperty("Referer", LOGIN_URL)
            c.setRequestProperty("Cookie", cookies(ctx))
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            mergeSetCookies(ctx, c.headerFields["Set-Cookie"] ?: c.headerFields["set-cookie"])
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = runCatching { stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } }.getOrNull().orEmpty()
            fun detail() = describeResponse(method, path, code, c.contentType, c.getHeaderField("Location"), text)
            if (code == 401 || code == 403 || code in 300..399) throw AuthException("HTTP $code", detail())
            if (code !in 200..299) throw HttpException("сервер ответил $code", detail())
            if (text.trimStart().startsWith("<")) throw AuthException("вместо данных пришла страница входа", detail())
            return text
        } finally {
            c.disconnect()
        }
    }

    /**
     * Does the session work? Throws [AuthException] when no role is accepted (the login is gone).
     * Used by the login screens, so it tries every role: a parent's session is just as valid.
     */
    fun studentId(ctx: Context): String {
        var first: Exception? = null
        for (r in rolesToTry(savedRole(ctx), null)) {
            try {
                return idOf(students(ctx, r))
            } catch (e: Exception) {
                if (first == null || first is AuthException && e !is AuthException) first = e
            }
        }
        throw first ?: AuthException("нет входа")
    }

    private fun students(ctx: Context, role: String): JSONArray {
        val text = http(ctx, "GET", "$STUDENT_PATH?role=$role")
        return runCatching { JSONArray(text) }.getOrElse {
            throw HttpException("ученик: ответ не список", "GET $STUDENT_PATH?role=$role: " + summarizeBody(text))
        }
    }

    /** The child to check a login with (the best of [candidates]). */
    private fun idOf(arr: JSONArray): String {
        if (arr.length() == 0) throw IOException("в «Моей школе» не найден ученик")
        val i = candidates(arr, null).firstOrNull()
            ?: throw HttpException("в ответе нет student_id", "Ученик: " + shapeOf(arr))
        return arr.getJSONObject(i).optString("student_id")
    }

    /**
     * Positions of the children in the order to try. A parent account lists several, and the
     * order changes between calls; the diary gives data only for some (issue #1: the one with
     * `permission_mark=true` and `student_region_active=true`, the other answers 403).
     * So: the child that worked last time, then not switched off, then marks allowed, then the
     * region not marked inactive; otherwise the server's order.
     */
    internal fun candidates(arr: JSONArray, saved: String?): List<Int> =
        (0 until arr.length())
            .filter { arr.optJSONObject(it)?.optString("student_id").orEmpty().isNotBlank() }
            .sortedWith(compareByDescending<Int> { arr.getJSONObject(it).optString("student_id") == saved }
                .thenByDescending { !arr.getJSONObject(it).optBoolean("disabled", false) }
                .thenByDescending { arr.getJSONObject(it).opt("permission_mark") == true }
                .thenByDescending { arr.getJSONObject(it).opt("student_region_active") != false })

    /** One child's yes/no fields: "permission_mark=true, trusted=true". */
    private fun flagsOf(o: JSONObject): String =
        o.keys().asSequence().sorted().filter { o.opt(it) is Boolean }.joinToString(", ") { "$it=${o.opt(it)}" }

    /**
     * "1 шт.; поля: a, b; флаги: trusted=false" without names or ids: only the keys, and the
     * values that are plain yes/no (whether a parent is confirmed, a child switched off, ...).
     */
    internal fun shapeOf(arr: JSONArray): String {
        val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        val keys = all.firstOrNull()?.keys()?.asSequence()?.sorted()?.toList().orEmpty()
        val flags = all.map { flagsOf(it) }.filter { it.isNotEmpty() }
        return "${arr.length()} шт.; поля: " + keys.joinToString(", ").ifEmpty { "нет" } +
            if (flags.isEmpty()) "" else "; флаги: " + flags.joinToString(" | ")
    }

    /**
     * What a failed request got back, with nothing personal: method and path without the query,
     * the code, content type, where a redirect pointed (host and path) and the body's shape.
     */
    internal fun describeResponse(method: String, path: String, code: Int, contentType: String?, location: String?, body: String): String {
        val where = location?.let { l ->
            runCatching { java.net.URI(l).let { u -> ", ведёт на ${u.host ?: ""}${u.path ?: ""}" } }.getOrDefault("")
        }.orEmpty()
        val type = contentType?.substringBefore(";")?.trim()?.ifEmpty { null } ?: "без типа"
        return "$method ${path.substringBefore("?")}: HTTP $code, $type$where; " + summarizeBody(body)
    }

    /** Body shape for the report: HTML or not, JSON keys, and short values of error fields only. */
    internal fun summarizeBody(body: String): String {
        val t = body.trim()
        if (t.isEmpty()) return "тело пустое"
        if (t.startsWith("<")) {
            val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(t)?.groupValues?.get(1)?.trim()?.take(60)
            return "HTML ${t.length} байт" + if (title.isNullOrEmpty()) "" else ", заголовок «$title»"
        }
        val obj = runCatching { JSONObject(t) }.getOrNull()
        if (obj != null) {
            val keys = obj.keys().asSequence().sorted().toList()
            val errors = keys.filter { it.lowercase() in ERROR_KEYS }.mapNotNull { k ->
                obj.opt(k)?.takeIf { it is String || it is Number || it is Boolean }?.let { "$k=${it.toString().take(80)}" }
            }
            return "JSON-объект, поля: " + keys.joinToString(", ").ifEmpty { "нет" } +
                if (errors.isEmpty()) "" else "; " + errors.joinToString("; ")
        }
        val arr = runCatching { JSONArray(t) }.getOrNull()
        if (arr != null) return "JSON-список, ${arr.length()} шт."
        return "текст ${t.length} байт"
    }

    private val ERROR_KEYS = setOf("code", "error", "errorcode", "error_code", "message", "status", "description", "title", "reason")

    fun interval(d: LocalDate) =
        "${d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}${d.get(IsoFields.WEEK_BASED_YEAR)}"

    /**
     * Lessons for the last 10 weeks + next week (dated schedule, changes, absences),
     * marks for the last 10 weeks, homework for this and next week.
     */
    fun fetch(ctx: Context, today: LocalDate = LocalDate.now()): Fetched {
        val notes = mutableListOf<String>()
        var auth: AuthException? = null
        var refused: RefusedException? = null
        var other: Exception? = null
        for (r in rolesToTry(savedRole(ctx), WebCapture.role(ctx))) {
            val who = try {
                students(ctx, r)
            } catch (e: AuthException) {
                auth = auth ?: e; notes += "role=$r: ${e.detail}"; continue
            } catch (e: IOException) {
                other = other ?: e; notes += "role=$r: " + ((e as? HttpException)?.detail ?: e.message); continue
            }
            val kids = candidates(who, savedChild(ctx))
            if (kids.isEmpty()) {
                val e = if (who.length() == 0) IOException("в «Моей школе» не найден ученик")
                else HttpException("в ответе нет student_id", "Ученик: " + shapeOf(who))
                other = other ?: e; notes += "role=$r: ${e.message}; ученик: ${shapeOf(who)}"; continue
            }
            // a refusal for one child is not a refusal for the next (at most 3, to go easy on the server)
            for (i in kids.take(3)) {
                val child = who.getJSONObject(i)
                val which = if (who.length() > 1) ", ребёнок ${i + 1} из ${who.length()} (${flagsOf(child)})" else ""
                try {
                    val f = datamart(ctx, child.optString("student_id"), who, today)
                    saveRole(ctx, r)
                    saveChild(ctx, child.optString("student_id"))
                    val before = if (notes.isEmpty()) "" else "\nДо этого не вышло:\n" + notes.joinToString("\n")
                    return f.copy(report = "Роль: $r$which$before\n${f.report}")
                } catch (e: RefusedException) {
                    refused = refused ?: e; notes += "role=$r$which: ${e.detail}"
                }
            }
        }
        val all = notes.joinToString("\n")
        // some role found the student: the login works, the diary just would not give data
        refused?.let { throw RefusedException(it.message.orEmpty(), all) }
        other?.let { throw if (it is HttpException) HttpException(it.message.orEmpty(), all) else it }
        throw auth?.let { AuthException(it.message.orEmpty(), all) } ?: AuthException("нет входа")
    }

    private fun datamart(ctx: Context, sid: String, who: JSONArray, today: LocalDate): Fetched {
        val q = JSONArray()
        fun add(type: String, d: LocalDate) =
            q.put(JSONObject().put("interval_id", interval(d)).put("obj_type", type).put("student_id", sid))
        for (w in -9L..1L) add("student_lessons", today.plusWeeks(w))
        // marks for the whole school year so far (terms need them), at least 10 weeks
        for (w in 0L until marksWeeks(today)) add("student_marks", today.minusWeeks(w))
        add("student_homeworks_materials", today)
        add("student_homeworks_materials", today.plusWeeks(1))
        val student = "Ученик: " + shapeOf(who) + "; запросов: ${q.length()}"
        // the student request just worked with these cookies, so a refusal here is not an expired login
        val text = try {
            http(ctx, "POST", DATAMART_PATH, q.toString())
        } catch (e: AuthException) {
            throw RefusedException("дневник не отдал данные, ${e.message}", e.detail + "\n" + student)
        } catch (e: HttpException) {
            throw HttpException(e.message.orEmpty(), e.detail + "\n" + student)
        }
        val resp = runCatching { JSONArray(text) }.getOrElse {
            throw HttpException("дневник ответил не списком", "POST $DATAMART_PATH: " + summarizeBody(text) + "\n" + student)
        }
        return parseDatamart(resp, today)
    }

    /** Weeks since 1 September (10..40). */
    fun marksWeeks(today: LocalDate): Long {
        val y = if (today.monthValue >= 8) today.year else today.year - 1
        val start = LocalDate.of(y, 9, 1)
        return (java.time.temporal.ChronoUnit.WEEKS.between(start, today) + 1).coerceIn(10, 40)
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
        /** (subject, ISO date) of tests found in lesson topics and homework. */
        val tests: List<Pair<String, String>> = emptyList(),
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
        val tests = LinkedHashSet<Pair<String, String>>()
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
                        if (looksLikeTest(text)) tests += subject to due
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
                    // the lesson topic often says "Контрольная работа №2": only used as a flag, never stored
                    if (looksLikeTest(pick(o, "lesson_theme", "theme", "topic", "lesson_topic", "theme_name", "control_form")))
                        tests += subject to st.toLocalDate().toString()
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
        report.append("ДЗ: ${homework.size}, пропусков: ${absences.values.sum()} (уроков с полем пропуска: $withSkipField), контрольных: ${tests.size}\n")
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
            tests = tests.toList(),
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
    private fun failFile(ctx: Context) = File(ctx.filesDir, "ms_report_fail.txt")

    /** A successful load: its report replaces the last failure. */
    fun write(ctx: Context, text: String) = runCatching { file(ctx).writeText(text); failFile(ctx).delete() }

    /** A failed load: kept apart, so the last good report (the data's shape) is not lost. */
    fun fail(ctx: Context, what: String, detail: String) = runCatching {
        failFile(ctx).writeText("Звонок ${BuildConfig.VERSION_NAME}, ${LocalDateTime.now().withNano(0)}\nЗагрузка не удалась: $what\n$detail")
    }

    fun read(ctx: Context): String {
        val fail = runCatching { failFile(ctx).readText() }.getOrNull()
        val ok = runCatching { file(ctx).readText() }.getOrNull()
        return when {
            fail != null && ok != null -> "$fail\n\nПоследняя удачная загрузка:\n$ok"
            fail != null -> "$fail\n\nУдачных загрузок ещё не было"
            else -> ok ?: "Отчёта пока нет"
        }
    }
}

/** Last sync result, in a file so both processes see it. */
object SchoolStatus {
    /** [REFUSED]: logged in, but the diary does not give this account its data (see [MySchool.RefusedException]). */
    enum class State { NONE, SYNCING, OK, AUTH, REFUSED, ERROR }

    private fun file(ctx: Context) = File(ctx.filesDir, "ms_status.txt")

    fun write(ctx: Context, s: State, detail: String = "") = runCatching {
        file(ctx).writeText("${s.name}\n${System.currentTimeMillis()}\n$detail")
    }

    fun state(ctx: Context): Pair<State, Long> {
        val p = runCatching { file(ctx).readText().split("\n", limit = 3) }.getOrNull()
        val s = p?.getOrNull(0)?.let { runCatching { State.valueOf(it) }.getOrNull() } ?: State.NONE
        return s to (p?.getOrNull(1)?.toLongOrNull() ?: 0L)
    }

    private fun noticeFile(ctx: Context) = File(ctx.filesDir, "ms_auth_notice.txt")

    /** True when the "log in again" notice has not been shown since the last successful sync. */
    fun authNoticeDue(ctx: Context) = !noticeFile(ctx).exists()
    fun markAuthNotice(ctx: Context) = runCatching { noticeFile(ctx).writeText("1") }
    fun clearAuthNotice(ctx: Context) = noticeFile(ctx).delete()

    fun line(ctx: Context): String {
        if (!MySchool.isConnected(ctx)) return "Моя школа: подключить дневник"
        val p = runCatching { file(ctx).readText().split("\n", limit = 3) }.getOrNull()
        val (s, at) = state(ctx)
        val time = if (at > 0) java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale("ru")).format(at) else ""
        return when (s) {
            State.NONE -> "Моя школа: подключено, нажми чтобы обновить"
            State.SYNCING -> "Моя школа: обновляю…"
            State.OK -> if (p?.getOrNull(2) == "L=0")
                "Моя школа: оценки обновлены $time, но расписание не пришло. Зажми строку и выбери «Отчёт»"
            else "Моя школа: обновлено $time · нажми чтобы обновить"
            State.AUTH -> "Моя школа: вход устарел, нажми чтобы войти снова"
            State.REFUSED -> "Моя школа: вход есть, но дневник не отдал данные (${p?.getOrNull(2).orEmpty()}). " +
                "Зажми строку, выбери «Отчёт» и пришли его"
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
            SchoolReport.write(ctx, "Звонок ${BuildConfig.VERSION_NAME}, ${LocalDateTime.now().withNano(0)}\n${f.report}")
            val data = Repo.load(ctx, fresh = true)
            if (f.grades.isNotEmpty()) GradeInbox.record(ctx, data.grades, f.grades, data)
            // Holidays / start of term come back empty: keep what we had rather than wipe it.
            val today = java.time.LocalDate.now()
            val fresh = data.copy(
                days = f.days.ifEmpty { data.days },
                grades = f.grades.ifEmpty { data.grades },
                dated = if (f.hasLessons) f.dated else data.dated,
                datedFrom = if (f.hasLessons) f.datedFrom else data.datedFrom,
                datedTo = if (f.hasLessons) f.datedTo else data.datedTo,
                homework = if (f.hasHomework) mergeHomework(data.homework, f.homework, today) else data.homework,
                absences = if (f.hasLessons) f.absences else data.absences,
                tests = if (f.hasLessons || f.hasHomework) f.tests else data.tests,
            )
            if (Settings.changeAlerts(ctx)) scheduleChanges(data, fresh, LocalDateTime.now())
                .forEach { (title, text) -> Notices.add(ctx, title, text) }
            Repo.save(ctx, fresh)
            SchoolStatus.write(ctx, SchoolStatus.State.OK, "L=${f.days.values.sumOf { it.size }}")
            SchoolStatus.clearAuthNotice(ctx)
            ReloginState.clear(ctx)
            SessionClock.schedule(ctx)
            AfterLesson.schedule(ctx)
            true
        } catch (e: MySchool.RefusedException) {
            SchoolStatus.write(ctx, SchoolStatus.State.REFUSED, e.message.orEmpty().substringAfterLast(", "))
            SchoolReport.fail(ctx, e.message.orEmpty(), e.detail)
            // A fresh session might still help (if the student check passes on an old one):
            // one quiet attempt, it syncs again after. Never the "log in again" notice: it loops.
            if (!ReloginState.tried(ctx)) ReloginJob.start(ctx)
            false
        } catch (e: MySchool.AuthException) {
            SchoolStatus.write(ctx, SchoolStatus.State.AUTH, e.message.orEmpty())
            SchoolReport.fail(ctx, "вход устарел, ${e.message}", e.detail)
            SessionLog.expired(ctx)
            if (!ReloginState.tried(ctx)) {
                // first try to get a new session quietly (main process); it syncs again after
                ReloginJob.start(ctx)
            } else if (SchoolStatus.authNoticeDue(ctx)) {
                // say it once (on the phone, where the login happens, and on the watch)
                SchoolStatus.markAuthNotice(ctx)
                val title = "Войди в «Мою школу» снова"
                val text = "Вход на Госуслугах устарел, дневник не обновляется"
                PhoneNotify.show(ctx, title, text, channel = PhoneNotify.CHANNEL_SCHOOL, login = true)
                Notices.add(ctx, title, text)
            }
            false
        } catch (e: Throwable) {
            SchoolStatus.write(ctx, SchoolStatus.State.ERROR, e.message ?: e.javaClass.simpleName)
            SchoolReport.fail(ctx, e.message ?: e.javaClass.simpleName,
                (e as? MySchool.HttpException)?.detail ?: e.javaClass.simpleName)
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
        val kind = params.extras.getString(EXTRA_KIND) ?: KIND_SYNC
        if (kind != KIND_SYNC) {
            val finish = { runCatching { jobFinished(params, false) }; Unit }
            val data = Repo.load(this, fresh = true)
            val now = LocalDateTime.now().plusSeconds(30)
            val msg = runCatching {
                when (kind) {
                    KIND_BREAK -> breakText(data, now)
                    KIND_PREBELL -> preBellText(data, now.minusSeconds(30))
                    KIND_EVENING -> eveningReminder(data, now)
                    KIND_WEEKLY -> weeklySummary(data, now)
                    else -> null
                }
            }.getOrNull() ?: run { finish(); return true }
            // the evening and weekly notes are worth a phone notification when the watch is away
            BandSync.notifyWatch(this, msg.first, msg.second, phoneFallback = kind == KIND_EVENING || kind == KIND_WEEKLY, done = finish)
            return true
        }
        thread(name = "school-sync") {
            try {
                // a failed sync may still have something to say (e.g. "log in again")
                if (SchoolSync.run(this) || Notices.peek(this).isNotEmpty()) BandSync.sync(this, interactive = false)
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
        const val EXTRA_KIND = "kind"
        const val KIND_SYNC = "sync"
        const val KIND_BREAK = "break"
        const val KIND_PREBELL = "prebell"
        const val KIND_EVENING = "evening"
        const val KIND_WEEKLY = "weekly"
        private val IDS = mapOf(KIND_SYNC to ID_NOW, KIND_BREAK to 4209, KIND_PREBELL to 4210, KIND_EVENING to 4211, KIND_WEEKLY to 4212)

        /**
         * Do it right now: refresh the diary (1 and 5 minutes after a lesson) or announce the
         * break on the watch. Expedited where Android allows it.
         */
        fun runNow(ctx: Context, kind: String = KIND_SYNC) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            val extras = android.os.PersistableBundle().apply { putString(EXTRA_KIND, kind) }
            fun builder() = JobInfo.Builder(IDS[kind] ?: ID_NOW, ComponentName(ctx, SyncJob::class.java))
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
