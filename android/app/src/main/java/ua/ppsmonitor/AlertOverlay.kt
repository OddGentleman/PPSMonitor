package ua.ppsmonitor

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SystemSettings
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/**
 * A 30-second card in the upper-right corner of the TV, above any video.
 * It never takes focus or touches, so playback and the remote keep working.
 */
class AlertOverlay(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var card: LinearLayout? = null
    private lateinit var battery: TextView
    private lateinit var detail: TextView
    private var event = 0
    private var hideAt = 0L

    companion object {
        const val DISPLAY_MS = 30000L
        fun allowed(context: Context) = SystemSettings.canDrawOverlays(context)
    }

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    fun show(kind: Int, title: String) {
        event = kind
        hideAt = System.currentTimeMillis() + DISPLAY_MS
        val accent = when (kind) { 2 -> Color.rgb(255, 158, 64); 3 -> Color.rgb(72, 242, 176); else -> Color.rgb(89, 212, 255) }
        if (card == null) {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22), dp(16), dp(22), dp(18))
                background = GradientDrawable().apply { setColor(Color.argb(240, 18, 27, 36)); cornerRadius = dp(16).toFloat() }
            }
            fun line(size: Float, bold: Boolean) = TextView(context).apply {
                textSize = size
                setTextColor(Color.WHITE)
                if (bold) typeface = Typeface.DEFAULT_BOLD
                box.addView(this)
            }
            line(13f, true).tag = "eyebrow"
            line(26f, true).tag = "title"
            battery = line(40f, true)
            detail = line(17f, false)
            detail.setTextColor(Color.rgb(198, 212, 225))
            val params = WindowManager.LayoutParams(
                dp(340), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.END; x = dp(32); y = dp(28) }
            try { wm.addView(box, params) } catch (_: Exception) { return }
            card = box
            main.post(refresh)
        }
        card?.let { c ->
            (c.findViewWithTag<TextView>("eyebrow")).apply {
                text = if (kind == MonitorService.TEST) "BLUETTI  /  ТЕСТ" else "BLUETTI"
                setTextColor(accent)
            }
            c.findViewWithTag<TextView>("title").text = title
        }
    }

    fun hide() {
        main.removeCallbacks(refresh)
        card?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        card = null
    }

    /** Live readings every second while the card is up. */
    private val refresh = object : Runnable {
        override fun run() {
            if (card == null) return
            if (System.currentTimeMillis() >= hideAt) { hide(); return }
            Thread {
                val d = try { JSONObject(Station.statusJson()) } catch (_: Exception) { null }
                main.post { draw(d) }
            }.start()
            main.postDelayed(this, 1000)
        }
    }

    private fun draw(d: JSONObject?) {
        if (card == null) return
        val ok = d != null && d.optBoolean("connected") && !d.optBoolean("stale", true)
        battery.text = if (ok) "%.0f %%".format(d.optDouble("battery")) else "—"
        if (!ok) { detail.text = context.getString(R.string.alert_waiting); return }
        val outage = event == 2
        val watts = d.optInt(if (outage) "output_watts" else "input_watts", -1)
        val parts = mutableListOf<String>()
        if (watts >= 0) parts += context.getString(if (outage) R.string.alert_output else R.string.alert_input, watts)
        val minutes = d.optInt(if (outage) "remaining_minutes" else "time_to_full_minutes", 0)
        if (minutes > 0) parts += context.getString(if (outage) R.string.alert_runtime else R.string.alert_full, Format.duration(minutes))
        detail.text = parts.joinToString("\n")
    }
}
