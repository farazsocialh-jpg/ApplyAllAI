package com.jobradar.app.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.util.UUID

/**
 * Spec 0.4: Save / Dismiss / Report are append-only outbox events; the server
 * deduplicates idempotently by event_id UUID. Local restore replays the log, so
 * nothing is lost if the process dies before the events reach the server.
 */
@Entity(tableName = "outbox_events")
data class OutboxEventEntity(
    @PrimaryKey val eventId: String,
    val type: String,
    val jobId: String,
    val reason: String?,
    val createdAt: Long,
    val syncedAt: Long? = null,
)

@Dao
interface OutboxDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: OutboxEventEntity)

    @Query("SELECT * FROM outbox_events ORDER BY createdAt ASC")
    suspend fun all(): List<OutboxEventEntity>

    @Query("SELECT COUNT(*) FROM outbox_events WHERE syncedAt IS NULL")
    suspend fun countPending(): Int

    @Query("SELECT * FROM outbox_events WHERE syncedAt IS NULL ORDER BY createdAt ASC")
    suspend fun pending(): List<OutboxEventEntity>

    @Query("UPDATE outbox_events SET syncedAt = :syncedAt WHERE syncedAt IS NULL")
    suspend fun markSynced(syncedAt: Long)

    @Query("UPDATE outbox_events SET syncedAt = :syncedAt WHERE eventId = :eventId AND syncedAt IS NULL")
    suspend fun markSynced(eventId: String, syncedAt: Long)

    @Query("DELETE FROM outbox_events")
    suspend fun clear()
}

/** Cached discovery listings for offline/cold-start Radar feed. */
@Entity(tableName = "listing_cache")
data class ListingCacheEntity(
    @PrimaryKey val id: String,
    val version: Long = 1L,
    val title: String,
    val employer: String,
    val location: String,
    val remote: Boolean,
    /** Parsed work mode, kept so hybrid/onsite filters survive a cold start. */
    val workMode: String = "unknown",
    val employmentType: String,
    val salaryMin: Int? = null,
    val salaryMax: Int? = null,
    val salaryCurrency: String? = null,
    val description: String,
    val skillsCsv: String = "",
    val postedHoursAgo: Double = 0.0,
    val sourceTier: Int = 1,
    val sourceLabel: String = "",
    val applyUrl: String,
    val requiresLicense: Boolean = false,
    val requiresClearance: Boolean = false,
    val languageRequirement: String? = null,
    @ColumnInfo(defaultValue = "UNKNOWN")
    val sponsorshipState: String = "UNKNOWN",
    @ColumnInfo(defaultValue = "UNKNOWN")
    val sponsorLicence: String = "UNKNOWN",
    @ColumnInfo(defaultValue = "UNCLEAR")
    val remoteScope: String = "UNCLEAR",
    @ColumnInfo(defaultValue = "")
    val remoteCountriesCsv: String = "",
    @ColumnInfo(defaultValue = "UNCLEAR")
    val eligibilityState: String = "UNCLEAR",
    @ColumnInfo(defaultValue = "")
    val eligibilityEvidenceCsv: String = "",
    @ColumnInfo(defaultValue = "")
    val eligibilityBlockersCsv: String = "",
    val firstSeenAt: String? = null,
    val lastVerifiedAt: String? = null,
    val trustEmployer: String = "UNKNOWN",
    val trustListing: String = "UNVERIFIED",
    val trustActivity: String = "STALE",
    val cachedAt: Long = System.currentTimeMillis(),
    /**
     * Legacy v5 column. Nothing reads it and no code sets it to true; it stays
     * only so v9 adds its columns instead of rebuilding the table and risking
     * the user's cached rows. Sponsorship now comes from [sponsorshipState].
     */
    @ColumnInfo(defaultValue = "0")
    val visaSponsorship: Boolean = false,
) {
    fun toListing(): Listing = Listing(
        id = id,
        version = version,
        title = title,
        employer = employer,
        location = location,
        remote = remote,
        workMode = workMode,
        employmentType = employmentType,
        salaryMin = salaryMin,
        salaryMax = salaryMax,
        salaryCurrency = salaryCurrency,
        description = description,
        skills = skillsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() },
        postedHoursAgo = postedHoursAgo,
        sourceTier = sourceTier,
        sourceLabel = sourceLabel,
        applyUrl = applyUrl,
        requiresLicense = requiresLicense,
        requiresClearance = requiresClearance,
        languageRequirement = languageRequirement,
        sponsorship = com.jobradar.core.contracts.SponsorshipState.fromWire(sponsorshipState),
        sponsorLicence = com.jobradar.core.contracts.SponsorLicence.fromWire(sponsorLicence),
        remoteScope = com.jobradar.core.contracts.RemoteScope.fromWire(remoteScope),
        remoteCountries = remoteCountriesCsv
            .split(",").map { it.trim().uppercase() }.filter { it.isNotBlank() },
        eligibility = com.jobradar.core.contracts.EligibilityState.fromWire(eligibilityState),
        eligibilityEvidence = eligibilityEvidenceCsv
            .split("\u001f").map { it.trim() }.filter { it.isNotBlank() },
        eligibilityBlockers = eligibilityBlockersCsv
            .split("\u001f").map { it.trim() }.filter { it.isNotBlank() },
        firstSeenAt = firstSeenAt,
        lastVerifiedAt = lastVerifiedAt,
        trust = com.jobradar.core.trust.TrustDraft(
            employer = runCatching { com.jobradar.core.trust.EmployerLegitimacy.valueOf(trustEmployer) }.getOrDefault(com.jobradar.core.trust.EmployerLegitimacy.UNKNOWN),
            listing = runCatching { com.jobradar.core.trust.ListingAuthenticity.valueOf(trustListing) }.getOrDefault(com.jobradar.core.trust.ListingAuthenticity.UNVERIFIED),
            activity = runCatching { com.jobradar.core.trust.RecruitmentActivity.valueOf(trustActivity) }.getOrDefault(com.jobradar.core.trust.RecruitmentActivity.STALE),
            evidence = listOf("Cached feed"),
        ),
    )

    companion object {
        fun fromListing(l: Listing): ListingCacheEntity = ListingCacheEntity(
            id = l.id,
            version = l.version,
            title = l.title,
            employer = l.employer,
            location = l.location,
            remote = l.remote,
            workMode = l.workMode,
            employmentType = l.employmentType,
            salaryMin = l.salaryMin,
            salaryMax = l.salaryMax,
            salaryCurrency = l.salaryCurrency,
            description = l.description,
            skillsCsv = l.skills.joinToString(","),
            postedHoursAgo = l.postedHoursAgo,
            sourceTier = l.sourceTier,
            sourceLabel = l.sourceLabel,
            applyUrl = l.applyUrl,
            requiresLicense = l.requiresLicense,
            requiresClearance = l.requiresClearance,
            languageRequirement = l.languageRequirement,
            sponsorshipState = l.sponsorship.wire,
            sponsorLicence = l.sponsorLicence.wire,
            remoteScope = l.remoteScope.wire,
            remoteCountriesCsv = l.remoteCountries.joinToString(",") { it.uppercase() },
            eligibilityState = l.eligibility.wire,
            eligibilityEvidenceCsv = l.eligibilityEvidence.joinToString("\u001f"),
            eligibilityBlockersCsv = l.eligibilityBlockers.joinToString("\u001f"),
            firstSeenAt = l.firstSeenAt,
            lastVerifiedAt = l.lastVerifiedAt,
            trustEmployer = l.trust.employer.name,
            trustListing = l.trust.listing.name,
            trustActivity = l.trust.activity.name,
        )
    }
}

@Dao
interface ListingCacheDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ListingCacheEntity>)
    @Query("SELECT * FROM listing_cache ORDER BY cachedAt DESC")
    suspend fun all(): List<ListingCacheEntity>
    @Query("DELETE FROM listing_cache")
    suspend fun clear()
}

@Database(
    entities = [
        OutboxEventEntity::class,
        PersonaEntity::class,
        ProfileVersionEntity::class,
        RadarMetaEntity::class,
        CvDraftEntity::class,
        ApplySnapshotEntity::class,
        ExportRecordEntity::class,
        ApplicationEntity::class,
        ApplicationEventEntity::class,
        OutreachDraftEntity::class,
        InterviewNoteEntity::class,
        OfferEntity::class,
        HiringContactEntity::class,
        InboxSignalEntity::class,
        ListingCacheEntity::class,
        PipelineEntryEntity::class,
        PipelineChecklistEntity::class,
        ClientLeadEntity::class,
        ResumeDraftEntity::class,
    ],
    version = 10,
    exportSchema = true,
)
abstract class RadarDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao
    abstract fun personaDao(): PersonaDao
    abstract fun profileVersionDao(): ProfileVersionDao
    abstract fun radarMetaDao(): RadarMetaDao
    abstract fun cvDraftDao(): CvDraftDao
    abstract fun applySnapshotDao(): ApplySnapshotDao
    abstract fun exportRecordDao(): ExportRecordDao
    abstract fun applicationDao(): ApplicationDao
    abstract fun applicationEventDao(): ApplicationEventDao
    abstract fun outreachDraftDao(): OutreachDraftDao
    abstract fun interviewNoteDao(): InterviewNoteDao
    abstract fun offerDao(): OfferDao
    abstract fun hiringContactDao(): HiringContactDao
    abstract fun inboxSignalDao(): InboxSignalDao
    abstract fun listingCacheDao(): ListingCacheDao
    abstract fun pipelineEntryDao(): PipelineEntryDao
    abstract fun pipelineChecklistDao(): PipelineChecklistDao
    abstract fun clientLeadDao(): ClientLeadDao
    abstract fun resumeDraftDao(): ResumeDraftDao

    companion object {
        /** v1 shipped only the outbox; v2 added the profile/copy/snapshot tables. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS profile_versions (" +
                        "versionId TEXT NOT NULL PRIMARY KEY, " +
                        "createdAt INTEGER NOT NULL, " +
                        "origin TEXT NOT NULL, " +
                        "parentVersionId TEXT, " +
                        "label TEXT NOT NULL, " +
                        "score INTEGER NOT NULL, " +
                        "band TEXT NOT NULL, " +
                        "profileJson TEXT NOT NULL, " +
                        "auditJson TEXT NOT NULL, " +
                        "reviewJson TEXT NOT NULL, " +
                        "lineageJson TEXT NOT NULL, " +
                        "changeSummary TEXT NOT NULL)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS radar_meta (" +
                        "id INTEGER NOT NULL PRIMARY KEY, " +
                        "masterVersionId TEXT, " +
                        "currentVersionId TEXT)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS cv_drafts (" +
                        "jobId TEXT NOT NULL PRIMARY KEY, " +
                        "jobTitle TEXT NOT NULL, " +
                        "jobVersion INTEGER NOT NULL, " +
                        "masterVersionId TEXT NOT NULL, " +
                        "applyUrl TEXT NOT NULL, " +
                        "fitBefore INTEGER NOT NULL, " +
                        "fitAfter INTEGER NOT NULL, " +
                        "sniperJson TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS apply_snapshots (" +
                        "snapshotId TEXT NOT NULL PRIMARY KEY, " +
                        "jobId TEXT NOT NULL, " +
                        "jobVersion INTEGER NOT NULL, " +
                        "masterVersionId TEXT NOT NULL, " +
                        "cvRevision INTEGER NOT NULL, " +
                        "coverLetterRevision INTEGER NOT NULL, " +
                        "applyUrl TEXT NOT NULL, " +
                        "cvText TEXT NOT NULL, " +
                        "coverText TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS export_records (" +
                        "exportId TEXT NOT NULL PRIMARY KEY, " +
                        "createdAt INTEGER NOT NULL, " +
                        "kind TEXT NOT NULL, " +
                        "label TEXT NOT NULL, " +
                        "templateId TEXT NOT NULL, " +
                        "fileName TEXT NOT NULL, " +
                        "jobId TEXT)"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE outbox_events ADD COLUMN syncedAt INTEGER")
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS personas (" +
                        "personaId TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "personaJson TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "isActive INTEGER NOT NULL DEFAULT 0)"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS applications (" +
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
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS application_events (" +
                        "eventId TEXT NOT NULL PRIMARY KEY, " +
                        "applicationId TEXT NOT NULL, " +
                        "fromStage TEXT, " +
                        "toStage TEXT NOT NULL, " +
                        "note TEXT, " +
                        "createdAt INTEGER NOT NULL)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS outreach_drafts (" +
                        "draftId TEXT NOT NULL PRIMARY KEY, " +
                        "applicationId TEXT NOT NULL, " +
                        "touchDay INTEGER NOT NULL, " +
                        "channel TEXT NOT NULL DEFAULT 'email', " +
                        "subject TEXT NOT NULL, " +
                        "body TEXT NOT NULL, " +
                        "status TEXT NOT NULL DEFAULT 'draft', " +
                        "scheduledAt INTEGER, " +
                        "updatedAt INTEGER NOT NULL)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS interview_notes (" +
                        "interviewId TEXT NOT NULL PRIMARY KEY, " +
                        "applicationId TEXT NOT NULL, " +
                        "stageLabel TEXT NOT NULL, " +
                        "scheduledAt INTEGER, " +
                        "prepJson TEXT, " +
                        "notes TEXT, " +
                        "outcome TEXT, " +
                        "updatedAt INTEGER NOT NULL)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS offers (" +
                        "offerId TEXT NOT NULL PRIMARY KEY, " +
                        "applicationId TEXT NOT NULL, " +
                        "baseSalary INTEGER, " +
                        "currency TEXT, " +
                        "bonusOrEquity TEXT, " +
                        "notes TEXT, " +
                        "decision TEXT, " +
                        "updatedAt INTEGER NOT NULL)"
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS hiring_contacts (" +
                        "contactId TEXT NOT NULL PRIMARY KEY, " +
                        "applicationId TEXT NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "roleTitle TEXT NOT NULL, " +
                        "email TEXT NOT NULL, " +
                        "verification TEXT NOT NULL, " +
                        "catchAllDomain INTEGER NOT NULL, " +
                        "sourceNote TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS inbox_signals (" +
                        "signalId TEXT NOT NULL PRIMARY KEY, " +
                        "applicationId TEXT NOT NULL, " +
                        "senderDomain TEXT NOT NULL, " +
                        "subjectSummary TEXT NOT NULL, " +
                        "kind TEXT NOT NULL, " +
                        "suggestedStage TEXT NOT NULL, " +
                        "status TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL)"
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS listing_cache (" +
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
                        "cachedAt INTEGER NOT NULL)"
                )
            }
        }

        /** v7 stores the parsed work mode on cached listings. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE listing_cache ADD COLUMN workMode TEXT NOT NULL DEFAULT 'unknown'"
                )
                // Recover what the old rows can still tell us.
                database.execSQL(
                    "UPDATE listing_cache SET workMode = 'remote' WHERE remote = 1"
                )
            }
        }

        /**
         * v8 adds the canonical contract columns (sponsorship, remote scope,
         * eligibility, salary currency, provenance). Additive only: old rows
         * keep neutral values and no data is dropped.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE listing_cache ADD COLUMN salaryCurrency TEXT")
                database.execSQL(
                    "ALTER TABLE listing_cache ADD COLUMN sponsorshipState TEXT NOT NULL DEFAULT 'UNKNOWN'"
                )
                database.execSQL(
                    "ALTER TABLE listing_cache ADD COLUMN remoteScope TEXT NOT NULL DEFAULT 'UNCLEAR'"
                )
                database.execSQL(
                    "ALTER TABLE listing_cache ADD COLUMN remoteCountriesCsv TEXT NOT NULL DEFAULT ''"
                )
                database.execSQL(
                    "ALTER TABLE listing_cache ADD COLUMN eligibilityState TEXT NOT NULL DEFAULT 'UNCLEAR'"
                )
                database.execSQL(
                    "ALTER TABLE listing_cache ADD COLUMN eligibilityEvidenceCsv TEXT NOT NULL DEFAULT ''"
                )
                database.execSQL("ALTER TABLE listing_cache ADD COLUMN firstSeenAt TEXT")
                database.execSQL("ALTER TABLE listing_cache ADD COLUMN lastVerifiedAt TEXT")
            }
        }

        /**
         * v9 adds the Phase 2 fields (sponsor licence, eligibility blockers).
         *
         * Additive only: two `ALTER TABLE ADD COLUMN` statements. The legacy
         * `visaSponsorship` column stays in the table and is never read. A
         * rebuild would risk the user's cached rows for no gain, so no table is
         * copied or dropped.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE listing_cache ADD COLUMN sponsorLicence TEXT NOT NULL DEFAULT 'UNKNOWN'"
                )
                database.execSQL(
                    "ALTER TABLE listing_cache ADD COLUMN eligibilityBlockersCsv TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        /**
         * v10 adds the Action Hub tables. Additive only: four new tables and
         * their indexes. Existing rows are not touched.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS pipeline_entries (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "listingId TEXT, " +
                        "title TEXT NOT NULL, " +
                        "company TEXT NOT NULL, " +
                        "sourceUrl TEXT NOT NULL, " +
                        "stage TEXT NOT NULL, " +
                        "appliedAt INTEGER, " +
                        "lastContactAt INTEGER, " +
                        "nextFollowUpAt INTEGER, " +
                        "matchScoreSnapshot INTEGER, " +
                        "notes TEXT NOT NULL, " +
                        "outreachDraft TEXT NOT NULL, " +
                        "updatedAt INTEGER NOT NULL)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS pipeline_checklist (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "entryId TEXT NOT NULL, " +
                        "label TEXT NOT NULL, " +
                        "isDone INTEGER NOT NULL, " +
                        "sortOrder INTEGER NOT NULL, " +
                        "FOREIGN KEY(entryId) REFERENCES pipeline_entries(id) ON DELETE CASCADE)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_pipeline_checklist_entryId " +
                        "ON pipeline_checklist(entryId)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS client_leads (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "externalHash TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "platform TEXT NOT NULL, " +
                        "url TEXT NOT NULL, " +
                        "budgetText TEXT, " +
                        "descriptionText TEXT NOT NULL, " +
                        "postedAt INTEGER, " +
                        "riskScore INTEGER NOT NULL, " +
                        "riskLevel TEXT NOT NULL, " +
                        "riskFlagsJson TEXT NOT NULL, " +
                        "matchScore INTEGER, " +
                        "matchStatus TEXT NOT NULL, " +
                        "isSaved INTEGER NOT NULL, " +
                        "isDismissed INTEGER NOT NULL)"
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_client_leads_externalHash " +
                        "ON client_leads(externalHash)"
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS resume_drafts (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "listingId TEXT, " +
                        "baseResumeId TEXT NOT NULL, " +
                        "editedText TEXT NOT NULL, " +
                        "baselineScore INTEGER, " +
                        "currentScore INTEGER, " +
                        "appliedFixIdsJson TEXT NOT NULL, " +
                        "updatedAt INTEGER NOT NULL)"
                )
            }
        }

        fun build(context: Context): RadarDatabase {
            val app = context.applicationContext
            System.loadLibrary("sqlcipher")
            val passphrase = DbKeyStore.passphrase(app)
            val encryptionReady = encryptLegacyPlaintextDatabase(app, passphrase)
            val builder = Room.databaseBuilder(app, RadarDatabase::class.java, "radar.db")
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4,
                    MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
                    MIGRATION_8_9, MIGRATION_9_10,
                )
            if (encryptionReady) {
                builder.openHelperFactory(
                    SupportOpenHelperFactory(passphrase.toByteArray(Charsets.UTF_8)),
                )
            }
            return builder.build()
        }

        /**
         * Earlier builds wrote an unencrypted `radar.db`. SQLCipher cannot open that
         * file with a key, so copy it into a new encrypted database with
         * `sqlcipher_export` before Room starts.
         *
         * Returns false when the copy failed; the caller then opens unencrypted this
         * run so the user's data stays reachable and the migration retries next launch.
         */
        private fun encryptLegacyPlaintextDatabase(context: Context, passphrase: String): Boolean {
            val dbFile = context.getDatabasePath("radar.db")
            if (!dbFile.exists() || dbFile.length() < 16L) return true
            val header = ByteArray(16)
            dbFile.inputStream().use { stream ->
                if (stream.read(header) != header.size) return true
            }
            if (String(header, Charsets.US_ASCII) != "SQLite format 3\u0000") return true

            val encryptedFile = File(dbFile.parentFile, "radar.db.enc")
            encryptedFile.delete()
            return runCatching {
                net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    dbFile.path,
                    null as String?,
                    null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE,
                    null,
                ).use { legacy ->
                    val escapedPath = encryptedFile.path.replace("'", "''")
                    val escapedKey = passphrase.replace("'", "''")
                    legacy.rawExecSQL("ATTACH DATABASE '$escapedPath' AS encrypted KEY '$escapedKey'")
                    legacy.rawExecSQL("SELECT sqlcipher_export('encrypted')")
                    legacy.rawExecSQL("DETACH DATABASE encrypted")
                }
                File(dbFile.path + "-wal").delete()
                File(dbFile.path + "-shm").delete()
                val backup = File(dbFile.path + ".plaintext.bak")
                backup.delete()
                check(dbFile.renameTo(backup)) { "Could not park the plaintext database" }
                if (!encryptedFile.renameTo(dbFile)) {
                    backup.renameTo(dbFile)
                    error("Could not install the encrypted database")
                }
                backup.delete()
                true
            }.getOrDefault(false).also { encryptedFile.delete() }
        }
    }
}

/** Observable state of the outbox sync pipeline. */
enum class SyncState {
    IDLE,
    PENDING,
    PAUSED_AUTH,
    CONFLICT,
    RETRYING,
    DONE,
}

/** Backwards-friendly alias used by some callers. */
typealias OutboxSyncState = SyncState

object OutboxTypes {
    const val SAVE = "save"
    const val UNSAVE = "unsave"
    const val DISMISS = "dismiss"
    const val UNDO_DISMISS = "undo_dismiss"
    const val REPORT = "report"
    const val APPLICATION_COMPLETED = "application_completed"
    const val APPLICATION_SKIPPED = "application_skipped"
    const val APPLICATION_RETURNED = "application_returned"
    const val APPLICATION_STAGE = "application_stage"
    const val FOLLOW_UP_DUE = "follow_up_due"
    const val BROKEN_LINK = "broken_link"
}

data class Feedback(
    val saved: Set<String>,
    val dismissed: Map<String, String>,
    val reported: Set<String> = emptySet(),
    val applied: Set<String> = emptySet(),
    val brokenLinks: Set<String> = emptySet(),
)

class OutboxRepository(private val dao: OutboxDao) {

    suspend fun append(type: String, jobId: String, reason: String? = null) {
        dao.insert(
            OutboxEventEntity(
                eventId = UUID.randomUUID().toString(),
                type = type,
                jobId = jobId,
                reason = reason,
                createdAt = System.currentTimeMillis(),
            ),
        )
    }

    /** Idempotent append used by pipeline transitions; the same eventId is ignored. */
    suspend fun appendOnce(eventId: String, type: String, jobId: String, reason: String? = null) {
        dao.insert(
            OutboxEventEntity(
                eventId = eventId,
                type = type,
                jobId = jobId,
                reason = reason,
                createdAt = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun loadFeedback(): Feedback {
        val saved = linkedSetOf<String>()
        val dismissed = linkedMapOf<String, String>()
        val reported = linkedSetOf<String>()
        val applied = linkedSetOf<String>()
        val brokenLinks = linkedSetOf<String>()
        dao.all().forEach { event ->
            when (event.type) {
                OutboxTypes.SAVE -> saved.add(event.jobId)
                OutboxTypes.UNSAVE -> saved.remove(event.jobId)
                OutboxTypes.DISMISS -> dismissed[event.jobId] = event.reason ?: "Unspecified"
                OutboxTypes.UNDO_DISMISS -> dismissed.remove(event.jobId)
                OutboxTypes.REPORT -> reported.add(event.jobId)
                OutboxTypes.APPLICATION_COMPLETED -> applied.add(event.jobId)
                OutboxTypes.BROKEN_LINK -> brokenLinks.add(event.jobId)
            }
        }
        return Feedback(saved = saved, dismissed = dismissed, reported = reported, applied = applied, brokenLinks = brokenLinks)
    }

    suspend fun pendingCount(): Int = dao.countPending()

    suspend fun pendingEvents(): List<OutboxEventEntity> = dao.pending()

    /**
     * Local-only reconciliation for this Android increment: the events have
     * already been folded into the in-memory feedback state by [loadFeedback],
     * and there is no remote outbox yet. Marking them synced keeps the pending
     * badge honest; the backend increment replaces this with WorkManager replay
     * + server ack before clearing syncedAt.
     */

    /**
     * Mark exactly the event ids the server acknowledged. Anything it did not
     * ack stays pending, so a partial replay is retried instead of lost.
     */
    suspend fun markSynced(eventIds: Collection<String>, syncedAt: Long = System.currentTimeMillis()) {
        eventIds.forEach { eventId -> dao.markSynced(eventId, syncedAt) }
    }

    suspend fun clear() = dao.clear()
}

/**
 * The War Room screen lives in the data package's import surface while the
 * ViewModel owns the state. This alias keeps both references to one type.
 */
typealias RadarUiState = com.jobradar.app.RadarUiState

/** Detail tabs inside the War Room application sheet. */
enum class WarRoomDetailTab { STAGE, OUTREACH, INTERVIEW, OFFER }

/** Offer decisions the War Room can record without inferring employer intent. */
enum class OfferDecision {
    PENDING,
    ACCEPTED,
    DECLINED,
    NEGOTIATING,
}
