package com.mzgszm.apkofframp.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mzgszm.apkofframp.core.RemoteConfig

/**
 * 1.0 and 1.1 to 1.2: when a failed upload or a refused login may be tried again, whether a version has to be
 * sent again, and no more "allow HTTP". SQLite before Android 14 cannot drop a column, so that table is rebuilt.
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE apps ADD COLUMN retryAt INTEGER")
        db.execSQL("ALTER TABLE apps ADD COLUMN resend INTEGER NOT NULL DEFAULT 0")

        db.execSQL(
            "CREATE TABLE destinations_new (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, " +
                "baseUrl TEXT NOT NULL, passwordEnc TEXT, maxRequestMiB INTEGER NOT NULL, isDefault INTEGER NOT NULL, " +
                "hashVerify INTEGER, authFailed INTEGER NOT NULL, authRetryAt INTEGER, lastTestSummary TEXT)"
        )
        val columns = "id, name, baseUrl, passwordEnc, maxRequestMiB, isDefault, hashVerify, authFailed, lastTestSummary"
        db.execSQL("INSERT INTO destinations_new ($columns) SELECT $columns FROM destinations")
        db.execSQL("DROP TABLE destinations")
        db.execSQL("ALTER TABLE destinations_new RENAME TO destinations")

        // Earlier versions could write a password with a non-English letter into an error message.
        db.execSQL("UPDATE apps SET lastError = NULL WHERE lastError LIKE '%PW value%'")
        db.execSQL("UPDATE uploads SET error = 'Upload failed' WHERE error LIKE '%PW value%'")
        dropTypedCredentials(db)
    }

    /** Earlier versions stored the base URL as typed, with any password in it. */
    private fun dropTypedCredentials(db: SupportSQLiteDatabase) {
        val clean = mutableMapOf<Long, String>()
        db.query("SELECT id, baseUrl FROM destinations WHERE baseUrl LIKE '%@%' OR baseUrl LIKE '%?%' OR baseUrl LIKE '%#%'").use { c ->
            while (c.moveToNext()) {
                val url = runCatching {
                    RemoteConfig(c.getString(1), null, RemoteConfig.MIN_REQUEST_BYTES, allowHttp = true).baseUrl()
                }.getOrNull()
                if (url != null) clean[c.getLong(0)] = url
            }
        }
        for ((id, url) in clean) db.execSQL("UPDATE destinations SET baseUrl = ? WHERE id = ?", arrayOf<Any>(url, id))
    }
}
