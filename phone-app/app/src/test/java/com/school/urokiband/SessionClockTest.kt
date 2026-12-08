package com.school.urokiband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SessionClockTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val now = 1_800_000_000_000L

    private fun jwt(iatSec: Long?, expSec: Long): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val head = enc.encodeToString("""{"alg":"RS256"}""".toByteArray())
        val body = enc.encodeToString(("{" + (iatSec?.let { "\"iat\":$it," } ?: "") + "\"exp\":$expSec}").toByteArray())
        return "$head.$body.c2lnbmF0dXJl"
    }

    @Test fun readsTokenEndTimesOnly() {
        val header = "a=1; acc_t=${jwt(now / 1000, (now + 6 * hour) / 1000)}; b=not.a.jwt"
        val t = SessionClock.tokens(header)
        assertEquals(1, t.size)
        assertEquals("acc_t", t[0].name)
        assertEquals(now + 6 * hour, t[0].expires)
        assertEquals(now, t[0].issued)
    }

    @Test fun renewsFifteenMinutesBeforeTheToken() {
        val header = "acc_t=${jwt(now / 1000, (now + 6 * hour) / 1000)}"
        assertEquals(now + 6 * hour - 15 * min, SessionClock.nextRefresh(header, emptyList(), now))
    }

    @Test fun shortAccessTokensAreNotTheSessionLimit() {
        // a 10-minute token the server refreshes by itself + a 5-hour one: the 5-hour one counts
        val header = "x=${jwt(now / 1000, (now + 10 * min) / 1000)}; y=${jwt(now / 1000, (now + 5 * hour) / 1000)}"
        assertEquals(now + 5 * hour - 15 * min, SessionClock.nextRefresh(header, emptyList(), now))
    }

    @Test fun withoutTokensUsesHowLongLoginsLived() {
        val start = now - hour
        val events = listOf(
            now - 30 * hour to "login", now - 25 * hour to "expired",   // lived 5 h
            now - 20 * hour to "quiet", now - 16 * hour to "expired",   // lived 4 h
            start to "login",
        )
        assertEquals(start + 4 * hour - 20 * min, SessionClock.nextRefresh("a=1", events, now))
        // nothing known yet: every few hours from the last login
        assertEquals(start + SessionClock.FALLBACK_MS, SessionClock.nextRefresh("a=1", listOf(start to "login"), now))
    }

    @Test fun neverLoops() {
        // the token says "now", but we renewed 5 min ago: wait 30 min after that renewal
        val header = "acc_t=${jwt(null, (now + 25 * min) / 1000)}"
        val renewed = listOf(now - 5 * min to "refresh")
        assertEquals(now + 25 * min, SessionClock.nextRefresh(header, renewed, now))
        // a failed renewal: not again for 2 h
        val failed = listOf(now - 5 * min to "refresh-failed esia.gosuslugi.ru/login")
        assertEquals(now - 5 * min + 2 * hour, SessionClock.nextRefresh(header, failed, now))
        // never in the past
        val old = listOf(now - 10 * hour to "login")
        assertTrue(SessionClock.nextRefresh("a=1", old, now)!! >= now + 10 * min)
    }

    @Test fun noLoginNoAlarm() {
        assertNull(SessionClock.nextRefresh(null, emptyList(), now))
        assertNull(SessionClock.nextRefresh("", emptyList(), now))
    }

    @Test fun reportNamesRenewals() {
        val text = SessionLog.describe(listOf(
            now to "login",
            now + 5 * hour to "refresh",
            now + 10 * hour to "refresh-failed esia.gosuslugi.ru/login",
        ))
        assertTrue(text, text.contains("вход обновлён заранее"))
        assertTrue(text, text.contains("обновить вход заранее не удалось, остановился на esia.gosuslugi.ru/login"))
    }
}
