package app.splitaudio

import android.content.Context

/** 免費版（fdroid）功能表：功能清單頁（FeaturesActivity）與逐功能回報（FeatureReport）共用這一張表。
 *  code 格式 [a-z0-9_]{1,24}，只能從這裡取，回報的 note 以 "feat=<code>;" 開頭。 */
object Features {
    class Item(val code: String, val title: Int, val desc: Int, val flagship: Boolean = false)

    val ALL: List<Item> = listOf(
        Item("route_simple", R.string.ft_route_simple, R.string.ft_route_simple_d, flagship = true),
        Item("route_custom", R.string.ft_route_custom, R.string.ft_route_custom_d),
        Item("hold_pause", R.string.ft_hold_pause, R.string.ft_hold_pause_d, flagship = true),
        Item("app_volume", R.string.ft_app_volume, R.string.ft_app_volume_d),
        Item("dev_volume", R.string.ft_dev_volume, R.string.ft_dev_volume_d),
        Item("vol_key", R.string.ft_vol_key, R.string.ft_vol_key_d),
        Item("mic_keep", R.string.ft_mic_keep, R.string.ft_mic_keep_d),
        Item("multi_focus", R.string.ft_multi_focus, R.string.ft_multi_focus_d),
        Item("feat_report", R.string.ft_feat_report, R.string.ft_feat_report_d),   // 支援工具，不算主打
    )

    fun has(code: String) = ALL.any { it.code == code }

    // 偏好：暫停後保持分流。檔名與鍵名給 Route.kt 讀，不可改；未設＝true
    const val PREFS = "features"
    const val KEY_HOLD = "hold_on_pause"
    fun holdOnPause(c: Context): Boolean = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HOLD, true)
    fun setHoldOnPause(c: Context, on: Boolean) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HOLD, on).apply()

    // 主畫面入口按鈕的固定 view tag（判重用）
    const val BTN_TAG = "sa_features_btn"
    /** 純邏輯：parent 底下現有 view 的 tag 清單裡沒有入口按鈕才要加 */
    fun entryNeeded(tags: List<Any?>): Boolean = BTN_TAG !in tags

    // ── 功能健康：隨版本更新的公開相容資料（assets，發版時人工複製；App 不連網拉取）──
    // 「少於 5 則／3 種機型不輸出」門檻只在 ~/scripts/sa_devdata_gen.py 檔頭一處，App 不重複套
    const val HEALTH_ASSET = "feature_health.json"
    const val HEALTH_MAX_BYTES = 64 * 1024
    const val HEALTH_MAX_VAL = 1_000_000L
    /** n＝回報數（works＋problem）、models＝機型數、pct＝能用百分比（整數除法捨去） */
    data class Health(val n: Int, val models: Int, val pct: Int)

    private val INT_RE = Regex("^[0-9]{1,7}$")
    private fun intField(o: Map<*, *>, k: String): Long? {
        val x = o[k] as? HealthJson.Num ?: return null          // 缺欄、字串、null、布林＝非法
        if (!INT_RE.matches(x.text)) return null              // 小數、負數、指數＝非法
        val v = x.text.toLong()
        return if (v in 0..HEALTH_MAX_VAL) v else null
    }

    /** 整檔：null、超過 64KiB、解析失敗、v 不是 1、沒有 items 物件＝空。
     *  單項：三欄須為 0..1,000,000 的整數且 works＋problem＞0，不符只略過該項；除法只在檢查通過後做。 */
    fun parseHealth(bytes: ByteArray?): Map<String, Health> {
        if (bytes == null || bytes.size > HEALTH_MAX_BYTES) return emptyMap()
        val root = try { HealthJson(String(bytes, Charsets.UTF_8)).parse() } catch (_: Exception) { return emptyMap() }
        if (root !is Map<*, *>) return emptyMap()
        val v = root["v"]
        if (v !is HealthJson.Num || v.text != "1") return emptyMap()
        val items = root["items"] as? Map<*, *> ?: return emptyMap()
        val out = LinkedHashMap<String, Health>()
        for ((k, raw) in items) {
            val code = k as? String ?: continue
            if (!FeatureReport.CODE_RE.matches(code)) continue
            val o = raw as? Map<*, *> ?: continue
            val w = intField(o, "works") ?: continue
            val p = intField(o, "problem") ?: continue
            val m = intField(o, "models") ?: continue
            if (w + p <= 0) continue
            out[code] = Health((w + p).toInt(), m.toInt(), (w * 100 / (w + p)).toInt())
        }
        return out
    }

    /** 讀 assets；最多讀 64KiB＋1 位元組（超過就當壞檔），任何錯誤＝空 */
    fun loadHealth(c: Context): Map<String, Health> = try {
        c.assets.open(HEALTH_ASSET).use { s ->
            val buf = java.io.ByteArrayOutputStream(); val b = ByteArray(8192)
            while (buf.size() <= HEALTH_MAX_BYTES) { val r = s.read(b); if (r < 0) break; buf.write(b, 0, r) }
            parseHealth(buf.toByteArray())
        }
    } catch (_: Throwable) { emptyMap() }
}

/** 最小 JSON 解析（只給功能健康檔用；JVM 單元測試可跑，不依賴 android org.json）。
 *  物件→Map、陣列→List、字串→String、數字→[Num]（保留原文，交給呼叫端判整數）、true/false/null。深度上限 16。 */
internal class HealthJson(private val s: String) {
    class Num(val text: String)
    private var i = 0
    private val NUM_RE = Regex("^-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?$")

    fun parse(): Any? { val v = value(0); ws(); require(i == s.length); return v }

    private fun ws() { while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) i++ }
    private fun expect(c: Char) { ws(); require(i < s.length && s[i] == c); i++ }

    private fun value(d: Int): Any? {
        require(d <= 16); ws(); require(i < s.length)
        return when (s[i]) {
            '{' -> obj(d); '[' -> arr(d); '"' -> str()
            't' -> lit("true", true); 'f' -> lit("false", false); 'n' -> lit("null", null)
            else -> num()
        }
    }

    private fun lit(w: String, v: Any?): Any? { require(s.startsWith(w, i)); i += w.length; return v }

    private fun num(): Num {
        val st = i
        while (i < s.length && s[i] in "+-0123456789.eE") i++
        val t = s.substring(st, i); require(NUM_RE.matches(t)); return Num(t)
    }

    private fun str(): String {
        i++; val sb = StringBuilder()
        while (true) {
            require(i < s.length); val c = s[i++]
            when {
                c == '"' -> return sb.toString()
                c == '\\' -> {
                    require(i < s.length); val e = s[i++]
                    when (e) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'u' -> { require(i + 4 <= s.length); sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> throw IllegalArgumentException()
                    }
                }
                c < ' ' -> throw IllegalArgumentException()
                else -> sb.append(c)
            }
        }
    }

    private fun obj(d: Int): Map<String, Any?> {
        i++; val m = LinkedHashMap<String, Any?>(); ws()
        if (i < s.length && s[i] == '}') { i++; return m }
        while (true) {
            ws(); require(i < s.length && s[i] == '"'); val k = str()
            expect(':'); m[k] = value(d + 1); ws()
            require(i < s.length)
            if (s[i] == ',') { i++; continue }
            expect('}'); return m
        }
    }

    private fun arr(d: Int): List<Any?> {
        i++; val l = ArrayList<Any?>(); ws()
        if (i < s.length && s[i] == ']') { i++; return l }
        while (true) {
            l.add(value(d + 1)); ws(); require(i < s.length)
            if (s[i] == ',') { i++; continue }
            expect(']'); return l
        }
    }
}
