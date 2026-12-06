package com.vmc.motioncues

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller

/** Receives the package installer's answer for an update we started. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                Updater.setState(Updater.State.WaitingForConfirmation)
                if (MainActivity.visible) {
                    // The user is looking at the app: show Android's "Install" dialog right away.
                    context.startActivity(confirm)
                } else {
                    // Don't pop a dialog over a video; leave a notification instead.
                    val pi = PendingIntent.getActivity(
                        context, 11, confirm,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    Updater.notify(context, context.getString(R.string.update_ready_title),
                        context.getString(R.string.update_ready_text), pi)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                // Normally the app restarts as the new version before this arrives.
                Updater.setState(Updater.State.UpToDate(Updater.currentVersion(context)))
            }
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                Updater.setState(Updater.State.Error(context.getString(R.string.update_cancelled)))
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"
                Updater.setState(Updater.State.Error("Update failed: $msg"))
            }
        }
    }
}
