package com.mzgszm.apkofframp.work

import android.content.Context
import android.net.ConnectivityManager
import android.os.BatteryManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.mzgszm.apkofframp.core.Naming
import com.mzgszm.apkofframp.data.Settings
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

object Work {
    const val PERIODIC_SWEEP = "sweep"
    const val SWEEP_NOW = "sweep-now"
    const val KEY_PKG = "pkg"
    const val KEY_CODE = "versionCode"
    const val KEY_FORCE = "force"

    private const val PKG_TAG = "pkg:"
    fun tagFor(pkg: String) = "$PKG_TAG$pkg"

    fun schedulePeriodic(context: Context, minutes: Int) {
        val req = PeriodicWorkRequestBuilder<SweepWorker>(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_SWEEP, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun sweepNow(context: Context) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(SWEEP_NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<SweepWorker>().build())
    }

    fun constraints(s: Settings): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (s.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(s.chargingOnly)
        .build()

    /**
     * One unique job per package, so a sweep and an instant-mode event cannot both upload the same version,
     * and a newer version takes over from an older one that is still going.
     *
     * A job for the same version is left alone if it is running, or if nobody asked for it. When the user asks
     * ([byUser]), a job that only waits is started over with the current settings and without its retry delay.
     * [replace] always starts over, for when the destination or the network settings changed.
     */
    suspend fun enqueueUpload(
        context: Context, pkg: String, versionCode: Long, force: Boolean, settings: Settings,
        byUser: Boolean = false, replace: Boolean = false,
    ) {
        val wm = WorkManager.getInstance(context)
        val name = Naming.uploadWorkName(pkg)
        val current = unfinished(context, pkg)
        val sameVersion = current != null && versionTag(versionCode) in current.tags
        if (!replace && sameVersion && (current.state == WorkInfo.State.RUNNING || !byUser)) return

        val req = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(constraints(settings))
            // Linear: a big upload runs in many ten-minute slices, and each slice counts as an attempt.
            .setBackoffCriteria(BackoffPolicy.LINEAR, 60, TimeUnit.SECONDS)
            .setInputData(workDataOf(KEY_PKG to pkg, KEY_CODE to versionCode, KEY_FORCE to force))
            .addTag(tagFor(pkg))
            .addTag(versionTag(versionCode))
            .build()
        wm.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, req).await()
    }

    private fun versionTag(versionCode: Long) = "version:$versionCode"

    private suspend fun unfinished(context: Context, pkg: String): WorkInfo? =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(Naming.uploadWorkName(pkg)).first()
            .firstOrNull { !it.state.isFinished }

    suspend fun isQueued(context: Context, pkg: String): Boolean = unfinished(context, pkg) != null

    suspend fun runningIds(context: Context): List<String> =
        WorkManager.getInstance(context)
            .getWorkInfosFlow(androidx.work.WorkQuery.fromStates(WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED))
            .first()
            .map { it.id.toString() }

    /** Packages whose upload is running at this moment. */
    suspend fun runningPackages(context: Context): Set<String> =
        WorkManager.getInstance(context)
            .getWorkInfosFlow(androidx.work.WorkQuery.fromStates(WorkInfo.State.RUNNING))
            .first()
            .flatMap { it.tags }
            .filter { it.startsWith(PKG_TAG) }
            .map { it.removePrefix(PKG_TAG) }
            .toSet()

    /** What a queued upload is waiting for right now, or null if it can start. */
    fun waitingFor(context: Context, s: Settings): String? {
        val metered = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false
        val charging = context.getSystemService(BatteryManager::class.java)?.isCharging != false
        return when {
            s.wifiOnly && metered && s.chargingOnly && !charging -> "Wi-Fi and charging"
            s.wifiOnly && metered -> "Wi-Fi"
            s.chargingOnly && !charging -> "charging"
            else -> null
        }
    }

    /** Waits until the cancellation is recorded, so a new upload queued right after is not mistaken for the old one. */
    suspend fun cancelFor(context: Context, pkg: String) {
        WorkManager.getInstance(context).cancelAllWorkByTag(tagFor(pkg)).await()
    }
}
