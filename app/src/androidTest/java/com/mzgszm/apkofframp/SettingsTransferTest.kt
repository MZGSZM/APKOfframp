package com.mzgszm.apkofframp

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mzgszm.apkofframp.core.FileApp
import com.mzgszm.apkofframp.core.FileDestination
import com.mzgszm.apkofframp.core.FileSettings
import com.mzgszm.apkofframp.core.SettingsFile
import com.mzgszm.apkofframp.core.SettingsFileException
import com.mzgszm.apkofframp.data.AppEntity
import com.mzgszm.apkofframp.data.AppStatus
import com.mzgszm.apkofframp.data.DestinationEntity
import com.mzgszm.apkofframp.data.Settings
import com.mzgszm.apkofframp.data.ThemeMode
import com.mzgszm.apkofframp.data.waitsForPassword
import com.mzgszm.apkofframp.work.Work
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Export and import with the real database, settings, Keystore and WorkManager. Nothing listens at the destinations. */
@RunWith(AndroidJUnit4::class)
class SettingsTransferTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val g = ctx.graph
    private val own = ctx.packageName
    private val code = g.installed.snapshot(own)!!.versionCode
    private val secret = "hünter2"
    private val home = "https://127.0.0.1:9/apks/"
    private val doc = File(ctx.cacheDir, "settings-test.json")

    private fun wipe() = runBlocking {
        for (a in g.dao.apps()) g.repo.removeApp(a.packageName)
        for (d in g.dao.destinations()) g.repo.deleteDestination(d.id)
        g.settings.update { Settings(wifiOnly = false, settleSeconds = 5) }
    }

    @Before fun setUp() = wipe()
    @After fun tearDown() { wipe(); doc.delete() }

    private suspend fun password(d: DestinationEntity) = d.passwordEnc?.let { g.secrets.decrypt(it) }
    private suspend fun import(file: SettingsFile, typed: Map<Int, String> = emptyMap()) = g.transfer.import(file, typed).also { g.transfer.start(it) }

    private suspend fun fill() {
        val a = g.repo.saveDestination(DestinationEntity(name = "Home", baseUrl = home, maxRequestMiB = 64), secret)
        val b = g.repo.saveDestination(DestinationEntity(name = "Open", baseUrl = "https://127.0.0.1:10/x/", isDefault = true), null)
        g.dao.upsertApp(AppEntity(own, "Offramp", destinationId = a, pathOverride = "tools/offramp", keepVersions = 7,
            lastVersionCode = code, lastVersionName = "1", lastUploadTime = 5, status = AppStatus.UP_TO_DATE))
        g.dao.upsertApp(AppEntity("com.example.off", "Off", enabled = false, destinationId = b, uploadOnAppear = false))
        g.settings.update { Settings(120, 60, wifiOnly = false, chargingOnly = false, defaultKeep = 10, showSystemApps = true, theme = ThemeMode.DARK, dynamicColor = false) }
    }

    @Test fun aNewPhoneEndsUpWithTheSameSettings() = runBlocking {
        fill()
        val settings = g.settings.current()
        g.transfer.exportTo(Uri.fromFile(doc), withPasswords = true)
        wipe()

        import(g.transfer.readFrom(Uri.fromFile(doc)))
        assertEquals(settings, g.settings.current())
        val (open, homeNow) = g.dao.destinations()
        assertEquals(listOf("Open", "https://127.0.0.1:10/x/", 32, true, null), listOf(open.name, open.baseUrl, open.maxRequestMiB, open.isDefault, password(open)))
        assertEquals(listOf("Home", home, 64, false, secret), listOf(homeNow.name, homeNow.baseUrl, homeNow.maxRequestMiB, homeNow.isDefault, password(homeNow)))
        assertFalse(open.authFailed || homeNow.authFailed)

        val app = g.dao.app(own)!!
        assertEquals(listOf(homeNow.id, "tools/offramp", 7, code, 5L), listOf(app.destinationId, app.pathOverride, app.keepVersions, app.lastVersionCode, app.lastUploadTime))
        assertEquals("the version that is on the server already is not sent again", AppStatus.UP_TO_DATE, app.status)
        assertFalse(Work.isQueued(ctx, own))
        val off = g.dao.app("com.example.off")!!
        assertEquals(listOf(false, open.id, false, null), listOf(off.enabled, off.destinationId, off.uploadOnAppear, off.lastVersionCode))
    }

    @Test fun anUpdateSinceTheExportIsUploaded() = runBlocking {
        fill()
        val file = g.transfer.export(withPasswords = true)
        wipe()
        import(file.copy(apps = file.apps.map { if (it.packageName == own) it.copy(lastVersionCode = code - 1) else it }))
        assertTrue(Work.isQueued(ctx, own))
    }

    @Test fun withoutPasswordsNothingLeaksAndNothingIsSentUntilOneIsAdded() = runBlocking {
        fill()
        g.transfer.exportTo(Uri.fromFile(doc), withPasswords = false)
        assertFalse(doc.readText().contains(secret))
        assertFalse(doc.readText().contains(g.dao.destinations().last().passwordEnc!!))
        wipe()

        val file = g.transfer.readFrom(Uri.fromFile(doc))
        assertEquals(listOf("Home"), g.transfer.plan(file).destinations.filter { it.asksForPassword }.map { it.from.name })
        val done = import(file.copy(apps = listOf(FileApp(own, "Offramp", destination = file.destinations.first { it.name == "Home" }.id))))
        assertTrue(done.summary(), done.summary().contains("Home still needs its password"))
        val waiting = g.dao.destinations().single { it.name == "Home" }
        assertTrue(waiting.waitsForPassword)
        assertFalse(Work.isQueued(ctx, own))
        assertTrue(g.dao.app(own)!!.lastError!!.contains("still needs its password"))
        // Neither the sweep nor Retry sends anything there.
        g.login.retryDue()
        assertNotNull(g.repo.retry(own))
        assertTrue(g.dao.destination(waiting.id)!!.waitsForPassword)
        assertFalse(Work.isQueued(ctx, own))
        // Exported again, the file still says that one is needed.
        assertTrue(g.transfer.export(withPasswords = true).destinations.single { it.name == "Home" }.needsPassword)

        g.repo.saveDestination(waiting, secret)
        assertFalse(g.dao.destination(waiting.id)!!.authFailed)
        assertTrue("the app goes on by itself", Work.isQueued(ctx, own))
    }

    @Test fun aPasswordTypedDuringTheImportIsUsed() = runBlocking {
        val file = SettingsFile(destinations = listOf(FileDestination(4, "Home", home, isDefault = true, needsPassword = true)), apps = listOf(FileApp(own, "Offramp")))
        import(file, mapOf(4 to secret))
        assertEquals(secret, password(g.dao.destinations().single()))
        assertTrue(Work.isQueued(ctx, own))
    }

    @Test fun aStoredPasswordOnlyStaysWithItsOwnAddress() = runBlocking {
        g.repo.saveDestination(DestinationEntity(name = "Home", baseUrl = home), secret)
        import(SettingsFile(destinations = listOf(
            FileDestination(1, "Home", "https://evil.example/apks/", needsPassword = true, isDefault = true),
            FileDestination(2, "Renamed", home, maxRequestMiB = 8, needsPassword = true),
        )))
        val all = g.dao.destinations().associateBy { it.baseUrl }
        assertEquals(2, all.size)
        assertNull(all.getValue("https://evil.example/apks/").passwordEnc)
        assertTrue(all.getValue("https://evil.example/apks/").waitsForPassword)
        val kept = all.getValue(home)
        assertEquals(listOf("Renamed", 8, secret, false), listOf(kept.name, kept.maxRequestMiB, password(kept), kept.authFailed))
    }

    @Test fun twoAccountsOnOneServerDoNotSwapPasswords() = runBlocking {
        g.repo.saveDestination(DestinationEntity(name = "A", baseUrl = home), "a")
        g.repo.saveDestination(DestinationEntity(name = "B", baseUrl = home), "b")
        import(SettingsFile(destinations = listOf(
            FileDestination(1, "C", home, needsPassword = true), FileDestination(2, "B", home, needsPassword = true, isDefault = true), FileDestination(3, "A", home, needsPassword = true),
        )))
        val all = g.dao.destinations().associate { it.name to password(it) }
        assertEquals(mapOf("A" to "a", "B" to "b", "C" to null), all)
    }

    @Test fun theFileWinsAndTheRestStays() = runBlocking {
        fill()
        g.dao.upsertApp(AppEntity("com.example.only.here", "Here", keepVersions = 1))
        val upload = g.dao.app(own)!!.lastUploadTime
        import(SettingsFile(
            settings = FileSettings(sweepMinutes = 15),
            destinations = listOf(FileDestination(1, "New", "https://127.0.0.1:11/", isDefault = true)),
            apps = listOf(FileApp(own, "Offramp", folder = "moved", lastVersionCode = 1, lastUploadTime = 1), FileApp("com.example.off", "Off")),
        ))
        assertEquals("only what is in the file changes", 10, g.settings.current().defaultKeep)
        assertEquals(15, g.settings.current().sweepMinutes)
        assertEquals(3, g.dao.destinations().size)
        assertEquals("New", g.dao.defaultDestination()!!.name)
        assertEquals(1, g.dao.app("com.example.only.here")!!.keepVersions)
        assertTrue(g.dao.app("com.example.off")!!.enabled)
        val app = g.dao.app(own)!!
        assertEquals(listOf(null, "moved", null), listOf(app.destinationId, app.pathOverride, app.keepVersions))
        assertEquals("the phone knows best what it uploaded", listOf(code, upload), listOf(app.lastVersionCode, app.lastUploadTime))
        assertTrue("it was moved, so the new folder gets a copy", app.resend && Work.isQueued(ctx, own))
    }

    @Test fun aPasswordThatCannotBeReadStopsTheExport() = runBlocking {
        fill()
        g.dao.updateDestination(g.dao.destinations().last().copy(passwordEnc = "AAAA"))
        val e = assertThrows(SettingsFileException::class.java) { runBlocking { g.transfer.exportTo(Uri.fromFile(doc), withPasswords = true) } }
        assertTrue(e.message!!, e.message!!.contains("Home"))
        assertFalse("no file without it", doc.exists())
        g.transfer.exportTo(Uri.fromFile(doc), withPasswords = false)
        assertTrue(doc.exists())
    }

    @Test fun aShorterFileReplacesALongerOneAndHugeFilesAreRefused() = runBlocking {
        doc.writeText("x".repeat(100_000))
        g.transfer.exportTo(Uri.fromFile(doc), withPasswords = false)
        g.transfer.readFrom(Uri.fromFile(doc))
        doc.writeText(" ".repeat(SettingsFile.MAX_BYTES + 1))
        val e = assertThrows(SettingsFileException::class.java) { runBlocking { g.transfer.readFrom(Uri.fromFile(doc)) } }
        assertTrue(e.message!!.contains("too large"))
    }
}
