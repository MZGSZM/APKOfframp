package com.mzgszm.apkofframp

import com.mzgszm.apkofframp.core.Naming
import com.mzgszm.apkofframp.core.Publisher
import com.mzgszm.apkofframp.core.RemoteConfig
import com.mzgszm.apkofframp.core.TestReport
import com.mzgszm.apkofframp.core.UploadRules
import com.mzgszm.apkofframp.core.copyparty.CopypartyClient
import com.mzgszm.apkofframp.core.copyparty.PermissionMissingException
import com.mzgszm.apkofframp.data.AppEntity
import com.mzgszm.apkofframp.data.AppStatus
import com.mzgszm.apkofframp.data.DestinationEntity
import com.mzgszm.apkofframp.work.Work
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Resolved destination for one app. */
data class AppTarget(val dest: DestinationEntity, val remote: RemoteConfig, val folder: List<String>, val keep: Int)

class Repo(private val g: Graph) {
    private val dao get() = g.dao

    // Destinations

    fun remoteFor(d: DestinationEntity): RemoteConfig =
        RemoteConfig(
            baseUrl = d.baseUrl,
            password = d.passwordEnc?.let { g.secrets.decrypt(it) },
            maxRequestBytes = RemoteConfig.mib(d.maxRequestMiB),
        )

    fun publisher(remote: RemoteConfig) = Publisher(CopypartyClient(remote, g.http), remote)

    suspend fun destinationFor(app: AppEntity): DestinationEntity? =
        app.destinationId?.let { dao.destination(it) } ?: dao.defaultDestination()

    suspend fun target(app: AppEntity): AppTarget? {
        val dest = destinationFor(app) ?: return null
        val remote = remoteFor(dest)
        val keep = app.keepVersions ?: g.settings.current().defaultKeep
        return AppTarget(dest, remote, remote.folder(app.packageName, app.pathOverride), keep)
    }

    /**
     * Saves a destination. [newPassword] null keeps the stored one, empty clears it.
     * Editing clears a refused login, re-tests apps paused on it, and retries the ones that failed.
     */
    suspend fun saveDestination(d: DestinationEntity, newPassword: String?): Long {
        // Validate before saving so a bad URL never reaches the database.
        val remote = RemoteConfig(d.baseUrl, newPassword, RemoteConfig.mib(d.maxRequestMiB))
        val enc = when {
            newPassword == null -> d.passwordEnc
            newPassword.isEmpty() -> null
            else -> g.secrets.encrypt(newPassword)
        }
        val id = dao.saveDestination(
            d.copy(
                // Without any user name, password or query typed into it.
                baseUrl = remote.baseUrl(),
                passwordEnc = enc, authFailed = false, authRetryAt = null,
                hashVerify = if (d.id == 0L) null else d.hashVerify,
            )
        )
        resumeAppsOn(id)
        return id
    }

    /** After a destination was edited: re-tests the apps paused on it, and retries the ones that failed. */
    suspend fun resumeAppsOn(id: Long) {
        for (app in dao.appsFor(id, isDefault = dao.destination(id)?.isDefault == true)) {
            when (app.status) {
                AppStatus.PAUSED -> retestAndResume(app.packageName)
                AppStatus.FAILED -> { dao.clearFailure(app.packageName); check(app.packageName) }
                else -> Unit
            }
        }
    }

    suspend fun deleteDestination(id: Long) = dao.deleteDestination(id)

    suspend fun testDestination(d: DestinationEntity): TestReport = withContext(Dispatchers.IO) {
        val report = publisher(remoteFor(d)).testConnection()
        val summary = buildString {
            val missing = report.missing()
            append(if (missing.isEmpty()) "All five permissions work" else "Missing: ${missing.joinToString(" ")}")
            append(". Hash verification ")
            append(if (report.hashVerify) "works." else "is not available, sizes are checked instead.")
        }
        dao.updateDestination(d.copy(hashVerify = report.hashVerify, lastTestSummary = summary, authFailed = false, authRetryAt = null))
        report
    }

    /** Returns a note when the request went through but its file could not be deleted. */
    suspend fun testRequestSize(d: DestinationEntity): String? = withContext(Dispatchers.IO) {
        publisher(remoteFor(d)).testRequestSize()
    }

    // Apps

    /**
     * Adds or re-adds an app. [destinationId] null means the default destination. It is set before
     * the first upload is queued, so "upload now" goes to the chosen destination from the start.
     */
    suspend fun addApp(pkg: String, label: String, uploadNow: Boolean, destinationId: Long? = null) {
        require(Naming.isValidPackage(pkg)) { "Not a valid package ID" }
        if (destinationId != null) requireNotNull(dao.destination(destinationId)) { "That destination no longer exists" }
        val existing = dao.app(pkg)
        val snap = g.installed.snapshot(pkg)
        val row = AppEntity(
            packageName = pkg,
            displayName = snap?.label ?: label.ifBlank { pkg },
            enabled = true,
            destinationId = destinationId,
            pathOverride = existing?.pathOverride,
            keepVersions = existing?.keepVersions,
            lastVersionCode = existing?.lastVersionCode ?: if (!uploadNow) snap?.versionCode else null,
            lastVersionName = existing?.lastVersionName ?: if (!uploadNow) snap?.versionName else null,
            lastUploadTime = existing?.lastUploadTime,
            lastCertDigest = existing?.lastCertDigest,
            uploadOnAppear = uploadNow,
            status = when {
                snap == null -> AppStatus.WAITING
                uploadNow -> AppStatus.PENDING
                else -> AppStatus.UP_TO_DATE
            },
        )
        dao.upsertApp(row)
        if (snap != null && uploadNow) check(pkg)
    }

    suspend fun removeApp(pkg: String) {
        Work.cancelFor(g.app, pkg)
        dao.removeApp(pkg)
        g.extractor.cleanupAll(pkg)
    }

    /** The folder [app] uploads to, as an address. Null without a usable destination. */
    suspend fun place(app: AppEntity): String? = runCatching { target(app) }.getOrNull()?.let(::folderLink)

    /** Saves an app's upload settings and returns a line for the snackbar. */
    suspend fun updateAppSettings(pkg: String, destinationId: Long?, pathOverride: String?, keep: Int?): String {
        val app = dao.app(pkg) ?: return "App not found"
        val folder = Naming.cleanFolder(pathOverride)
        if (destinationId != null) requireNotNull(dao.destination(destinationId)) { "That destination no longer exists" }

        val before = place(app)
        dao.setAppSettings(pkg, destinationId, folder, keep)
        return afterSettingsChange(pkg, before)
    }

    /**
     * Acts on settings that were just saved. [before] is the [place] the app uploaded to until then.
     *
     * When the destination or folder changes, the installed version is sent to the new place:
     * any job still headed for the old one is cancelled, and a forced upload replaces it.
     * Without that, a job that had already picked the old destination finished there, and the
     * new destination got nothing until the app's next update.
     */
    suspend fun afterSettingsChange(pkg: String, before: String?): String {
        val updated = dao.app(pkg) ?: return "Saved"
        val after = runCatching { target(updated) }.getOrNull()

        if (after == null || folderLink(after) == before) {
            if (updated.status == AppStatus.PAUSED) retestAndResume(pkg)
            return "Saved"
        }
        val where = after.dest.name

        Work.cancelFor(g.app, pkg)
        dao.resetStage(pkg)
        g.notifier.cancelProgress(pkg)

        val sent = updated.lastUploadTime != null || updated.resend ||
            updated.status == AppStatus.PENDING || updated.status == AppStatus.UPLOADING || updated.status == AppStatus.FAILED
        // Remembered until it is done, so a failure, a pause or a reboot in between cannot lose it.
        if (sent) dao.requestResend(pkg)

        // A pause belongs to the old destination's permissions. Check the new one before sending anything.
        if (updated.status == AppStatus.PAUSED) {
            retestAndResume(pkg)?.let { return "Saved. $where: $it" }
        }
        if (!sent) return "Saved. The next update uploads to $where."
        if (!updated.enabled) return "Saved. It uploads to $where once you turn the app on."
        if (after.dest.authFailed) g.login.retry(after.dest)?.let { return "Saved. $it" }

        val snap = g.installed.snapshot(pkg) ?: return "Saved. It uploads to $where once it is installed."
        check(pkg, byUser = true)
        return "Saved. ${snap.versionName ?: snap.versionCode} goes to $where" + waitNote()
    }

    private suspend fun waitNote(): String =
        Work.waitingFor(g.app, g.settings.current())?.let { ", waiting for $it." } ?: "."

    suspend fun setEnabled(pkg: String, enabled: Boolean) {
        dao.setEnabled(pkg, enabled)
        if (enabled) check(pkg) else {
            Work.cancelFor(g.app, pkg)
            g.extractor.cleanupAll(pkg)
        }
    }

    /**
     * Compares the installed version with the last upload and queues an upload if one is due.
     * Called by the sweep, instant mode, and after adding an app. [byUser] skips the wait after a failure.
     */
    suspend fun check(pkg: String, byUser: Boolean = false) {
        val app = dao.app(pkg) ?: return
        if ((!app.enabled && !byUser) || app.status == AppStatus.PAUSED) return
        val snap = g.installed.snapshot(pkg)
        if (snap == null) {
            if (app.status != AppStatus.WAITING) {
                dao.clearFailure(pkg)
                dao.setStatus(pkg, AppStatus.WAITING, null)
            }
            g.extractor.cleanupAll(pkg)
            return
        }
        if (app.lastVersionCode == null && !app.uploadOnAppear) {
            // Added without "upload now" while not installed: the version it appears with is the baseline.
            dao.setBaseline(pkg, snap.versionCode, snap.versionName)
            return
        }
        val step = UploadRules.next(
            snap.versionCode, app.lastVersionCode, app.resend, app.failedVersionCode, app.retryAt, System.currentTimeMillis(), byUser,
        )
        when (step) {
            UploadRules.Step.HOLD -> return
            UploadRules.Step.UP_TO_DATE -> {
                if ((app.status == AppStatus.WAITING || app.status == AppStatus.PENDING) && !Work.isQueued(g.app, pkg)) {
                    dao.setStatus(pkg, AppStatus.UP_TO_DATE, null)
                }
                return
            }
            UploadRules.Step.UPLOAD -> Unit
        }
        // Shown on the app instead of as a notification. These hold until something else changes.
        val dest = destinationFor(app)
        if (dest == null) {
            dao.setFailed(pkg, null, null, "No destination. Add one in Settings.")
            return
        }
        if (dest.authFailed) {
            dao.setFailed(pkg, null, null, g.login.message(dest))
            return
        }
        dao.clearFailure(pkg)
        dao.setPending(pkg)
        Work.enqueueUpload(g.app, pkg, snap.versionCode, force = app.resend || byUser, settings = g.settings.current(), byUser = byUser)
    }

    suspend fun checkAll() {
        for (app in dao.apps()) check(app.packageName)
    }

    /** An upload killed with the whole app leaves "Uploading 43%" and its notification behind until it runs again. */
    suspend fun resetStuck() {
        val running = Work.runningPackages(g.app)
        for (app in dao.apps()) {
            if (app.status != AppStatus.UPLOADING || app.packageName in running) continue
            dao.setInterrupted(app.packageName)
            g.notifier.cancelProgress(app.packageName)
        }
    }

    /** Starts waiting and running uploads over after "Wi-Fi only" or "Charging only" changed. Finished parts are kept. */
    suspend fun applyNetworkSettings() {
        val settings = g.settings.current()
        for (app in dao.apps()) {
            val pkg = app.packageName
            if (!Work.isQueued(g.app, pkg)) continue
            val snap = g.installed.snapshot(pkg) ?: continue
            Work.enqueueUpload(g.app, pkg, snap.versionCode, force = app.resend, settings = settings, replace = true)
        }
    }

    /** Upload now: sends the installed version even if it was already uploaded. Returns a line for the snackbar. */
    suspend fun uploadNow(pkg: String): String {
        val app = dao.app(pkg) ?: return "App not found"
        g.installed.snapshot(pkg) ?: throw IllegalStateException("${app.displayName} is not installed")
        val dest = destinationFor(app) ?: throw IllegalStateException("Add a destination in Settings first")
        dao.requestResend(pkg)
        if (dest.authFailed) g.login.retry(dest)?.let { return it }
        if (app.status == AppStatus.PAUSED) retestAndResume(pkg)?.let { return it } else check(pkg, byUser = true)
        return "Upload queued" + waitNote()
    }

    /** Tries a failed or paused app again. Returns null if an upload was queued, or what is still wrong. */
    suspend fun retry(pkg: String): String? {
        val app = dao.app(pkg) ?: return "App not found"
        // The version may have been uploaded before, to another destination for example.
        dao.requestResend(pkg)
        destinationFor(app)?.let { d ->
            if (d.authFailed) g.login.retry(d)?.let { problem ->
                dao.setFailed(pkg, null, null, problem)
                return problem
            }
        }
        if (app.status == AppStatus.PAUSED) return retestAndResume(pkg)
        check(pkg, byUser = true)
        return dao.app(pkg)?.takeIf { it.status == AppStatus.FAILED }?.lastError
    }

    /** Cancel on the progress notification. The version stays cancelled until the user retries it or a newer one arrives. */
    suspend fun cancelUpload(pkg: String) {
        val app = dao.app(pkg) ?: return
        Work.cancelFor(g.app, pkg)
        g.notifier.cancelProgress(pkg)
        val installed = g.installed.snapshot(pkg)?.versionCode
        if (installed == null || !Naming.shouldUpload(installed, app.lastVersionCode)) dao.dropResend(pkg)
        else dao.setFailed(pkg, installed, retryAt = null, error = "Cancelled. Tap Retry to upload this version.")
    }

    /** Runs the permission pre-flight. On success the app is unpaused and checked; on failure it stays paused. */
    suspend fun retestAndResume(pkg: String): String? {
        val app = dao.app(pkg) ?: return null
        val t = target(app) ?: return "No destination"
        return try {
            withContext(Dispatchers.IO) { publisher(t.remote).checkPermissions(t.folder, t.keep) }
            dao.setStatus(pkg, AppStatus.PENDING, null)
            g.notifier.cancelAttention(pkg)
            check(pkg, byUser = true)
            null
        } catch (e: PermissionMissingException) {
            val msg = "Missing copyparty permission: ${e.missing.joinToString(", ")}"
            dao.setStatus(pkg, AppStatus.PAUSED, msg)
            msg
        } catch (e: IOException) {
            val msg = e.message ?: e.javaClass.simpleName
            dao.setStatus(pkg, AppStatus.PAUSED, msg)
            msg
        }
    }

    fun folderLink(t: AppTarget): String = t.remote.url(t.folder, dir = true)
}
