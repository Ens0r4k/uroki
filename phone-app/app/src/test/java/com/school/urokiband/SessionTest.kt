package com.school.urokiband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    @Test fun setCookieUpdatesAddsAndDeletes() {
        val merged = MySchool.mergeCookies(
            "a=1; acc_t=old; b=2",
            listOf(
                "acc_t=new; Path=/; Secure; HttpOnly",
                "c=3; Max-Age=3600",
                "b=; Path=/",
                "a=x; Max-Age=0",
            )
        )
        assertEquals("acc_t=new; c=3", merged)
    }

    @Test fun cookieValuesWithEqualsSurvive() {
        assertEquals("t=ab==; u=1", MySchool.mergeCookies("t=ab==", listOf("u=1; Max-Age=100")))
    }

    @Test fun sessionLifetimeIsReported() {
        val h = 3_600_000L
        val t0 = 1_800_000_000_000L
        val text = SessionLog.describe(listOf(
            t0 to "login",
            t0 + 5 * h + 20 * 60_000 to "expired",
            t0 + 6 * h to "quiet-failed esia.gosuslugi.ru/login",
            t0 + 7 * h to "login",
            t0 + 8 * h to "expired",
            t0 + 8 * h + 60_000 to "quiet",
        ))
        assertTrue(text, text.contains("вход устарел, прожил 5 ч 20 мин"))
        assertTrue(text, text.contains("тихий вход не удался, остановился на esia.gosuslugi.ru/login"))
        assertTrue(text, text.contains("прожил 1 ч 0 мин"))
        assertTrue(text, text.contains("тихий вход удался"))
        assertEquals("Сессии: нет данных", SessionLog.describe(emptyList()))
    }
}
