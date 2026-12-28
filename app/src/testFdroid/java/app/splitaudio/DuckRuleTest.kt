package app.splitaudio

import org.junit.Assert.assertEquals
import org.junit.Test

class DuckRuleTest {
    private var now = 1_000_000L
    private fun rule() = DuckRule { now }
    private val E = 1e-6f

    @Test fun processStartIsOne() {
        assertEquals(1f, rule().factor(), E)   // 新進程＝新物件，係數一律 1
    }

    @Test fun multipliesWithoutOverwritingUser() {
        val d = rule(); d.duck(0.3f)
        val user = 0.8f
        assertEquals(0.24f, d.effective(user), E)
        assertEquals(0.8f, user, E)
        assertEquals(0.5f, DuckRule.effective(0.5f, 1f), E)
    }

    @Test fun clampFactor() {
        assertEquals(0.1f, DuckRule.clamp(0.01f), E)
        assertEquals(0.1f, DuckRule.clamp(-5f), E)
        assertEquals(1f, DuckRule.clamp(3f), E)
        assertEquals(1f, DuckRule.clamp(Float.NaN), E)
        assertEquals(1f, DuckRule.clamp(Float.POSITIVE_INFINITY), E)
        assertEquals(0.5f, DuckRule.clamp(0.5f), E)
    }

    @Test fun restoreOnException() {
        val d = rule(); d.duck(0.2f)
        d.guard { throw IllegalStateException("x") }
        assertEquals(1f, d.factor(), E)
    }

    @Test fun restoreOnCall() {
        val d = rule(); d.duck(0.2f); d.onCall()
        assertEquals(1f, d.factor(), E)
    }

    @Test fun restoreOnUserVolumeAndTakesNewValue() {
        val d = rule(); d.duck(0.2f)
        val v = d.onUserVolume(0.6f)
        assertEquals(0.6f, v, E)
        assertEquals(0.6f, d.effective(v), E)
    }

    @Test fun restoreAfterTimeout() {
        val d = rule(); d.duck(0.2f)
        now += DuckRule.TIMEOUT_MS - 1
        assertEquals(0.2f, d.factor(), E)
        now += 1
        assertEquals(1f, d.factor(), E)
        now -= 100_000   // 時鐘倒退也還原
        d.duck(0.2f); now -= 1
        assertEquals(1f, d.factor(), E)
    }

    @Test fun duckWithOneOrMoreIsRestore() {
        val d = rule(); d.duck(0.2f); d.duck(1.5f)
        assertEquals(1f, d.factor(), E)
    }
}
