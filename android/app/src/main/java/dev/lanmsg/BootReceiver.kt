package dev.lanmsg

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts LanmsgService automatically after device reboot so lanmsg stays
 * always on in the background.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val svc = Intent(context, LanmsgService::class.java)
            context.startForegroundService(svc)
        }
    }
}
