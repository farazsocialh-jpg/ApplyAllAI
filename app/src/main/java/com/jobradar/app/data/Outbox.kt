package com.jobradar.app.data

import android.content.Context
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

    @Query("SELECT COUNT(*) FROM outbox_events")
    suspend fun count(): Int

    @Query("DELETE FROM outbox_events")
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
    ],
    version = 4,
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

    companion object {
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

        fun build(context: Context): RadarDatabase =
            Room.databaseBuilder(context.applicationContext, RadarDatabase::class.java, "radar.db")
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}

object OutboxTypes {
    const val SAVE = "save"
    const val UNSAVE = "unsave"
    const val DISMISS = "dismiss"
    const val UNDO_DISMISS = "undo_dismiss"
    const val REPORT = "report"
    const val APPLICATION_COMPLETED = "application_completed"
    const val APPLICATION_SKIPPED = "application_skipped"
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

    suspend fun pendingCount(): Int = dao.count()

    suspend fun clear() = dao.clear()
}
