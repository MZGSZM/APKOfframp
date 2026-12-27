package com.mzgszm.apkofframp

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.mzgszm.apkofframp.core.Naming
import com.mzgszm.apkofframp.data.Settings
import com.mzgszm.apkofframp.system.Extractor
import com.mzgszm.apkofframp.system.InstalledApps
import com.mzgszm.apkofframp.work.Work
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * A test APK installed, updated, detected, then extracted and verified.
 * The emulator workflow pushes /data/local/tmp/offramp-testapp-v1.apk and -v2.apk (built from :testapp).
 */
@RunWith(AndroidJUnit4::class)
class DetectAndExtractTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val apps = InstalledApps(ctx)
    private val extractor = Extractor(ctx, apps)
    private val testPkg = "com.mzgszm.offramptest"

    private fun shell(cmd: String): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
    }

    @After fun cleanup() {
        shell("pm uninstall $testPkg")
    }

    @Test fun installUpdateDetectExtract() {
        val v1 = "/data/local/tmp/offramp-testapp-v1.apk"
        val v2 = "/data/local/tmp/offramp-testapp-v2.apk"
        // The emulator workflow sets requireTestApks, so a missing file fails there instead of skipping quietly.
        val pushed = shell("ls $v1 $v2").contains("v2.apk")
        if (InstrumentationRegistry.getArguments().getString("requireTestApks") == "1") assertTrue("test APKs not pushed", pushed)
        assumeTrue("test APKs not pushed", pushed)

        shell("pm uninstall $testPkg")
        assertTrue(shell("pm install -r $v1").contains("Success"))
        val first = apps.snapshot(testPkg)
        assertNotNull(first)
        assertEquals(1L, first!!.versionCode)
        assertTrue(Naming.shouldUpload(first.versionCode, null))

        // Pretend version 1 was uploaded; nothing new to do.
        assertFalse(Naming.shouldUpload(apps.snapshot(testPkg)!!.versionCode, 1))

        assertTrue(shell("pm install -r $v2").contains("Success"))
        val second = apps.snapshot(testPkg)!!
        assertEquals(2L, second.versionCode)
        assertTrue("an update is detected", Naming.shouldUpload(second.versionCode, 1))

        val ex = extractor.extract(second)
        assertEquals("apk", ex.ext)
        assertTrue(File(second.sourceDir).readBytes().contentEquals(ex.upload.readBytes()))
        assertEquals(sha256(ex.upload), ex.sha256)
        assertEquals(testPkg to 2L, apps.archiveInfo(ex.upload.path))
        assertNotNull(ex.certDigest)
        extractor.cleanup(testPkg, 2)
        assertFalse(ex.dir.exists())
    }

    @Test fun extractOwnInstallAndVerify() {
        // Always available: the app under test itself.
        val snap = apps.snapshot(ctx.packageName)!!.copy(splitSourceDirs = emptyList())
        val ex = extractor.extract(snap)
        assertEquals("apk", ex.ext)
        assertEquals(ctx.packageName to snap.versionCode, apps.archiveInfo(ex.upload.path))
        extractor.cleanup(ctx.packageName, snap.versionCode)
    }

    @Test fun splitsAreBundledFromTheInstallAndTakeNoOtherSpace() {
        // The real base APK plus a stand-in split, since a build from Gradle has none.
        val split = File(ctx.cacheDir, "split_config.en.apk").apply { writeBytes(ByteArray(12_345) { it.toByte() }) }
        val snap = apps.snapshot(ctx.packageName)!!.copy(splitSourceDirs = listOf(split.path))
        val ex = extractor.extract(snap)
        assertEquals("apks", ex.ext)
        ZipFile(ex.upload).use { z ->
            assertEquals(listOf("base.apk", split.name), z.entries().toList().map { it.name })
            for (f in listOf(File(snap.sourceDir), split)) {
                assertTrue(f.name, f.readBytes().contentEquals(z.getInputStream(z.getEntry(f.name)).readBytes()))
            }
        }
        val extra = ex.dir.walkTopDown().filter { it.isFile && it != ex.upload }.sumOf { it.length() }
        assertTrue("only the bundle takes space, not a copy of each file as well: $extra", extra < 1000)

        // Reused while nothing changed, made again when a split did.
        val made = ex.upload.lastModified()
        assertEquals(made, extractor.extract(snap).upload.lastModified())
        split.appendBytes(ByteArray(10))
        val again = extractor.extract(snap)
        assertEquals(split.length(), ZipFile(again.upload).use { it.getEntry(split.name).size })
        extractor.cleanupAll(ctx.packageName)
        split.delete()
    }

    @Test fun sweepAndInstantModeCannotQueueTheSameVersionTwice() = runBlocking {
        val pkg = "com.example.duplicate.test"
        val wm = WorkManager.getInstance(ctx)
        val s = Settings(wifiOnly = false, chargingOnly = false)
        fun open() = wm.getWorkInfosForUniqueWork(Naming.uploadWorkName(pkg)).get().single { !it.state.isFinished }.id

        // Holding the lock keeps the jobs unfinished while the test looks at them.
        ctx.graph.uploadLock(pkg).withLock {
            Work.enqueueUpload(ctx, pkg, 42, force = false, settings = s)
            val first = open()
            Work.enqueueUpload(ctx, pkg, 42, force = false, settings = s)
            assertEquals("the same job, not a new one", first, open())

            Work.enqueueUpload(ctx, pkg, 43, force = false, settings = s)
            assertNotEquals("a newer version takes over", first, open())

            Work.cancelFor(ctx, pkg)
            assertFalse(Work.isQueued(ctx, pkg))
        }
    }

    private fun sha256(f: File) =
        MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
}
