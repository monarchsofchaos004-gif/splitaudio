package app.splitaudio

import app.splitaudio.AutoConnectRule.Reason
import app.splitaudio.AutoConnectRule.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoConnectRuleTest {
    private val T = 10_000_000_000L
    private val MIN = 60_000L
    private fun ok() = State(enabled = true, connected = false, inCall = false, playing = false, otherOutput = false, now = T)
    private fun r(s: State) = AutoConnectRule.decide(s).reason

    @Test fun allPassTriesOnce() {
        val d = AutoConnectRule.decide(ok())
        assertTrue(d.tryNow); assertEquals(Reason.TRY, d.reason)
    }

    @Test fun disabledAndUnsetBlock() {
        assertEquals(Reason.DISABLED, r(ok().copy(enabled = false)))
        assertEquals(Reason.DISABLED, r(ok().copy(enabled = null)))   // 沒設定＝關
    }

    @Test fun eachBlockerAlone() {
        assertEquals(Reason.CONNECTED, r(ok().copy(connected = true)))
        assertEquals(Reason.IN_CALL, r(ok().copy(inCall = true)))
        assertEquals(Reason.PLAYING, r(ok().copy(playing = true)))
        assertEquals(Reason.OTHER_OUTPUT, r(ok().copy(otherOutput = true)))
        assertEquals(Reason.MANUAL_DISCONNECT, r(ok().copy(manualDisconnectAt = T - 29 * MIN)))
        assertEquals(Reason.BACKOFF, r(ok().copy(failures = 1, lastFailAt = T - 9 * MIN)))
        assertEquals(Reason.TOO_SOON, r(ok().copy(lastTryAt = T - 4 * MIN)))
    }

    @Test fun orderFirstBlockerWins() {
        val all = State(enabled = null, connected = true, inCall = true, playing = true, otherOutput = true, now = T,
            manualDisconnectAt = T, failures = 3, lastFailAt = T, lastTryAt = T)
        assertEquals(Reason.DISABLED, r(all))
        assertEquals(Reason.CONNECTED, r(all.copy(enabled = true)))
        assertEquals(Reason.IN_CALL, r(all.copy(enabled = true, connected = false)))
        assertEquals(Reason.PLAYING, r(all.copy(enabled = true, connected = false, inCall = false)))
        assertEquals(Reason.OTHER_OUTPUT, r(all.copy(enabled = true, connected = false, inCall = false, playing = false)))
        assertEquals(Reason.MANUAL_DISCONNECT, r(all.copy(enabled = true, connected = false, inCall = false, playing = false, otherOutput = false)))
    }

    @Test fun windowsExpire() {
        assertEquals(Reason.TRY, r(ok().copy(manualDisconnectAt = T - 30 * MIN)))
        assertEquals(Reason.TRY, r(ok().copy(failures = 1, lastFailAt = T - 10 * MIN)))
        assertEquals(Reason.TRY, r(ok().copy(lastTryAt = T - 5 * MIN)))
    }

    @Test fun backoffDoublesAndCaps() {
        assertEquals(0L, AutoConnectRule.backoffMs(0))
        assertEquals(10 * MIN, AutoConnectRule.backoffMs(1))
        assertEquals(20 * MIN, AutoConnectRule.backoffMs(2))
        assertEquals(40 * MIN, AutoConnectRule.backoffMs(3))
        assertEquals(320 * MIN, AutoConnectRule.backoffMs(6))
        assertEquals(360 * MIN, AutoConnectRule.backoffMs(7))      // 上限 6 小時
        assertEquals(360 * MIN, AutoConnectRule.backoffMs(1000))
        assertEquals(Reason.BACKOFF, r(ok().copy(failures = 3, lastFailAt = T - 39 * MIN)))
        assertEquals(Reason.TRY, r(ok().copy(failures = 3, lastFailAt = T - 40 * MIN)))
        assertEquals(Reason.BACKOFF, r(ok().copy(failures = 50, lastFailAt = T - 359 * MIN)))
        assertEquals(Reason.TRY, r(ok().copy(failures = 50, lastFailAt = T - 360 * MIN)))
    }

    @Test fun unknownStateNeverTries() {
        assertEquals(Reason.UNKNOWN_STATE, r(ok().copy(connected = null)))
        assertEquals(Reason.UNKNOWN_STATE, r(ok().copy(inCall = null)))
        assertEquals(Reason.UNKNOWN_STATE, r(ok().copy(playing = null)))
        assertEquals(Reason.UNKNOWN_STATE, r(ok().copy(otherOutput = null)))
        assertEquals(Reason.DISABLED, r(ok().copy(enabled = null, connected = null)))   // 沒開＝DISABLED 先於未知
        assertEquals(Reason.UNKNOWN_STATE, r(ok().copy(connected = null, inCall = true)))  // 未知先於其他擋下條件
    }

    @Test fun futureTimestampIsUnknownNotTry() {
        // 時間戳晚於 now（時鐘倒退）＝時間不可信 → 保守不試
        assertEquals(Reason.UNKNOWN_STATE, r(ok().copy(manualDisconnectAt = T + 5 * MIN)))
        assertEquals(Reason.UNKNOWN_STATE, r(ok().copy(failures = 2, lastFailAt = T + MIN)))
        assertEquals(Reason.UNKNOWN_STATE, r(ok().copy(lastTryAt = T + 1)))
        assertEquals(Reason.DISABLED, r(ok().copy(enabled = false, lastTryAt = T + MIN)))
        // 時間追上後回到一般規則，不會永久卡住
        assertEquals(Reason.TOO_SOON, r(ok().copy(lastTryAt = T + MIN, now = T + 2 * MIN)))
        assertEquals(Reason.TRY, r(ok().copy(lastTryAt = T + MIN, now = T + 6 * MIN)))
    }

    @Test fun deviceKeyOpaqueAndStable() {
        val a = AutoConnectRule.deviceKey("AA:BB:CC:DD:EE:FF", "salt1")
        assertEquals(16, a.length)
        assertFalse(a.contains("AA", ignoreCase = true) && a.contains("FF", ignoreCase = true) && a.contains(":"))
        assertEquals(a, AutoConnectRule.deviceKey("aa:bb:cc:dd:ee:ff", "salt1"))   // 大小寫同一台
        assertNotEquals(a, AutoConnectRule.deviceKey("AA:BB:CC:DD:EE:FF", "salt2"))  // 換鹽就不同
        assertEquals("dev#1", AutoConnectRule.logName(0))
    }
}
