package com.jobradar.app.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Applies the v7 -> v8 migration to a real v7 table and checks the result.
 * Uses the framework SQLite driver, not SQLCipher: the migration is plain SQL.
 */
@RunWith(RobolectricTestRunner::class)
class ListingCacheMigrationTest {

    private val v7ListingCache = "CREATE TABLE IF NOT EXISTS listing_cache (" +
        "id TEXT NOT NULL PRIMARY KEY, " +
        "version INTEGER NOT NULL, " +
        "title TEXT NOT NULL, " +
        "employer TEXT NOT NULL, " +
        "location TEXT NOT NULL, " +
        "remote INTEGER NOT NULL, " +
        "employmentType TEXT NOT NULL, " +
        "salaryMin INTEGER, " +
        "salaryMax INTEGER, " +
        "description TEXT NOT NULL, " +
        "skillsCsv TEXT NOT NULL, " +
        "postedHoursAgo REAL NOT NULL, " +
        "sourceTier INTEGER NOT NULL, " +
        "sourceLabel TEXT NOT NULL, " +
        "applyUrl TEXT NOT NULL, " +
        "visaSponsorship INTEGER NOT NULL, " +
        "requiresLicense INTEGER NOT NULL, " +
        "requiresClearance INTEGER NOT NULL, " +
        "languageRequirement TEXT, " +
        "trustEmployer TEXT NOT NULL, " +
        "trustListing TEXT NOT NULL, " +
        "trustActivity TEXT NOT NULL, " +
        "cachedAt INTEGER NOT NULL, " +
        "workMode TEXT NOT NULL DEFAULT 'unknown')"

    private val insertV7Row = "INSERT INTO listing_cache (" +
        "id, version, title, employer, location, remote, workMode, employmentType, " +
        "salaryMin, salaryMax, description, skillsCsv, postedHoursAgo, sourceTier, " +
        "sourceLabel, applyUrl, visaSponsorship, requiresLicense, requiresClearance, " +
        "languageRequirement, trustEmployer, trustListing, trustActivity, cachedAt) VALUES (" +
        "'old', 1, 'Data Engineer', 'Acme', 'London', 1, 'remote', 'Full-Time', " +
        "60000, 80000, 'desc', 'python,sql', 2.0, 1, 'seed', " +
        "'https://example.com/jobs/old', 1, 0, 0, NULL, 'CONFIRMED', 'OFFICIAL_DIRECT', " +
        "'RECENTLY_VERIFIED_OPEN', 0)"

    @Test
    fun `v7 to v8 adds contract columns and keeps old rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-7-8.db"
        context.deleteDatabase(name)

        val callback = object : SupportSQLiteOpenHelper.Callback(7) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(v7ListingCache)
                db.execSQL(insertV7Row)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(callback)
                .build(),
        )

        try {
            val db = helper.writableDatabase
            RadarDatabase.MIGRATION_7_8.migrate(db)

            db.query(
                "SELECT title, salaryCurrency, sponsorshipState, remoteScope, " +
                    "remoteCountriesCsv, eligibilityState, eligibilityEvidenceCsv, " +
                    "firstSeenAt, lastVerifiedAt FROM listing_cache WHERE id = 'old'",
            ).use { cursor ->
                assertTrue("old row must survive the migration", cursor.moveToFirst())
                assertEquals("Data Engineer", cursor.getString(0))
                assertNull("currency stays unknown", cursor.getString(1))
                assertEquals("UNKNOWN", cursor.getString(2))
                assertEquals("UNCLEAR", cursor.getString(3))
                assertEquals("", cursor.getString(4))
                assertEquals("UNCLEAR", cursor.getString(5))
                assertEquals("", cursor.getString(6))
                assertNull("provenance stays unset", cursor.getString(7))
                assertNull(cursor.getString(8))
            }
        } finally {
            helper.close()
            context.deleteDatabase(name)
        }
    }
}
