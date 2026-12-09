package com.school.urokiband

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.concurrent.thread

/**
 * Shows the real Госуслуги login page. The user types the login, password and SMS code
 * there themselves; we only keep the resulting session cookies once the diary
 * ("/school...") opens and the API answers with a student.
 */
class LoginActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var hint: TextView
    private lateinit var progress: ProgressBar
    @Volatile private var checking = false
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
            fitsSystemWindows = true
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(8), dp(10))
        }
        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = "Вход в «Мою школу»"
                textSize = 17f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(getColor(R.color.chalk))
            })
            hint = TextView(context).apply {
                text = "Войди в Госуслуги как обычно. Пароль видят только Госуслуги, приложение его не получает."
                textSize = 12f
                setTextColor(getColor(R.color.dim))
            }
            addView(hint)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(TextView(this).apply {
            text = "Закрыть"
            textSize = 14f
            setTextColor(getColor(R.color.accent))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { finish() }
        })
        root.addView(bar)

        progress = ProgressBar(this, null, 0, android.R.style.Widget_ProgressBar_Horizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(MATCH_PARENT, dp(3)))

        web = WebView(this)
        root.addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // what the diary page itself asks for goes into the report (and its role into MySchool)
        WebCapture.clear(this)
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                WebCapture.record(applicationContext, request.method, request.url?.toString(), request.requestHeaders)
                return null
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
                if (url.startsWith(MySchool.BASE + "/school")) tryFinish()
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                progress.visibility = View.VISIBLE
            }
        }
        web.loadUrl(MySchool.LOGIN_URL)
    }

    /** The diary page opened: check that the session really works, then save it. */
    private fun tryFinish() {
        if (checking || done) return
        val cookie = CookieManager.getInstance().getCookie(MySchool.BASE) ?: return
        checking = true
        hint.text = "Проверяю вход…"
        thread {
            MySchool.saveSession(this, cookie)
            val ok = runCatching { MySchool.studentId(this) }
            runOnUiThread {
                checking = false
                if (ok.isSuccess) {
                    done = true
                    hint.text = "Вход есть, открываю дневник…"
                    // maybe another account than before: which role works is found anew
                    MySchool.forgetRole(this)
                    CookieManager.getInstance().flush()
                    SchoolStatus.write(this, SchoolStatus.State.NONE)
                    ReloginState.clear(this)
                    SessionLog.loggedIn(this, quiet = false)
                    SessionClock.schedule(this)
                    SyncJob.schedule(this)
                    setResult(RESULT_OK)
                    finishAfterPage(System.currentTimeMillis())
                } else {
                    // Still on the way (first load before the redirect to ESIA), or no student.
                    if (ok.exceptionOrNull() !is MySchool.AuthException) {
                        hint.text = "Вход есть, но дневник не открылся: ${ok.exceptionOrNull()?.message}"
                    } else {
                        hint.text = "Войди в Госуслуги как обычно. Пароль видят только Госуслуги, приложение его не получает."
                    }
                    MySchool.forget(this)
                }
            }
        }
    }

    /**
     * Let the diary page ask for its data first (up to [PAGE_WAIT_MS]): its requests show how
     * this account is served (a parent's differs from a pupil's), see [WebCapture].
     */
    private fun finishAfterPage(since: Long) {
        if (isFinishing || isDestroyed) return
        if (WebCapture.lastDataAt >= since || System.currentTimeMillis() - since > PAGE_WAIT_MS) {
            // a moment more for the requests that go with it
            web.postDelayed({ if (!isFinishing) finish() }, 700)
            return
        }
        web.postDelayed({ finishAfterPage(since) }, 400)
    }

    @Deprecated("Activity back handling")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    companion object {
        private const val PAGE_WAIT_MS = 8_000L
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
