package com.school.urokiband

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.xiaomi.xms.wearable.Wearable
import com.xiaomi.xms.wearable.auth.Permission
import com.xiaomi.xms.wearable.exception.AppNotInstalledException
import com.xiaomi.xms.wearable.exception.DeviceDisconnectedException
import com.xiaomi.xms.wearable.exception.PermissionDeniedException
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Runs in the separate ":band" process (see AndroidManifest.xml).
 * Notify's xms-wearable-lib can throw on the main thread inside its own
 * ServiceConnection, where we cannot catch it. In its own process such a crash
 * only kills this service; the app and the widget keep working, and the
 * error is shown in the band status line.
 */
class BandService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    /** Screen turned on: redraw the widgets, in case the firmware held back the bell alarm. */
    private val screenOn = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            runCatching {
                Repo.invalidate() // this process may hold an old copy of the data
                WidgetUpdater.updateAll(ctx)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        installQuietCrashHandler(this)
        runCatching {
            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(screenOn, filter, RECEIVER_NOT_EXPORTED)
            else registerReceiver(screenOn, filter)
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOn) }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val keep = Settings.keepLink(this)
        // started with startForegroundService(): must go foreground right away, even to stop
        if (keep || intent?.action == ACTION_KEEP) goForeground()
        if (!keep) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            if (intent?.action == ACTION_KEEP) {
                stopSelf(startId); return START_NOT_STICKY
            }
        }
        BandSync.sync(this, intent?.getBooleanExtra(EXTRA_INTERACTIVE, false) ?: false)
        // kept alive: the watch's "sync"/"refresh" requests always find someone listening
        return if (keep) START_STICKY else START_NOT_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm?.createNotificationChannel(
            android.app.NotificationChannel(CHANNEL, "Связь с часами", android.app.NotificationManager.IMPORTANCE_MIN)
                .apply { setShowBadge(false) }
        )
        val open = android.app.PendingIntent.getActivity(
            this, 6, Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = android.app.Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("Связь с часами")
            .setContentText("Часы могут обновлять дневник и получать уведомления")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else startForeground(NOTIF_ID, n)
        }.onFailure { CrashLog.save(this, "foreground", it) }
    }

    companion object {
        private const val EXTRA_INTERACTIVE = "interactive"
        private const val ACTION_KEEP = "com.school.urokiband.KEEP_LINK"
        private const val CHANNEL = "link"
        private const val NOTIF_ID = 77

        /** Start (or stop) the always-on link according to the setting. Safe to call often. */
        fun ensureRunning(ctx: Context) {
            runCatching {
                val i = Intent(ctx, BandService::class.java).setAction(ACTION_KEEP)
                if (Settings.keepLink(ctx)) ctx.startForegroundService(i)
                else ctx.stopService(Intent(ctx, BandService::class.java))
            }.onFailure { CrashLog.save(ctx, "link service", it) }
        }

        /** Ask the :band process to send the current data to the band. */
        fun request(ctx: Context, interactive: Boolean) {
            runCatching {
                ctx.startService(Intent(ctx, BandService::class.java).putExtra(EXTRA_INTERACTIVE, interactive))
            }
        }
    }
}

/**
 * For the ":band" process (band link + background sync): save the crash for the app to show,
 * then exit silently instead of the system "app has stopped" dialog.
 */
fun installQuietCrashHandler(ctx: Context) {
    val app = ctx.applicationContext
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        runCatching {
            BandStatus.write(app, BandStatus.State.ERROR, "${e.javaClass.simpleName}: ${e.message}")
            CrashLog.save(app, "band", e)
            app.sendBroadcast(Intent(BandStatus.ACTION).setPackage(app.packageName))
        }
        if (t === Looper.getMainLooper().thread) {
            android.os.Process.killProcess(android.os.Process.myPid())
            System.exit(10)
        } else previous?.uncaughtException(t, e)
    }
}

/** Last band link state, stored in a file so both processes can read it. */
object BandStatus {
    const val ACTION = "com.school.urokiband.BAND_STATUS"

    enum class State { IDLE, CONNECTING, SENT, DELIVERED, NO_ACK, NO_BAND, NO_APP, NO_PERMISSION, ERROR }

    private fun file(ctx: Context) = File(ctx.filesDir, "band_status.txt")

    fun write(ctx: Context, s: State, detail: String = "") {
        file(ctx).writeText("${s.name}\n$detail")
    }

    private fun read(ctx: Context): Pair<State, String> {
        val parts = runCatching { file(ctx).readText().split("\n", limit = 2) }.getOrNull()
        val state = parts?.getOrNull(0)?.let { runCatching { State.valueOf(it) }.getOrNull() } ?: State.IDLE
        return state to parts?.getOrNull(1).orEmpty()
    }

    fun state(ctx: Context): State = read(ctx).first

    private fun rxFile(ctx: Context) = File(ctx.filesDir, "band_rx.txt")

    /** How many messages came FROM the band (tells "band can't hear us" from "we can't hear the band"). */
    fun countFromBand(ctx: Context) {
        val n = runCatching { rxFile(ctx).readText().trim().toInt() }.getOrDefault(0)
        runCatching { rxFile(ctx).writeText((n + 1).toString()) }
    }

    private fun fromBand(ctx: Context) = runCatching { rxFile(ctx).readText().trim().toInt() }.getOrDefault(0)

    fun line(ctx: Context): String {
        val (state, detail) = read(ctx)
        val rx = " · от часов пришло: ${fromBand(ctx)}"
        return when (state) {
            State.IDLE -> "Браслет: нажми, чтобы отправить расписание"
            State.CONNECTING -> "Браслет: подключение…"
            State.SENT -> "Браслет: отправлено в $detail, жду ответ часов$rx"
            State.DELIVERED -> "Браслет: данные на часах, обновлено в $detail"
            State.NO_ACK -> "Браслет не ответил. Открой «Звонок» на часах и нажми сюда$rx"
            State.NO_BAND -> "Браслет не найден. Открой Notify, проверь подключение и нажми сюда"
            State.NO_APP -> "На браслете нет приложения «Звонок». Установи .rpk через Notify"
            State.NO_PERMISSION -> "Нужно разрешение в Notify. Нажми сюда"
            State.ERROR -> "Ошибка связи с браслетом: $detail"
        }
    }
}

/** Talks to Notify for Xiaomi through xms-wearable-lib. Only used inside BandService. */
object BandSync {
    private val main = Handler(Looper.getMainLooper())
    private var listeningNode: String? = null
    private const val MAX_GRADES = 25
    private const val ACK_WAIT_MS = 10_000L
    private val HHMM = DateTimeFormatter.ofPattern("HH:mm")

    fun sync(ctx: Context, interactive: Boolean) {
        set(ctx, BandStatus.State.CONNECTING)
        guard(ctx) {
            Wearable.getNodeApi(ctx).connectedNodes
                .addOnSuccessListener { nodes ->
                    guard(ctx) {
                        val node = nodes?.firstOrNull()
                        if (node == null) {
                            set(ctx, BandStatus.State.NO_BAND)
                            announceOnPhone(ctx)
                        } else {
                            listen(ctx, node.id)
                            announce(ctx, node.id)
                            if (interactive) openThenSend(ctx, node.id)
                            else send(ctx, node.id, interactive = false, retried = false)
                        }
                    }
                }
                .addOnFailureListener {
                    fail(ctx, null, it, interactive, true)
                    announceOnPhone(ctx)
                }
        }
        // Notify never answered (not installed, or did not accept the connection)
        main.postDelayed({
            if (BandStatus.state(ctx) == BandStatus.State.CONNECTING)
                set(ctx, BandStatus.State.ERROR, "Notify не отвечает. Notify for Xiaomi установлен и запущен?")
        }, 15_000)
    }

    /** The band app only receives while it is open: start it on the wrist, then send. */
    private fun openThenSend(ctx: Context, nodeId: String): Unit = guard(ctx) {
        Wearable.getNodeApi(ctx).launchWearApp(nodeId, "/pages/index")
            .addOnSuccessListener { main.postDelayed({ send(ctx, nodeId, true, retried = true) }, 2500) }
            .addOnFailureListener { send(ctx, nodeId, true, retried = false) }
    }

    private fun send(ctx: Context, nodeId: String, interactive: Boolean, retried: Boolean): Unit = guard(ctx) {
        val data = Repo.load(ctx, fresh = true)
        // only what the watch needs: next 8 days of real lessons/homework, the newest marks
        val json = data.forBand(java.time.LocalDate.now(), maxGrades = MAX_GRADES).toJson()
        // averages over ALL grades (the band only gets the last MAX_GRADES)
        json.put("a", org.json.JSONArray(data.grades.groupBy { it.subject }.toSortedMap().mapNotNull { (s, g) ->
            val n = g.mapNotNull { it.value.toIntOrNull() }
            if (n.isEmpty()) null else org.json.JSONArray(listOf(s, n.average()))
        }))
        // when the diary was last downloaded (the watch warns when it is old)
        if (MySchool.isConnected(ctx)) json.put("s", data.updated)
        val payload = json.toString().toByteArray(Charsets.UTF_8)
        Wearable.getMessageApi(ctx).sendMessage(nodeId, payload)
            .addOnSuccessListener {
                val kb = String.format(java.util.Locale.US, "%.1f", payload.size / 1024.0)
                set(ctx, BandStatus.State.SENT, "${LocalTime.now().format(HHMM)} ($kb КБ)")
                // the band answers {"t":"ack"}; silence means it did not get it (app closed?)
                main.postDelayed({
                    if (BandStatus.state(ctx) == BandStatus.State.SENT && interactive)
                        set(ctx, BandStatus.State.NO_ACK)
                }, ACK_WAIT_MS)
            }
            .addOnFailureListener { e ->
                if (interactive && !retried && e !is PermissionDeniedException &&
                    e !is AppNotInstalledException && e !is DeviceDisconnectedException
                ) guard(ctx) {
                    // The band app is probably not running: open it and try once more.
                    Wearable.getNodeApi(ctx).launchWearApp(nodeId, "/pages/index")
                        .addOnSuccessListener {
                            main.postDelayed({ send(ctx, nodeId, true, retried = true) }, 1500)
                        }
                        .addOnFailureListener { fail(ctx, nodeId, e, interactive, true) }
                } else fail(ctx, nodeId, e, interactive, retried)
            }
    }

    private fun fail(ctx: Context, nodeId: String?, e: Exception, interactive: Boolean, retried: Boolean) {
        when (e) {
            is DeviceDisconnectedException -> set(ctx, BandStatus.State.NO_BAND)
            is AppNotInstalledException -> set(ctx, BandStatus.State.NO_APP)
            is PermissionDeniedException -> {
                set(ctx, BandStatus.State.NO_PERMISSION)
                if (interactive && nodeId != null && !retried) requestPermission(ctx, nodeId)
            }
            else -> set(ctx, BandStatus.State.ERROR, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun requestPermission(ctx: Context, nodeId: String): Unit = guard(ctx) {
        Wearable.getAuthApi(ctx).requestPermission(nodeId, Permission.DEVICE_MANAGER, Permission.NOTIFY)
            .addOnSuccessListener { send(ctx, nodeId, interactive = false, retried = true) }
            .addOnFailureListener { set(ctx, BandStatus.State.NO_PERMISSION) }
    }

    /**
     * Messages from the band: {"t":"sync"} = "send me the data" (each time the band app opens),
     * {"t":"ack"} = "got it" (after the band saved what we sent).
     */
    private fun listen(ctx: Context, nodeId: String): Unit = guard(ctx) {
        if (listeningNode == nodeId) return@guard
        Wearable.getMessageApi(ctx).addListener(nodeId) { from, bytes ->
            val text = String(bytes, Charsets.UTF_8)
            BandStatus.countFromBand(ctx)
            val msg = runCatching { org.json.JSONObject(text) }.getOrNull()
            val t = msg?.optString("t").orEmpty().ifEmpty {
                when {
                    text.contains("ack") -> "ack"
                    text.contains("refresh") -> "refresh"
                    text.contains("sync") -> "sync"
                    else -> ""
                }
            }
            main.post {
                when (t) {
                    "ack" -> set(ctx, BandStatus.State.DELIVERED, LocalTime.now().format(HHMM))
                    "refresh" -> refreshSchool(ctx, from)
                    "sync" -> send(ctx, from, interactive = false, retried = true)
                    // a task ticked off on the watch
                    "hw" -> if (msg != null) guard(ctx) { tickFromBand(ctx, msg) }
                }
            }
        }.addOnSuccessListener { listeningNode = nodeId }
    }

    /** The watch asked: re-download «Моя школа», tell the watch how it goes, then send the data. */
    private fun refreshSchool(ctx: Context, nodeId: String) {
        if (!MySchool.isConnected(ctx)) {
            statusToBand(ctx, nodeId, "Дневник не подключён на телефоне")
            return
        }
        statusToBand(ctx, nodeId, "Телефон загружает дневник…")
        kotlin.concurrent.thread(name = "band-refresh") {
            val ok = runCatching { SchoolSync.run(ctx) }.getOrDefault(false)
            main.post {
                if (ok) {
                    send(ctx, nodeId, interactive = false, retried = true)
                    announce(ctx, nodeId)
                }
                else statusToBand(ctx, nodeId, SchoolStatus.line(ctx).removePrefix("Моя школа: ").take(80))
            }
        }
    }

    /** {"t":"hw","s":subject,"d":due,"x":text (first 140 chars),"v":1|0} from the watch. */
    private fun tickFromBand(ctx: Context, m: org.json.JSONObject) {
        val s = m.optString("s")
        val d = m.optString("d")
        val x = m.optString("x")
        val done = m.optInt("v", 1) == 1
        Repo.update(ctx) { data ->
            val h = data.homework.firstOrNull { it.subject == s && it.due == d && it.text.take(140) == x }
            if (h == null) data else data.withDone(h, done)
        }
    }

    /**
     * A one-off notification on the watch (bell, reminder, summary). [phoneFallback]: show it on
     * the phone when the watch is not reachable. [done] is always called once.
     */
    fun notifyWatch(ctx: Context, title: String, text: String, phoneFallback: Boolean, done: () -> Unit) {
        var finished = false
        val finish = { if (!finished) { finished = true; done() } }
        val fallback = { if (phoneFallback) PhoneNotify.show(ctx, title, text, channel = PhoneNotify.CHANNEL_SCHOOL); finish() }
        try {
            Wearable.getNodeApi(ctx).connectedNodes
                .addOnSuccessListener { nodes ->
                    val node = nodes?.firstOrNull()
                    if (node == null) fallback() else Wearable.getNotifyApi(ctx).sendNotify(node.id, title, text)
                        .addOnSuccessListener { st -> if (st.isSuccess) finish() else fallback() }
                        .addOnFailureListener { fallback() }
                }
                .addOnFailureListener { fallback() }
        } catch (e: Throwable) {
            CrashLog.save(ctx, "watch notification", e)
            fallback()
        }
        main.postDelayed({ finish() }, 20_000) // never keep a job hanging
    }

    /** New marks and other notices from the last diary download -> notifications on the watch. */
    private fun announce(ctx: Context, nodeId: String): Unit = guard(ctx) {
        val fresh = GradeInbox.peek(ctx)
        val notices = Notices.take(ctx).toMutableList() // taken: never say the same thing twice
        if (fresh.isNotEmpty()) {
            notices.add(0, GradeInbox.text(fresh))
            GradeInbox.clear(ctx)
        }
        notices.forEach { (title, text) ->
            Wearable.getNotifyApi(ctx).sendNotify(nodeId, title, text)
                .addOnSuccessListener { st -> if (!st.isSuccess) PhoneNotify.show(ctx, title, text) }
                .addOnFailureListener { PhoneNotify.show(ctx, title, text) }
        }
    }

    /** The watch is not reachable: show the new marks (and notices) on the phone instead. */
    private fun announceOnPhone(ctx: Context) {
        val fresh = GradeInbox.peek(ctx)
        if (fresh.isNotEmpty()) {
            GradeInbox.clear(ctx)
            val (title, text) = GradeInbox.text(fresh)
            PhoneNotify.show(ctx, title, text)
        }
        Notices.take(ctx).forEach { (title, text) -> PhoneNotify.show(ctx, title, text, channel = PhoneNotify.CHANNEL_SCHOOL) }
    }

    private fun statusToBand(ctx: Context, nodeId: String, text: String): Unit = guard(ctx) {
        val msg = org.json.JSONObject().put("t", "status").put("text", text).toString()
        Wearable.getMessageApi(ctx).sendMessage(nodeId, msg.toByteArray(Charsets.UTF_8))
    }

    private inline fun guard(ctx: Context, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            set(ctx, BandStatus.State.ERROR, "${e.javaClass.simpleName}: ${e.message}")
            CrashLog.save(ctx, "band", e)
        }
    }

    private fun set(ctx: Context, s: BandStatus.State, detail: String = "") {
        BandStatus.write(ctx, s, detail)
        ctx.sendBroadcast(Intent(BandStatus.ACTION).setPackage(ctx.packageName))
    }
}
