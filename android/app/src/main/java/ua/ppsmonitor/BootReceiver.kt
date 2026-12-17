package ua.ppsmonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Resumes power alerts after a reboot or an app update, if the user turned them on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            MonitorService.sync(context)
    }
}
