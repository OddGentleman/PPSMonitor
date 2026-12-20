package ua.ppsmonitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SystemSettings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Settings, built in code with standard widgets so the TV remote and touch both work.
 * The same screen adapts its size and padding to the phone or TV layout.
 */
class SettingsActivity : Activity() {
    private lateinit var s: Settings
    private lateinit var esp: EditText
    private lateinit var espHeading: TextView
    private lateinit var group: EditText
    private lateinit var station: TextView
    private lateinit var found: LinearLayout
    private lateinit var scanButton: Button
    private lateinit var alerts: Switch
    private lateinit var levels: EditText
    private lateinit var changes: Switch
    private lateinit var link: Switch
    private lateinit var share: Switch
    private var reminder = 30
    private var updateMinutes = 5
    private var tv = false
    private var scanning = false
    private val main = Handler(Looper.getMainLooper())
    private val seen = mutableSetOf<String>()

    private val ink = Color.rgb(244, 247, 250)
    private val muted = Color.rgb(162, 175, 185)
    private val accent = Color.rgb(134, 216, 250)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = Settings(this)
        tv = Settings.useTvLayout(this)
        val scale = if (tv) 1.25f else 1f
        val pad = (if (tv) 48 else 20).dp

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun heading(text: Int) = TextView(this).apply {
            setText(text); textSize = 20f * scale; setTextColor(accent)
            setPadding(0, 22.dp, 0, 6.dp)
            root.addView(this)
        }
        fun note(text: CharSequence) = TextView(this).apply {
            this.text = text; textSize = 14f * scale; setTextColor(muted)
            root.addView(this)
        }
        fun choice(selected: String, options: List<Pair<String, Int>>, onPick: (String) -> Unit) = RadioGroup(this).apply {
            orientation = if (tv) RadioGroup.HORIZONTAL else RadioGroup.VERTICAL
            options.forEach { (value, label) ->
                addView(RadioButton(this@SettingsActivity).apply {
                    id = View.generateViewId(); setText(label); textSize = 16f * scale; setTextColor(ink)
                    isChecked = value == selected
                    setOnCheckedChangeListener { _, on -> if (on) onPick(value) }
                    setPadding(8.dp, 10.dp, 24.dp, 10.dp)
                })
            }
            root.addView(this)
        }
        fun field(value: String, hint: Int, type: Int) = EditText(this).apply {
            setText(value); setHint(hint); inputType = type; textSize = 18f * scale
            setTextColor(ink); setHintTextColor(muted); setSingleLine()
            root.addView(this)
        }

        TextView(this).apply {
            setText(R.string.settings_title); textSize = 28f * scale; setTextColor(ink)
            root.addView(this)
        }
        note(getString(if (Settings.deviceIsTv(this)) R.string.settings_device_tv else R.string.settings_device_phone))

        heading(R.string.settings_layout)
        choice(s.layout, listOf("auto" to R.string.layout_auto, "phone" to R.string.layout_phone, "tv" to R.string.layout_tv)) { s.layout = it }

        heading(R.string.settings_source)
        choice(s.source, listOf("auto" to R.string.source_auto, "esp" to R.string.source_esp, "ble" to R.string.source_ble)) {
            s.source = it
            showEsp(it)
        }

        espHeading = heading(R.string.settings_esp)
        esp = field(s.espHost, R.string.settings_esp_hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        showEsp(s.source)

        heading(R.string.settings_station)
        station = note(stationLabel())
        scanButton = Button(this).apply {
            setText(R.string.settings_scan); textSize = 16f * scale
            setOnClickListener { scan() }
            root.addView(this)
        }
        found = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; root.addView(this) }
        Button(this).apply {
            setText(R.string.settings_forget); textSize = 14f * scale
            setOnClickListener { s.bleAddress = ""; s.bleName = ""; station.text = stationLabel() }
            root.addView(this)
        }

        heading(R.string.settings_group)
        group = field(s.scheduleGroup, R.string.settings_group_hint, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)

        fun switch(text: Int, on: Boolean) = Switch(this).apply {
            setText(text); textSize = 16f * scale; setTextColor(ink); isChecked = on
            setPadding(0, 8.dp, 0, 8.dp)
            root.addView(this)
        }
        heading(R.string.settings_alerts)
        alerts = switch(R.string.settings_alerts_switch, s.alerts).apply {
            setOnCheckedChangeListener { _: CompoundButton, on: Boolean -> if (on) askNotifications() }
        }
        note(getString(R.string.settings_alerts_note))
        heading(R.string.settings_battery)
        levels = field(s.batteryLevels.joinToString(", "), R.string.settings_battery_hint, InputType.TYPE_CLASS_TEXT)
        heading(R.string.settings_reminder)
        reminder = s.reminderMinutes
        choice(reminder.toString(), listOf("0" to R.string.reminder_off, "15" to R.string.reminder_15,
            "30" to R.string.reminder_30, "60" to R.string.reminder_60)) { reminder = it.toInt() }
        changes = switch(R.string.settings_changes, s.scheduleChanges)
        link = switch(R.string.settings_link, s.linkAlert)

        heading(R.string.settings_updates)
        updateMinutes = s.updateMinutes
        choice(updateMinutes.toString(), listOf("0" to R.string.updates_live, "5" to R.string.updates_5,
            "10" to R.string.updates_10, "15" to R.string.updates_15)) { updateMinutes = it.toInt() }
        note(getString(R.string.settings_updates_note))
        Button(this).apply {
            setText(R.string.settings_battery_optimization); textSize = 14f * scale
            setOnClickListener { batteryOptimization() }
            root.addView(this)
        }
        if (!MonitorService.canExact(this)) Button(this).apply {
            setText(R.string.settings_exact); textSize = 14f * scale
            setOnClickListener { exactAlarms() }
            root.addView(this)
        }

        heading(R.string.settings_share)
        share = switch(R.string.settings_share_switch, s.lanShare)
        val here = LanServer.addresses().joinToString(", ") { "$it:${LanServer.PORT}" }
        note(getString(R.string.settings_share_note, here.ifEmpty { getString(R.string.settings_share_offline) }))

        if (Settings.deviceIsTv(this)) {
            note(getString(R.string.settings_overlay_note))
            Button(this).apply {
                setText(R.string.settings_overlay); textSize = 14f * scale
                setOnClickListener { overlayPermission() }
                root.addView(this)
            }
        }
        Button(this).apply {
            setText(R.string.settings_test); textSize = 14f * scale
            setOnClickListener {
                if (save()) startForegroundService(Intent(this@SettingsActivity, MonitorService::class.java).setAction(MonitorService.ACTION_TEST))
            }
            root.addView(this)
        }

        heading(R.string.settings_pause)
        note(getString(R.string.settings_pause_note))
        Button(this).apply {
            setText(R.string.action_pause); textSize = 14f * scale
            setOnClickListener {
                MonitorService.pause(this@SettingsActivity)
                Toast.makeText(this@SettingsActivity, R.string.paused, Toast.LENGTH_LONG).show()
                finishAffinity()
            }
            root.addView(this)
        }

        Button(this).apply {
            setText(R.string.settings_save); textSize = 18f * scale
            setOnClickListener { if (save()) finish() }
            root.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 24.dp })
        }
        note(getString(R.string.settings_footer, BuildConfig.VERSION_NAME))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(13, 17, 21))
            addView(root)
        })
        // Open without a cursor in a text field. On a phone the page itself holds the first focus;
        // on a TV the remote starts on the first option.
        if (!tv) root.apply { isFocusableInTouchMode = true; requestFocus() }
    }

    /** The ESP32 address is pointless when only Bluetooth is used. The value is kept for later. */
    private fun showEsp(source: String) {
        val visible = if (source == "ble") View.GONE else View.VISIBLE
        espHeading.visibility = visible
        esp.visibility = visible
        if (visible == View.GONE) esp.clearFocus()
    }

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    private fun stationLabel() =
        if (s.bleAddress.isEmpty()) getString(R.string.settings_station_none)
        else "${s.bleName.ifEmpty { "BLUETTI" }} · ${s.bleAddress}"

    private fun save(): Boolean {
        val host = esp.text.toString().trim().removePrefix("http://").trimEnd('/')
        // A hidden field (Bluetooth only) cannot be corrected, so it is not checked.
        if (s.source != "ble" && host.isNotEmpty() && !Settings.validHost(host)) { toast(R.string.error_esp); return false }
        val g = group.text.toString().trim().replace(',', '.')
        if (g.isNotEmpty() && !OutageSchedule.validGroup(g)) { toast(R.string.error_group); return false }
        val text = levels.text.toString()
        val parsed = text.split(',', ' ', ';').filter { it.isNotBlank() }.map { it.trim().removeSuffix("%").toIntOrNull() }
        if (parsed.any { it == null || it !in 1..99 }) { toast(R.string.error_levels); return false }
        if (s.source != "ble" || Settings.validHost(host) || host.isEmpty()) s.espHost = host
        s.scheduleGroup = g
        s.alerts = alerts.isChecked
        s.batteryLevels = parsed.filterNotNull().distinct().sortedDescending()
        s.reminderMinutes = reminder
        s.scheduleChanges = changes.isChecked
        s.linkAlert = link.isChecked
        s.updateMinutes = updateMinutes
        s.lanShare = share.isChecked
        if (!s.configured && !s.scheduleOn) { toast(R.string.error_source); return false }
        Station.init(this)
        Station.reconfigure()
        MonitorService.sync(this)
        return true
    }

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    // ---- Bluetooth ----

    private fun blePermissions() = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun scan() {
        val missing = blePermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 1); return }
        startScan()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) startScan()
            else toast(R.string.error_bluetooth_permission)
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: result.device.name ?: return
            val model = Bluetti.findModel(name) ?: return
            val address = result.device.address
            if (!seen.add(address)) return
            main.post {
                found.addView(Button(this@SettingsActivity).apply {
                    text = "$name · ${model.family.label.uppercase()} · ${result.rssi} dBm"
                    setOnClickListener {
                        s.bleAddress = address
                        s.bleName = name
                        station.text = stationLabel()
                        found.removeAllViews()
                        stopScan()
                        Station.reconfigure()
                    }
                })
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        if (adapter == null || !adapter.isEnabled) { toast(R.string.error_bluetooth_off); return }
        if (scanning) return
        seen.clear(); found.removeAllViews()
        scanning = true
        scanButton.setText(R.string.settings_scanning)
        adapter.bluetoothLeScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        main.postDelayed({ stopScan() }, 12000)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        scanButton.setText(R.string.settings_scan)
        try { getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
        if (seen.isEmpty()) found.addView(TextView(this).apply { setText(R.string.settings_scan_empty); setTextColor(muted); gravity = Gravity.START })
    }

    override fun onPause() { stopScan(); super.onPause() }

    // ---- Alerts ----

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        if (s.bleAddress.isNotEmpty() && Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 3)
    }

    @SuppressLint("BatteryLife") // Monitoring a power station is the case this exemption exists for.
    private fun batteryOptimization() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) { toast(R.string.battery_granted); return }
        try {
            startActivity(Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try { startActivity(Intent(SystemSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { toast(R.string.battery_manual) }
        }
    }

    private fun exactAlarms() {
        if (Build.VERSION.SDK_INT < 31) return
        try {
            startActivity(Intent(SystemSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        } catch (_: Exception) { toast(R.string.battery_manual) }
    }

    private fun overlayPermission() {
        if (AlertOverlay.allowed(this)) { toast(R.string.overlay_granted); return }
        try {
            startActivity(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            // Many TV builds hide this screen. install.ps1 grants it over adb instead.
            toast(R.string.overlay_adb)
        }
    }
}
