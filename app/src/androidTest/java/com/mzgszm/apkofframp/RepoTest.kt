package com.mzgszm.apkofframp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.mzgszm.apkofframp.core.Naming
import com.mzgszm.apkofframp.data.AppEntity
import com.mzgszm.apkofframp.data.AppStatus
import com.mzgszm.apkofframp.data.DestinationEntity
import com.mzgszm.apkofframp.data.UploadEntity
import com.mzgszm.apkofframp.data.VersionEntity
import com.mzgszm.apkofframp.data.VersionState
import com.mzgszm.apkofframp.work.Work
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the buttons and the sweep do to an app's upload, with the real database and WorkManager. The monitored app is
 * Offramp itself, since that is always installed. Nothing listens at the destination, so an upload never finishes.
 */
@RunWith(AndroidJUnit4::class)
class RepoTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val g = ctx.graph
    private val pkg = ctx.packageName
    private val code = g.installed.snapshot(pkg)!!.versionCode
    private var dest = 0L

    @Before fun setUp() = runBlocking {
        g.settings.update { it.copy(wifiOnly = false, chargingOnly = false, settleSeconds = 5) }
        dest = g.dao.saveDestination(DestinationEntity(name = "Nowhere", baseUrl = "https://127.0.0.1:9/apks/", isDefault = true))
    }

    @After fun tearDown() = runBlocking {
        g.repo.removeApp(pkg)
        g.repo.deleteDestination(dest)
    }

    private suspend fun app() = g.dao.app(pkg)!!
    private suspend fun queued() = Work.isQueued(ctx, pkg)

    @Test fun retryAfterAFailedMoveSendsTheVersionAgain() = runBlocking {
        // The installed version was uploaded once, and sending it to another destination failed.
        g.dao.upsertApp(AppEntity(pkg, "Offramp", lastVersionCode = code, lastUploadTime = 1, status = AppStatus.FAILED, lastError = "x"))
        assertNull(g.repo.retry(pkg))
        assertTrue(queued())
        assertTrue(app().resend)
        assertNotEquals(AppStatus.UP_TO_DATE, app().status)
        // The sweep does not decide that there is nothing to do, either.
        g.repo.check(pkg)
        assertTrue(queued())
    }

    @Test fun cancelLastsUntilTheUserRetries() = runBlocking {
        g.dao.upsertApp(AppEntity(pkg, "Offramp"))
        g.repo.check(pkg)
        assertTrue(queued())
        g.repo.cancelUpload(pkg)
        g.repo.check(pkg)
        assertFalse("the sweep leaves it cancelled", queued())
        assertEquals(AppStatus.FAILED, app().status)
        assertTrue(app().lastError!!.startsWith("Cancelled"))
        g.repo.retry(pkg)
        assertTrue(queued())
    }

    @Test fun aFailureIsNotRepeatedByEverySweep() = runBlocking {
        g.dao.upsertApp(AppEntity(pkg, "Offramp"))
        g.dao.setFailed(pkg, code, System.currentTimeMillis() + 60_000, "Not enough free space")
        g.repo.check(pkg)
        assertFalse(queued())
        assertEquals("the reason stays readable", "Not enough free space", app().lastError)
        g.dao.setFailed(pkg, code, System.currentTimeMillis() - 1, "Not enough free space")
        g.repo.check(pkg)
        assertTrue("its time has come", queued())
    }

    @Test fun uploadNowDoesNotWaitForTheRetryDelay() = runBlocking {
        suspend fun job() = WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow(Naming.uploadWorkName(pkg)).first().single { !it.state.isFinished }
        g.dao.upsertApp(AppEntity(pkg, "Offramp"))
        g.repo.check(pkg)
        // The connection is refused, and WorkManager waits a minute before it tries again.
        withTimeout(60_000) { while (job().let { it.state != WorkInfo.State.ENQUEUED || it.runAttemptCount < 1 }) delay(200) }
        assertEquals(AppStatus.PENDING, app().status)
        assertTrue(app().lastError!!.startsWith("Retrying: "))
        val waiting = job().id
        g.repo.check(pkg)
        assertEquals("a sweep leaves it alone", waiting, job().id)
        assertTrue("and the reason stays readable", app().lastError!!.startsWith("Retrying: "))
        g.repo.uploadNow(pkg)
        assertNotEquals("the user does not have to wait", waiting, job().id)
    }

    @Test fun aRefusedLoginIsShownOnTheAppsItHoldsBack() = runBlocking {
        g.dao.upsertApp(AppEntity(pkg, "Offramp"))
        g.dao.setLoginRefused(dest, System.currentTimeMillis() + 60_000)
        g.repo.check(pkg)
        assertFalse(queued())
        assertEquals(AppStatus.FAILED, app().status)
        assertTrue(app().lastError!!.contains("refused the login"))
        // Once it works again, the next sweep goes on by itself.
        g.dao.clearLoginRefused(dest)
        g.repo.check(pkg)
        assertTrue(queued())
    }

    @Test fun changingTheFolderSendsTheInstalledVersionThere() = runBlocking {
        g.dao.upsertApp(AppEntity(pkg, "Offramp", lastVersionCode = code, lastUploadTime = 1, status = AppStatus.UP_TO_DATE))
        g.repo.check(pkg)
        assertFalse(queued())
        g.repo.updateAppSettings(pkg, null, "elsewhere", null)
        assertTrue(queued())
        assertTrue(app().resend)
    }

    @Test fun anUploadKilledHalfwayDoesNotStayAtItsPercentage() = runBlocking {
        g.dao.upsertApp(AppEntity(pkg, "Offramp", lastVersionCode = code, status = AppStatus.UPLOADING, progress = 43))
        g.repo.resetStuck()
        assertEquals(AppStatus.PENDING, app().status)
        assertEquals(-1, app().progress)
    }

    @Test fun removingAnAppForgetsItsVersionsAndHistory() = runBlocking {
        g.dao.upsertApp(AppEntity(pkg, "Offramp"))
        g.dao.insertVersion(VersionEntity(packageName = pkg, versionCode = 1, versionName = "1", size = 1, sha256 = "x", uploadTime = 1,
            destinationId = dest, state = VersionState.CURRENT, remotePath = "/x", url = "https://h/x"))
        g.dao.insertUpload(UploadEntity(workId = "repo-test", packageName = pkg, displayName = "Offramp", versionCode = 1, versionName = "1", startTime = 1))
        g.repo.removeApp(pkg)
        assertNull(g.dao.app(pkg))
        assertTrue(g.dao.observeVersions(pkg).first().isEmpty())
        assertTrue(g.dao.observeHistoryFor(pkg).first().isEmpty())
    }
}
