package com.jobradar.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import android.content.SharedPreferences
import com.jobradar.app.OnboardingDraft
import com.jobradar.core.audit.AuditPillar
import com.jobradar.core.audit.CvAuditResult
import com.jobradar.core.audit.Deduction
import com.jobradar.core.audit.PillarScore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Entity(tableName = "profile_versions")
data class ProfileVersionEntity(
    @PrimaryKey val versionId: String,
    val createdAt: Long,
    val origin: String,
    val parentVersionId: String?,
    val label: String,
    val score: Int,
    val band: String,
    val profileJson: String,
    val auditJson: String,
    val reviewJson: String,
    val lineageJson: String,
    val changeSummary: String,
)

@Entity(tableName = "radar_meta")
data class RadarMetaEntity(
    @PrimaryKey val id: Int = 1,
    val masterVersionId: String?,
    val currentVersionId: String?,
)

@Entity(tableName = "cv_drafts")
data class CvDraftEntity(
    @PrimaryKey val jobId: String,
    val jobTitle: String,
    val jobVersion: Long,
    val masterVersionId: String,
    val applyUrl: String,
    val fitBefore: Int,
    val fitAfter: Int,
    val sniperJson: String,
    val createdAt: Long,
)

@Entity(tableName = "apply_snapshots")
data class ApplySnapshotEntity(
    @PrimaryKey val snapshotId: String,
    val jobId: String,
    val jobVersion: Long,
    val masterVersionId: String,
    val cvRevision: Int,
    val coverLetterRevision: Int,
    val applyUrl: String,
    val cvText: String,
    val coverText: String,
    val createdAt: Long,
)

@Entity(tableName = "export_records")
data class ExportRecordEntity(
    @PrimaryKey val exportId: String,
    val createdAt: Long,
    val kind: String,
    val label: String,
    val templateId: String,
    val fileName: String,
    val jobId: String?,
)

@Entity(tableName = "personas")
data class PersonaEntity(
    @PrimaryKey val personaId: String,
    val name: String,
    val personaJson: String,
    val createdAt: Long,
    val isActive: Boolean = false,
)

@Dao
interface PersonaDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(persona: PersonaEntity)

    @Query("SELECT * FROM personas ORDER BY createdAt DESC")
    suspend fun all(): List<PersonaEntity>

    @Query("SELECT * FROM personas WHERE personaId = :personaId")
    suspend fun byId(personaId: String): PersonaEntity?

    @Query("DELETE FROM personas WHERE personaId = :personaId")
    suspend fun delete(personaId: String)

    @Query("DELETE FROM personas")
    suspend fun clear()
}

@Dao
interface ProfileVersionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(version: ProfileVersionEntity)

    @Query("SELECT * FROM profile_versions ORDER BY createdAt DESC")
    suspend fun all(): List<ProfileVersionEntity>

    @Query("SELECT * FROM profile_versions WHERE versionId = :versionId")
    suspend fun byId(versionId: String): ProfileVersionEntity?

    @Query("DELETE FROM profile_versions WHERE versionId = :versionId")
    suspend fun delete(versionId: String)
}

@Dao
interface RadarMetaDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(meta: RadarMetaEntity)

    @Query("SELECT * FROM radar_meta WHERE id = 1")
    suspend fun get(): RadarMetaEntity?
}

@Dao
interface CvDraftDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(draft: CvDraftEntity)

    @Query("SELECT * FROM cv_drafts ORDER BY createdAt DESC")
    suspend fun all(): List<CvDraftEntity>

    @Query("SELECT * FROM cv_drafts WHERE jobId = :jobId")
    suspend fun byJob(jobId: String): CvDraftEntity?

    @Query("DELETE FROM cv_drafts WHERE jobId = :jobId")
    suspend fun delete(jobId: String)

    @Query("DELETE FROM cv_drafts")
    suspend fun clear()
}

@Dao
interface ApplySnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(snapshot: ApplySnapshotEntity)

    @Query("SELECT * FROM apply_snapshots ORDER BY createdAt DESC")
    suspend fun all(): List<ApplySnapshotEntity>

    @Query("DELETE FROM apply_snapshots WHERE snapshotId = :snapshotId")
    suspend fun delete(snapshotId: String)
}

@Dao
interface ExportRecordDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: ExportRecordEntity)

    @Query("SELECT * FROM export_records ORDER BY createdAt DESC")
    suspend fun all(): List<ExportRecordEntity>

    @Query("DELETE FROM export_records WHERE exportId = :exportId")
    suspend fun delete(exportId: String)
}

data class VersionSummary(
    val versionId: String,
    val label: String,
    val origin: String,
    val score: Int,
    val band: String,
    val createdAt: Long,
)

data class ExportSummary(
    val exportId: String,
    val kind: String,
    val label: String,
    val templateId: String,
    val fileName: String,
    val createdAt: Long,
    val jobId: String? = null,
)

data class CvDraftInfo(
    val jobId: String,
    val jobTitle: String,
    val fitAfter: Int,
    val createdAt: Long,
    val json: String,
)

data class StoredVersion(
    val entity: ProfileVersionEntity,
    val profile: Profile,
    val audit: CvAuditResult,
    val review: ReviewDraft,
)

data class RestoredState(
    val current: StoredVersion,
    val masterVersionId: String?,
    val masterScore: Int,
    val versions: List<VersionSummary>,
)

object ProfileCodec {

    fun encode(profile: Profile): String = buildJsonObject {
        put("fullName", profile.fullName)
        put("email", profile.contactEmail)
        put("phone", profile.phone)
        put("linkedin_url", profile.linkedinUrl)
        put("location", profile.location)
        put("summary", profile.summary)
        put("bullets", profile.bullets.asJsonArray())
        put("skills", profile.skills.asJsonArray())
        put("languages", profile.languages.asJsonArray())
        put("experiences", profile.experiences.asExperienceJsonArray())
        put("education", profile.education.asEducationJsonArray())
        put("certifications", profile.certifications.asJsonArray())
        put("projects", profile.projects.asJsonArray())
        put("needs_sponsorship", profile.needsSponsorship)
        put("holds_license", profile.holdsLicense)
        put("holds_clearance", profile.holdsClearance)
        put(
            "persona",
            buildJsonObject {
                put("id", profile.persona.id)
                put("name", profile.persona.name)
                put("target_titles", profile.persona.targetTitles.asJsonArray())
                put("seniority", profile.persona.seniority)
                put("location", profile.persona.location)
                put("work_mode", profile.persona.workMode)
                put("employment_types", profile.persona.employmentTypes.asJsonArray())
                profile.persona.salaryFloor?.let { put("salary_floor", it) }
                put("demand_skills", profile.persona.demandSkills.asJsonArray())
                put("exclusions", profile.persona.exclusions.asJsonArray())
            },
        )
    }.toString()

    fun decode(json: String): Profile? = runCatching {
        val obj = Json.parseToJsonElement(json).jsonObject
        val personaObj = obj["persona"]?.jsonObject ?: return null
        Profile(
            fullName = obj.string("fullName") ?: "Your name",
            contactEmail = obj.string("email").orEmpty(),
            phone = obj.string("phone").orEmpty(),
            linkedinUrl = obj.string("linkedin_url").orEmpty(),
            location = obj.string("location").orEmpty(),
            summary = obj.string("summary").orEmpty(),
            bullets = obj.strings("bullets"),
            persona = Persona(
                id = personaObj.string("id") ?: "p-local",
                name = personaObj.string("name") ?: "My persona",
                targetTitles = personaObj.strings("target_titles"),
                seniority = personaObj.string("seniority").orEmpty(),
                location = personaObj.string("location").orEmpty(),
                workMode = personaObj.string("work_mode").orEmpty(),
                employmentTypes = personaObj.strings("employment_types").toSet(),
                salaryFloor = personaObj["salary_floor"]?.jsonPrimitive?.intOrNull,
                demandSkills = personaObj.strings("demand_skills"),
                exclusions = personaObj.strings("exclusions"),
            ),
            skills = obj.strings("skills"),
            languages = obj.strings("languages"),
            needsSponsorship = obj.bool("needs_sponsorship"),
            holdsLicense = obj.bool("holds_license"),
            holdsClearance = obj.bool("holds_clearance"),
            experiences = obj.experiences("experiences"),
            education = obj.education("education"),
            certifications = obj.strings("certifications"),
            projects = obj.strings("projects"),
        )
    }.getOrNull()
}

object AuditCodec {

    fun encode(audit: CvAuditResult): String = buildJsonObject {
        put("total", audit.displayedTotal)
        put("band", audit.band.label)
        put(
            "pillars",
            buildJsonArray {
                audit.pillars.forEach { pillar ->
                    add(
                        buildJsonObject {
                            put("pillar", pillar.pillar.name)
                            put("score", pillar.score)
                            put(
                                "deductions",
                                buildJsonArray {
                                    pillar.deductions.forEach { deduction ->
                                        add(
                                            buildJsonObject {
                                                put("reason", deduction.reason)
                                                put("points", deduction.points)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            },
        )
    }.toString()

    fun decode(json: String): CvAuditResult? = runCatching {
        val obj = Json.parseToJsonElement(json).jsonObject
        val pillars = (obj["pillars"] as? JsonArray)?.mapNotNull { element ->
            val pillarJson = element.jsonObject
            val pillar = AuditPillar.entries.firstOrNull { it.name == pillarJson.string("pillar") }
                ?: return@mapNotNull null
            val deductions = (pillarJson["deductions"] as? JsonArray)?.mapNotNull { deductionElement ->
                val deduction = deductionElement.jsonObject
                val reason = deduction.string("reason") ?: return@mapNotNull null
                Deduction(reason, deduction["points"]?.jsonPrimitive?.doubleOrNull ?: 0.0)
            } ?: emptyList()
            PillarScore(pillar, pillarJson["score"]?.jsonPrimitive?.doubleOrNull ?: 0.0, deductions)
        } ?: emptyList()
        if (pillars.isEmpty()) null else CvAuditResult(pillars)
    }.getOrNull()
}

object ReviewCodec {

    fun encode(review: ReviewDraft): String = buildJsonObject {
        put("bullets", review.bullets.asJsonArray())
        put("contactEmail", review.contactEmail)
        put("fullName", review.fullName)
        put("phone", review.phone)
        put("location", review.location)
        put("linkedinUrl", review.linkedinUrl)
        put("summary", review.summary)
        put("skills", review.skills)
        put("languages", review.languages)
        put("extraSkills", review.extraSkills)
        put("experiences", review.experiences.asExperienceJsonArray())
        put("education", review.education.asEducationJsonArray())
        put("certifications", review.certifications)
        put("projects", review.projects)
        put("needsSponsorship", review.needsSponsorship)
        put("holdsLicense", review.holdsLicense)
        put("holdsClearance", review.holdsClearance)
        put("scannedPdf", review.scannedPdf)
        put("scrambledColumns", review.scrambledColumns)
        put("nonStandardHeaders", review.nonStandardHeaders)
        put("missingContact", review.missingContact)
        put("inconsistentDates", review.inconsistentDates)
        put("brokenLinks", review.brokenLinks)
        put("duplicates", review.duplicates)
        put("spellingErrors", review.spellingErrors)
    }.toString()

    fun decode(json: String): ReviewDraft = runCatching {
        val obj = Json.parseToJsonElement(json).jsonObject
        ReviewDraft(
            bullets = obj.strings("bullets"),
            contactEmail = obj.string("contactEmail").orEmpty(),
            fullName = obj.string("fullName").orEmpty(),
            phone = obj.string("phone").orEmpty(),
            location = obj.string("location").orEmpty(),
            linkedinUrl = obj.string("linkedinUrl").orEmpty(),
            summary = obj.string("summary").orEmpty(),
            skills = obj.string("skills").orEmpty(),
            languages = obj.string("languages") ?: "English",
            extraSkills = obj.string("extraSkills").orEmpty(),
            experiences = obj.experiences("experiences"),
            education = obj.education("education"),
            certifications = obj.string("certifications").orEmpty(),
            projects = obj.string("projects").orEmpty(),
            needsSponsorship = obj.bool("needsSponsorship"),
            holdsLicense = obj.bool("holdsLicense"),
            holdsClearance = obj.bool("holdsClearance"),
            scannedPdf = obj.bool("scannedPdf"),
            scrambledColumns = obj.bool("scrambledColumns"),
            nonStandardHeaders = obj.int("nonStandardHeaders"),
            missingContact = obj.bool("missingContact"),
            inconsistentDates = obj.int("inconsistentDates"),
            brokenLinks = obj.int("brokenLinks"),
            duplicates = obj.int("duplicates"),
            spellingErrors = obj.int("spellingErrors"),
        )
    }.getOrDefault(ReviewDraft())
}

/**
 * Onboarding draft persistence. Only non-secret answers are stored: the account
 * password is deliberately never written to disk. This keeps a half-finished CV
 * review after a process restart without turning onboarding into a fake wizard.
 */
object OnboardingStore {

    private const val KEY = "onboarding_draft"

    fun save(preferences: SharedPreferences, draft: OnboardingDraft) {
        val json = buildJsonObject {
            put("step", draft.step)
            put("fullName", draft.fullName)
            put("email", draft.email)
            put("targetTitles", draft.targetTitles)
            put("seniority", draft.seniority)
            put("location", draft.location)
            put("workMode", draft.workMode)
            put("employmentTypes", JsonArray(draft.employmentTypes.map { JsonPrimitive(it) }))
            put("salaryFloor", draft.salaryFloor)
            put("exclusions", draft.exclusions)
            put("cvText", draft.cvText)
            put("importSource", draft.importSource)
            put("uploadedFileName", draft.uploadedFileName)
            put("parseStatus", draft.parseStatus)
            put("parseStageLabel", draft.parseStageLabel)
            put("parseError", draft.parseError)
            put("backendStatus", draft.backendStatus)
            put("backendStage", draft.backendStage)
            put("diagnostics", JsonArray(draft.diagnostics.map { JsonPrimitive(it) }))
            put("currency", draft.currency)
            put("currencyAssumed", draft.currencyAssumed)
            put("review", ReviewCodec.encode(draft.review))
            put("notifications", draft.notifications)
            put("firstMoverThreshold", draft.firstMoverThreshold.toDouble())
            put("quietHours", draft.quietHours)
            put("emailIntelOff", draft.emailIntelOff)
        }.toString()
        preferences.edit().putString(KEY, json).apply()
    }

    fun load(preferences: SharedPreferences): OnboardingDraft? = runCatching {
        val raw = preferences.getString(KEY, null) ?: return@runCatching null
        val obj = Json.parseToJsonElement(raw).jsonObject
        OnboardingDraft(
            step = obj.int("step").coerceIn(0, 8),
            fullName = obj.string("fullName").orEmpty(),
            email = obj.string("email").orEmpty(),
            targetTitles = obj.string("targetTitles").orEmpty(),
            seniority = obj.string("seniority").orEmpty(),
            location = obj.string("location").orEmpty(),
            workMode = obj.string("workMode").orEmpty().ifBlank { "Remote" },
            employmentTypes = obj.strings("employmentTypes").toSet().ifEmpty { setOf("Full-Time") },
            salaryFloor = obj.string("salaryFloor").orEmpty(),
            exclusions = obj.string("exclusions").orEmpty(),
            cvText = obj.string("cvText").orEmpty(),
            importSource = obj.string("importSource").orEmpty().ifBlank { "none" },
            uploadedFileName = obj.string("uploadedFileName").orEmpty(),
            parseStatus = obj.string("parseStatus").orEmpty().ifBlank { "idle" },
            parseStageLabel = obj.string("parseStageLabel").orEmpty(),
            parseError = obj.string("parseError").orEmpty(),
            backendStatus = obj.string("backendStatus").orEmpty(),
            backendStage = obj.string("backendStage").orEmpty(),
            diagnostics = obj.strings("diagnostics"),
            currency = obj.string("currency").orEmpty().ifBlank { "USD" },
            currencyAssumed = obj.bool("currencyAssumed"),
            review = obj.string("review")?.let { ReviewCodec.decode(it) } ?: ReviewDraft(),
            notifications = obj.bool("notifications"),
            firstMoverThreshold = obj["firstMoverThreshold"]?.jsonPrimitive?.content?.toFloatOrNull()
                ?: 0.85f,
            quietHours = obj.bool("quietHours"),
            emailIntelOff = obj.bool("emailIntelOff"),
        )
    }.getOrNull()

    fun clear(preferences: SharedPreferences) = preferences.edit().remove(KEY).apply()
}

class ProfileStore(private val db: RadarDatabase) {

    private val versions = db.profileVersionDao()
    private val meta = db.radarMetaDao()
    private val drafts = db.cvDraftDao()
    private val snapshots = db.applySnapshotDao()
    private val exports = db.exportRecordDao()

    suspend fun restore(): RestoredState? {
        val storedMeta = meta.get() ?: return null
        val rows = versions.all()
        val current = rows.firstOrNull { it.versionId == storedMeta.currentVersionId }
            ?: rows.firstOrNull()
            ?: return null
        val profile = ProfileCodec.decode(current.profileJson) ?: return null
        val audit = AuditCodec.decode(current.auditJson) ?: return null
        val masterScore = rows.firstOrNull { it.versionId == storedMeta.masterVersionId }?.score
            ?: current.score
        return RestoredState(
            current = StoredVersion(current, profile, audit, ReviewCodec.decode(current.reviewJson)),
            masterVersionId = storedMeta.masterVersionId,
            masterScore = masterScore,
            versions = rows.sortedByDescending { it.createdAt }.map { it.summary() },
        )
    }

    suspend fun saveMaster(
        versionId: String,
        profile: Profile,
        audit: CvAuditResult,
        review: ReviewDraft,
        label: String,
        summary: String,
    ) {
        versions.insert(encodeRow(versionId, ORIGIN_MASTER, null, profile, audit, review, emptyMap(), label, summary))
        meta.put(RadarMetaEntity(masterVersionId = versionId, currentVersionId = versionId))
    }

    suspend fun saveChild(
        versionId: String,
        profile: Profile,
        audit: CvAuditResult,
        review: ReviewDraft,
        origin: String,
        parentVersionId: String?,
        label: String,
        summary: String,
        lineage: Map<Int, String> = emptyMap(),
    ): StoredVersion {
        val id = versionId
        val row = encodeRow(id, origin, parentVersionId, profile, audit, review, lineage, label, summary)
        versions.insert(row)
        val storedMeta = meta.get()
        meta.put(
            RadarMetaEntity(
                masterVersionId = storedMeta?.masterVersionId ?: parentVersionId,
                currentVersionId = id,
            ),
        )
        return StoredVersion(row, profile, audit, review)
    }

    suspend fun summaries(): List<VersionSummary> =
        versions.all().sortedByDescending { it.createdAt }.map { it.summary() }

    suspend fun saveDraft(draft: CvDraftEntity) = drafts.insert(draft)

    suspend fun draft(jobId: String): CvDraftEntity? = drafts.byJob(jobId)

    suspend fun deleteDraft(jobId: String) = drafts.delete(jobId)

    suspend fun allDrafts(): List<CvDraftEntity> = drafts.all()

    suspend fun saveSnapshot(snapshot: ApplySnapshotEntity) = snapshots.insert(snapshot)

    suspend fun snapshots(): List<ApplySnapshotEntity> = snapshots.all()

    suspend fun addExport(record: ExportRecordEntity) = exports.insert(record)

    suspend fun exports(): List<ExportSummary> = exports.all().map {
        ExportSummary(it.exportId, it.kind, it.label, it.templateId, it.fileName, it.createdAt, it.jobId)
    }

    suspend fun clearAll() {
        versions.all().forEach { row -> versions.delete(row.versionId) }
        meta.put(RadarMetaEntity(masterVersionId = null, currentVersionId = null))
        db.personaDao().clear()
        drafts.clear()
        exports.all().forEach { record -> exports.delete(record.exportId) }
        snapshots.all().forEach { snapshot -> snapshots.delete(snapshot.snapshotId) }
    }

    private fun encodeRow(
        versionId: String,
        origin: String,
        parentVersionId: String?,
        profile: Profile,
        audit: CvAuditResult,
        review: ReviewDraft,
        lineage: Map<Int, String>,
        label: String,
        summary: String,
    ): ProfileVersionEntity = ProfileVersionEntity(
        versionId = versionId,
        createdAt = System.currentTimeMillis(),
        origin = origin,
        parentVersionId = parentVersionId,
        label = label,
        score = audit.displayedTotal,
        band = audit.band.label,
        profileJson = ProfileCodec.encode(profile),
        auditJson = AuditCodec.encode(audit),
        reviewJson = ReviewCodec.encode(review),
        lineageJson = buildJsonObject {
            lineage.forEach { (index, bullet) -> put(index.toString(), bullet) }
        }.toString(),
        changeSummary = summary,
    )

    private fun ProfileVersionEntity.summary() = VersionSummary(
        versionId = versionId,
        label = label,
        origin = origin,
        score = score,
        band = band,
        createdAt = createdAt,
    )
}

fun ExportRecordEntity.summary(): ExportSummary = ExportSummary(
    exportId = exportId,
    kind = kind,
    label = label,
    templateId = templateId,
    fileName = fileName,
    createdAt = createdAt,
    jobId = jobId,
)

const val ORIGIN_MASTER = "master"
const val ORIGIN_CV_LAB = "cv_lab"
const val ORIGIN_FIX_QUEUE = "fix_queue"
const val ORIGIN_SNIPER = "sniper"

private fun Collection<String>.asJsonArray(): JsonArray = JsonArray(map { JsonPrimitive(it) })

private fun List<ExperienceEntry>.asExperienceJsonArray(): JsonArray = JsonArray(
    map { entry ->
        buildJsonObject {
            put("employer", entry.employer)
            put("title", entry.title)
            put("startYm", entry.startYm)
            put("endYm", entry.endYm)
            put("bullets", entry.bullets.asJsonArray())
        }
    },
)

private fun List<EducationEntry>.asEducationJsonArray(): JsonArray = JsonArray(
    map { entry ->
        buildJsonObject {
            put("institution", entry.institution)
            put("credential", entry.credential)
            put("startYm", entry.startYm)
            put("endYm", entry.endYm)
        }
    },
)

private fun JsonObject.experiences(key: String): List<ExperienceEntry> =
    (this[key] as? JsonArray)?.mapNotNull { element ->
        (element as? JsonObject)?.let { obj ->
            ExperienceEntry(
                employer = obj.string("employer").orEmpty(),
                title = obj.string("title").orEmpty(),
                startYm = obj.string("startYm").orEmpty(),
                endYm = obj.string("endYm").orEmpty(),
                bullets = obj.strings("bullets"),
            )
        }
    } ?: emptyList()

private fun JsonObject.education(key: String): List<EducationEntry> =
    (this[key] as? JsonArray)?.mapNotNull { element ->
        (element as? JsonObject)?.let { obj ->
            EducationEntry(
                institution = obj.string("institution").orEmpty(),
                credential = obj.string("credential").orEmpty(),
                startYm = obj.string("startYm").orEmpty(),
                endYm = obj.string("endYm").orEmpty(),
            )
        }
    } ?: emptyList()

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { element ->
        (element as? JsonPrimitive)?.takeIf { it.isString }?.content
    } ?: emptyList()

private fun JsonObject.bool(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.content == "true"

private fun JsonObject.int(key: String): Int =
    (this[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
