package ua.ppsmonitor

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/** User settings. The APK itself carries no addresses: everything is chosen on the device. */
class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** auto: ESP32 when reachable, else direct Bluetooth. esp / ble force one source. */
    var source: String
        get() = prefs.getString("source", "auto") ?: "auto"
        set(v) = prefs.edit().putString("source", v).apply()
    var espHost: String
        get() = prefs.getString("esp", "") ?: ""
        set(v) = prefs.edit().putString("esp", v).apply()
    var bleAddress: String
        get() = prefs.getString("ble", "") ?: ""
        set(v) = prefs.edit().putString("ble", v).apply()
    var bleName: String
        get() = prefs.getString("bleName", "") ?: ""
        set(v) = prefs.edit().putString("bleName", v).apply()
    /** Ivano-Frankivsk outage queue such as 4.2; empty hides the schedule. */
    var scheduleGroup: String
        get() = prefs.getString("scheduleGroup", "4.2") ?: ""
        set(v) = prefs.edit().putString("scheduleGroup", v).apply()
    val scheduleOn get() = OutageSchedule.validGroup(scheduleGroup)

    /** Battery levels that raise a notification while discharging, highest first, e.g. 30,15,5. */
    var batteryLevels: List<Int>
        get() = (prefs.getString("batteryLevels", "20") ?: "").split(',', ' ', ';')
            .mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..99 }.distinct().sortedDescending()
        set(v) = prefs.edit().putString("batteryLevels", v.joinToString(",")).apply()
    /** Minutes before a planned outage to remind, 0 for none. */
    var reminderMinutes: Int
        get() = prefs.getInt("reminder", 30)
        set(v) = prefs.edit().putInt("reminder", v).apply()
    /** Announce a newly published or changed schedule. */
    var scheduleChanges: Boolean
        get() = prefs.getBoolean("scheduleChanges", true)
        set(v) = prefs.edit().putBoolean("scheduleChanges", v).apply()
    /** Announce when no reading has arrived for a while. */
    var linkAlert: Boolean
        get() = prefs.getBoolean("linkAlert", true)
        set(v) = prefs.edit().putBoolean("linkAlert", v).apply()
    /** Background updates: 0 keeps a live link (most battery), else every 5, 10 or 15 minutes. */
    var updateMinutes: Int
        get() = prefs.getInt("updateMinutes", 5)
        set(v) = prefs.edit().putInt("updateMinutes", v).apply()
    /** Turned off by the user until the app is opened again: no service, alarms or restart after boot. */
    var paused: Boolean
        get() = prefs.getBoolean("paused", false)
        set(v) = prefs.edit().putBoolean("paused", v).apply()
    var alerts: Boolean
        get() = prefs.getBoolean("alerts", false)
        set(v) = prefs.edit().putBoolean("alerts", v).apply()
    /** Serve /status and /power-history to other devices on port [LanServer.PORT]. */
    var lanShare: Boolean
        get() = prefs.getBoolean("lanShare", false)
        set(v) = prefs.edit().putBoolean("lanShare", v).apply()
    /** auto, phone or tv. */
    var layout: String
        get() = prefs.getString("layout", "auto") ?: "auto"
        set(v) = prefs.edit().putString("layout", v).apply()

    val configured get() = espHost.isNotEmpty() || bleAddress.isNotEmpty()

    companion object {
        /** True on Android TV and Google TV, including TV boxes without a touch screen. */
        fun deviceIsTv(context: Context): Boolean {
            val ui = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
            val pm = context.packageManager
            return ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
                pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
                (!pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) && pm.hasSystemFeature("android.software.leanback_only"))
        }

        fun useTvLayout(context: Context): Boolean = when (Settings(context).layout) {
            "tv" -> true
            "phone" -> false
            else -> deviceIsTv(context)
        }

        /** Accepts a bare private IPv4 address or host name, optionally with a port. */
        fun validHost(host: String) = Regex("^[A-Za-z0-9.-]{1,63}(:[0-9]{1,5})?$").matches(host)
    }
}
