package com.jobradar.app.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Applies the v8 -> v9 migration to a real v8 table. v9 is additive: it adds
 * the Phase 2 columns and keeps the legacy `visaSponsorship` column and every
 * cached row untouched, so no user data can be lost to a table rebuild.
 */
@RunWith(RobolectricTestRunner::class)
class ListingCacheMigration89Test {

    private val v8ListingCache = "CREATE TABLE IF NOT EXISTS listing_cache (" +
        "id TEXT NOT NULL PRIMARY KEY, " +
        "version INTEGER NOT NULL, " +
        "title TEXT NOT NULL, " +
        "employer TEXT NOT NULL, " +
        "location TEXT NOT NULL, " +
        "remote INTEGER NOT NULL, " +
        "workMode TEXT NOT NULL DEFAULT 'unknown', " +
        "employmentType TEXT NOT NULL, " +
        "salaryMin INTEGER, " +
        "salaryMax INTEGER, " +
        "salaryCurrency TEXT, " +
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
        "sponsorshipState TEXT NOT NULL DEFAULT 'UNKNOWN', " +
        "remoteScope TEXT NOT NULL DEFAULT 'UNCLEAR', " +
        "remoteCountriesCsv TEXT NOT NULL DEFAULT '', " +
        "eligibilityState TEXT NOT NULL DEFAULT 'UNCLEAR', " +
        "eligibilityEvidenceCsv TEXT NOT NULL DEFAULT '', " +
        "firstSeenAt TEXT, " +
        "lastVerifiedAt TEXT, " +
        "trustEmployer TEXT NOT NULL, " +
        "trustListing TEXT NOT NULL, " +
        "trustActivity TEXT NOT NULL, " +
        "cachedAt INTEGER NOT NULL)"

    private val insertV8Row = "INSERT INTO listing_cache (" +
        "id, version, title, employer, location, remote, workMode, employmentType, " +
        "salaryMin, salaryMax, salaryCurrency, description, skillsCsv, postedHoursAgo, " +
        "sourceTier, sourceLabel, applyUrl, visaSponsorship, requiresLicense, " +
        "requiresClearance, languageRequirement, sponsorshipState, remoteScope, " +
        "remoteCountriesCsv, eligibilityState, eligibilityEvidenceCsv, firstSeenAt, " +
        "lastVerifiedAt, trustEmployer, trustListing, trustActivity, cachedAt) VALUES (" +
        "'old', 1, 'Data Engineer', 'Acme', 'London', 1, 'hybrid', 'Full-Time', " +
        "60000, 80000, 'GBP', 'desc', 'python,sql', 2.0, 1, 'seed', " +
        "'https://example.com/jobs/old', 1, 0, 0, NULL, 'PROVIDED', 'COUNTRY', " +
        "'GB,IE', 'ELIGIBLE', 'posting says visa support', '2026-12-01T10:00:00Z', " +
        "'2026-12-10T10:00:00Z', 'CONFIRMED', 'OFFICIAL_DIRECT', " +
        "'RECENTLY_VERIFIED_OPEN', 0)"

    @Test
    fun `v8 to v9 adds columns and keeps every cached row`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-8-9.db"
        context.deleteDatabase(name)

        val callback = object : SupportSQLiteOpenHelper.Callback(8) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(v8ListingCache)
                db.execSQL(insertV8Row)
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
            RadarDatabase.MIGRATION_8_9.migrate(db)

            db.query(
                "SELECT title, workMode, salaryCurrency, sponsorshipState, sponsorLicence, " +
                    "remoteScope, remoteCountriesCsv, eligibilityState, " +
                    "eligibilityEvidenceCsv, eligibilityBlockersCsv, visaSponsorship, " +
                    "firstSeenAt, lastVerifiedAt FROM listing_cache WHERE id = 'old'",
            ).use { cursor ->
                assertTrue("old row must survive the migration", cursor.moveToFirst())
                assertEquals("Data Engineer", cursor.getString(0))
                assertEquals("hybrid", cursor.getString(1))
                assertEquals("GBP", cursor.getString(2))
                assertEquals("PROVIDED", cursor.getString(3))
                assertEquals("UNKNOWN", cursor.getString(4))
                assertEquals("COUNTRY", cursor.getString(5))
                assertEquals("GB,IE", cursor.getString(6))
                assertEquals("ELIGIBLE", cursor.getString(7))
                assertEquals("posting says visa support", cursor.getString(8))
                assertEquals("", cursor.getString(9))
                // The legacy column is kept, so its old value is untouched.
                assertEquals(1, cursor.getInt(10))
                assertEquals("2026-12-01T10:00:00Z", cursor.getString(11))
                assertEquals("2026-12-10T10:00:00Z", cursor.getString(12))
            }

            db.query("PRAGMA table_info(listing_cache)").use { cursor ->
                val columns = buildList {
                    while (cursor.moveToNext()) add(cursor.getString(1))
                }
                assertTrue("visaSponsorship stays in the table", "visaSponsorship" in columns)
                assertTrue("sponsorLicence must exist", "sponsorLicence" in columns)
                assertTrue("eligibilityBlockersCsv must exist", "eligibilityBlockersCsv" in columns)
            }

            // Additive only: no rebuild table is left behind.
            db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
                val tables = buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
                assertTrue("listing_cache_new must not exist", "listing_cache_new" !in tables)
            }
        } finally {
            helper.close()
            context.deleteDatabase(name)
        }
    }
}
