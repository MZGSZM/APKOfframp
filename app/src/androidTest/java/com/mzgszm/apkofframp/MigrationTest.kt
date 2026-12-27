package com.mzgszm.apkofframp

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mzgszm.apkofframp.data.OfframpDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** An install of 1.1.0 keeps its apps, destinations, versions and history. Room also compares every table with the code. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test.db"

    @After fun delete() {
        ctx.deleteDatabase(name)
    }

    /** The tables as Room made them for version 1. */
    private val v1 = listOf(
        "CREATE TABLE `apps` (`packageName` TEXT NOT NULL, `displayName` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `destinationId` INTEGER, " +
            "`pathOverride` TEXT, `keepVersions` INTEGER, `lastVersionCode` INTEGER, `lastVersionName` TEXT, `lastUploadTime` INTEGER, " +
            "`lastCertDigest` TEXT, `status` TEXT NOT NULL, `lastError` TEXT, `failedVersionCode` INTEGER, `uploadOnAppear` INTEGER NOT NULL, " +
            "`progress` INTEGER NOT NULL, `stageVersionCode` INTEGER, `stage` TEXT NOT NULL, `addedTime` INTEGER NOT NULL, PRIMARY KEY(`packageName`))",
        "CREATE TABLE `destinations` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `baseUrl` TEXT NOT NULL, " +
            "`passwordEnc` TEXT, `maxRequestMiB` INTEGER NOT NULL, `allowHttp` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, " +
            "`hashVerify` INTEGER, `authFailed` INTEGER NOT NULL, `lastTestSummary` TEXT)",
        "CREATE TABLE `versions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `packageName` TEXT NOT NULL, `versionCode` INTEGER NOT NULL, " +
            "`versionName` TEXT, `size` INTEGER NOT NULL, `sha256` TEXT NOT NULL, `uploadTime` INTEGER NOT NULL, `destinationId` INTEGER NOT NULL, " +
            "`state` TEXT NOT NULL, `remotePath` TEXT NOT NULL, `url` TEXT NOT NULL, `certChanged` INTEGER NOT NULL)",
        "CREATE INDEX `index_versions_packageName` ON `versions` (`packageName`)",
        "CREATE TABLE `uploads` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `workId` TEXT NOT NULL, `packageName` TEXT NOT NULL, " +
            "`displayName` TEXT NOT NULL, `versionCode` INTEGER NOT NULL, `versionName` TEXT, `startTime` INTEGER NOT NULL, `finishTime` INTEGER, " +
            "`outcome` TEXT NOT NULL, `size` INTEGER NOT NULL, `destinationId` INTEGER, `error` TEXT)",
        "CREATE INDEX `index_uploads_packageName` ON `uploads` (`packageName`)",
        "CREATE UNIQUE INDEX `index_uploads_workId` ON `uploads` (`workId`)",
    )

    @Test fun version1BecomesVersion2() = runBlocking {
        ctx.deleteDatabase(name)
        val file = ctx.getDatabasePath(name).apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v1.forEach(db::execSQL)
            db.execSQL("INSERT INTO destinations VALUES (3, 'Home', 'https://zack:hunter2@h/apks/?pw=hunter2', 'enc', 32, 1, 1, 1, 1, 'ok')")
            db.execSQL("INSERT INTO destinations VALUES (7, 'Plain', 'https://p/apks/', NULL, 64, 0, 0, NULL, 0, NULL)")
            db.execSQL(
                "INSERT INTO apps VALUES ('com.a.b', 'App', 1, 7, 'custom', 5, 12, '1.2', 99, 'cert', 'FAILED', " +
                    "'Unexpected char 0xfc at 2 in PW value: hunter2', 13, 1, -1, 13, 'STAGED', 1)"
            )
            db.execSQL("INSERT INTO versions VALUES (1, 'com.a.b', 12, '1.2', 10, 'x', 99, 7, 'CURRENT', '/p', 'https://p/p', 0)")
            db.execSQL("INSERT INTO uploads VALUES (1, 'w', 'com.a.b', 'App', 12, '1.2', 98, 99, 'FAILED', 10, 7, 'Unexpected char 0xfc at 2 in PW value: hunter2')")
            db.version = 1
        }

        val db = OfframpDb.open(ctx, name)
        try {
            val dao = db.dao()
            val app = dao.app("com.a.b")!!
            assertEquals(7L, app.destinationId)
            assertEquals("custom", app.pathOverride)
            assertEquals(12L, app.lastVersionCode)
            assertEquals(13L, app.failedVersionCode)
            assertNull(app.retryAt)
            assertEquals(false, app.resend)
            assertNull("a password in an error message goes", app.lastError)

            val home = dao.destination(3)!!
            assertEquals("https://h/apks/", home.baseUrl)
            assertEquals("enc", home.passwordEnc)
            assertEquals(true, home.isDefault)
            assertEquals(true, home.authFailed)
            assertNull(home.authRetryAt)
            assertEquals("https://p/apks/", dao.destination(7)!!.baseUrl)
            assertEquals(64, dao.destination(7)!!.maxRequestMiB)

            assertEquals(1, dao.liveVersions("com.a.b").size)
            assertEquals("Upload failed", dao.uploadByWork("w")!!.error)
        } finally {
            db.close()
        }
    }
}
