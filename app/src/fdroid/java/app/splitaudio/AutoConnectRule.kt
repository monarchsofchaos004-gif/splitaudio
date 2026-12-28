package app.splitaudio

import java.security.MessageDigest

/** 藍牙輸出裝置「空閒自動連」要不要試一次（純函式，本輪不接線、不加權限、不加畫面開關）。
 *  平台限制：一般 App 不能發起 A2DP 連線，唯一路徑是 Shizuku 身分呼叫隱藏介面（各版本簽章不同）；
 *  傳統藍牙在連線前無法得知耳機是否正被別支手機使用，「不搶連」只做到本機側保守條件。
 *  逐裝置：每台裝置一份 [State]；沒設定＝關。 */
object AutoConnectRule {
    // ── 變化點（冷卻與退避）──
    const val MANUAL_HOLD_MS = 30 * 60_000L          // 使用者手動斷線後 30 分鐘內不連
    const val BACKOFF_BASE_MS = 10 * 60_000L         // 失敗退避 10 分鐘起倍增
    const val BACKOFF_MAX_MS = 6 * 60 * 60_000L      // 退避上限 6 小時
    const val MIN_GAP_MS = 5 * 60_000L               // 兩次嘗試至少隔 5 分鐘

    /** 擋下原因依判斷順序排列；[TRY]＝全部通過，本次觸發試一次 */
    enum class Reason { DISABLED, UNKNOWN_STATE, CONNECTED, IN_CALL, PLAYING, OTHER_OUTPUT, MANUAL_DISCONNECT, BACKOFF, TOO_SOON, TRY }

    data class Decision(val tryNow: Boolean, val reason: Reason)

    /** enabled＝null 表示沒設定（等同關）；四個狀態欄 null＝取不到（未知）→ 保守不試（[Reason.UNKNOWN_STATE]）。
     *  時間一律用單調鐘（SystemClock.elapsedRealtime）、只存記憶體；毫秒，0＝沒有；比 now 還晚的時間戳＝時鐘狀態未知 → 保守不試（UNKNOWN_STATE；時間追上後自動恢復，不會卡死）。 */
    data class State(
        val enabled: Boolean?,
        val connected: Boolean?,
        val inCall: Boolean?,
        val playing: Boolean?,
        val otherOutput: Boolean?,
        val now: Long,
        val manualDisconnectAt: Long = 0L,
        val failures: Int = 0,
        val lastFailAt: Long = 0L,
        val lastTryAt: Long = 0L,
    )

    /** 連續失敗 n 次後的退避長度：0 次＝0；1 次＝10 分鐘，之後倍增，上限 6 小時 */
    fun backoffMs(failures: Int): Long {
        if (failures <= 0) return 0L
        var ms = BACKOFF_BASE_MS
        repeat(minOf(failures - 1, 16)) { ms = minOf(ms * 2, BACKOFF_MAX_MS) }
        return minOf(ms, BACKOFF_MAX_MS)
    }

    private fun no(r: Reason) = Decision(false, r)

    /** 時鐘防呆：時間戳晚於 now（時鐘倒退或來源錯）＝時間不可信 */
    fun clockSuspect(s: State): Boolean =
        s.manualDisconnectAt > s.now || s.lastFailAt > s.now || s.lastTryAt > s.now

    fun decide(s: State): Decision {
        if (s.enabled != true) return no(Reason.DISABLED)
        if (s.connected == null || s.inCall == null || s.playing == null || s.otherOutput == null || clockSuspect(s)) return no(Reason.UNKNOWN_STATE)
        val manual = s.manualDisconnectAt
        val failAt = s.lastFailAt
        val tryAt = s.lastTryAt
        return when {
            s.connected -> no(Reason.CONNECTED)
            s.inCall -> no(Reason.IN_CALL)
            s.playing -> no(Reason.PLAYING)
            s.otherOutput -> no(Reason.OTHER_OUTPUT)
            manual > 0 && s.now - manual < MANUAL_HOLD_MS -> no(Reason.MANUAL_DISCONNECT)
            s.failures > 0 && failAt > 0 && s.now - failAt < backoffMs(s.failures) -> no(Reason.BACKOFF)
            tryAt > 0 && s.now - tryAt < MIN_GAP_MS -> no(Reason.TOO_SOON)
            else -> Decision(true, Reason.TRY)
        }
    }

    /** 裝置鍵＝(本機鹽＋位址) 的 SHA-256 前 16 碼；不用顯示名稱，也不保存原始位址 */
    fun deviceKey(address: String, salt: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest((salt + "|" + address.uppercase()).toByteArray(Charsets.UTF_8))
        return d.take(8).joinToString("") { "%02x".format(it) }
    }

    /** 日誌只記 dev#n（n＝裝置在本機清單中的序號，從 1 起） */
    fun logName(index: Int): String = "dev#" + (index + 1)
}
