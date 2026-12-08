package com.school.urokiband

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Notes per subject («конспекты»): photos of the board + a text note, in
 * filesDir/notes/<subject>/. Photos never leave the phone (not in the backup either).
 */
object Notes {
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

    private fun safe(subject: String) = subject.replace(Regex("[^\\p{L}\\p{N} ]"), "_").trim().ifEmpty { "_" }

    private fun root(ctx: Context) = File(ctx.filesDir, "notes")

    fun dir(ctx: Context, subject: String): File = File(root(ctx), safe(subject)).apply {
        mkdirs()
        File(this, "subject.txt").takeIf { !it.exists() }?.writeText(subject)
    }

    fun photos(ctx: Context, subject: String): List<File> =
        File(root(ctx), safe(subject)).listFiles { f -> f.name.endsWith(".jpg") && f.length() > 0 }
            ?.sortedByDescending { it.name }.orEmpty()

    fun newPhoto(ctx: Context, subject: String): File = File(dir(ctx, subject), LocalDateTime.now().format(STAMP) + ".jpg")

    fun uri(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)

    fun text(ctx: Context, subject: String): String =
        runCatching { File(File(root(ctx), safe(subject)), "notes.txt").readText() }.getOrDefault("")

    fun setText(ctx: Context, subject: String, text: String) {
        runCatching { File(dir(ctx, subject), "notes.txt").writeText(text) }
    }

    /** subject -> text note, for the backup. */
    fun allTexts(ctx: Context): Map<String, String> =
        root(ctx).listFiles()?.mapNotNull { d ->
            val name = runCatching { File(d, "subject.txt").readText() }.getOrNull() ?: return@mapNotNull null
            val t = runCatching { File(d, "notes.txt").readText() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            name to t
        }?.toMap().orEmpty()

    /** Copy a photo (e.g. the one taken from the widget for Gemini) into a subject's notes. */
    fun keepCopy(ctx: Context, subject: String, src: File): Boolean = runCatching {
        if (!src.exists() || src.length() == 0L) return false
        src.copyTo(newPhoto(ctx, subject), overwrite = true)
        true
    }.getOrDefault(false)

    /** The lesson a photo taken [now] belongs to: the current one, one that ended < 15 min ago, or one starting in < 10 min. */
    fun subjectAt(data: SchoolData, now: LocalDateTime): String? {
        val t = now.toLocalTime()
        val today = data.lessonsFor(now.toLocalDate())
        return (today.firstOrNull { t >= it.startTime && t < it.endTime }
            ?: today.lastOrNull { it.endTime <= t && it.endTime.plusMinutes(15) > t }
            ?: today.firstOrNull { it.startTime > t && it.startTime.minusMinutes(10) <= t })?.subject
    }
}

/** Save everything to one JSON file (and back): schedule, marks, homework, settings, text notes. */
object Backup {
    fun export(ctx: Context): String = JSONObject()
        .put("app", "uroki")
        .put("v", 1)
        .put("version", BuildConfig.VERSION_NAME)
        .put("at", LocalDateTime.now().withNano(0).toString())
        .put("data", Repo.load(ctx, fresh = true).toJson())
        .put("settings", Settings.all(ctx))
        .put("notes", JSONObject(Notes.allTexts(ctx)))
        .toString(1)

    /** Returns a short summary of what was restored; throws on a file that is not a backup. */
    fun import(ctx: Context, text: String): String {
        val o = JSONObject(text)
        require(o.optString("app") == "uroki") { "это не резервная копия «Уроков»" }
        val data = SchoolData.fromJson(o.getJSONObject("data"))
        o.optJSONObject("settings")?.let { Settings.restore(ctx, it) }
        o.optJSONObject("notes")?.let { n -> n.keys().forEach { Notes.setText(ctx, it, n.optString(it)) } }
        Repo.save(ctx, data)
        val lessons = data.days.values.sumOf { it.size }
        return "уроков в неделе: $lessons, оценок: ${data.grades.size}, ДЗ: ${data.homework.size}"
    }
}

/**
 * OriginOS is strict with background apps. These checks say what stands between the app
 * and on-time notifications, and open the right settings screen for each.
 */
object Reliability {
    data class Check(val title: String, val sub: String, val ok: Boolean?, val button: String, val open: (Activity) -> Unit)

    fun batteryOk(ctx: Context): Boolean =
        ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true

    private fun start(a: Activity, vararg intents: Intent) {
        for (i in intents) if (runCatching { a.startActivity(i); true }.getOrDefault(false)) return
    }

    private fun details(pkg: String) =
        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))

    fun checks(ctx: Context): List<Check> {
        val pkg = ctx.packageName
        val notif = Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val alarms = Build.VERSION.SDK_INT < 31 ||
            ctx.getSystemService(android.app.AlarmManager::class.java)?.canScheduleExactAlarms() == true
        return listOf(
            Check("Батарея без ограничений", "иначе система «усыпляет» приложение и звонки опаздывают",
                batteryOk(ctx), "Разрешить") { a ->
                @Suppress("BatteryLife")
                start(a, Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg")),
                    Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), details(pkg))
            },
            Check("Автозапуск и работа в фоне", "в i Manager: «Управление приложениями», затем «Автозапуск» и «Звонок». " +
                "Статус здесь не виден, проверь сам", null, "Открыть") { a ->
                start(a,
                    Intent().setClassName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                    Intent().setClassName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                    Intent().setClassName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                    details(pkg))
            },
            Check("Уведомления", "оценки, напоминания и «войди снова», когда часы далеко", notif, "Включить") { a ->
                start(a, Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg), details(pkg))
            },
            Check("Точное время", "звонки и обновление дневника минута в минуту", alarms, "Разрешить") { a ->
                if (Build.VERSION.SDK_INT >= 31) start(a, Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$pkg")), details(pkg))
            },
            Check("Notify for Xiaomi: то же самое", "через него идёт связь с часами: ему тоже нужны батарея без ограничений и автозапуск",
                null, "Открыть") { a -> start(a, details("com.mc.xiaomi1")) },
        )
    }
}
