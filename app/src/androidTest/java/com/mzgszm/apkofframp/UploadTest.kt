package com.mzgszm.apkofframp

import android.annotation.SuppressLint
import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mzgszm.apkofframp.data.AppEntity
import com.mzgszm.apkofframp.data.AppStatus
import com.mzgszm.apkofframp.data.DestinationEntity
import com.mzgszm.apkofframp.data.Outcome
import com.mzgszm.apkofframp.data.VersionEntity
import com.mzgszm.apkofframp.data.VersionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * The whole way: a real app is installed and updated, WorkManager runs the upload, and a real copyparty gets the files.
 *
 * The emulator workflow starts the server on the machine that runs the emulator and passes its address as `server`.
 * Without that this is skipped, unless requireTestApks is set.
 */
@RunWith(AndroidJUnit4::class)
class UploadTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val g = ctx.graph
    private val args = InstrumentationRegistry.getArguments()
    private val pkg = "com.mzgszm.offramptest"
    private val usual = g.http
    private var dest = 0L

    private fun shell(cmd: String): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
    }

    @After fun tearDown() = runBlocking {
        g.repo.removeApp(pkg)
        if (dest != 0L) g.repo.deleteDestination(dest)
        g.http = usual
        shell("pm uninstall $pkg")
        Unit
    }

    /** Accepts any certificate. For the throwaway server of this test only. */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun trusting(): OkHttpClient {
        val any = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(any), SecureRandom()) }
        return usual.newBuilder().sslSocketFactory(tls.socketFactory, any).hostnameVerifier { _, _ -> true }.build()
    }

    private suspend fun awaitUpload(what: String, done: (AppEntity) -> Boolean) {
        val ok = withTimeoutOrNull(120_000) {
            while (true) {
                val a = g.dao.app(pkg)
                if (a != null && a.status == AppStatus.UP_TO_DATE && done(a)) break
                delay(250)
            }
            true
        }
        val history = g.dao.observeHistoryFor(pkg).first().map { "${it.versionCode} ${it.outcome} ${it.error}" }
        assertNotNull("$what did not finish: ${g.dao.app(pkg)} $history", ok)
    }

    private fun download(url: String): ByteArray =
        g.http.newCall(Request.Builder().url(url).header("PW", "hunter").build()).execute().use { r ->
            assertEquals(url, 200, r.code)
            r.body.bytes()
        }

    private fun installedBytes() = File(g.installed.snapshot(pkg)!!.sourceDir).readBytes()
    private suspend fun versions(): List<VersionEntity> = g.dao.observeVersions(pkg).first()

    @Test fun installUpdateResendAndMove() = runBlocking {
        val v1 = "/data/local/tmp/offramp-testapp-v1.apk"
        val v2 = "/data/local/tmp/offramp-testapp-v2.apk"
        val server = args.getString("server")
        val ready = server != null && shell("ls $v1 $v2").contains("v2.apk")
        if (args.getString("requireTestApks") == "1") assertTrue("no server or no test APKs", ready)
        assumeTrue("no server or no test APKs", ready)

        g.http = trusting()
        g.settings.update { it.copy(wifiOnly = false, chargingOnly = false, settleSeconds = 5) }
        val folder = "run-${System.currentTimeMillis()}"
        dest = g.repo.saveDestination(DestinationEntity(name = "CI", baseUrl = "$server$folder/", isDefault = true), "hunter")

        // First upload.
        assertTrue(shell("pm install -r $v1").contains("Success"))
        val first = installedBytes()
        g.repo.addApp(pkg, "Test", uploadNow = true)
        awaitUpload("the first upload") { it.lastVersionCode == 1L }
        assertArrayEquals(first, download(versions().single().url))

        // An update replaces it, and the old one moves to older/ with its link.
        assertTrue(shell("pm install -r $v2").contains("Success"))
        val second = installedBytes()
        g.repo.check(pkg)
        awaitUpload("the update") { it.lastVersionCode == 2L }
        val (current, old) = versions()
        assertEquals(listOf(2L, VersionState.CURRENT), listOf(current.versionCode, current.state))
        assertEquals(listOf(1L, VersionState.ARCHIVED), listOf(old.versionCode, old.state))
        assertTrue(old.url, "/older/" in old.url)
        assertArrayEquals(second, download(current.url))
        assertArrayEquals(first, download(old.url))

        // Upload now on the same version sends nothing and changes nothing.
        g.repo.uploadNow(pkg)
        awaitUpload("the resend") { !it.resend }
        assertEquals(Outcome.SKIPPED, g.dao.observeHistoryFor(pkg).first().first().outcome)
        assertEquals(listOf(VersionState.CURRENT, VersionState.ARCHIVED), versions().map { it.state })

        // Another folder gets its own copy, and the one in the old folder stays.
        g.repo.updateAppSettings(pkg, null, "elsewhere", null)
        awaitUpload("the move") { !it.resend }
        val copies = versions().filter { it.versionCode == 2L }
        assertEquals(2, copies.size)
        copies.forEach { assertArrayEquals(second, download(it.url)) }

        // Nothing is left behind on the phone.
        assertTrue(File(ctx.cacheDir, "work/$pkg").walkTopDown().none { it.isFile })
    }
}
