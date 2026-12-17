package ua.ppsmonitor

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Data for the dashboard and the alerts, from the ESP32 over Wi-Fi or straight from the station
 * over Bluetooth. Both produce the ESP32's /status and /power-history JSON so the pages stay shared.
 */
@SuppressLint("StaticFieldLeak") // Holds the application context only.
object Station : BleStation.Listener {
    interface GridListener { fun onGridChange(event: Int, status: JSONObject) }

    private lateinit var app: Context
    private val watchers = mutableSetOf<String>()
    private var ble: BleStation? = null
    private var bleKey = ""
    private val history = PowerHistory()
    private val grid = Bluetti.GridFilter()
    var gridListener: GridListener? = null

    // Latest direct-Bluetooth state, guarded by this object.
    private var reading: Bluetti.Reading? = null
    private var model: Bluetti.Model? = null
    private var name = ""
    private var linked = false
    private var encrypted = false
    private var rssi: Int? = null
    private var sampleId = 0L

    // Auto mode prefers the ESP32 and falls back to Bluetooth after repeated failures.
    private var espFailures = 0
    private var espRetryAt = 0L
    @Volatile var activeSource = "none"; private set

    fun init(context: Context) { if (!::app.isInitialized) app = context.applicationContext }

    private val settings get() = Settings(app)

    /** A screen or the alert service needs data. Bluetooth runs only while someone watches. */
    @Synchronized fun acquire(who: String) { watchers += who; update() }
    @Synchronized fun release(who: String) { watchers -= who; update() }

    /** Re-reads settings, e.g. after the user picks another station. */
    /** Reads now instead of at the end of the current wait. */
    fun kick() { synchronized(this) { ble }?.kick() }

    @Synchronized fun reconfigure() {
        espFailures = 0; espRetryAt = 0
        update()
    }

    private fun bluetoothAllowed() = Build.VERSION.SDK_INT < 31 ||
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun wantsBle(): Boolean {
        val s = settings
        if (s.bleAddress.isEmpty() || s.source == "esp") return false
        if (s.source == "ble" || s.espHost.isEmpty()) return true
        return SystemClock.elapsedRealtime() < espRetryAt // auto mode while the ESP32 is unreachable
    }

    @Synchronized private fun update() {
        val s = settings
        val key = s.bleAddress + "|" + s.bleName
        val run = watchers.isNotEmpty() && wantsBle() && bluetoothAllowed()
        if (!run || key != bleKey) {
            ble?.stop(); ble = null
            linked = false; reading = null
        }
        if (run && ble == null) {
            bleKey = key
            ble = BleStation(app, s.bleAddress, s.bleName, this).also { it.start() }
        }
        // Screens want a reading every second. The alerts alone follow the update setting; between
        // readings the phone may sleep, and the alert service's alarm calls kick().
        val minutes = s.updateMinutes
        val period = if (watchers.any { it != "alerts" }) 1000L else if (minutes <= 0) 5000L else minutes * 60000L
        ble?.let { b ->
            val before = b.periodMs
            b.periodMs = period
            if (period < before) b.kick()
        }
    }

    override fun onReading(model: Bluetti.Model, name: String, reading: Bluetti.Reading) {
        val event: Int
        synchronized(this) {
            this.model = model; this.name = name; this.reading = reading
            linked = true
            sampleId++
            history.record(reading.ms, reading.output)
            event = grid.update(Bluetti.gridState(reading.ac10, reading.acIn), reading.ms)
        }
        if (event != 0) gridListener?.onGridChange(event, JSONObject(bleStatus()))
    }

    override fun onLink(connected: Boolean, model: Bluetti.Model?, name: String, encrypted: Boolean, rssi: Int?) {
        synchronized(this) {
            linked = connected
            if (model != null) this.model = model
            if (name.isNotEmpty()) this.name = name
            this.encrypted = encrypted
            this.rssi = rssi
            if (!connected) { reading = null; grid.clear() }
        }
    }

    // ---- JSON for the pages ----

    /** The /status document. Blocking: call off the main thread. */
    fun statusJson(): String {
        val s = settings
        val useEsp = s.espHost.isNotEmpty() && s.source != "ble" &&
            (s.source == "esp" || s.bleAddress.isEmpty() || SystemClock.elapsedRealtime() >= espRetryAt)
        if (useEsp) {
            try {
                val text = http("http://${s.espHost}/status", 2000)
                synchronized(this) { espFailures = 0; espRetryAt = 0 }
                activeSource = "esp"
                update()
                val json = JSONObject(text).put("source", "esp")
                return json.toString()
            } catch (e: Exception) {
                synchronized(this) {
                    // In auto mode, use Bluetooth for a minute after three failed requests.
                    if (++espFailures >= 3 && s.source == "auto" && s.bleAddress.isNotEmpty()) {
                        espRetryAt = SystemClock.elapsedRealtime() + 60000
                        update()
                    }
                }
                if (s.source == "esp" || s.bleAddress.isEmpty()) {
                    activeSource = "none"
                    throw IOException("ESP32 unreachable", e)
                }
            }
        }
        update()
        activeSource = if (ble != null) "ble" else "none"
        return bleStatus()
    }

    /** The /power-history document from the same source as /status. */
    fun historyJson(): String {
        val s = settings
        if (activeSource == "esp" && s.espHost.isNotEmpty()) return http("http://${s.espHost}/power-history", 5000)
        return history.json(SystemClock.elapsedRealtime())
    }

    @Synchronized fun bleStatus(): String {
        val now = SystemClock.elapsedRealtime()
        val r = reading
        val m = model
        val age = if (r != null) now - r.ms else -1
        val ok = linked && r != null && age in 0 until 15000 && r.soc10 != Bluetti.NONE
        fun n(v: Int) = if (!ok || v < 0 || v >= Bluetti.NONE) "null" else v.toString()
        fun f(v: Int) = if (!ok || v < 0) "null" else if (v != 0) "true" else "false"
        fun q(v: String) = JSONObject.quote(v)
        val gridNow = if (r != null && ok) Bluetti.gridState(r.ac10, r.acIn) else -1
        return buildString {
            append("{\"source\":\"ble\",\"connected\":").append(linked)
            append(",\"stale\":").append(!ok)
            append(",\"last_update_seconds\":").append(if (age < 0) "null" else (age / 1000).toString())
            append(",\"sample_id\":").append(sampleId)
            append(",\"uptime_ms\":").append(now)
            append(",\"vendor\":\"BLUETTI\",\"model\":").append(if (m != null) q(m.prefix) else "null")
            append(",\"station_name\":").append(if (name.isNotEmpty()) q(name) else "null")
            append(",\"protocol\":").append(if (m != null) q(m.family.label) else "null")
            append(",\"encrypted\":").append(encrypted)
            append(",\"key_exchange_failed\":").append(encrypted && !linked)
            append(",\"capacity_wh\":").append(if (m != null && m.wh > 0) m.wh.toString() else "null")
            append(",\"age_ms\":").append(if (age < 0) "null" else age.toString())
            append(",\"ble_rssi\":").append(rssi?.toString() ?: "null")
            if (r != null) {
                append(",\"battery\":").append(if (ok) String.format(Locale.ROOT, "%.1f", r.soc10 / 10f) else "null")
                append(",\"input_watts\":").append(n(r.input))
                append(",\"output_watts\":").append(n(r.output))
                append(",\"ac_input_watts\":").append(n(r.acIn))
                append(",\"dc_input_watts\":").append(n(r.dcIn))
                append(",\"ac_output_watts\":").append(n(r.acOut))
                append(",\"dc_output_watts\":").append(n(r.dcOut))
                append(",\"ac_input_volts\":").append(if (ok && r.ac10 != Bluetti.NONE) String.format(Locale.ROOT, "%.1f", r.ac10 / 10f) else "null")
                append(",\"remaining_minutes\":").append(n(if (r.left > 0) r.left else -1))
                append(",\"time_to_full_minutes\":").append(n(if (r.full > 0) r.full else -1))
                append(",\"charging\":").append(f(r.charging))
                append(",\"ac_enabled\":").append(f(r.acOn))
            } else {
                append(",\"battery\":null,\"input_watts\":null,\"output_watts\":null,\"remaining_minutes\":null")
            }
            append(",\"grid_present\":").append(if (grid.stable >= 0 && grid.stable == gridNow) (grid.stable == 1).toString() else "null")
            append('}')
        }
    }

    // ---- Alerts while the dashboard is closed (ESP32 source) ----

    private val espGrid = Bluetti.GridFilter()

    /**
     * The current status for the alert service, polling the ESP32 and raising its grid events.
     * Bluetooth readings raise their events on their own. Null when there is no source.
     */
    fun pollForAlerts(): JSONObject? {
        val s = settings
        if (activeSource == "ble" || s.espHost.isEmpty() || s.source == "ble") {
            if (watchers.isNotEmpty()) update()
            return if (synchronized(this) { ble } != null) JSONObject(bleStatus()) else null
        }
        val json = try { JSONObject(statusJson()) } catch (_: Exception) { return null }
        if (json.optString("source") != "esp") return json
        val now = SystemClock.elapsedRealtime()
        val state = if (!json.optBoolean("connected") || json.optBoolean("stale", true)) -1 else {
            val volts = json.optDouble("ac_input_volts", Double.NaN)
            val ac10 = if (volts.isNaN()) Bluetti.NONE else (volts * 10).toInt()
            Bluetti.gridState(ac10, json.optInt("ac_input_watts", Bluetti.NONE))
        }
        val event = synchronized(espGrid) { espGrid.update(state, now) }
        if (event != 0) gridListener?.onGridChange(event, json)
        return json
    }

    fun http(url: String, timeout: Int, headers: Map<String, String> = emptyMap()): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout
        c.useCaches = false
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally { c.disconnect() }
    }
}
