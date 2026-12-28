package app.splitaudio

import android.content.Context

/** Remembers the media volume per Bluetooth output device (keyed by type + product name). Pure helpers are unit-tested. */
object DevVol {
    const val CAP = 30
    private const val PREFS = "devvol"
    private const val ON = "enabled"

    fun key(name: String, type: Int): String = "d:" + type + ":" + name.trim()

    fun valid(raw: Map<String, *>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for ((k, v) in raw) if (k.startsWith("d:") && v is Int) out[k] = v
        return out
    }

    fun target(saved: Int?, max: Int): Int? = if (saved == null) null else saved.coerceIn(0, maxOf(0, max))

    /** Keys to delete so that at most [cap] remain; oldest timestamp goes first. */
    fun evict(times: Map<String, Long>, cap: Int): List<String> {
        val extra = times.size - maxOf(0, cap)
        if (extra <= 0) return emptyList()
        return times.entries.sortedBy { it.value }.take(extra).map { it.key }
    }

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(c: Context): Boolean = p(c).getBoolean(ON, true)
    fun setEnabled(c: Context, on: Boolean) { p(c).edit().putBoolean(ON, on).apply() }

    fun saved(c: Context, key: String): Int? { val s = p(c); return if (s.contains(key)) s.getInt(key, 0) else null }

    fun save(c: Context, key: String, index: Int) {
        val s = p(c)
        val e = s.edit().putInt(key, index).putLong("t:$key", System.currentTimeMillis())
        e.apply()
        val times = valid(s.all).keys.associateWith { s.getLong("t:$it", 0L) }.toMutableMap()
        times[key] = System.currentTimeMillis()
        val drop = evict(times, CAP)
        if (drop.isNotEmpty()) { val d = s.edit(); for (k in drop) d.remove(k).remove("t:$k"); d.apply() }
    }

    fun forget(c: Context, key: String) { p(c).edit().remove(key).remove("t:$key").apply() }

    fun all(c: Context): Map<String, Int> = valid(p(c).all)

    fun clear(c: Context) {
        val e = p(c).edit()
        for (k in all(c).keys) e.remove(k).remove("t:$k")
        e.apply()
    }
}
