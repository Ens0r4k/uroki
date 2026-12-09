package com.school.urokiband

import android.content.Context
import java.io.File
import java.net.URI

/**
 * What the real diary page asks the server, seen from the login WebViews
 * (`shouldInterceptRequest`): the path, the query's names (and its `role`), the header names.
 * A parent account is served differently from a pupil's and nobody has written down how;
 * this shows it in the report, and the `role` the page uses is tried by [MySchool.fetch].
 *
 * Nothing personal is kept: digits in paths become `#`, and a value (query or header) is kept
 * only when it is short and has no digits, so no ids, tokens or cookies.
 * Recording happens in the main process (WebView); [role] is read from ":band" too.
 */
object WebCapture {
    private fun file(ctx: Context) = File(ctx.filesDir, "ms_web_requests.txt")
    private fun roleFile(ctx: Context) = File(ctx.filesDir, "ms_web_role.txt")
    private const val KEEP = 20

    /** Last time (ms) the page asked for diary data, in this process: the login waits for it. */
    @Volatile var lastDataAt = 0L
        private set

    /** The `role` the diary page used when it asked who the student is. */
    fun role(ctx: Context): String? =
        runCatching { roleFile(ctx).readText().trim() }.getOrNull()?.takeIf { MySchool.safeRole(it) }

    /** A new manual login: start from what this page does now. */
    fun clear(ctx: Context) {
        file(ctx).delete()
        roleFile(ctx).delete()
        lastDataAt = 0L
    }

    /** From `shouldInterceptRequest` (a WebView thread). Never throws. */
    @Synchronized
    fun record(ctx: Context, method: String?, url: String?, headers: Map<String, String>?) {
        runCatching {
            val u = URI(url ?: return)
            if (!isDiaryApi(u)) return
            val path = u.rawPath.orEmpty()
            if (path.endsWith("/datamart") || "/myschool/" in path && method == "POST") lastDataAt = System.currentTimeMillis()
            if (path.endsWith("/auth/student")) {
                query(u)["role"]?.takeIf { MySchool.safeRole(it) }?.let { roleFile(ctx).writeText(it) }
            }
            val line = describe(method.orEmpty(), u, headers.orEmpty())
            val f = file(ctx)
            val old = runCatching { f.readLines() }.getOrDefault(emptyList())
            if (line in old) return
            f.writeText((old + line).takeLast(KEEP).joinToString("\n"))
        }
    }

    internal fun isDiaryApi(u: URI) = u.host.orEmpty().let { it == "gosuslugi.ru" || it.endsWith(".gosuslugi.ru") } &&
        u.rawPath.orEmpty().let { "/api/" in it && "school" in it.lowercase() }

    private fun query(u: URI): Map<String, String> =
        u.rawQuery.orEmpty().split("&").filter { it.isNotEmpty() }.associate {
            java.net.URLDecoder.decode(it.substringBefore("="), "UTF-8") to
                java.net.URLDecoder.decode(it.substringAfter("=", ""), "UTF-8")
        }

    /** "POST /api/myschool/v1/datamart?role=parent | заголовки: accept=application/json, x-id" */
    internal fun describe(method: String, u: URI, headers: Map<String, String>): String {
        val path = u.rawPath.orEmpty().replace(Regex("\\d{3,}"), "#")
        val q = query(u).entries.sortedBy { it.key }.joinToString("&") { (k, v) -> if (safeValue(v)) "$k=$v" else k }
        val h = headers.entries
            .map { it.key.lowercase() to it.value }
            .filter { (k, _) -> k !in NOISE && !k.startsWith("sec-") }
            .sortedBy { it.first }
            .joinToString(", ") { (k, v) -> if (safeValue(v) && k !in SECRET) "$k=$v" else k }
        val host = if (u.host == "www.gosuslugi.ru") "" else u.host.orEmpty()
        return "$method $host$path" + (if (q.isEmpty()) "" else "?$q") + " | заголовки: " + h.ifEmpty { "нет" }
    }

    /** Short and without digits: not an id, a token or a date. */
    internal fun safeValue(v: String) = v.length in 1..40 && v.none { it.isDigit() } &&
        v.all { it.isLetter() || it in "-_./,;=*+ " }

    private val NOISE = setOf("user-agent", "accept-language", "accept-encoding", "referer", "origin", "connection", "cache-control", "pragma")
    private val SECRET = setOf("cookie", "authorization")

    fun report(ctx: Context): String {
        val lines = runCatching { file(ctx).readLines() }.getOrDefault(emptyList())
        if (lines.isEmpty()) return "Запросы сайта: не видно (появятся после входа)"
        return "Запросы сайта при входе:\n" + lines.joinToString("\n") { "  $it" }
    }
}
