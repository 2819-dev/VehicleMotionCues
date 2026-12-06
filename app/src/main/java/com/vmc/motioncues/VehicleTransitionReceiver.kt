package com.vmc.motioncues

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/** Starts the dots when a car ride begins and stops them (if auto-started) when it ends. */
class VehicleTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        val event = result.transitionEvents
            .filter { it.activityType == DetectedActivity.IN_VEHICLE }
            .maxByOrNull { it.elapsedRealTimeNanos } ?: return
        // Ignore stale events (e.g. replayed after a long sleep).
        val ageMs = (SystemClock.elapsedRealtimeNanos() - event.elapsedRealTimeNanos) / 1_000_000
        if (ageMs > 10 * 60_000) return

        val prefs = Prefs(context)
        when (event.transitionType) {
            ActivityTransition.ACTIVITY_TRANSITION_ENTER -> {
                if (!prefs.autoStart || MotionCueService.running) return
                if (!Settings.canDrawOverlays(context)) return
                val pending = goAsync()
                BootstrapOverlay.show(context)
                // Give the system a moment to register the overlay as visible.
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        MotionCueService.start(context, auto = true)
                    } catch (_: Exception) {
                        BootstrapOverlay.remove(context)
                    } finally {
                        pending.finish()
                    }
                }, 400)
            }
            ActivityTransition.ACTIVITY_TRANSITION_EXIT ->
                MotionCueService.send(context, MotionCueService.ACTION_AUTO_EXIT)
        }
    }
}
