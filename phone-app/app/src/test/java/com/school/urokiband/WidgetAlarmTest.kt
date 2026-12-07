package com.school.urokiband

import android.app.AlarmManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/** The widget countdown must never run past the bell: an exact wake-up alarm is always set for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetAlarmTest {
    private val ctx = RuntimeEnvironment.getApplication()
    private val am = ctx.getSystemService(AlarmManager::class.java)
    private fun ms(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun status(current: Boolean, minutesToBell: Long): DayStatus {
        val now = LocalDateTime.now()
        val l = Lesson("Физика", "214", "08:00", "08:45")
        return DayStatus(if (current) l else null, null, null, listOf(l), now.plusMinutes(minutesToBell))
    }

    @Test fun inLessonBothBellAndProgressAreScheduled() {
        val st = status(current = true, minutesToBell = 40)
        WidgetUpdater.schedule(ctx, st, hasWidgets = true)
        val alarms = shadowOf(am).scheduledAlarms
        assertEquals(2, alarms.size)
        val bell = alarms.single { it.type == AlarmManager.RTC_WAKEUP }
        assertEquals(ms(st.validUntil) + 1_000, bell.triggerAtMs)
        assertTrue(alarms.any { it.type == AlarmManager.RTC && it.triggerAtMs < bell.triggerAtMs })
    }

    @Test fun nearTheBellOnlyTheExactAlarmIsLeft() {
        WidgetUpdater.schedule(ctx, status(current = true, minutesToBell = 40), hasWidgets = true)
        val st = status(current = true, minutesToBell = 3)
        WidgetUpdater.schedule(ctx, st, hasWidgets = true)
        val alarms = shadowOf(am).scheduledAlarms
        assertEquals(1, alarms.size)
        assertEquals(AlarmManager.RTC_WAKEUP, alarms[0].type)
        assertEquals(ms(st.validUntil) + 1_000, alarms[0].triggerAtMs)
    }

    @Test fun noWidgetsNoAlarms() {
        WidgetUpdater.schedule(ctx, status(current = true, minutesToBell = 40), hasWidgets = true)
        WidgetUpdater.schedule(ctx, status(current = true, minutesToBell = 40), hasWidgets = false)
        assertTrue(shadowOf(am).scheduledAlarms.isEmpty())
    }
}
