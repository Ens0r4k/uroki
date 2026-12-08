package com.school.urokiband

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File

/**
 * Renew the Госуслуги login before it runs out (1.8.3).
 *
 * Until 1.8.2 the quiet re-login only started after the diary had already said "log in again",
 * and by then the single sign-on behind it had often expired too. Now the app works out when
 * the session will end and does the quiet re-login ~15 minutes earlier, while it still works:
 * - from the cookies: a cookie holding a JWT has its end time ("exp") inside;
 * - otherwise from [SessionLog]: how long the last logins lived;
 * - otherwise every [FALLBACK_MS].
 * Only cookie names and times are ever shown (in the report), never their values.
 */
object SessionClock {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    /** A token living less than this is refreshed by the server itself, not the session limit. */
    private const val MIN_LIFE = 45 * MIN
    private const val LEAD = 15 * MIN
    const val FALLBACK_MS = 3 * HOUR

    /** A cookie that holds a JWT: its name, when it was issued (0 if unknown) and when it ends, in ms. */
    data class Token(val name: String, val issued: Long, val expires: Long)

    /** JWT cookies in a Cookie header. Pure; values are only decoded, never kept. */
    fun tokens(cookieHeader: String): List<Token> =
        cookieHeader.split(";").mapNotNull { part ->
            val name = part.substringBefore("=").trim()
            val value = runCatching { java.net.URLDecoder.decode(part.substringAfter("=", "").trim(), "UTF-8") }
                .getOrDefault("").removePrefix("Bearer ").trim()
            val bits = value.split(".")
            if (name.isEmpty() || bits.size != 3 || bits[1].length < 8) return@mapNotNull null
            runCatching {
                val payload = String(java.util.Base64.getUrlDecoder().decode(bits[1].trimEnd('=')), Charsets.UTF_8)
                val j = JSONObject(payload)
                val exp = j.optLong("exp", 0L)
                if (exp <= 0) null else Token(name, j.optLong("iat", 0L) * 1000, exp * 1000)
            }.getOrNull()
        }

    /** How long the last few logins lived until the diary said "expired" (ms, newest last). */
    internal fun lifetimes(events: List<Pair<Long, String>>): List<Long> {
        val out = mutableListOf<Long>()
        var since: Long? = null
        for ((t, k) in events) when (k.substringBefore(" ")) {
            "login", "quiet", "refresh" -> since = t
            "expired" -> { since?.let { out += t - it }; since = null }
        }
        return out
    }

    /** When the current session started (last login of any kind), or null. */
    internal fun lastStart(events: List<Pair<Long, String>>): Long? =
        events.lastOrNull { it.second.substringBefore(" ") in setOf("login", "quiet", "refresh") }?.first

    /** When to renew the login, in ms; null when there is no login. Pure. */
    fun nextRefresh(cookieHeader: String?, events: List<Pair<Long, String>>, now: Long): Long? {
        if (cookieHeader.isNullOrBlank()) return null
        // never renew in a loop: 30 min after a renewal (it may not have moved the end time),
        // 2 h after a failed one (then the usual re-login after expiry takes over)
        val lastTry = events.lastOrNull { it.second.startsWith("refresh") }
        val soonest = maxOf(
            now + 10 * MIN,
            lastTry?.let { (t, k) -> t + if (k.startsWith("refresh-failed")) 2 * HOUR else 30 * MIN } ?: 0L,
        )
        val fromTokens = tokens(cookieHeader)
            .filter { it.expires > now + 20 * MIN && (it.issued == 0L || it.expires - it.issued >= MIN_LIFE) }
            .minOfOrNull { it.expires }
        if (fromTokens != null) return maxOf(fromTokens - LEAD, soonest)
        val start = lastStart(events) ?: now
        val life = lifetimes(events).takeLast(3).filter { it >= MIN_LIFE }.minOrNull()
        val at = if (life != null) start + life - 20 * MIN else start + FALLBACK_MS
        // already past (the phone slept through it): soon, then every FALLBACK_MS
        return maxOf(at, soonest)
    }

    private fun stamp(ctx: Context) = File(ctx.filesDir, "ms_refresh_at.txt")

    /** The planned renewal (ms) or null, for the report. */
    fun planned(ctx: Context): Long? = runCatching { stamp(ctx).readText().trim().toLong() }.getOrNull()

    /** (Re)arm the alarm. Safe from any process: it only reads files and sets an alarm. */
    fun schedule(ctx: Context) = runCatching {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return@runCatching
        val pi = PendingIntent.getBroadcast(
            ctx, 7, Intent(ctx, SessionRefreshReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val at = nextRefresh(MySchool.session(ctx), SessionLog.events(ctx), System.currentTimeMillis())
        if (at == null) {
            am.cancel(pi); stamp(ctx).delete(); return@runCatching
        }
        // inexact is fine (minutes don't matter) and needs no exact-alarm permission
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        stamp(ctx).writeText(at.toString())
    }.onFailure { CrashLog.save(ctx, "session clock", it) }

    /** Lines for the report: token names with their end times, and the planned renewal. */
    fun report(ctx: Context): String {
        val fmt = java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale("ru"))
        val out = mutableListOf<String>()
        val t = tokens(MySchool.session(ctx).orEmpty())
        out += if (t.isEmpty()) "Токены со сроком в cookie: нет"
        else "Токены: " + t.joinToString("; ") { k ->
            "${k.name} до ${fmt.format(k.expires)}" +
                if (k.issued > 0) ", живёт ${SessionLog.duration(k.expires - k.issued)}" else ""
        }
        out += planned(ctx)?.let { "Обновление входа заранее: ${fmt.format(it)}" } ?: "Обновление входа заранее: не запланировано"
        return out.joinToString("\n")
    }
}

/** Fires before the session ends: renew the login quietly (main process, see [ReloginJob]). */
class SessionRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!MySchool.isConnected(ctx)) return
        ReloginJob.start(ctx, proactive = true)
    }
}
