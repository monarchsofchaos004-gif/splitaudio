package app.splitaudio

import app.splitaudio.FeatureReport.Entry
import app.splitaudio.FeatureReport.Queue
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FeatureReportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val T0 = 1_000_000_000_000L
    private val RID0 = "0123456789abcdef"
    private val RID_SAMPLE = "feat=hold_pause;rid=0123456789abcdef;"   // 契約樣本：sa_devdata_gen.py 自測用同一字面值
    private fun pk(code: String = "hold_pause", verdict: String = "works", diag: String = "route=running", note: String = "", rid: String = RID0) =
        FeatureReport.packet(code, verdict, "0.5.12 (fdroid)", "fdroid", "Pixel 8", "AP1A, Android 14 (API 34)", "simple", diag, note, rid)
    private fun keys(json: String) = Regex("(?:^\\{|,)\"([a-z]+)\":\"").findAll(json).map { it.groupValues[1] }.toList()
    private fun entry(code: String, at: Long = T0, tries: Int = 0, body: String = "{\"x\":\"$code\"}") = Entry(code, "works", at, tries, body)
    private fun queue() = Queue(File(tmp.root, "fbq.json"))

    // ── scrub ──
    @Test fun scrubPackageUidMac() {
        val s = FeatureReport.scrub("pkg com.spotify.music and com.tencent.mm uid=10234 mac AA:bb:01:02:03:0F, again com.spotify.music")
        assertFalse(s.contains("spotify")); assertFalse(s.contains("tencent")); assertFalse(s.contains("10234"))
        assertFalse(s.contains("AA:bb", ignoreCase = true))
        assertTrue(s.contains("uid=#")); assertTrue(s.contains("[mac]"))
        assertEquals(2, Regex("pkg#1").findAll(s).count())   // 同名同號
        assertEquals(1, Regex("pkg#2").findAll(s).count())
    }

    @Test fun scrubKeepsPlainText() {
        assertEquals("route=running 0.5.12 approute.sh", FeatureReport.scrub("route=running 0.5.12 approute.sh"))
    }

    @Test fun diagWhitelistOnly() {
        val d = FeatureReport.diagText(true, false, "custom", 3, true, "normal")
        assertEquals("route=running\nrule=off\nmode=custom\ntargets=3\nhold=on\naudio=normal", d)
        val bad = FeatureReport.diagText(false, false, "com.evil.app", 1, false, "com.evil.app")
        assertFalse(bad.contains("evil")); assertTrue(bad.contains("mode=?")); assertTrue(bad.contains("audio=?"))
    }

    // ── 封包 ──
    @Test fun packetTenKeysAndNote() {
        val s = pk(note = "hi com.foo.bar uid=77")!!
        assertEquals(listOf("app", "verdict", "version", "flavor", "device", "rom", "mode", "diag", "note", "nick"), keys(s))
        assertTrue(s.contains("\"note\":\"feat=hold_pause;"))
        assertFalse(s.contains("foo.bar")); assertFalse(s.contains("uid=77"))
        assertTrue(s.contains("\"nick\":\"\""))
        assertTrue(s.contains("\"app\":\"splitaudio\""))
    }

    @Test fun packetScrubsDiagToo() {
        val s = pk(diag = "x com.secret.app y uid=5 00:11:22:33:44:55")!!
        assertFalse(s.contains("secret")); assertFalse(s.contains("uid=5")); assertFalse(s.contains("00:11"))
    }

    @Test fun packetSizeLimits() {
        val big = "\u0001".repeat(10000)   // 每字元 JSON 轉義成 6 位元組
        val s = pk(diag = big)!!
        assertTrue(s.toByteArray(Charsets.UTF_8).size <= FeatureReport.MAX_PACKET_BYTES)
        assertEquals(10, keys(s).size)
        val long = pk(diag = "a".repeat(9000))!!
        assertTrue(long.length < 5000)   // diag ≤ 4000
        assertTrue(long.contains("a".repeat(4000)) && !long.contains("a".repeat(4001)))
    }

    @Test fun badCodeOrVerdictRejected() {
        for (c in listOf("", "Hold", "hold-pause", "hold pause", "not_in_table", "a".repeat(25), "hold_pause;x"))
            assertNull(c, pk(code = c))
        assertNull(pk(verdict = "maybe"))
        assertNotNull(pk())
    }

    @Test fun featuresTableValid() {
        val codes = Features.ALL.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
        for (c in codes) assertTrue(c, FeatureReport.CODE_RE.matches(c))
        assertEquals(listOf("route_simple", "hold_pause"), Features.ALL.filter { it.flagship }.map { it.code })   // 主打恰好這兩項
        assertEquals(listOf("route_simple", "route_custom", "hold_pause", "app_volume", "dev_volume", "vol_key", "mic_keep",
            "multi_focus", "feat_report"), codes)                                                             // 九項全留、順序不變
    }

    // ── 節流 ──
    @Test fun throttleSameFeature10Min() {
        assertTrue(FeatureReport.allowed(T0, 0L, emptyList()))
        assertFalse(FeatureReport.allowed(T0 + 9 * 60_000L, T0, emptyList()))
        assertTrue(FeatureReport.allowed(T0 + 10 * 60_000L, T0, emptyList()))
    }

    @Test fun throttleHourlyAndDaily() {
        val four = (0 until 4).map { T0 - it * 1000L }
        assertTrue(FeatureReport.allowed(T0, 0L, four))
        assertFalse(FeatureReport.allowed(T0, 0L, four + (T0 - 5000L)))   // 第 6 則（小時 5 則）
        // 一小時後小時額度恢復
        assertTrue(FeatureReport.allowed(T0 + FeatureReport.HOUR_MS + 10_000L, 0L, four + (T0 - 5000L)))
        // 一天 15 則：分散在不同小時
        val day = (0 until 15).map { T0 - it * 2 * FeatureReport.HOUR_MS / 2 }   // 每 1 小時一則
        assertFalse(FeatureReport.allowed(T0, 0L, day))
        assertTrue(FeatureReport.allowed(T0, 0L, day.take(14)))
    }

    @Test fun histRoundTripPrunes() {
        val h = FeatureReport.parseHist(FeatureReport.addHist(listOf(T0 - 2 * FeatureReport.DAY_MS, T0 - 1000), T0))
        assertEquals(listOf(T0 - 1000, T0), h)
        assertEquals(emptyList<Long>(), FeatureReport.parseHist("junk,,"))
    }

    // ── 失敗分類 ──
    @Test fun classify() {
        assertEquals(FeatureReport.Kind.OK, FeatureReport.classify(200))
        assertEquals(FeatureReport.Kind.DROP, FeatureReport.classify(400))
        assertEquals(FeatureReport.Kind.DROP, FeatureReport.classify(413))
        assertEquals(FeatureReport.Kind.BACKOFF, FeatureReport.classify(429))
        assertEquals(FeatureReport.Kind.RETRY, FeatureReport.classify(503))
        assertEquals(FeatureReport.Kind.RETRY, FeatureReport.classify(-1))
    }

    // ── 佇列 ──
    @Test fun queueMaxFiveAndOverwrite() {
        val q = queue()
        listOf("route_simple", "route_custom", "hold_pause", "app_volume", "dev_volume", "vol_key").forEachIndexed { i, c -> assertTrue(q.put(entry(c, T0 + i))) }
        val l = q.load()
        assertEquals(5, l.size)
        assertEquals("route_custom", l.first().code)   // 最舊的被擠掉
        assertTrue(q.put(entry("hold_pause", T0 + 99, body = "NEW")))
        val l2 = q.load()
        assertEquals(5, l2.size)
        assertEquals(1, l2.count { it.code == "hold_pause" })
        assertEquals("NEW", l2.first { it.code == "hold_pause" }.body)
    }

    @Test fun queueStoresBodyBytesExactly() {
        val body = "{\"note\":\"feat=hold_pause;中文 \\\" \\n\"}"
        val q = queue(); q.put(entry("hold_pause", body = body))
        assertEquals(body, q.load().single().body)
    }

    @Test fun queueCorruptCleared() {
        val f = File(tmp.root, "fbq.json")
        for (junk in listOf("not json", "[{\"c\":\"hold_pause\"}]", "[{\"c\":\"nope_code\",\"v\":\"works\",\"t\":1,\"n\":0,\"b\":\"eA==\"}]", "")) {
            f.writeText(junk)
            assertEquals(emptyList<Entry>(), Queue(f).load())
            assertFalse(f.exists())
        }
    }

    /** 讓下一次寫入失敗：在暫存檔位置放一個非空目錄（寫不進、也刪不掉） */
    private fun blockWrites() { val d = File(tmp.root, "fbq.json.tmp"); d.mkdirs(); File(d, "x").writeText("x") }
    private fun unblockWrites() { File(tmp.root, "fbq.json.tmp").deleteRecursively() }

    @Test fun queueWriteFailureKeepsOriginal() {
        val q = queue()
        assertTrue(q.put(entry("hold_pause")))
        blockWrites()
        assertFalse(q.put(entry("route_simple")))        // 寫失敗回 false
        unblockWrites()
        assertEquals(listOf("hold_pause"), q.load().map { it.code })   // 原檔保留、不清空
    }

    @Test fun updateUnchangedDoesNotWrite() {
        val q = queue(); q.put(entry("hold_pause")); q.put(entry("route_simple"))
        blockWrites()
        assertEquals(2, q.update { it }?.size)           // 沒變＝不寫，照樣算成功
        assertNull(q.update { it.drop(1) })              // 要寫而寫不進＝null（剩 1 筆要寫檔；清空是刪檔不受影響）
        unblockWrites()
        assertEquals(2, q.load().size)
    }

    // ── 解碼驗值 ──
    @Test fun decodeRejectsIllegal() {
        val ok = entry("hold_pause")
        assertEquals(listOf(ok), FeatureReport.decode(FeatureReport.encode(listOf(ok))))
        val full = entry("hold_pause", body = "x".repeat(FeatureReport.MAX_PACKET_BYTES))   // 剛好滿載＝合法（比解碼後位元組）
        assertNotNull(FeatureReport.decode(FeatureReport.encode(listOf(full))))
        val six = listOf("route_simple", "route_custom", "hold_pause", "app_volume", "dev_volume", "vol_key").map { entry(it) }
        assertNull(FeatureReport.decode(FeatureReport.encode(six)))                                      // 超過 5 筆
        assertNull(FeatureReport.decode(FeatureReport.encode(listOf(entry("hold_pause", tries = -1)))))  // 次數負
        assertNull(FeatureReport.decode(FeatureReport.encode(listOf(entry("nope_code")))))               // 不在功能表
        assertNull(FeatureReport.decode(FeatureReport.encode(listOf(entry("hold_pause",
            body = "x".repeat(FeatureReport.MAX_PACKET_BYTES + 1))))))                                   // 超過 12KiB
    }

    // ── scrub：橫線 MAC、裝置欄截 64 ──
    @Test fun scrubDashMacAndDeviceCap() {
        assertEquals("bt [mac] ok", FeatureReport.scrub("bt 0a-1B-2c-3D-4e-5F ok"))
        val s = pk(diag = "route=running")
        assertNotNull(s)
        val dev = FeatureReport.packet("hold_pause", "works", "0.6", "fdroid", "d".repeat(100), "r".repeat(100), "simple", "", "", RID0)!!
        assertTrue(dev.contains("\"device\":\"" + "d".repeat(64) + "\""))
        assertTrue(dev.contains("\"rom\":\"" + "r".repeat(64) + "\""))
        val mac = FeatureReport.packet("hold_pause", "works", "0.6", "fdroid", "Pixel 0a-1B-2c-3D-4e-5F", "rom", "simple", "", "", RID0)!!
        assertFalse(mac.contains("4e-5F")); assertTrue(mac.contains("[mac]"))
    }

    // ── 退避：時鐘往回調不卡住 ──
    @Test fun backoffIgnoresClockRollback() {
        assertTrue(FeatureReport.inBackoff(T0, T0 + FeatureReport.BACKOFF_MS))
        assertFalse(FeatureReport.inBackoff(T0, T0))
        assertFalse(FeatureReport.inBackoff(T0, T0 + 10 * FeatureReport.HOUR_MS))   // 存的到期遠在未來＝時鐘被往回調
        val q = queue(); q.put(entry("hold_pause"))
        val r = flush(q, back = T0 + 10 * FeatureReport.HOUR_MS) { 200 }
        assertEquals(listOf("hold_pause"), r.sent)
    }

    // ── 沖送中寫入失敗即中止（M1）：2 筆以上，三情境各驗 send 只 1 次、原檔不變、running 釋放後再觸發能送完 ──
    private fun m1(status: Int, expectSent: Boolean) {
        val q = queue(); q.put(entry("hold_pause")); q.put(entry("route_simple"))
        val f = File(tmp.root, "fbq.json"); val before = f.readBytes()
        val running = AtomicBoolean(false)
        val calls = ArrayList<String>()
        blockWrites()
        val r = flush(q, running = running) { calls.add(it); status }
        unblockWrites()
        assertEquals(listOf(entry("hold_pause").body), calls)          // 只送 1 次：沒重送、沒送第二筆
        assertTrue(before.contentEquals(f.readBytes()))                // 原檔逐位元不變
        assertFalse(running.get())                                      // 已釋放
        assertEquals(if (expectSent) listOf("hold_pause") else emptyList<String>(), r.sent)   // 2xx＝當下記送達
        assertTrue(r.dropped.isEmpty())
        val again = ArrayList<String>()
        val r2 = flush(q, running = running) { again.add(it); 200 }   // 解除寫入失敗後再觸發
        assertTrue(r2.ran)
        assertEquals(listOf(entry("hold_pause").body, entry("route_simple").body), again)
        assertTrue(q.load().isEmpty())
    }

    @Test fun m1OkThenRemoveFails() = m1(200, true)
    @Test fun m1BadRequestThenRemoveFails() = m1(400, false)
    @Test fun m1ServerErrorThenTriesWriteFails() = m1(503, false)

    @Test fun m1SendThrowsReleasesRunning() {
        val q = queue(); q.put(entry("hold_pause")); q.put(entry("route_simple"))
        val running = AtomicBoolean(false)
        var calls = 0
        val r = flush(q, running = running) { calls++; throw IOException("down") }   // 斷網例外＝暫時失敗
        assertTrue(r.ran); assertEquals(1, calls); assertFalse(running.get())
        assertEquals(0, q.load().first().tries)                          // 斷網不計次
        try { flush(q, running = running) { throw OutOfMemoryError("boom") }; fail() } catch (_: OutOfMemoryError) {}
        assertFalse(running.get())                                      // 連 Error 穿出去也在 finally 放開
        assertTrue(flush(q, running = running) { 200 }.ran)
        assertTrue(q.load().isEmpty())
    }

    @Test fun flushStaleHeadWriteFailsStops() {
        val q = queue(); q.put(entry("hold_pause", at = T0 - FeatureReport.QUEUE_MAX_AGE_MS - 1)); q.put(entry("route_simple"))
        blockWrites()
        var calls = 0
        val r = flush(q) { calls++; 200 }
        unblockWrites()
        assertEquals(0, calls); assertTrue(r.dropped.isEmpty())   // 丟過期筆寫不進＝停，不誤報已丟、也不送後面那筆
        assertEquals(2, q.load().size)
    }

    // ── rid 一次性編號（同一筆重送不重計、兩次獨立回報不誤併）──
    private val RID_NOTE = Regex("\"note\":\"feat=([a-z0-9_]{1,24});rid=([0-9a-f]{16});")
    private fun ridOf(s: String) = RID_NOTE.find(s)!!.groupValues[2]

    @Test fun ridContractSample() {
        val s = pk()!!
        assertTrue(s.contains("\"note\":\"$RID_SAMPLE"))
        assertEquals(10, keys(s).size)
    }

    @Test fun newRidFormatAndUnique() {
        val rids = (1..1000).map { FeatureReport.newRid() }
        assertTrue(rids.all { FeatureReport.RID_RE.matches(it) })
        assertEquals(1000, rids.toSet().size)
    }

    @Test fun ridInvalidRejected() {
        for (bad in listOf("", "0123456789abcde", "0123456789abcdef0", "0123456789ABCDEF", "0123456789abcdeg", "0123456789abcdef\n"))
            assertNull(bad, pk(rid = bad))
    }

    @Test fun ridPrefixNotScrubbed() {
        val s = pk(note = "com.foo.bar uid=77 0a-1b-2c-3d-4e-5f")!!
        assertTrue(s.contains("\"note\":\"${RID_SAMPLE}pkg#1 uid=# [mac]\""))
        assertFalse(s.contains("com.foo")); assertFalse(s.contains("uid=77")); assertFalse(s.contains("0a-1b"))
    }

    @Test fun ridKeptWhenDiagTruncated() {
        val s = pk(diag = "中".repeat(5000))!!
        assertTrue(s.toByteArray(Charsets.UTF_8).size <= FeatureReport.MAX_PACKET_BYTES)
        assertTrue(s.contains("\"note\":\"$RID_SAMPLE"))
    }

    @Test fun ridResendSameBytes() {
        val body = pk(rid = FeatureReport.newRid())!!
        val q = queue(); assertTrue(q.put(entry("hold_pause", body = body)))
        val seen = ArrayList<String>()
        flush(q) { seen.add(it); -1 }                                      // 第一次：回應遺失（-1）
        val r = flush(q) { seen.add(it); 200 }                             // 第二次：收到
        assertEquals(2, seen.size)
        assertEquals(body, seen[0]); assertEquals(seen[0], seen[1])        // 原樣重送：同 rid、位元組相同
        assertEquals(ridOf(body), ridOf(seen[1]))
        assertEquals(listOf("hold_pause"), r.sent); assertTrue(q.load().isEmpty())
    }

    @Test fun ridTwoIndependentReportsDistinct() {
        val a = pk(rid = FeatureReport.newRid())!!; val b = pk(rid = FeatureReport.newRid())!!   // 同功能、同結果、同機型、同內容
        assertEquals(a.replace(ridOf(a), ""), b.replace(ridOf(b), ""))     // 除 rid 外完全相同
        assertTrue(ridOf(a) != ridOf(b))                                   // 產生端不會誤併
    }

    private fun flush(q: Queue, now: Long = T0, back: Long = 0L, running: AtomicBoolean = AtomicBoolean(false), send: (String) -> Int) =
        FeatureReport.flush(q, now, back, running, send)

    @Test fun flushOkSendsInOrderAndEmpties() {
        val q = queue(); q.put(entry("route_simple")); q.put(entry("hold_pause"))
        val order = ArrayList<String>()
        val r = flush(q) { order.add(it); 200 }
        assertEquals(2, order.size); assertTrue(order[0].contains("route_simple"))
        assertEquals(listOf("route_simple", "hold_pause"), r.sent)
        assertEquals(emptyList<Entry>(), q.load())
    }

    @Test fun flush400And413Dropped() {
        val q = queue(); q.put(entry("route_simple")); q.put(entry("hold_pause"))
        val codes = ArrayDeque(listOf(400, 413))
        val r = flush(q) { codes.removeFirst() }
        assertEquals(listOf("route_simple" to 400, "hold_pause" to 413), r.dropped)
        assertTrue(r.sent.isEmpty()); assertTrue(q.load().isEmpty())
    }

    @Test fun flush429BacksOffAndKeeps() {
        val q = queue(); q.put(entry("route_simple")); q.put(entry("hold_pause"))
        val n = AtomicInteger()
        val r = flush(q) { n.incrementAndGet(); 429 }
        assertEquals(1, n.get())   // 停止本次沖送
        assertEquals(T0 + FeatureReport.BACKOFF_MS, r.backoffUntil)
        assertEquals(2, q.load().size); assertEquals(0, q.load()[0].tries)
        // 退避期間不送
        val n2 = AtomicInteger()
        flush(q, now = T0 + 1000, back = r.backoffUntil) { n2.incrementAndGet(); 200 }
        assertEquals(0, n2.get())
        // 退避過後再送
        val r3 = flush(q, now = T0 + FeatureReport.BACKOFF_MS, back = r.backoffUntil) { 200 }
        assertEquals(2, r3.sent.size)
    }

    @Test fun flushNetworkDownKeepsWithoutCounting() {
        val q = queue(); q.put(entry("route_simple")); q.put(entry("hold_pause"))
        val n = AtomicInteger()
        val boom: (String) -> Int = { n.incrementAndGet(); throw IOException("down") }
        repeat(5) { i ->
            val r = flush(q, send = boom)
            assertEquals(i + 1, n.get())                              // 每輪只試隊首 1 次，沒往下試
            assertTrue(r.dropped.isEmpty()); assertTrue(r.sent.isEmpty())
        }
        assertEquals(listOf(0, 0), q.load().map { it.tries })         // 斷網不計次、不丟
        val r = flush(q) { 200 }
        assertEquals(listOf("route_simple", "hold_pause"), r.sent)
        assertTrue(q.load().isEmpty())
    }

    @Test fun flush5xxDropsAfter3() {
        val q = queue(); q.put(entry("route_simple")); q.put(entry("hold_pause"))
        flush(q) { 503 }; assertEquals(1, q.load()[0].tries); assertEquals(2, q.load().size)
        flush(q) { 503 }; assertEquals(2, q.load()[0].tries)
        val r = flush(q) { 503 }                           // 有回應的可重試碼第 3 次＝丟
        assertEquals(1, q.load().size)
        assertEquals("route_simple" to 503, r.dropped.single())
    }

    @Test fun flush5xxKeeps() {
        val q = queue(); q.put(entry("hold_pause"))
        val r = flush(q) { 503 }
        assertTrue(r.sent.isEmpty()); assertEquals(1, q.load().size); assertEquals(1, q.load()[0].tries)
    }

    @Test fun flushDropsAfter72h() {
        val q = queue(); q.put(entry("hold_pause", at = T0)); q.put(entry("route_simple", at = T0 + FeatureReport.QUEUE_MAX_AGE_MS))
        val sent = ArrayList<String>()
        val r = flush(q, now = T0 + FeatureReport.QUEUE_MAX_AGE_MS + 1) { sent.add(it); 200 }
        assertEquals(listOf("hold_pause" to -1), r.dropped)
        assertEquals(1, sent.size); assertTrue(sent[0].contains("route_simple"))
    }

    @Test fun flushCorruptQueueIsEmptyAndHarmless() {
        File(tmp.root, "fbq.json").writeText("###")
        val r = flush(queue()) { 200 }
        assertTrue(r.ran); assertTrue(r.sent.isEmpty())
    }

    @Test fun flushRunsOnlyOnce() {
        val q = queue(); q.put(entry("hold_pause"))
        val running = AtomicBoolean(false)
        val inSend = CountDownLatch(1); val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val t = Thread { flush(q, running = running) { calls.incrementAndGet(); inSend.countDown(); release.await(5, TimeUnit.SECONDS); 200 } }
        t.start()
        assertTrue(inSend.await(5, TimeUnit.SECONDS))
        val second = flush(q, running = running) { calls.incrementAndGet(); 200 }   // 第一個還在跑
        assertFalse(second.ran)
        release.countDown(); t.join(5000)
        assertEquals(1, calls.get())
        assertFalse(running.get())   // 跑完會放開，之後又能跑
        assertTrue(flush(q, running = running) { 200 }.ran)
    }

    // ── 退件修正：送出期間別的執行緒寫佇列不掉件 ──
    @Test fun flushKeepsEntryPutDuringSend() {
        val q = queue(); q.put(entry("route_simple"))
        val inSend = CountDownLatch(1); val release = CountDownLatch(1)
        val t = Thread { flush(q) { inSend.countDown(); release.await(5, TimeUnit.SECONDS); 503 } }   // 伺服器暫時錯誤（計次）
        t.start()
        assertTrue(inSend.await(5, TimeUnit.SECONDS))
        assertTrue(q.put(entry("hold_pause", T0 + 1)))   // 送出中途新進一筆
        release.countDown(); t.join(5000)
        val l = q.load()
        assertEquals(listOf("route_simple", "hold_pause"), l.map { it.code })
        assertEquals(1, l[0].tries); assertEquals(0, l[1].tries)
    }

    @Test fun flushOkDoesNotRemoveNewerSameFeature() {
        val q = queue(); q.put(entry("hold_pause", body = "OLD"))
        val inSend = CountDownLatch(1); val release = CountDownLatch(1)
        val bodies = ArrayList<String>()
        val t = Thread { flush(q) { b -> synchronized(bodies) { bodies.add(b) }; if (b == "OLD") { inSend.countDown(); release.await(5, TimeUnit.SECONDS); 503 } else 503 } }
        t.start()
        assertTrue(inSend.await(5, TimeUnit.SECONDS))
        assertTrue(q.put(entry("hold_pause", T0 + 1, body = "NEW")))   // 同功能新蓋舊
        release.countDown(); t.join(5000)
        val l = q.load()
        assertEquals(1, l.size); assertEquals("NEW", l[0].body); assertEquals(0, l[0].tries)
        val r = flush(q) { 200 }
        assertEquals(listOf("hold_pause"), r.sent); assertEquals(emptyList<Entry>(), q.load())
    }

    @Test fun concurrentPutsKeepFive() {
        val codes = listOf("route_simple", "route_custom", "hold_pause", "app_volume", "dev_volume", "vol_key", "mic_keep", "multi_focus")   // 8 執行緒
        repeat(30) {
            val q = queue(); q.clear()
            val go = CountDownLatch(1); val fails = AtomicInteger()
            val ts = codes.mapIndexed { i, c -> Thread { go.await(5, TimeUnit.SECONDS); if (!q.put(entry(c, T0 + i))) fails.incrementAndGet() } }
            ts.forEach { it.start() }; go.countDown(); ts.forEach { it.join(5000) }
            assertEquals(0, fails.get())
            val l = q.load()
            assertEquals(5, l.size); assertEquals(5, l.map { it.code }.toSet().size)
        }
    }

    // ── 入口判重 ──
    @Test fun entryDedup() {
        assertTrue(Features.entryNeeded(emptyList()))
        assertTrue(Features.entryNeeded(listOf(null, "other")))
        assertFalse(Features.entryNeeded(listOf(null, Features.BTN_TAG)))
    }
}
