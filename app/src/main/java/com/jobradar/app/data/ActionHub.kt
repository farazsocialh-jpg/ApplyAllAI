package com.jobradar.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.jobradar.core.action.ScamFlag
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Action Hub tables. All four live inside the existing encrypted Room database;
 * nothing here opens a network connection or a second store.
 */

/** One application tracked on the Pipeline tab. */
@Entity(tableName = "pipeline_entries")
data class PipelineEntryEntity(
    @PrimaryKey val id: String,
    val listingId: String? = null,
    val title: String,
    val company: String,
    val sourceUrl: String = "",
    val stage: String = "SAVED",
    val appliedAt: Long? = null,
    val lastContactAt: Long? = null,
    val nextFollowUpAt: Long? = null,
    val matchScoreSnapshot: Int? = null,
    val notes: String = "",
    val outreachDraft: String = "",
    val updatedAt: Long,
)

/** One checklist row inside a Prep Sheet. */
@Entity(
    tableName = "pipeline_checklist",
    foreignKeys = [
        ForeignKey(
            entity = PipelineEntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entryId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("entryId")],
)
data class PipelineChecklistEntity(
    @PrimaryKey val id: String,
    val entryId: String,
    val label: String,
    val isDone: Boolean = false,
    val sortOrder: Int = 0,
)

/** One freelance or service lead on the Clients tab. */
@Entity(
    tableName = "client_leads",
    indices = [Index(value = ["externalHash"], unique = true)],
)
data class ClientLeadEntity(
    @PrimaryKey val id: String,
    /** Stable dedupe key for the same post across feed refreshes. */
    val externalHash: String,
    val title: String,
    val platform: String,
    val url: String,
    val budgetText: String? = null,
    val descriptionText: String = "",
    val postedAt: Long? = null,
    val riskScore: Int = 0,
    val riskLevel: String = "LOW",
    val riskFlagsJson: String = "[]",
    val matchScore: Int? = null,
    val matchStatus: String = "UNPARSED",
    val isSaved: Boolean = false,
    val isDismissed: Boolean = false,
)

/** One edited resume draft tracked by the ATS Check tab. */
@Entity(tableName = "resume_drafts")
data class ResumeDraftEntity(
    @PrimaryKey val id: String,
    val listingId: String? = null,
    val baseResumeId: String,
    val editedText: String,
    val baselineScore: Int? = null,
    val currentScore: Int? = null,
    val appliedFixIdsJson: String = "[]",
    val updatedAt: Long,
)

@Dao
interface PipelineEntryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: PipelineEntryEntity)

    @Query("SELECT * FROM pipeline_entries ORDER BY updatedAt DESC")
    suspend fun all(): List<PipelineEntryEntity>

    @Query("SELECT * FROM pipeline_entries WHERE id = :id")
    suspend fun byId(id: String): PipelineEntryEntity?

    @Query("SELECT * FROM pipeline_entries WHERE stage = :stage ORDER BY updatedAt DESC")
    suspend fun byStage(stage: String): List<PipelineEntryEntity>

    /**
     * Follow-up reminder query: open entries whose follow-up date is due on or
     * before the end of today. OFFER and CLOSED never remind.
     */
    @Query(
        "SELECT * FROM pipeline_entries WHERE nextFollowUpAt <= :endOfToday " +
            "AND stage NOT IN ('OFFER','CLOSED') ORDER BY nextFollowUpAt ASC",
    )
    suspend fun dueForReminder(endOfToday: Long): List<PipelineEntryEntity>

    @Query("DELETE FROM pipeline_entries WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM pipeline_entries")
    suspend fun clear()
}

@Dao
interface PipelineChecklistDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: PipelineChecklistEntity)

    @Query("SELECT * FROM pipeline_checklist WHERE entryId = :entryId ORDER BY sortOrder ASC")
    suspend fun byEntry(entryId: String): List<PipelineChecklistEntity>

    @Query("UPDATE pipeline_checklist SET isDone = :isDone WHERE id = :id")
    suspend fun setDone(id: String, isDone: Boolean)

    @Query("DELETE FROM pipeline_checklist WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM pipeline_checklist WHERE entryId = :entryId")
    suspend fun deleteByEntry(entryId: String)

    @Query("DELETE FROM pipeline_checklist")
    suspend fun clear()
}

@Dao
interface ClientLeadDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(leads: List<ClientLeadEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(lead: ClientLeadEntity): Long

    @Query("SELECT * FROM client_leads ORDER BY postedAt DESC, riskScore ASC")
    suspend fun all(): List<ClientLeadEntity>

    @Query("SELECT * FROM client_leads WHERE id = :id")
    suspend fun byId(id: String): ClientLeadEntity?

    @Query("SELECT * FROM client_leads WHERE externalHash = :externalHash")
    suspend fun byExternalHash(externalHash: String): ClientLeadEntity?

    @Query("UPDATE client_leads SET isSaved = :isSaved WHERE id = :id")
    suspend fun setSaved(id: String, isSaved: Boolean)

    @Query("UPDATE client_leads SET isDismissed = :isDismissed WHERE id = :id")
    suspend fun setDismissed(id: String, isDismissed: Boolean)

    @Query("DELETE FROM client_leads WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM client_leads")
    suspend fun clear()
}

@Dao
interface ResumeDraftDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(draft: ResumeDraftEntity)

    @Query("SELECT * FROM resume_drafts ORDER BY updatedAt DESC")
    suspend fun all(): List<ResumeDraftEntity>

    @Query("SELECT * FROM resume_drafts WHERE id = :id")
    suspend fun byId(id: String): ResumeDraftEntity?

    @Query("SELECT * FROM resume_drafts WHERE listingId = :listingId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestForListing(listingId: String): ResumeDraftEntity?

    @Query("DELETE FROM resume_drafts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM resume_drafts")
    suspend fun clear()
}

/** JSON helpers for the two list columns stored as text in the Action Hub tables. */
object ActionHubCodecs {

    /** Store the exact scam flags that produced a lead's risk score. */
    fun encodeFlags(flags: List<ScamFlag>): String = buildJsonArray {
        flags.forEach { flag ->
            add(
                buildJsonObject {
                    put("code", flag.code)
                    put("label", flag.label)
                    put("weight", flag.weight)
                },
            )
        }
    }.toString()

    fun decodeFlags(json: String): List<ScamFlag> = runCatching {
        val array = Json.parseToJsonElement(json) as? JsonArray ?: return@runCatching emptyList()
        array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val code = obj.string("code") ?: return@mapNotNull null
            ScamFlag(
                code = code,
                label = obj.string("label") ?: code,
                weight = (obj["weight"] as? JsonPrimitive)?.intOrNull ?: 0,
            )
        }
    }.getOrDefault(emptyList())

    fun encodeFixIds(ids: Set<String>): String =
        JsonArray(ids.sorted().map { JsonPrimitive(it) }).toString()

    fun decodeFixIds(json: String): Set<String> = runCatching {
        (Json.parseToJsonElement(json) as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            ?.toSet()
            ?: emptySet()
    }.getOrDefault(emptySet())
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
