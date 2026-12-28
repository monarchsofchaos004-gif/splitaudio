package app.splitaudio

import org.junit.Assert.*
import org.junit.Test

class DevVolTest {
    @Test fun key_format_and_trim() {
        assertEquals("d:8:Buds Pro", DevVol.key("  Buds Pro ", 8))
        assertEquals("d:26:", DevVol.key("", 26))
    }
    @Test fun key_differs_by_type() { assertNotEquals(DevVol.key("X", 8), DevVol.key("X", 26)) }

    @Test fun valid_keeps_only_d_prefixed_ints() {
        val raw = mapOf<String, Any>("d:8:A" to 5, "enabled" to true, "t:d:8:A" to 123L, "d:8:B" to "x", "d:8:C" to 0)
        assertEquals(mapOf("d:8:A" to 5, "d:8:C" to 0), DevVol.valid(raw))
    }
    @Test fun valid_empty() { assertTrue(DevVol.valid(emptyMap<String, Any>()).isEmpty()) }

    @Test fun target_null_when_unsaved() { assertNull(DevVol.target(null, 15)) }
    @Test fun target_clamps() {
        assertEquals(15, DevVol.target(40, 15)); assertEquals(0, DevVol.target(-3, 15)); assertEquals(7, DevVol.target(7, 15))
    }

    @Test fun evict_drops_oldest() {
        val t = mapOf("a" to 3L, "b" to 1L, "c" to 2L)
        assertEquals(listOf("b"), DevVol.evict(t, 2))
        assertEquals(listOf("b", "c"), DevVol.evict(t, 1))
    }
    @Test fun evict_nothing_when_under_cap() {
        assertTrue(DevVol.evict(mapOf("a" to 1L), 30).isEmpty())
        assertTrue(DevVol.evict(emptyMap(), 0).isEmpty())
    }
}
