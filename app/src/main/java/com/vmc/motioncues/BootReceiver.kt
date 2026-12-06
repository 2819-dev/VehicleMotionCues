package com.vmc.motioncues

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Activity-recognition registrations are lost on reboot and app update; restore them. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Prefs(context).autoStart) VehicleDetection.enable(context)
        UpdateWorker.schedule(context)
    }
}
