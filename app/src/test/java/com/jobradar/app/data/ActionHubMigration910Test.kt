package com.jobradar.app.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Applies the v9 -> v10 migration to a real v9 table. v10 is additive: it adds
 * the four Action Hub tables and leaves every existing row untouched.
 */
@RunWith(RobolectricTestRunner::class)
class ActionHubMigration910Test {

    private val v9Applications = "CREATE TABLE IF NOT EXISTS applications (" +
        "applicationId TEXT NOT NULL PRIMARY KEY, " +
        "jobId TEXT NOT NULL, " +
        "jobTitle TEXT NOT NULL, " +
        "employer TEXT NOT NULL, " +
        "stage TEXT NOT NULL, " +
        "snapshotId TEXT, " +
        "applyUrl TEXT, " +
        "notes TEXT, " +
        "nextFollowUpAt INTEGER, " +
        "createdAt INTEGER NOT NULL, " +
        "updatedAt INTEGER NOT NULL, " +
        "version INTEGER NOT NULL DEFAULT 0)"

    private val insertV9Application = "INSERT INTO applications (" +
        "applicationId, jobId, jobTitle, employer, stage, createdAt, updatedAt, version) VALUES (" +
        "'app-old', 'job-1', 'Data Engineer', 'Acme', 'APPLIED', 100, 200, 0)"

    @Test
    fun `v9 to v10 creates Action Hub tables and keeps every old row`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-9-10.db"
        context.deleteDatabase(name)

        val callback = object : SupportSQLiteOpenHelper.Callback(9) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(v9Applications)
                db.execSQL(insertV9Application)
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
            RadarDatabase.MIGRATION_9_10.migrate(db)

            // Old row survives untouched.
            db.query("SELECT jobTitle, stage FROM applications WHERE applicationId = 'app-old'")
                .use { cursor ->
                    assertTrue("old application row must survive", cursor.moveToFirst())
                    assertEquals("Data Engineer", cursor.getString(0))
                    assertEquals("APPLIED", cursor.getString(1))
                }

            // All four new tables exist.
            db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
                val tables = buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
                assertTrue("pipeline_entries must exist", "pipeline_entries" in tables)
                assertTrue("pipeline_checklist must exist", "pipeline_checklist" in tables)
                assertTrue("client_leads must exist", "client_leads" in tables)
                assertTrue("resume_drafts must exist", "resume_drafts" in tables)
            }

            // Rows insert with the expected columns.
            db.execSQL(
                "INSERT INTO pipeline_entries (id, listingId, title, company, sourceUrl, stage, " +
                    "appliedAt, lastContactAt, nextFollowUpAt, matchScoreSnapshot, notes, " +
                    "outreachDraft, updatedAt) VALUES ('entry-1', 'job-1', 'Data Engineer', " +
                    "'Acme', 'https://example.com/job', 'APPLIED', 10, 20, 30, 74, 'note', " +
                    "'draft', 40)",
            )
            db.execSQL(
                "INSERT INTO pipeline_checklist (id, entryId, label, isDone, sortOrder) " +
                    "VALUES ('check-1', 'entry-1', 'Tailor CV', 0, 1)",
            )
            db.execSQL(
                "INSERT INTO client_leads (id, externalHash, title, platform, url, budgetText, " +
                    "descriptionText, postedAt, riskScore, riskLevel, riskFlagsJson, matchScore, " +
                    "matchStatus, isSaved, isDismissed) VALUES ('lead-1', 'hash-1', " +
                    "'Landing page', 'RemoteOK', 'https://example.com/lead', '$500', 'desc', " +
                    "50, 15, 'LOW', '[]', 68, 'PARSED', 0, 0)",
            )
            db.execSQL(
                "INSERT INTO resume_drafts (id, listingId, baseResumeId, editedText, " +
                    "baselineScore, currentScore, appliedFixIdsJson, updatedAt) VALUES " +
                    "('draft-1', 'job-1', 'master', 'edited', 62, 78, '[\"fix-1\"]', 60)",
            )

            db.query("SELECT title, matchScoreSnapshot FROM pipeline_entries WHERE id = 'entry-1'")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Data Engineer", cursor.getString(0))
                    assertEquals(74, cursor.getInt(1))
                }

            // externalHash is a unique dedupe key.
            val duplicate = runCatching {
                db.execSQL(
                    "INSERT INTO client_leads (id, externalHash, title, platform, url, " +
                        "descriptionText, riskScore, riskLevel, riskFlagsJson, matchStatus, " +
                        "isSaved, isDismissed) VALUES ('lead-2', 'hash-1', 'Dup', 'RemoteOK', " +
                        "'https://example.com/dup', 'desc', 0, 'LOW', '[]', 'UNPARSED', 0, 0)",
                )
            }
            assertTrue("duplicate externalHash must be rejected", duplicate.isFailure)

            // Deleting an entry cascades to its checklist rows.
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL("DELETE FROM pipeline_entries WHERE id = 'entry-1'")
            db.query("SELECT COUNT(*) FROM pipeline_checklist WHERE entryId = 'entry-1'")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                }

            // Additive only: no rebuild table is left behind.
            db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
                val tables = buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
                assertFalse("pipeline_entries_new must not exist", "pipeline_entries_new" in tables)
            }
        } finally {
            helper.close()
            context.deleteDatabase(name)
        }
    }
}
