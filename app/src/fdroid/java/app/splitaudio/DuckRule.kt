package app.splitaudio

/** 聽到講話時降音量的「還原」邏輯（只交模組，不接線、不加錄音權限、沒有開關）。
 *  有效音量＝使用者音量×係數；係數只存在記憶體，永不寫入每 App 音量檔（使用者設定不被覆寫）。
 *  五種強制還原（係數回 1）：①進程啟動（新物件一律 1）②異常（[guard] 內任何例外）③通話介入
 *  ④使用者調音量（立即取消降音、採用新值）⑤降音超過 [TIMEOUT_MS]。 */
class DuckRule(private val clock: () -> Long) {
    companion object {
        // ── 變化點（降音係數與超時）──
        const val MIN_FACTOR = 0.1f
        const val MAX_FACTOR = 1f
        const val TIMEOUT_MS = 30_000L

        /** 非有限值（NaN、無限大）當 1；其餘夾在 0.1～1 */
        fun clamp(f: Float): Float = if (!f.isFinite()) 1f else f.coerceIn(MIN_FACTOR, MAX_FACTOR)

        /** 相乘不覆寫：回傳新值，不動傳入的使用者音量 */
        fun effective(userVolume: Float, factor: Float): Float = userVolume * clamp(factor)
    }

    @Volatile private var factor = 1f
    @Volatile private var since = 0L

    /** 目前係數；降音超過 [TIMEOUT_MS]（或時鐘倒退）就自動還原成 1 */
    fun factor(): Float {
        val f = factor
        if (f < 1f) {
            val age = clock() - since
            if (age < 0 || age >= TIMEOUT_MS) { restore(); return 1f }
        }
        return f
    }

    fun duck(f: Float) = guard {
        val c = clamp(f)
        if (c >= 1f) restore() else { since = clock(); factor = c }
    }

    fun effective(userVolume: Float): Float = effective(userVolume, factor())

    fun onCall() = restore()

    /** 使用者自己調了音量：取消降音，回傳要採用的新值（原樣） */
    fun onUserVolume(newVolume: Float): Float { restore(); return newVolume }

    fun restore() { factor = 1f; since = 0L }

    /** 任何例外路徑都回 1，例外不往外丟 */
    fun guard(block: () -> Unit) {
        try { block() } catch (_: Throwable) { restore() }
    }
}
