package ua.ppsmonitor

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.os.Build
import android.widget.FrameLayout
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream

/**
 * The dashboard. The same pages as the Samsung TV app, served from the APK:
 * tv.html (remote control, 16:9, landscape) or phone.html (touch, scrolling, portrait).
 * Requests to /status and /power-history are answered natively from [Station].
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private var tv = false
    private var group = ""
    private var layoutKey = ""

    companion object {
        const val ORIGIN = "https://ppsmonitor.local"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Station.init(this)
        tv = Settings.useTvLayout(this)
        if (tv) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            immersive()
        }
        web = WebView(this).apply {
            setBackgroundColor(Color.rgb(12, 18, 25))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true // the schedule cache uses localStorage
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            isFocusable = true
            isFocusableInTouchMode = true
            webViewClient = Client()
            addJavascriptInterface(Bridge(), "App")
        }
        // Android 15 draws apps edge to edge: keep the page clear of the status and navigation bars.
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(12, 18, 25))
            addView(web)
            setOnApplyWindowInsetsListener { v, insets ->
                if (tv) v.setPadding(0, 0, 0, 0)
                else if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                } else @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                insets
            }
        })
        if (!Settings(this).configured) startActivity(Intent(this, SettingsActivity::class.java))
        // Opening the app ends a pause chosen with "Turn off until next launch".
        Settings(this).paused = false
        MonitorService.sync(this)
    }

    override fun onResume() {
        super.onResume()
        val s = Settings(this)
        val key = s.layout + "|" + s.scheduleGroup
        // Settings may have changed the layout or the outage group: rebuild the page.
        if (key != layoutKey) {
            if (layoutKey.isNotEmpty() && Settings.useTvLayout(this) != tv) { recreate(); return }
            layoutKey = key
            group = if (s.scheduleOn) s.scheduleGroup else ""
            web.loadUrl("$ORIGIN/")
        }
        Station.acquire("screen")
        Station.reconfigure()
        web.onResume()
        web.resumeTimers()
        web.requestFocus()
    }

    override fun onPause() {
        Station.release("screen")
        web.onPause()
        web.pauseTimers()
        super.onPause()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && tv) immersive()
    }

    private fun immersive() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // TV remotes: Menu or Settings opens the settings, a long press on OK as well.
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) {
            startActivity(Intent(this, SettingsActivity::class.java)); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER && event.repeatCount == 0) event.startTracking()
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            startActivity(Intent(this, SettingsActivity::class.java)); return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    inner class Bridge {
        @JavascriptInterface
        fun openSettings() = runOnUiThread { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            if (url.scheme != "https" || url.host != "ppsmonitor.local") return blocked()
            return when (url.path) {
                "", "/" -> page()
                "/status" -> json { Station.statusJson() }
                "/power-history" -> json { Station.historyJson() }
                "/schedule" -> schedule()
                else -> blocked()
            }
        }

        private fun page(): WebResourceResponse {
            val name = if (tv) "tv.html" else "phone.html"
            val html = try { assets.open(name).use { String(it.readBytes(), Charsets.UTF_8) } }
            catch (_: Exception) { "<!doctype html><meta charset=utf-8><body style='color:#fff;background:#0c1219;font:20px sans-serif'>" +
                "Сторінки не зібрано. Запустіть android/build.ps1." }
            var out = html.replace("SCHEDULE_GROUP", group)
            if (group.isEmpty()) out = out.replace("</style>", "#schedule{display:none}</style>")
            return response("text/html", out, 200)
        }

        private fun json(body: () -> String): WebResourceResponse = try {
            response("application/json", body(), 200)
        } catch (_: Exception) {
            response("application/json", "{}", 503)
        }

        /** The Ivano-Frankivsk schedule, downloaded natively (no CORS) and shared with the alerts. */
        private fun schedule(): WebResourceResponse {
            if (group.isEmpty()) return blocked()
            OutageSchedule.refresh(this@MainActivity, 5 * 60000L)
            return response("application/json", OutageSchedule.pageJson(this@MainActivity), 200)
        }

        private fun blocked() = response("text/plain", "", 404)

        private fun response(type: String, body: String, code: Int): WebResourceResponse {
            val reason = if (code == 200) "OK" else "Error"
            return WebResourceResponse(type, "utf-8", code, reason,
                mapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to ORIGIN),
                ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)))
        }
    }
}
