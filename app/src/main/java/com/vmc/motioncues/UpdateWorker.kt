package com.vmc.motioncues

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Background update check: twice a day, plus right after the dots are turned off. */
class UpdateWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result = try {
        Updater.autoUpdate(applicationContext)
        Result.success()
    } catch (e: Exception) {
        Result.retry()
    }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(ctx: Context) = safely(ctx) { wm ->
            wm.enqueueUniquePeriodicWork(
                "auto-update", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS).setConstraints(online).build(),
            )
        }

        fun checkSoon(ctx: Context) = safely(ctx) { wm ->
            wm.enqueueUniqueWork(
                "auto-update-now", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<UpdateWorker>().setConstraints(online)
                    .setInitialDelay(30, TimeUnit.SECONDS).build(),
            )
        }

        private inline fun safely(ctx: Context, block: (WorkManager) -> Unit) {
            try { block(WorkManager.getInstance(ctx.applicationContext)) } catch (_: IllegalStateException) {}
        }
    }
}
