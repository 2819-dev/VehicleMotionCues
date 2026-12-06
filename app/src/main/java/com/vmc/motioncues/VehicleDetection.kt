package com.vmc.motioncues

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity

/** Registers with Google Play services to be told when a car ride starts and ends. */
object VehicleDetection {
    const val ACTION = "com.vmc.motioncues.VEHICLE_TRANSITION"

    fun hasPermission(ctx: Context) = ContextCompat.checkSelfPermission(
        ctx, Manifest.permission.ACTIVITY_RECOGNITION
    ) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun enable(ctx: Context) {
        if (!hasPermission(ctx)) return
        val request = ActivityTransitionRequest(
            listOf(
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.IN_VEHICLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build(),
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.IN_VEHICLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT)
                    .build(),
            )
        )
        ActivityRecognition.getClient(ctx).requestActivityTransitionUpdates(request, pendingIntent(ctx))
    }

    @SuppressLint("MissingPermission")
    fun disable(ctx: Context) {
        if (!hasPermission(ctx)) return
        ActivityRecognition.getClient(ctx).removeActivityTransitionUpdates(pendingIntent(ctx))
    }

    private fun pendingIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0,
        Intent(ctx, VehicleTransitionReceiver::class.java).setAction(ACTION),
        // Must be mutable so Play services can attach the transition result.
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
}
