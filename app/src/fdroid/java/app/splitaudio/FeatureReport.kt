package app.splitaudio

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/** 逐功能一鍵回報。純邏輯寫成可單元測試的函式，Android 相依只在最下面薄層。
 *  封包沿用 [Feedback.json] 的 10 鍵；diag 只放白名單狀態，出口一律過 [scrub]；不呼叫 Route.diag()、不附 AppLog 原文。
 *  離線佇列 files/fbq.json 最多 5 筆（約數十 KB 內），由本檔自己覆蓋／丟棄，沒有別的清理者。 */
object FeatureReport {
    // ── 常數 ──
    const val MAX_DIAG = 4000
    const val MAX_PACKET_BYTES = 12 * 1024
    const val MAX_NOTE = 200
    const val RID_BYTES = 8                    // 每筆回報一次性編號（16 位小寫十六進位），協定同 sa_devdata_gen.py RID_RE
    const val MAX_DEV_FIELD = 64                // 裝置／系統欄位：過 scrub 後各截 64 字
    const val HOUR_MS = 3600_000L
    const val DAY_MS = 24 * HOUR_MS
    const val THROTTLE_MS = 10 * 60_000L      // 同功能同結果 10 分鐘內不重送
    const val HOURLY_MAX = 5                   // 本地預算：每小時
    const val DAILY_MAX = 15                   // 本地預算：每天
    const val QUEUE_MAX = 5
    const val QUEUE_TRIES = 3
    const val QUEUE_MAX_AGE_MS = 72 * HOUR_MS
    const val BACKOFF_MS = HOUR_MS             // 429 退避
    const val QUEUE_FILE = "fbq.json"
    const val PREFS = "feature_report"         // 不可用 Feedback 的 "feedback"

    val CODE_RE = Regex("^[a-z0-9_]{1,24}$")
    val VERDICTS = setOf("works", "problem")
    val RID_RE = Regex("^[0-9a-f]{16}$")
    private val RNG = java.security.SecureRandom()

    /** 每按一次回報產生一個；不存偏好、不從裝置資訊推導、不跨筆重用（匿名通道不帶識別碼） */
    fun newRid(): String = ByteArray(RID_BYTES).also { RNG.nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun validCode(code: String) = CODE_RE.matches(code) && Features.has(code)

    // ── 出口 scrub（純函式）──
    private val MAC = Regex("(?i)\\b[0-9a-f]{2}([:-][0-9a-f]{2}){5}\\b")   // 冒號或橫線分隔；不攔無分隔 12 位（誤殺太多）
    private val UID = Regex("(?i)uid=\\d+")
    private val PKG = Regex("(?<![A-Za-z0-9_.])[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*){2,}(?![A-Za-z0-9_])")

    /** 套件名→pkg#n（同名同號，[names] 可跨欄位共用）、uid=數字→uid=#、MAC→[mac] */
    fun scrub(s: String, names: MutableMap<String, Int> = HashMap()): String {
        var r = MAC.replace(s, "[mac]")
        r = UID.replace(r, "uid=#")
        return PKG.replace(r) { m -> "pkg#" + names.getOrPut(m.value) { names.size + 1 } }
    }

    // ── 白名單 diag ──
    private val MODES = setOf("simple", "custom")
    private val AUDIO = Regex("^[a-z_]{1,16}$")

    /** 只放：路由是否在跑、規則開關、模式、目標數、hold、音訊模式 */
    fun diagText(running: Boolean, ruleOn: Boolean, mode: String, targets: Int, hold: Boolean, audioMode: String): String =
        scrub(listOf(
            "route=" + (if (running) "running" else "stopped"),
            "rule=" + (if (ruleOn) "on" else "off"),
            "mode=" + (if (mode in MODES) mode else "?"),
            "targets=" + targets.coerceIn(0, 999),
            "hold=" + (if (hold) "on" else "off"),
            "audio=" + (if (AUDIO.matches(audioMode)) audioMode else "?"),
        ).joinToString("\n")).take(MAX_DIAG)

    fun audioModeName(m: Int): String = when (m) {
        0 -> "normal"; 1 -> "ringtone"; 2 -> "in_call"; 3 -> "in_communication"; 4 -> "call_screening"; else -> "other"
    }

    // ── 封包 ──
    /** 10 鍵、鍵序同 [Feedback.payload]；code、verdict 或 rid 不合法回 null；整包 UTF-8 超過上限就截 diag 重組。
     *  note 開頭 feat=<code>;rid=<16hex>;：rid 只在這裡組進封包一次，入列後原樣重送，產生端依 rid 去重 */
    fun packet(code: String, verdict: String, version: String, flavor: String, device: String, rom: String,
               mode: String, diag: String, userNote: String = "", rid: String): String? {
        if (!validCode(code) || verdict !in VERDICTS || !RID_RE.matches(rid)) return null
        val names = HashMap<String, Int>()
        val note = ("feat=$code;rid=$rid;" + scrub(userNote.trim(), names)).take(MAX_NOTE)   // 前綴不過 scrub，免得名稱替換咬到前綴
        var d = scrub(diag, names).take(MAX_DIAG)
        while (true) {
            val s = Feedback.json(listOf(
                "app" to "splitaudio",
                "verdict" to verdict,
                "version" to version.take(40),
                "flavor" to flavor.take(16),
                "device" to scrub(device, names).take(MAX_DEV_FIELD),
                "rom" to scrub(rom, names).take(MAX_DEV_FIELD),
                "mode" to mode.take(16),
                "diag" to d,
                "note" to note,
                "nick" to ""))
            if (s.toByteArray(Charsets.UTF_8).size <= MAX_PACKET_BYTES || d.isEmpty()) return s
            d = d.take(d.length / 2)
        }
    }

    // ── 節流 ──
    /** true＝可送。lastSameAt＝同功能同結果上次送的時間（0＝沒有）；sent＝近一天內各次送出時間 */
    fun allowed(now: Long, lastSameAt: Long, sent: List<Long>): Boolean {
        if (lastSameAt > 0 && Math.abs(now - lastSameAt) < THROTTLE_MS) return false
        if (sent.count { Math.abs(now - it) < HOUR_MS } >= HOURLY_MAX) return false
        if (sent.count { Math.abs(now - it) < DAY_MS } >= DAILY_MAX) return false
        return true
    }

    fun parseHist(s: String?): List<Long> = (s ?: "").split(',').mapNotNull { it.trim().toLongOrNull() }
    /** 加上這次並丟掉一天以前的 */
    fun addHist(h: List<Long>, now: Long): String = (h + now).filter { Math.abs(now - it) < DAY_MS }.joinToString(",")

    // ── 失敗分類統一出口 ──
    enum class Kind { OK, DROP, BACKOFF, RETRY }
    /** status：HTTP 狀態碼；斷網／例外＝-1 */
    /** 退避中＝現在早於退避到期、且到期不超過一個退避長度（手機時鐘往回調時，存的到期時間不算數，免得長期卡住） */
    fun inBackoff(now: Long, until: Long): Boolean = now < until && until - now <= BACKOFF_MS

    fun classify(status: Int): Kind = when {
        status in 200..299 -> Kind.OK
        status == 400 || status == 413 -> Kind.DROP
        status == 429 -> Kind.BACKOFF
        else -> Kind.RETRY   // 斷網、5xx、其他：留佇列，次數／時間到了才丟
    }

    // ── 離線佇列 ──
    data class Entry(val code: String, val verdict: String, val at: Long, val tries: Int, val body: String)

    private const val OBJ = "\\{\"c\":\"([a-z0-9_]{1,24})\",\"v\":\"(works|problem)\",\"t\":(\\d{1,18}),\"n\":(\\d{1,3}),\"b\":\"([A-Za-z0-9+/=]*)\"\\}"
    private val OBJ_RE = Regex(OBJ)
    private val FULL_RE = Regex("^\\[$OBJ(?:,$OBJ)*\\]\$")

    fun encode(l: List<Entry>): String = l.joinToString(",", "[", "]") {
        "{\"c\":\"${it.code}\",\"v\":\"${it.verdict}\",\"t\":${it.at},\"n\":${it.tries},\"b\":\"" +
            Base64.getEncoder().encodeToString(it.body.toByteArray(Charsets.UTF_8)) + "\"}"
    }

    /** 壞檔／不合格式／超過筆數上限／代碼不合格或不在表內／重試次數為負／封包超過 12KiB＝null */
    fun decode(text: String): List<Entry>? {
        val t = text.trim()
        if (t == "[]") return emptyList()
        if (!FULL_RE.matches(t)) return null
        return try {
            val l = OBJ_RE.findAll(t).map { m ->
                val g = m.groupValues
                Entry(g[1], g[2], g[3].toLong(), g[4].toInt(), String(Base64.getDecoder().decode(g[5]), Charsets.UTF_8))
            }.toList()
            if (l.size > QUEUE_MAX || l.any { !validCode(it.code) || it.tries < 0 ||
                    it.body.toByteArray(Charsets.UTF_8).size > MAX_PACKET_BYTES }) null else l
        } catch (_: Exception) { null }
    }

    /** fbq.json／fbq.json.tmp 的讀寫一律在這把鎖內（同一個 App 只有一個佇列檔）；網路送出不持鎖 */
    private val IO_LOCK = Any()

    class Queue(private val file: File) {
        /** 檔壞＝清空後回空清單 */
        fun load(): List<Entry> = synchronized(IO_LOCK) { loadLocked() }

        fun clear() = synchronized(IO_LOCK) { clearLocked() }

        /** 同功能新蓋舊，最多 [QUEUE_MAX] 筆（滿了丟最舊的） */
        fun put(e: Entry): Boolean = synchronized(IO_LOCK) {
            saveLocked((loadLocked().filter { it.code != e.code } + e).takeLast(QUEUE_MAX))
        }

        /** 鎖內「重讀→改→寫」；回改後的清單。結果與原清單相同＝不寫檔、照樣回清單（算成功）；
         *  只有需要寫而寫失敗才回 null。送出期間別的執行緒 put 進來的筆數因此不會被舊快照蓋掉 */
        fun update(f: (List<Entry>) -> List<Entry>): List<Entry>? = synchronized(IO_LOCK) {
            val o = loadLocked(); val n = f(o)
            if (n == o) n else if (saveLocked(n)) n else null
        }

        private fun loadLocked(): List<Entry> {
            if (!file.exists()) return emptyList()
            val e = try { decode(file.readText(Charsets.UTF_8)) } catch (_: Exception) { null }
            if (e == null) { clearLocked(); return emptyList() }
            return e
        }

        private fun clearLocked() {
            try { file.delete() } catch (_: Exception) {}
            try { File(file.path + ".tmp").delete() } catch (_: Exception) {}
        }

        /** 先寫暫存檔再改名；失敗＝只刪暫存檔、原檔保留、回 false（只有解碼失敗才清空） */
        private fun saveLocked(l: List<Entry>): Boolean = try {
            if (l.isEmpty()) !file.exists() || file.delete() else {   // 刪不掉＝寫入失敗（M1 中止語意）
                val tmp = File(file.path + ".tmp")
                tmp.writeText(encode(l), Charsets.UTF_8)
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            }
        } catch (_: Exception) { try { File(file.path + ".tmp").delete() } catch (_: Exception) {}; false }
    }

    class FlushResult(val ran: Boolean, val sent: List<String>, val dropped: List<Pair<String, Int>>, val backoffUntil: Long)

    /** 同一筆＝功能＋建立時間＋封包都一樣（tries 不算，送出期間可能被加過） */
    private fun same(a: Entry, b: Entry) = a.code == b.code && a.at == b.at && a.body == b.body

    /** 逐筆循序沖佇列；[running] 保證同時只有一個在跑；[send] 回 HTTP 狀態碼，斷網丟例外（或回 -1）。不加計時器、不加網路回呼。
     *  每輪在鎖內重讀取隊首、送完再在鎖內重讀並只改那一筆；送出期間新進的回報保留（同輪接著送）。 */
    fun flush(q: Queue, now: Long, backoffUntil: Long, running: AtomicBoolean, send: (String) -> Int): FlushResult {
        if (!running.compareAndSet(false, true)) return FlushResult(false, emptyList(), emptyList(), backoffUntil)
        try {
            val sent = ArrayList<String>(); val dropped = ArrayList<Pair<String, Int>>()
            var back = backoffUntil
            if (inBackoff(now, backoffUntil)) return FlushResult(true, sent, dropped, back)
            var rounds = 0
            while (rounds++ < QUEUE_MAX * QUEUE_TRIES * 4) {   // 防呆上限：送出期間一直有人塞也會停
                var head: Entry? = null
                var stale = false
                q.update { l ->
                    val h = l.firstOrNull(); head = h
                    stale = h != null && (now - h.at > QUEUE_MAX_AGE_MS || h.tries >= QUEUE_TRIES)
                    if (stale) l.drop(1) else l
                } ?: break
                val e = head ?: break
                if (stale) { dropped.add(e.code to -1); continue }
                val st = try { send(e.body) } catch (_: Exception) { -1 }
                val k = classify(st)
                if (k == Kind.RETRY && st < 0) break   // 斷網／例外：不計次、不寫檔，隊首留原地（72h 年齡上限照收）
                if (k == Kind.BACKOFF) { back = now + BACKOFF_MS; break }
                if (k == Kind.OK) sent.add(e.code)          // 2xx 當下就算送達，不以「移除成功」為條件
                val giveUp = k == Kind.RETRY && e.tries + 1 >= QUEUE_TRIES
                // 寫入失敗＝本輪立刻中止（原檔保留、隊首留原地；不重跑、不加計時器，等下次觸發）
                q.update { l ->
                    if (k == Kind.RETRY && !giveUp) l.map { if (same(it, e)) it.copy(tries = it.tries + 1) else it }
                    else l.filterNot { same(it, e) }
                } ?: break
                if (k == Kind.DROP || giveUp) dropped.add(e.code to st)
                if (k == Kind.RETRY) break   // 網路不通就不要一筆一筆試
            }
            return FlushResult(true, sent, dropped, back)
        } finally { running.set(false) }
    }

    // ── Android 薄層 ──
    enum class Outcome { SENT, QUEUED, THROTTLED, DROPPED, INVALID }

    private val flushing = AtomicBoolean(false)
    private fun sp(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun queue(c: Context) = Queue(File(c.filesDir, QUEUE_FILE))
    private fun ua(c: Context) = "SplitAudio/" + Diag.versionName(c) + " (+https://github.com/monarchsofchaos004-gif/splitaudio)"
    private fun post(c: Context, body: String): Int = Feedback.post(Feedback.endpoint(c), body, ua(c))

    /** 開頁時沖佇列（背景執行緒） */
    fun flushAsync(c: Context) {
        val app = c.applicationContext
        Thread { try { doFlush(app) } catch (_: Throwable) {} }.start()
    }

    private fun doFlush(app: Context): FlushResult {
        val p = sp(app); val old = p.getLong("backoff", 0L)
        val r = flush(queue(app), System.currentTimeMillis(), old, flushing) { post(app, it) }
        if (r.backoffUntil != old) p.edit().putLong("backoff", r.backoffUntil).apply()
        for (s in r.sent) AppLog.add("feat $s sent")
        for ((code, st) in r.dropped) AppLog.add("feat $code dropped $st")
        return r
    }

    /** 背景執行緒收集白名單狀態 */
    private fun collectDiag(app: Context): String {
        val running = try { Route.running(app) } catch (_: Throwable) { false }
        val on = try { running && Route.ruleOn(app) } catch (_: Throwable) { false }
        val am = try { audioModeName(app.getSystemService(android.media.AudioManager::class.java).mode) } catch (_: Throwable) { "?" }
        return diagText(running, on, Diag.mode(app), Outputs.all(app).size, Features.holdOnPause(app), am)
    }

    /** 背景送出（先進佇列、再沖）；done 在主執行緒 */
    fun submit(c: Context, code: String, verdict: String, note: String = "", done: (Outcome) -> Unit) {
        val app = c.applicationContext
        Thread {
            val o = try { run(app, code, verdict, note) } catch (_: Throwable) { Outcome.DROPPED }
            AppLog.add("feat $code $verdict $o")
            Handler(Looper.getMainLooper()).post { done(o) }
        }.start()
    }

    private fun run(app: Context, code: String, verdict: String, note: String): Outcome {
        if (!validCode(code) || verdict !in VERDICTS) return Outcome.INVALID
        val p = sp(app); val now = System.currentTimeMillis()
        val hist = parseHist(p.getString("hist", ""))
        val lastKey = "last_${code}_$verdict"
        if (!allowed(now, p.getLong(lastKey, 0L), hist)) return Outcome.THROTTLED
        val body = packet(code, verdict, Diag.versionName(app) + " (" + Dist.flavor + ")", Dist.flavor,
            Report.deviceName(Build.BRAND, Build.MODEL), Report.romText(Build.DISPLAY, Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
            Diag.mode(app), collectDiag(app), note, newRid()) ?: return Outcome.INVALID
        p.edit().putLong(lastKey, now).putString("hist", addHist(hist, now)).apply()
        if (queue(app).put(Entry(code, verdict, now, 0, body))) {
            val r = doFlush(app)
            return when {
                code in r.sent -> Outcome.SENT
                r.dropped.any { it.first == code } -> Outcome.DROPPED
                else -> Outcome.QUEUED
            }
        }
        // 佇列寫入失敗：降級即送不存（退避期間不送）
        if (inBackoff(now, p.getLong("backoff", 0L))) { p.edit().remove(lastKey).apply(); return Outcome.DROPPED }   // 沒送沒存＝退回節流戳（預算不退）
        val st = try { post(app, body) } catch (_: Exception) { -1 }
        if (classify(st) == Kind.BACKOFF) p.edit().putLong("backoff", now + BACKOFF_MS).apply()
        AppLog.add("feat $code direct $st")
        if (classify(st) == Kind.OK) return Outcome.SENT
        p.edit().remove(lastKey).apply()   // 沒送沒存＝退回節流戳，免得重試被誤擋
        return Outcome.DROPPED
    }
}
