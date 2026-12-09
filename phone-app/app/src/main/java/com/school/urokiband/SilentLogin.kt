package com.school.urokiband

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import kotlin.concurrent.thread

/**
 * Quiet re-login. The portal session (www.gosuslugi.ru cookies) lives only a few hours,
 * but the ESIA single sign-on behind it usually lives longer. Opening the diary in a hidden
 * WebView (which still has the ESIA cookies from the real login) is redirected through ESIA
 * and back without any input: we pick up the fresh portal cookies just like [LoginActivity].
 * When ESIA wants the password again the page simply stops at the login form and we give up
 * after [TIMEOUT_MS]: then the user is asked to log in, as before.
 *
 * Main process only (WebView); call [run] on the main thread.
 */
object SilentLogin {
    private const val TIMEOUT_MS = 45_000L
    @Volatile private var running = false

    /**
     * [host]: when the app is open, the WebView is attached to its window (1 px, invisible):
     * a detached WebView may not run the page's scripts that do the trip through ESIA.
     */
    fun run(ctx: Context, host: android.view.ViewGroup? = null, proactive: Boolean = false, done: (Boolean) -> Unit) {
        if (running || !MySchool.isConnected(ctx)) { done(false); return }
        running = true
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        val web = runCatching { WebView(host?.context ?: app) }.getOrElse {
            running = false; CrashLog.save(app, "silent login", it); done(false); return
        }
        if (host != null) runCatching {
            web.alpha = 0f
            host.addView(web, android.view.ViewGroup.LayoutParams(1, 1))
        }
        var finished = false
        var checking = false
        var lastUrl = MySchool.LOGIN_URL
        fun finish(ok: Boolean) {
            if (finished) return
            finished = true
            running = false
            main.removeCallbacksAndMessages(web)
            runCatching { (web.parent as? android.view.ViewGroup)?.removeView(web) }
            runCatching { web.stopLoading(); web.destroy() }
            // where it stopped (host + path only): "esia.gosuslugi.ru/login" = the password is needed
            SessionLog.attempt(app, ok, runCatching {
                val u = android.net.Uri.parse(lastUrl); "${u.host}${u.path}"
            }.getOrDefault(""), proactive)
            if (ok) SessionClock.schedule(app)
            done(ok)
        }
        /** The portal page is open: do its cookies make a working session yet? */
        fun check() {
            if (finished || checking || !lastUrl.startsWith(MySchool.BASE + "/school")) return
            val cookie = CookieManager.getInstance().getCookie(MySchool.BASE) ?: return
            checking = true
            thread(name = "silent-login") {
                val old = MySchool.session(app)
                MySchool.saveSession(app, cookie)
                val ok = runCatching { MySchool.studentId(app) }.isSuccess
                if (ok) CookieManager.getInstance().flush()
                else if (old != null) MySchool.saveSession(app, old) // keep what we had
                main.post {
                    checking = false
                    // not yet: the first /school load may come before the trip through ESIA
                    if (ok) finish(true)
                }
            }
        }
        main.postAtTime({ finish(false) }, web, android.os.SystemClock.uptimeMillis() + TIMEOUT_MS)
        // the diary is a single-page app: after the trip through ESIA it may change the address
        // without a new page load, so look again every few seconds
        for (k in 1..10) main.postAtTime({ check() }, web, android.os.SystemClock.uptimeMillis() + k * 4_000L)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                WebCapture.record(app, request.method, request.url?.toString(), request.requestHeaders)
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                lastUrl = url
            }

            override fun onPageFinished(view: WebView, url: String) {
                lastUrl = view.url ?: url
                check()
            }
        }
        web.loadUrl(MySchool.LOGIN_URL)
    }
}

/**
 * How long a login lives and whether the quiet re-login works: the answer to
 * "вход устарел 2 раза за день", shown in the «Моя школа» report.
 */
object SessionLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "ms_sessions.txt")

    private fun append(ctx: Context, line: String) = runCatching {
        val f = file(ctx)
        val lines = (runCatching { f.readLines() }.getOrDefault(emptyList()) + line).takeLast(30)
        f.writeText(lines.joinToString("\n"))
    }

    /** A login (by hand or quiet) gave a working session. */
    fun loggedIn(ctx: Context, quiet: Boolean) =
        append(ctx, "${System.currentTimeMillis()} ${if (quiet) "quiet" else "login"}")

    /** The diary said the session is over. Logged once per session. */
    fun expired(ctx: Context) {
        val last = runCatching { file(ctx).readLines().lastOrNull() }.getOrNull()
        if (last != null && last.endsWith(" expired")) return
        append(ctx, "${System.currentTimeMillis()} expired")
    }

    /** A quiet login: after the session ran out, or ([proactive]) before it does. */
    fun attempt(ctx: Context, ok: Boolean, where: String = "", proactive: Boolean = false) {
        val t = System.currentTimeMillis()
        if (proactive) append(ctx, if (ok) "$t refresh" else "$t refresh-failed" + if (where.isNotEmpty()) " $where" else "")
        else if (ok) loggedIn(ctx, quiet = true)
        else append(ctx, "$t quiet-failed" + if (where.isNotEmpty()) " $where" else "")
    }

    /** All logged events, oldest first: (time ms, kind and details). */
    fun events(ctx: Context): List<Pair<Long, String>> =
        runCatching { file(ctx).readLines() }.getOrDefault(emptyList())
            .mapNotNull { l -> l.split(" ", limit = 2).takeIf { it.size == 2 }?.let { p -> p[0].toLongOrNull()?.let { it to p[1] } } }

    /** Lines for the diagnostic report: "вход 07.12 08:10 → устарел через 5 ч 20 мин". */
    fun report(ctx: Context): String = describe(events(ctx))

    internal fun describe(events: List<Pair<Long, String>>): String {
        if (events.isEmpty()) return "Сессии: нет данных"
        val fmt = java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale("ru"))
        val out = mutableListOf("Сессии (последние):")
        var since: Long? = null
        for ((t, k) in events.takeLast(12)) {
            when (k.substringBefore(" ")) {
                "login", "quiet", "refresh" -> {
                    since = t
                    out += "  ${fmt.format(t)} " + when (k) {
                        "quiet" -> "тихий вход удался"
                        "refresh" -> "вход обновлён заранее"
                        else -> "вход вручную"
                    }
                }
                "refresh-failed" -> out += "  ${fmt.format(t)} обновить вход заранее не удалось" +
                    k.substringAfter(" ", "").let { if (it.isEmpty()) "" else ", остановился на $it" }
                "quiet-failed" -> out += "  ${fmt.format(t)} тихий вход не удался" +
                    k.substringAfter(" ", "").let { if (it.isEmpty()) "" else ", остановился на $it" }
                "expired" -> {
                    val life = since?.let { ", прожил " + duration(t - it) } ?: ""
                    out += "  ${fmt.format(t)} вход устарел$life"
                    since = null
                }
            }
        }
        return out.joinToString("\n")
    }

    internal fun duration(ms: Long): String {
        val m = ms / 60_000
        return if (m < 60) "$m мин" else "${m / 60} ч ${m % 60} мин"
    }
}

/**
 * Background side of the quiet re-login, in the main process. Started by [SchoolSync]
 * (in ":band", which must not touch WebView) when the diary says "log in again".
 */
class ReloginJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val proactive = params.extras.getBoolean(PROACTIVE, false)
        Handler(Looper.getMainLooper()).post {
            SilentLogin.run(this, null, proactive) { ok ->
                if (proactive) {
                    // the session still works: on success sync with the new one, otherwise nothing changes
                    if (ok) SyncJob.runNow(this)
                    runCatching { jobFinished(params, false) }
                    return@run
                }
                ReloginState.markTried(this)
                // either way sync again: with a new session it just works, without one
                // SchoolSync now sees the quiet attempt was made and tells the user to log in
                SyncJob.runNow(this)
                runCatching { jobFinished(params, false) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val ID = 4213
        private const val ID_PROACTIVE = 4214
        private const val PROACTIVE = "proactive"

        /** [proactive]: renew a session that still works (from [SessionClock]), not one that ran out. */
        fun start(ctx: Context, proactive: Boolean = false) = runCatching {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return@runCatching
            val id = if (proactive) ID_PROACTIVE else ID
            if (js.getPendingJob(id) != null) return@runCatching
            js.schedule(
                JobInfo.Builder(id, ComponentName(ctx, ReloginJob::class.java))
                    .setExtras(android.os.PersistableBundle().apply { putBoolean(PROACTIVE, proactive) })
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setOverrideDeadline(60_000)
                    .build()
            )
        }.onFailure { CrashLog.save(ctx, "relogin job", it) }
    }
}

/** One quiet attempt per expiry: a file both processes see. Cleared by a successful sync. */
object ReloginState {
    private fun file(ctx: Context) = File(ctx.filesDir, "ms_relogin.txt")
    fun tried(ctx: Context) = file(ctx).exists()
    fun markTried(ctx: Context) = runCatching { file(ctx).writeText(System.currentTimeMillis().toString()) }
    fun clear(ctx: Context) = file(ctx).delete()
}
