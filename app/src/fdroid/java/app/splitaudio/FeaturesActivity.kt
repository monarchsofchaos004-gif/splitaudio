package app.splitaudio

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** 免費版功能清單頁：每項「能用／異常」一鍵回報（只送本 App 狀態）＋「暫停後保持分流」開關。UI 用程式碼建，不加 layout xml。 */
class FeaturesActivity : Activity() {
    private var health: Map<String, Features.Health> = emptyMap()

    companion object {
        // 連點開關：同時只跑一條「停再啟」，跑的期間又切過就收尾後再跑一次（進程級單例）
        private val applying = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile private var again = false
        fun applyOnce(app: android.content.Context) {
            again = true
            if (!applying.compareAndSet(false, true)) return
            Thread {
                try { while (again) { again = false; try { Route.apply(app) } catch (_: Throwable) {} } }
                finally { applying.set(false) }
                if (again) applyOnce(app)
            }.start()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun btn(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 14f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(color) }
        stateListAnimator = null
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), dp(6), dp(4), dp(2)) }
        setOnClickListener { onClick() }
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(12))
        background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(Color.WHITE) }
        elevation = dp(3).toFloat()
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = getString(R.string.ft_title)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(MainActivity.C_BG_TOP, MainActivity.C_BG_BOTTOM))
        }
        root.addView(text("🧩 " + getString(R.string.ft_title), 22f, MainActivity.C_PURPLE, true).apply { setPadding(0, 0, 0, dp(8)) })
        root.addView(text(getString(R.string.ft_intro), 13f, MainActivity.C_TEXT_2).apply { setPadding(0, 0, 0, dp(6)) })
        root.addView(text("🔁 " + getString(R.string.ft_loop), 12f, MainActivity.C_TEXT_2).apply { setPadding(0, 0, 0, dp(10)) })

        // 暫停後保持分流（免費版主打）：切換後走既有「停再啟」路徑，不做熱更新
        root.addView(card().apply {
            val sw = Switch(this@FeaturesActivity).apply {
                text = getString(R.string.ft_hold_switch); textSize = 16f; setTextColor(MainActivity.C_TEXT)
                isChecked = Features.holdOnPause(this@FeaturesActivity)
                setOnCheckedChangeListener { _, on ->
                    Features.setHoldOnPause(this@FeaturesActivity, on)
                    applyOnce(applicationContext)
                }
            }
            addView(sw)
            addView(text(getString(R.string.ft_hold_switch_d), 12f, MainActivity.C_TEXT_2))
        })
        root.addView(text("🔒 " + getString(R.string.ft_privacy), 12f, MainActivity.C_TEXT_2).apply { setPadding(dp(4), 0, dp(4), dp(10)) })

        health = Features.loadHealth(this)
        for (it in Features.ALL) root.addView(featureCard(it))

        setContentView(ScrollView(this).apply { addView(root) })
        FeatureReport.flushAsync(this)   // 開頁沖一次離線佇列
    }

    private fun featureCard(f: Features.Item) = card().apply {
        val head = (if (f.flagship) "★ " else "") + getString(f.title)
        addView(text(head, 16f, if (f.flagship) MainActivity.C_ORANGE else MainActivity.C_TEXT, true))
        if (f.flagship) addView(text(getString(R.string.ft_flagship), 11f, MainActivity.C_ORANGE))
        addView(text(getString(f.desc), 13f, MainActivity.C_TEXT_2).apply { setPadding(0, dp(2), 0, dp(4)) })
        health[f.code]?.let { h -> addView(text(getString(R.string.ft_health, h.n, h.models, h.pct), 12f, MainActivity.C_TEXT_2).apply { setPadding(0, 0, 0, dp(4)) }) }
        addView(LinearLayout(this@FeaturesActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btn(getString(R.string.ft_works), MainActivity.C_GREEN) { report(f, "works") })
            addView(btn(getString(R.string.ft_problem), MainActivity.C_RED) { report(f, "problem") })
        })
    }

    private fun report(f: Features.Item, verdict: String) {
        FeatureReport.submit(this, f.code, verdict) { o ->
            Toast.makeText(this, getString(when (o) {
                FeatureReport.Outcome.SENT -> R.string.ft_sent
                FeatureReport.Outcome.QUEUED -> R.string.ft_queued
                FeatureReport.Outcome.THROTTLED -> R.string.ft_throttled
                else -> R.string.ft_failed
            }), Toast.LENGTH_SHORT).show()
        }
    }
}
