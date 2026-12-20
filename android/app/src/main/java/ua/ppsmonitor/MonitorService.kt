package ua.ppsmonitor

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Keeps watching the station and the outage schedule while the dashboard is closed:
 * grid changes (an overlay card over video on TVs when allowed), battery levels, planned outages,
 * schedule changes and a lost link.
 *
 * Updates: "continuous" holds a partial wake lock, so readings keep coming with the screen off.
 * Every 5, 10 or 15 minutes lets the phone sleep and wakes it with an alarm to read once.
 */
class MonitorService : Service(), Station.GridListener {
    private lateinit var worker: HandlerThread
    private lateinit var handler: Handler
    private var overlay: AlertOverlay? = null
    private var awake: PowerManager.WakeLock? = null
    private var lastFresh = 0L
    private var linkLost = false

    private val poll = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 5000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Station.init(this)
        channels(this)
        foreground()
        worker = HandlerThread("alerts").apply { start() }
        handler = Handler(worker.looper)
        lastFresh = SystemClock.elapsedRealtime()
        Station.gridListener = this
        Station.acquire("alerts")
        apply()
        handler.post(poll)
    }

    private var shownLine = ""
    private var shownAt = 0L

    /**
     * The monitoring notification in one short line: the last known charge, grid power by the
     * schedule and the update interval, e.g. "🔋 73% · ⚡ ON · 🔄 5 хв". Its time is the last reading.
     */
    private fun statusLine(): String {
        val soc = state().getInt("soc", -1)
        val parts = mutableListOf("🔋 " + if (soc >= 0) "$soc%" else "—")
        OutageSchedule.outageNow(this)?.let { parts += "⚡ " + if (it) "OFF" else "ON" }
        val minutes = Settings(this).updateMinutes
        parts += "🔄 " + if (minutes <= 0) getString(R.string.service_live) else getString(R.string.service_every, minutes)
        return parts.joinToString(" · ")
    }

    private fun serviceNotification(line: String): Notification {
        val at = state().getLong("socAt", 0)
        return Notification.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(line)
            .setShowWhen(at > 0)
            .setWhen(if (at > 0) at else System.currentTimeMillis())
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(this))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.action_pause), PendingIntent.getService(
                this, 3, Intent(this, MonitorService::class.java).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
            .build()
    }

    private fun foreground() {
        shownLine = statusLine()
        val notification = serviceNotification(shownLine)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, notification)
    }

    /** Applies the update setting: the wake lock for a live link, or the next alarm. */
    private fun apply() {
        val live = Settings(this).updateMinutes <= 0
        if (live && awake == null) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PPSMonitor:live")
                .apply { setReferenceCounted(false); acquire() }
        } else if (!live) {
            awake?.release(); awake = null
        }
        scheduleRefresh(this)
        LanServer.sync(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE) {
            // Satisfy a pending startForeground, then stop until the app is opened again.
            foreground()
            pause(this)
            return START_NOT_STICKY
        }
        foreground()
        when (intent?.action) {
            ACTION_TEST -> handler.post { onGridChange(TEST, Station.pollForAlerts() ?: JSONObject()) }
            ACTION_REFRESH -> handler.post { refreshNow() }
            ACTION_SETTINGS -> handler.post { apply(); Station.reconfigure() }
            else -> handler.post { apply() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        worker.quitSafely()
        if (Station.gridListener === this) Station.gridListener = null
        LanServer.stop()
        Station.release("alerts")
        overlay?.hide()
        awake?.release(); awake = null
        cancelAlarms(this)
        releaseAlarmLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** An alarm woke the phone: read the station now, wait for a fresh reading, then sleep again. */
    private fun refreshNow() {
        try {
            Station.kick()
            val deadline = SystemClock.elapsedRealtime() + 40000
            while (SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(2000)
                val status = Station.pollForAlerts()
                if (fresh(status)) break
            }
            tick()
        } catch (_: InterruptedException) {
        } finally {
            scheduleRefresh(this)
            releaseAlarmLock()
        }
    }

    private fun fresh(status: JSONObject?) =
        status != null && status.optBoolean("connected") && !status.optBoolean("stale", true) && !status.isNull("battery")

    private fun state() = getSharedPreferences("alerts", MODE_PRIVATE)

    /** One round of checks. Worker thread. */
    private fun tick() {
        val s = Settings(this)
        val status = Station.pollForAlerts()
        val now = SystemClock.elapsedRealtime()
        if (fresh(status)) {
            lastFresh = now
            if (linkLost) { linkLost = false; cancel(ID_LINK) }
            battery(s, status!!)
            state().edit().putInt("soc", Math.round(status.optDouble("battery")).toInt())
                .putLong("socAt", System.currentTimeMillis()).apply()
        } else if (s.linkAlert && !linkLost && now - lastFresh > Alerts.linkGraceMs(s.updateMinutes)) {
            linkLost = true
            notify(ID_LINK, CHANNEL_LINK, getString(R.string.alert_link_lost),
                getString(R.string.alert_link_lost_text, Format.duration(((now - lastFresh) / 60000).toInt())))
        }
        if (s.scheduleOn) schedule(s, status)
        val line = statusLine()
        // Redraw on a change, and at most once a minute to move the time of the latest reading.
        if (line != shownLine || (fresh(status) && now - shownAt >= 60000)) {
            shownLine = line
            shownAt = now
            try { getSystemService(NotificationManager::class.java).notify(1, serviceNotification(line)) } catch (_: SecurityException) {}
        }
    }

    private fun battery(s: Settings, status: JSONObject) {
        val soc = status.optDouble("battery", Double.NaN)
        if (soc.isNaN()) return
        val levels = s.batteryLevels
        val (level, announced) = Alerts.battery(levels, soc, state().getInt("announced", Alerts.NONE))
        state().edit().putInt("announced", announced).apply()
        if (level == null) return
        val parts = mutableListOf(getString(R.string.alert_battery_text, soc.toInt(), level))
        val minutes = status.optInt("remaining_minutes", 0)
        if (minutes > 0) parts += getString(R.string.alert_runtime, Format.duration(minutes))
        notify(ID_BATTERY, CHANNEL_BATTERY, getString(R.string.alert_battery, soc.toInt()), parts.joinToString(" · "))
    }

    private fun schedule(s: Settings, status: JSONObject?) {
        when (OutageSchedule.refresh(this)) {
            OutageSchedule.Change.PUBLISHED -> if (s.scheduleChanges) {
                val day = OutageSchedule.cached(this)[OutageSchedule.dateOf(1)]
                if (day != null) notify(ID_SCHEDULE, CHANNEL_SCHEDULE, getString(R.string.alert_schedule_tomorrow, s.scheduleGroup), day.periods())
            }
            OutageSchedule.Change.CHANGED -> if (s.scheduleChanges) {
                val days = OutageSchedule.cached(this)
                val text = listOfNotNull(
                    days[OutageSchedule.dateOf(0)]?.let { getString(R.string.schedule_today, it.periods()) },
                    days[OutageSchedule.dateOf(1)]?.let { getString(R.string.schedule_tomorrow, it.periods()) },
                ).joinToString("\n")
                notify(ID_SCHEDULE, CHANNEL_SCHEDULE, getString(R.string.alert_schedule_changed, s.scheduleGroup), text)
            }
            OutageSchedule.Change.NONE -> {}
        }
        val lead = s.reminderMinutes
        val next = OutageSchedule.nextOutage(this) ?: return
        if (lead <= 0) return
        val now = System.currentTimeMillis()
        val (start, end) = next
        val remindAt = start - lead * 60000L
        if (now >= remindAt && state().getLong("reminded", 0) != start) {
            state().edit().putLong("reminded", start).apply()
            val fmt = SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = OutageSchedule.ZONE }
            val parts = mutableListOf(getString(R.string.alert_reminder_text, fmt.format(start), fmt.format(end)))
            if (fresh(status)) {
                parts += "%.0f %%".format(Locale.ROOT, status!!.optDouble("battery"))
                val minutes = status.optInt("remaining_minutes", 0)
                if (minutes > 0) parts += getString(R.string.alert_runtime, Format.duration(minutes))
            }
            notify(ID_REMINDER, CHANNEL_SCHEDULE,
                getString(R.string.alert_reminder, Format.duration(((start - now + 59999) / 60000).toInt())), parts.joinToString(" · "))
        } else if (now < remindAt) {
            remindAlarm(this, remindAt)
        }
    }

    /** 2: outage, 3: power restored, 1: test. Called on a worker thread. */
    override fun onGridChange(event: Int, status: JSONObject) {
        val outage = event == 2
        val title = getString(when (event) { 2 -> R.string.alert_outage; 3 -> R.string.alert_restored; else -> R.string.alert_test })
        val battery = status.optDouble("battery", Double.NaN)
        val parts = mutableListOf<String>()
        if (!battery.isNaN()) parts += "%.0f %%".format(Locale.ROOT, battery)
        val key = if (outage) "output_watts" else "input_watts"
        val watts = status.optInt(key, -1)
        if (watts >= 0 && !status.isNull(key)) parts += getString(if (outage) R.string.alert_output else R.string.alert_input, watts)
        val minutes = status.optInt("remaining_minutes", 0)
        if (outage && minutes > 0) parts += getString(R.string.alert_runtime, Format.duration(minutes))

        if (Settings.deviceIsTv(this) && AlertOverlay.allowed(this)) {
            Handler(mainLooper).post {
                val o = overlay ?: AlertOverlay(this).also { overlay = it }
                o.show(event, title)
            }
            return
        }
        notify(ID_GRID, CHANNEL_ALERTS, title, parts.joinToString(" · "))
    }

    private fun notify(id: Int, channel: String, title: String, text: String) {
        val n = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(this))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .build()
        try { getSystemService(NotificationManager::class.java).notify(id, n) } catch (_: SecurityException) { /* not allowed */ }
    }

    private fun cancel(id: Int) = getSystemService(NotificationManager::class.java).cancel(id)

    companion object {
        const val CHANNEL_SERVICE = "monitor"
        const val CHANNEL_ALERTS = "grid"
        const val CHANNEL_BATTERY = "battery"
        const val CHANNEL_SCHEDULE = "schedule"
        const val CHANNEL_LINK = "link"
        const val ACTION_TEST = "ua.ppsmonitor.TEST_ALERT"
        const val ACTION_REFRESH = "ua.ppsmonitor.REFRESH"
        const val ACTION_SETTINGS = "ua.ppsmonitor.SETTINGS"
        const val ACTION_PAUSE = "ua.ppsmonitor.PAUSE"
        const val TEST = 1
        private const val ID_GRID = 2
        private const val ID_BATTERY = 3
        private const val ID_REMINDER = 4
        private const val ID_SCHEDULE = 5
        private const val ID_LINK = 6

        private var alarmLock: PowerManager.WakeLock? = null

        /** Held from the alarm until the service has read the station; times out on its own. */
        @Synchronized fun holdAlarmLock(context: Context) {
            val lock = alarmLock ?: context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PPSMonitor:refresh").apply { setReferenceCounted(false) }
            alarmLock = lock
            lock.acquire(60000)
        }

        @Synchronized fun releaseAlarmLock() { alarmLock?.let { if (it.isHeld) it.release() } }

        fun channels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            fun channel(id: String, name: Int, importance: Int) =
                nm.createNotificationChannel(NotificationChannel(id, context.getString(name), importance))
            channel(CHANNEL_SERVICE, R.string.channel_service, NotificationManager.IMPORTANCE_MIN)
            channel(CHANNEL_ALERTS, R.string.channel_alerts, NotificationManager.IMPORTANCE_HIGH)
            channel(CHANNEL_BATTERY, R.string.channel_battery, NotificationManager.IMPORTANCE_HIGH)
            channel(CHANNEL_SCHEDULE, R.string.channel_schedule, NotificationManager.IMPORTANCE_HIGH)
            channel(CHANNEL_LINK, R.string.channel_link, NotificationManager.IMPORTANCE_DEFAULT)
        }

        fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun alarm(context: Context, code: Int) = PendingIntent.getBroadcast(
            context, code, Intent(context, RefreshReceiver::class.java).setAction(ACTION_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun canExact(context: Context) = Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

        private fun set(context: Context, type: Int, at: Long, intent: PendingIntent) {
            val am = context.getSystemService(AlarmManager::class.java)
            // Exact alarms keep 5 minutes in deep sleep; inexact ones may stretch to about 10.
            try {
                if (canExact(context)) am.setExactAndAllowWhileIdle(type, at, intent)
                else am.setAndAllowWhileIdle(type, at, intent)
            } catch (_: SecurityException) { am.setAndAllowWhileIdle(type, at, intent) }
        }

        /** The next periodic read, or none for a live link. */
        fun scheduleRefresh(context: Context) {
            val minutes = Settings(context).updateMinutes
            if (minutes <= 0) { context.getSystemService(AlarmManager::class.java).cancel(alarm(context, 1)); return }
            set(context, AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + minutes * 60000L, alarm(context, 1))
        }

        /** Wakes the phone for an outage reminder at [at] (epoch ms). */
        fun remindAlarm(context: Context, at: Long) = set(context, AlarmManager.RTC_WAKEUP, at, alarm(context, 2))

        fun cancelAlarms(context: Context) {
            val am = context.getSystemService(AlarmManager::class.java)
            am.cancel(alarm(context, 1)); am.cancel(alarm(context, 2))
        }

        /**
         * Stops monitoring until the app is opened from the launcher again: the service, its alarms,
         * the Bluetooth link and the restart after a reboot. Alert settings are kept.
         */
        fun pause(context: Context) {
            Settings(context).paused = true
            context.stopService(Intent(context, MonitorService::class.java))
            cancelAlarms(context)
            releaseAlarmLock()
            context.getSystemService(NotificationManager::class.java).cancelAll()
        }

        /** Starts, updates or stops the service to match the settings. */
        fun sync(context: Context) {
            val intent = Intent(context, MonitorService::class.java).setAction(ACTION_SETTINGS)
            val s = Settings(context)
            if (s.alerts && !s.paused && (s.configured || s.scheduleOn)) {
                try { context.startForegroundService(intent) } catch (_: Exception) { /* background start refused */ }
            } else {
                context.stopService(intent)
                cancelAlarms(context)
            }
        }
    }
}

/** The periodic and reminder alarms. Keeps the phone awake until the service has read the station. */
class RefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Settings(context).paused) return
        MonitorService.holdAlarmLock(context)
        val service = Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_REFRESH)
        try {
            context.startService(service)
        } catch (_: Exception) {
            try { context.startForegroundService(service) } catch (_: Exception) { MonitorService.releaseAlarmLock() }
        }
    }
}

object Format {
    fun duration(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return (if (h > 0) "$h год" else "") + (if (m > 0 || h == 0) (if (h > 0) " " else "") + "$m хв" else "")
    }
}
