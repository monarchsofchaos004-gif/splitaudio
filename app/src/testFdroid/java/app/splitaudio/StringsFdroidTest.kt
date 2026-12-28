package app.splitaudio

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** fdroid 兩語系字串：鍵集合相同、ft_health 各有三個格式參數（%1$d %2$d %3$d） */
class StringsFdroidTest {
    private fun file(lang: String) = listOf("src/fdroid/res/$lang/strings_fdroid.xml", "app/src/fdroid/res/$lang/strings_fdroid.xml")
        .map { File(it) }.first { it.exists() }
    private fun strings(lang: String): Map<String, String> =
        Regex("<string name=\"([a-z_]+)\">([^<]*)</string>").findAll(file(lang).readText()).associate { it.groupValues[1] to it.groupValues[2] }

    @Test fun keySetsEqual() {
        val en = strings("values"); val zh = strings("values-zh-rTW")
        assertTrue(en.isNotEmpty())
        assertEquals(emptySet<String>(), en.keys - zh.keys)
        assertEquals(emptySet<String>(), zh.keys - en.keys)
    }

    @Test fun healthHasThreeArgs() {
        for (lang in listOf("values", "values-zh-rTW")) {
            val h = strings(lang)["ft_health"]!!
            assertEquals(listOf("%1\$d", "%2\$d", "%3\$d"), Regex("%\\d\\\$d").findAll(h).map { it.value }.toList())
        }
    }
}
