package app.splitaudio

import app.splitaudio.Hint.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class HintTest {
    /** 一切正常的基準輸入；每個案例只改一個欄位 */
    private fun pick(setupPending: Boolean = false, shizukuFlavor: Boolean = true, shizukuAlive: Boolean = true, shizukuGranted: Boolean = true,
                     backendAlive: Boolean = true, lastStart: String = "already", reg: String? = "ok", custom: Boolean = false,
                     btTarget: Boolean = false, btConnected: Boolean = true) =
        Hint.pick(setupPending, shizukuFlavor, shizukuAlive, shizukuGranted, backendAlive, lastStart, reg, custom, btTarget, btConnected)

    @Test fun nothingWrongIsNone() = assertEquals(Kind.NONE, pick())
    @Test fun playSetupNotDoneIsNone() = assertEquals(Kind.NONE, pick(setupPending = true, shizukuFlavor = false, backendAlive = false, btConnected = false))
    @Test fun shizukuNotRunning() = assertEquals(Kind.NEED_SHIZUKU_RUNNING, pick(shizukuAlive = false, shizukuGranted = false, backendAlive = false))
    @Test fun shizukuNotGranted() = assertEquals(Kind.NEED_SHIZUKU_GRANT, pick(shizukuGranted = false, backendAlive = false))
    @Test fun backendDisconnected() = assertEquals(Kind.BACKEND_DISCONNECTED, pick(shizukuFlavor = false, backendAlive = false))
    @Test fun noUidMeansNoApps() = assertEquals(Kind.NO_APPS, pick(lastStart = "start_skip:no_uid"))   // 字面值：常數被改這裡會紅
    @Test fun scriptRawOutputIsNotNoApps() = assertEquals(Kind.NONE, pick(lastStart = "start_fail:no_uid"))
    @Test fun otherFailureIsNotSystemRefused() = assertEquals(Kind.NONE, pick(reg = "fail:3:x"))
    @Test fun systemRefused() = assertEquals(Kind.SYS_REFUSED, pick(reg = "fail:3:-1"))
    @Test fun regOkOrUnknownIsNotRefused() { assertEquals(Kind.NONE, pick(reg = "ok")); assertEquals(Kind.NONE, pick(reg = null)) }
    @Test fun noBluetoothInSimpleMode() = assertEquals(Kind.NO_BT, pick(btConnected = false))
    @Test fun customModeWithoutBtTargetDoesNotReportNoBt() = assertEquals(Kind.NONE, pick(custom = true, btTarget = false, btConnected = false))
    @Test fun customModeWithBtTargetReportsNoBt() = assertEquals(Kind.NO_BT, pick(custom = true, btTarget = true, btConnected = false))

    @Test fun priorityOrder() {
        assertEquals(Kind.NEED_SHIZUKU_RUNNING, pick(shizukuAlive = false, shizukuGranted = false, backendAlive = false, lastStart = "start_skip:no_uid", reg = "fail:1:-1", btConnected = false))
        assertEquals(Kind.NO_APPS, pick(lastStart = "start_skip:no_uid", reg = "fail:1:-1", btConnected = false))
        assertEquals(Kind.SYS_REFUSED, pick(reg = "fail:1:-1", btConnected = false))
    }

    @Test fun skipNoUidConstantIsTheTurnedOverString() {
        assertEquals("start_skip:no_uid", Route.SKIP_NO_UID)
        assertEquals("start_fail:no_uid", Route.SCRIPT_NO_UID)
    }
}
