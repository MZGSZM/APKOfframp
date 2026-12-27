package com.mzgszm.apkofframp.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mzgszm.apkofframp.AppTarget
import com.mzgszm.apkofframp.Graph
import com.mzgszm.apkofframp.core.KeptLink
import com.mzgszm.apkofframp.core.Ledger
import com.mzgszm.apkofframp.core.Naming
import com.mzgszm.apkofframp.core.PreviousVersion
import com.mzgszm.apkofframp.core.PublishRequest
import com.mzgszm.apkofframp.core.PublishResult
import com.mzgszm.apkofframp.core.SettleCheck
import com.mzgszm.apkofframp.core.Stage
import com.mzgszm.apkofframp.core.StageStore
import com.mzgszm.apkofframp.core.UploadRules
import com.mzgszm.apkofframp.core.copyparty.AuthFailedException
import com.mzgszm.apkofframp.core.copyparty.CopypartyException
import com.mzgszm.apkofframp.core.copyparty.FileExistsException
import com.mzgszm.apkofframp.core.copyparty.PermissionMissingException
import com.mzgszm.apkofframp.core.copyparty.RedirectException
import com.mzgszm.apkofframp.core.copyparty.UnsafeSplitException
import com.mzgszm.apkofframp.core.copyparty.VerifyFailedException
import com.mzgszm.apkofframp.data.AppEntity
import com.mzgszm.apkofframp.data.AppStatus
import com.mzgszm.apkofframp.data.DestinationEntity
import com.mzgszm.apkofframp.data.Outcome
import com.mzgszm.apkofframp.data.Settings
import com.mzgszm.apkofframp.data.UploadEntity
import com.mzgszm.apkofframp.data.VersionEntity
import com.mzgszm.apkofframp.data.VersionState
import com.mzgszm.apkofframp.graph
import com.mzgszm.apkofframp.system.Extracted
import com.mzgszm.apkofframp.system.InstalledSnapshot
import com.mzgszm.apkofframp.system.LocalNetworkBlockedException
import com.mzgszm.apkofframp.system.NotEnoughSpaceException
import com.mzgszm.apkofframp.system.UnreadableApkException
import com.mzgszm.apkofframp.system.VersionChangedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Settle check, extract, publish (upload + rotate), then record and notify.
 *
 * Android stops a background job after about ten minutes and starts it again later, so a big upload runs in
 * slices. Each slice picks up where the last one stopped. Network failures return retry(), and WorkManager waits.
 */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val g: Graph get() = applicationContext.graph
    private val pkg: String get() = inputData.getString(Work.KEY_PKG).orEmpty()
    private val jobCode: Long get() = inputData.getLong(Work.KEY_CODE, -1)
    private val force: Boolean get() = inputData.getBoolean(Work.KEY_FORCE, false)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        g.uploadLock(pkg).withLock {
            try {
                upload()
            } finally {
                // Stopped by the system, cancelled, or replaced. The work directory stays, so a rerun resumes.
                if (!isActive) withContext(NonCancellable) {
                    g.dao.setInterrupted(pkg)
                    g.notifier.cancelProgress(pkg)
                }
            }
        }
    }

    private suspend fun upload(): Result {
        val app = g.dao.app(pkg) ?: return Result.success()
        if (!app.enabled && !force) return Result.success()

        // Confirm the install is complete and that this job still matches it.
        val settings = g.settings.current()
        val installed = g.installed.snapshot(pkg)
        val settled = installed?.let { settle(it, settings) }
        if (settled == null) {
            if (g.installed.snapshot(pkg) != null) return Result.retry()
            g.dao.setStatus(pkg, AppStatus.WAITING, null)
            return Result.success()
        }
        if (settled != jobCode) {
            // A newer version arrived while this job waited. Let a job for that version handle it.
            g.repo.check(pkg)
            return Result.success()
        }
        if (!force && !app.resend && !Naming.shouldUpload(settled, app.lastVersionCode)) {
            g.dao.setStatus(pkg, AppStatus.UP_TO_DATE, null)
            return Result.success()
        }

        // The repo does not queue an upload without a destination, or for one that refused the login. Either can
        // have changed while this job waited.
        val dest = g.repo.destinationFor(app)
        if (dest == null || dest.authFailed) {
            g.dao.setFailed(pkg, null, null, if (dest == null) "No destination. Add one in Settings." else g.login.message(dest))
            return Result.failure()
        }

        val history = g.dao.uploadByWork(id.toString()) ?: UploadEntity(
            workId = id.toString(), packageName = pkg, displayName = app.displayName,
            versionCode = jobCode, versionName = installed.versionName,
            startTime = System.currentTimeMillis(), destinationId = dest.id,
        ).let { it.copy(id = g.dao.insertUpload(it)) }

        val run = Run(app, settings, history, dest)
        return try {
            send(run)
            Result.success()
        } catch (e: Exception) {
            // Blocking code reports a stop as some other error. Only the coroutine knows what it really was.
            if (e is CancellationException || !currentCoroutineContext().isActive) throw CancellationException("Work stopped")
            failed(run, e)
        }
    }

    /** What one run is working on. The destination can still change while the files are being copied. */
    private class Run(val app: AppEntity, val settings: Settings, var history: UploadEntity, var dest: DestinationEntity)

    /** Returns the installed version code once two reads agree, or null if it never settled. */
    private suspend fun settle(installed: InstalledSnapshot, settings: Settings): Long? {
        val delayMs = settings.settleSeconds * 1000L
        // A later slice or a retry of an install that has been sitting there does not need to wait again.
        if (runAttemptCount > 0 && System.currentTimeMillis() - installed.lastUpdateTime > delayMs) return installed.versionCode
        return SettleCheck({ g.installed.snapshot(pkg)?.installState() }, { delay(it) }).await(delayMs)?.versionCode
    }

    private suspend fun send(run: Run) {
        val app = run.app
        g.dao.setStatus(pkg, AppStatus.UPLOADING, null)

        // One cheap request first. There is no point in copying gigabytes for a server that is down or says no.
        reach(g.repo.target(app) ?: throw IllegalStateException("No destination"))

        val (snap, done) = extract(run) ?: return

        val certChanged = app.lastCertDigest != null && done.certDigest != null && app.lastCertDigest != done.certDigest

        // The settle wait and the extract can take minutes. Read the app row again so a destination
        // or folder picked in the meantime is the one this upload goes to, not the one it started with.
        val latest = g.dao.app(pkg) ?: return
        val target = g.repo.target(latest) ?: throw IllegalStateException("No destination")
        if (target.dest.id != run.dest.id) {
            run.dest = target.dest
            run.history = run.history.copy(destinationId = target.dest.id)
            g.dao.updateUpload(run.history)
            if (target.dest.authFailed) throw AuthFailedException(g.login.message(target.dest))
        }

        val result = publish(app, latest, target, snap, done)
        record(run, latest, target, snap, done, certChanged, result)
    }

    private suspend fun reach(t: AppTarget) {
        if (g.localNetwork.blocks(t.remote.host)) throw LocalNetworkBlockedException()
        runInterruptible { g.repo.publisher(t.remote).checkPermissions(t.folder, t.keep) }
    }

    /** If the app updates while its files are copied, starts over from the settle check, a few times. Null hands over to another job. */
    private suspend fun extract(run: Run): Pair<InstalledSnapshot, Extracted>? {
        var restarts = 0
        while (true) {
            val s = g.installed.snapshot(pkg) ?: throw IOException("${run.app.displayName} was uninstalled")
            if (s.versionCode != jobCode) {
                g.notifier.cancelProgress(pkg)
                g.dao.setInterrupted(pkg)
                g.repo.check(pkg)
                return null
            }
            notifyProgress(run.app, s, 0, 0)
            try {
                return s to g.extractLock.withLock { runInterruptible { g.extractor.extract(s) } }
            } catch (e: VersionChangedException) {
                if (++restarts > 3) throw e
                settle(s, run.settings)
            }
        }
    }

    private suspend fun publish(app: AppEntity, latest: AppEntity, target: AppTarget, s: InstalledSnapshot, done: Extracted): PublishResult {
        // The previous version is the one current in this folder, which is not always the app's last
        // upload: after a destination change the last upload sits on the old server.
        val liveBefore = g.dao.liveVersions(pkg)
        val here = liveBefore.filter { Ledger.inFolder(target.remote, target.folder, it.url) }
        val previous = here.filter { it.state == VersionState.CURRENT }.maxByOrNull { it.versionCode }
            ?.let { PreviousVersion(it.versionName, it.versionCode) }
            ?: if (liveBefore.isEmpty()) {
                latest.lastVersionCode?.takeIf { latest.lastUploadTime != null }?.let { PreviousVersion(latest.lastVersionName, it) }
            } else {
                null
            }
        val request = PublishRequest(
            pkg = pkg,
            versionCode = s.versionCode,
            versionName = s.versionName,
            file = done.upload,
            ext = done.ext,
            folder = target.folder,
            keep = target.keep,
            previous = previous,
            lmodSeconds = s.lastUpdateTime / 1000,
            hashVerify = target.dest.hashVerify != false,
        )
        val store = DbStageStore(pkg, s.versionCode)
        var lastPct = -1
        var lastAt = 0L
        // Stopping the job interrupts the thread, which ends a request, a wait or a hash in progress.
        return runInterruptible {
            g.repo.publisher(target.remote).publish(request, store) { sent, total ->
                val pct = if (total > 0) ((sent * 100) / total).toInt() else 0
                val now = System.currentTimeMillis()
                if (pct != lastPct && now - lastAt > 500) {
                    lastPct = pct
                    lastAt = now
                    g.dao.setProgressBlocking(pkg, pct)
                    notifyProgress(app, s, sent, total)
                }
            }
        }
    }

    private suspend fun record(
        run: Run, latest: AppEntity, target: AppTarget, s: InstalledSnapshot, done: Extracted, certChanged: Boolean, result: PublishResult,
    ) {
        val now = System.currentTimeMillis()
        // Only records in the folder that was just rotated change. Copies on other destinations stay current there.
        val live = g.dao.liveVersions(pkg).filter { Ledger.inFolder(target.remote, target.folder, it.url) }
        val updates = Ledger.afterPublish(
            target.remote, target.folder, s.versionCode,
            live.map { KeptLink(it.id, it.versionCode, it.remotePath, it.url, it.state == VersionState.CURRENT, false) },
            result,
        )
        val currentUrl = target.remote.url(result.currentPath)
        val alreadyRecorded = result.alreadyPresent && live.any { it.state == VersionState.CURRENT && it.versionCode == s.versionCode }
        val newVersion = if (alreadyRecorded) null else VersionEntity(
            packageName = pkg, versionCode = s.versionCode, versionName = s.versionName,
            size = done.upload.length(), sha256 = done.sha256, uploadTime = now,
            destinationId = target.dest.id, state = VersionState.CURRENT,
            remotePath = Naming.vpath(result.currentPath), url = currentUrl, certChanged = certChanged,
        )
        g.dao.recordPublished(
            latest.copy(
                lastVersionCode = s.versionCode,
                lastVersionName = s.versionName,
                lastUploadTime = now,
                lastCertDigest = done.certDigest ?: latest.lastCertDigest,
                status = AppStatus.UP_TO_DATE,
                lastError = result.warnings.firstOrNull(),
            ),
            updates, newVersion,
            run.history.copy(
                finishTime = now, outcome = if (result.alreadyPresent) Outcome.SKIPPED else Outcome.UPLOADED,
                size = done.upload.length(), versionName = s.versionName,
                error = when {
                    result.alreadyPresent -> "Already on the server"
                    certChanged -> "Signing certificate changed"
                    else -> null
                },
            ),
        )

        g.extractor.cleanup(pkg, s.versionCode)
        g.notifier.cancelProgress(pkg)
        g.notifier.cancelAttention(pkg)
        val version = s.versionName ?: s.versionCode.toString()
        g.notifier.completed(pkg, run.app.displayName, version, currentUrl)
        if (certChanged) g.notifier.certChanged(pkg, run.app.displayName, version)
    }

    /** Turns an error into a retry, a pause, or a failure the user can see and act on. */
    private suspend fun failed(run: Run, e: Exception): Result {
        val now = System.currentTimeMillis()
        val message = e.message ?: e.javaClass.simpleName
        return when {
            e is AuthFailedException || (e is CopypartyException && e.loginRefused) -> {
                g.login.refused(run.dest)
                giveUp(run, g.login.message(run.dest), holdUntil = null, holdVersion = false, title = "Check the password for ${run.dest.name}")
            }
            e is PermissionMissingException -> {
                finishHistory(run, message)
                g.dao.setStatus(pkg, AppStatus.PAUSED, message)
                g.notifier.cancelProgress(pkg)
                g.notifier.attention(pkg, "${run.app.displayName} paused", "$message. Fix it on the server, then tap Retry.", retry = true)
                Result.failure()
            }
            // Android will not let Offramp read this version, now or later.
            e is UnreadableApkException -> giveUp(run, message, holdUntil = null, title = "Cannot read ${run.app.displayName}")
            canRetry(e) && now - run.history.startTime < UploadRules.GIVE_UP_MS -> {
                g.dao.setStatus(pkg, AppStatus.PENDING, "Retrying: $message")
                g.notifier.cancelProgress(pkg)
                Result.retry()
            }
            else -> giveUp(run, message, holdUntil = now + UploadRules.RETRY_FAILED_MS)
        }
    }

    /** Whether waiting a minute and running the same job again has a chance of working. */
    private fun canRetry(e: Exception): Boolean = when (e) {
        is CopypartyException -> e.temporary
        is NotEnoughSpaceException, is VerifyFailedException, is FileExistsException, is UnsafeSplitException,
        is RedirectException, is LocalNetworkBlockedException -> false
        else -> e is IOException
    }

    /**
     * [holdUntil] is when this version may be tried again on its own. Null leaves it to the user.
     * [holdVersion] false means the cause is not about this version, and the sweep goes by the destination instead.
     */
    private suspend fun giveUp(
        run: Run, message: String, holdUntil: Long?, holdVersion: Boolean = true, title: String = "Upload failed: ${run.app.displayName}",
    ): Result {
        finishHistory(run, message)
        g.extractor.cleanup(pkg, jobCode)
        g.dao.setFailed(pkg, jobCode.takeIf { holdVersion }, holdUntil.takeIf { holdVersion }, message)
        g.notifier.cancelProgress(pkg)
        g.notifier.attention(pkg, title, message, retry = true)
        return Result.failure()
    }

    private suspend fun finishHistory(run: Run, error: String) {
        g.dao.updateUpload(run.history.copy(finishTime = System.currentTimeMillis(), outcome = Outcome.FAILED, error = error))
    }

    private fun notifyProgress(app: AppEntity, s: InstalledSnapshot, sent: Long, total: Long) {
        g.notifier.progress(pkg, app.displayName, s.versionName ?: s.versionCode.toString(), sent, total)
    }

    /** Persists the rotation stage in the app row so a retry knows where the last attempt stopped. */
    private inner class DbStageStore(private val pkg: String, private val code: Long) : StageStore {
        override fun load(): Stage {
            val row = g.dao.appBlocking(pkg) ?: return Stage.NONE
            if (row.stageVersionCode != code) return Stage.NONE
            return runCatching { Stage.valueOf(row.stage) }.getOrDefault(Stage.NONE)
        }
        override fun save(stage: Stage) = g.dao.setStageBlocking(pkg, code, stage.name)
    }
}
