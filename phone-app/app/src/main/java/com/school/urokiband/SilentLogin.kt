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

    fun run(ctx: Context, done: (Boolean) -> Unit) {
        if (running || !MySchool.isConnected(ctx)) { done(false); return }
        running = true
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        val web = runCatching { WebView(app) }.getOrElse {
            running = false; CrashLog.save(app, "silent login", it); done(false); return
        }
        var finished = false
        var checking = false
        fun finish(ok: Boolean) {
            if (finished) return
            finished = true
            running = false
            main.removeCallbacksAndMessages(web)
            runCatching { web.stopLoading(); web.destroy() }
            SessionLog.attempt(app, ok)
            done(ok)
        }
        main.postAtTime({ finish(false) }, web, android.os.SystemClock.uptimeMillis() + TIMEOUT_MS)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (finished || checking || !url.startsWith(MySchool.BASE + "/school")) return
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

    fun attempt(ctx: Context, ok: Boolean) {
        if (ok) loggedIn(ctx, quiet = true) else append(ctx, "${System.currentTimeMillis()} quiet-failed")
    }

    /** Lines for the diagnostic report: "вход 07.12 08:10 → устарел через 5 ч 20 мин". */
    fun report(ctx: Context): String {
        val events = runCatching { file(ctx).readLines() }.getOrDefault(emptyList())
            .mapNotNull { l -> l.split(" ").takeIf { it.size == 2 }?.let { (t, k) -> t.toLongOrNull()?.let { it to k } } }
        return describe(events)
    }

    internal fun describe(events: List<Pair<Long, String>>): String {
        if (events.isEmpty()) return "Сессии: нет данных"
        val fmt = java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale("ru"))
        val out = mutableListOf("Сессии (последние):")
        var since: Long? = null
        for ((t, k) in events.takeLast(12)) {
            when (k) {
                "login", "quiet" -> {
                    since = t
                    out += "  ${fmt.format(t)} " + if (k == "quiet") "тихий вход удался" else "вход вручную"
                }
                "quiet-failed" -> out += "  ${fmt.format(t)} тихий вход не удался"
                "expired" -> {
                    val life = since?.let { " — прожил " + duration(t - it) } ?: ""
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
        Handler(Looper.getMainLooper()).post {
            SilentLogin.run(this) { ok ->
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

        fun start(ctx: Context) = runCatching {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return@runCatching
            if (js.getPendingJob(ID) != null) return@runCatching
            js.schedule(
                JobInfo.Builder(ID, ComponentName(ctx, ReloginJob::class.java))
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
