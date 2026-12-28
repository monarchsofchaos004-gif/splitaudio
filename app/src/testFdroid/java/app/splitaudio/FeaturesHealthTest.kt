package app.splitaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturesHealthTest {
    private fun ph(s: String) = Features.parseHealth(s.toByteArray(Charsets.UTF_8))
    private fun one(item: String) = ph("{\"v\":1,\"items\":{\"hold_pause\":$item}}")

    @Test fun percentFloors() {
        val m = ph("{\"v\":1,\"items\":{" +
            "\"hold_pause\":{\"works\":1,\"problem\":2,\"models\":3}," +
            "\"route_simple\":{\"works\":100,\"problem\":0,\"models\":5}," +
            "\"app_volume\":{\"works\":0,\"problem\":7,\"models\":4}}}")
        assertEquals(Features.Health(3, 3, 33), m["hold_pause"])
        assertEquals(Features.Health(100, 5, 100), m["route_simple"])
        assertEquals(Features.Health(7, 4, 0), m["app_volume"])
    }

    @Test fun wholeFileInvalidIsEmpty() {
        assertTrue(Features.parseHealth(null).isEmpty())
        for (s in listOf("", "not json", "[]", "{\"v\":2,\"items\":{}}", "{\"v\":\"1\",\"items\":{}}",
                "{\"v\":1}", "{\"v\":1,\"items\":[]}", "{\"v\":1,\"items\":{}} trailing"))
            assertTrue(s, ph(s).isEmpty())
        val big = ByteArray(Features.HEALTH_MAX_BYTES + 1) { ' '.code.toByte() }
        assertTrue(Features.parseHealth(big).isEmpty())
        val deep = "[".repeat(40) + "]".repeat(40)
        assertTrue(ph(deep).isEmpty())
    }

    @Test fun badItemSkippedOthersKept() {
        val bad = listOf(
            "{\"works\":\"5\",\"problem\":0,\"models\":3}",        // 字串
            "{\"works\":-1,\"problem\":2,\"models\":3}",           // 負數
            "{\"works\":1.5,\"problem\":2,\"models\":3}",          // 小數
            "{\"works\":1e3,\"problem\":2,\"models\":3}",          // 指數
            "{\"works\":1000001,\"problem\":0,\"models\":3}",      // 超過上限
            "{\"works\":0,\"problem\":0,\"models\":3}",            // 0＋0 不除
            "{\"works\":5,\"problem\":0}",                         // 缺欄
            "{\"problem\":2,\"models\":3}",                          // 缺 works
            "{\"works\":5,\"models\":3}",                            // 缺 problem
            "{\"works\":5,\"problem\":0,\"models\":-1}",              // models 負數
            "{\"works\":null,\"problem\":0,\"models\":1}",         // null
            "5")                                                   // 不是物件
        for (b in bad) assertTrue(b, one(b).isEmpty())
        val m = ph("{\"v\":1,\"items\":{\"BAD-KEY\":{\"works\":1,\"problem\":0,\"models\":1}," +
            "\"hold_pause\":{\"works\":-1,\"problem\":0,\"models\":1}," +
            "\"route_simple\":{\"works\":9,\"problem\":1,\"models\":3}}}")
        assertEquals(setOf("route_simple"), m.keys)
        assertEquals(90, m["route_simple"]!!.pct)
    }

    @Test fun maxValuesNoOverflow() {
        val m = one("{\"works\":1000000,\"problem\":1000000,\"models\":1000000}")
        assertEquals(Features.Health(2000000, 1000000, 50), m["hold_pause"])
    }

    @Test fun shippedAssetParses() {
        val f = listOf("src/fdroid/assets/feature_health.json", "app/src/fdroid/assets/feature_health.json")
            .map { java.io.File(it) }.firstOrNull { it.exists() } ?: throw AssertionError("找不到 feature_health.json")
        Features.parseHealth(f.readBytes())   // 不丟例外即可（空 items＝空表）
    }
}
