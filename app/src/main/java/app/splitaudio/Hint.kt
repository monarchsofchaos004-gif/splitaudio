package app.splitaudio

/** 主畫面「為什麼沒分流、下一步做什麼」的一句話提示：判斷與優先序都在 [pick] 這一張表，MainActivity 只呼叫它（不在畫面程式再疊 if）。
 *  輸入全是布林或字串（純函式，HintTest 守住）。優先序由上而下，第一個成立的就是答案。 */
object Hint {
    enum class Kind { NONE, NEED_SHIZUKU_RUNNING, NEED_SHIZUKU_GRANT, BACKEND_DISCONNECTED, NO_APPS, SYS_REFUSED, NO_BT }

    /** 系統真的拒絕＝有數字回傳碼（fail:<次數>:-1）；fail:<次數>:x 是別的例外，不說成系統拒絕 */
    private val REFUSED = Regex("fail:\\d+:-?\\d+")

    /**
     * @param setupPending   Play 版的一次性設定還沒完成（setup != null 且沒有後端）：交給既有的設定區塊，這裡不提示
     * @param shizukuFlavor  這一版靠 Shizuku（沒有一次性設定區塊）
     * @param lastStart      [Route.lastStart]；查無 UID 比對的是轉存後的 [Route.SKIP_NO_UID]，不是腳本原始輸出
     * @param reg            路由程式對 "reg" 的回答（ok／fail:<次數>:<碼>／null＝沒拿到）
     * @param btTarget       自訂模式有 App 選了藍牙輸出
     * @param btConnected    目前有藍牙輸出裝置連著
     */
    fun pick(setupPending: Boolean, shizukuFlavor: Boolean, shizukuAlive: Boolean, shizukuGranted: Boolean, backendAlive: Boolean,
             lastStart: String, reg: String?, custom: Boolean, btTarget: Boolean, btConnected: Boolean): Kind =
        listOf(
            Kind.NONE to setupPending,
            Kind.NEED_SHIZUKU_RUNNING to (shizukuFlavor && !shizukuAlive),
            Kind.NEED_SHIZUKU_GRANT to (shizukuFlavor && shizukuAlive && !shizukuGranted),
            Kind.BACKEND_DISCONNECTED to !backendAlive,
            Kind.NO_APPS to (lastStart == Route.SKIP_NO_UID),
            Kind.SYS_REFUSED to (reg != null && REFUSED.matches(reg)),
            Kind.NO_BT to ((!custom || btTarget) && !btConnected),
        ).firstOrNull { it.second }?.first ?: Kind.NONE

    /** 對應的白話字串資源（NONE＝不顯示） */
    fun textRes(k: Kind): Int = when (k) {
        Kind.NONE -> 0
        Kind.NEED_SHIZUKU_RUNNING -> R.string.hint_shz_running
        Kind.NEED_SHIZUKU_GRANT -> R.string.hint_shz_grant
        Kind.BACKEND_DISCONNECTED -> R.string.hint_backend_off
        Kind.NO_APPS -> R.string.hint_no_apps
        Kind.SYS_REFUSED -> R.string.hint_sys_refused
        Kind.NO_BT -> R.string.hint_no_bt
    }
}
