package dev.bloodlan

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts BloodlanService automatically after device reboot so bloodlan stays
 * always on in the background.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val svc = Intent(context, BloodlanService::class.java)
            context.startForegroundService(svc)
        }
    }
}
