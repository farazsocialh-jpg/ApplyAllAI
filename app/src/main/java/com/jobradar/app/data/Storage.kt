package com.jobradar.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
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

// ------------------------------------------------------------------ Room schema

/**
 * Immutable profile rows. A Master Profile is the `origin = master` row; every
 * accepted Fix Queue edit, CV Lab change and tailored variant adds a child row
 * that points at its parent instead of mutating the master.
 */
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

/** Current pointer, so a restart resumes on the last confirmed version. */
@Entity(tableName = "radar_meta")
data class RadarMetaEntity(
    @PrimaryKey val id: Int = 1,
    val masterVersionId: String?,
    val currentVersionId: String?,
)

/** A saved Inline Sniper Review draft, pinned as a card banner until applied. */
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

/** The frozen CV + Cover Letter handed to Direct Apply. */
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

/** Local export history until server-side Typst + PyMuPDF validation exists. */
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

// ------------------------------------------------------------------ Phase 3 war room entities

@Entity(tableName = "applications")
data class ApplicationEntity(
    @PrimaryKey val applicationId: String,
    val jobId: String,
    val jobTitle: String,
    val employer: String,
    val stage: String,
    val snapshotId: String? = null,
    val applyUrl: String? = null,
    val notes: String? = null,
    val nextFollowUpAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Int = 0,
)

@Entity(tableName = "application_events")
data class ApplicationEventEntity(
    @PrimaryKey val eventId: String,
    val applicationId: String,
    val fromStage: String?,
    val toStage: String,
    val note: String? = null,
    val createdAt: Long,
)

@Entity(tableName = "outreach_drafts")
data class OutreachDraftEntity(
    @PrimaryKey val draftId: String,
    val applicationId: String,
    val touchDay: Int,
    val channel: String = "email",
    val subject: String,
    val body: String,
    val status: String = "draft",
    val scheduledAt: Long? = null,
    val updatedAt: Long,
)

@Entity(tableName = "interview_notes")
data class InterviewNoteEntity(
    @PrimaryKey val interviewId: String,
    val applicationId: String,
    val stageLabel: String,
    val scheduledAt: Long? = null,
    val prepJson: String? = null,
    val notes: String? = null,
    val outcome: String? = null,
    val updatedAt: Long,
)

@Entity(tableName = "offers")
data class OfferEntity(
    @PrimaryKey val offerId: String,
    val applicationId: String,
    val baseSalary: Long? = null,
    val currency: String? = null,
    val bonusOrEquity: String? = null,
    val notes: String? = null,
    val decision: String? = null,
    val updatedAt: Long,
)

// ------------------------------------------------------------------ Phase 4 inside track

/** A hiring-team contact discovered or entered by the user, with its provenance. */
@Entity(tableName = "hiring_contacts")
data class HiringContactEntity(
    @PrimaryKey val contactId: String,
    val applicationId: String,
    val name: String,
    val roleTitle: String,
    val email: String,
    /** One of [ContactVerification.ALL]. Never upgraded without evidence. */
    val verification: String,
    val catchAllDomain: Boolean,
    val sourceNote: String,
    val createdAt: Long,
)

/** An inbox signal kept as a suggestion only; it never moves the pipeline by itself. */
@Entity(tableName = "inbox_signals")
data class InboxSignalEntity(
    @PrimaryKey val signalId: String,
    val applicationId: String,
    val senderDomain: String,
    val subjectSummary: String,
    val kind: String,
    val suggestedStage: String,
    /** One of [InboxSignalStatus.ALL]. */
    val status: String,
    val createdAt: Long,
)

object ContactVerification {
    const val PUBLIC_VERIFIED = "PUBLIC_VERIFIED"
    const val PATTERN_INFERRED = "PATTERN_INFERRED"
    const val SMTP_DELIVERABLE = "SMTP_DELIVERABLE"
    const val UNKNOWN = "UNKNOWN"

    val ALL = setOf(PUBLIC_VERIFIED, PATTERN_INFERRED, SMTP_DELIVERABLE, UNKNOWN)
}

object InboxSignalStatus {
    const val PENDING = "PENDING"
    const val CONFIRMED = "CONFIRMED"
    const val DISMISSED = "DISMISSED"

    val ALL = setOf(PENDING, CONFIRMED, DISMISSED)
}

@Dao
interface ApplicationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(application: ApplicationEntity)

    @Query("SELECT * FROM applications ORDER BY updatedAt DESC")
    suspend fun all(): List<ApplicationEntity>

    @Query("SELECT * FROM applications WHERE applicationId = :applicationId")
    suspend fun byId(applicationId: String): ApplicationEntity?

    @Query("SELECT * FROM applications WHERE jobId = :jobId")
    suspend fun byJob(jobId: String): ApplicationEntity?

    @Query("DELETE FROM applications WHERE applicationId = :applicationId")
    suspend fun delete(applicationId: String)

    @Query("DELETE FROM applications")
    suspend fun clear()
}

@Dao
interface ApplicationEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: ApplicationEventEntity)

    @Query("SELECT * FROM application_events WHERE applicationId = :applicationId ORDER BY createdAt ASC")
    suspend fun byApplication(applicationId: String): List<ApplicationEventEntity>

    @Query("DELETE FROM application_events WHERE applicationId = :applicationId")
    suspend fun deleteByApplication(applicationId: String)

    @Query("DELETE FROM application_events")
    suspend fun clear()
}

@Dao
interface OutreachDraftDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(draft: OutreachDraftEntity)

    @Query("SELECT * FROM outreach_drafts WHERE applicationId = :applicationId ORDER BY touchDay ASC")
    suspend fun byApplication(applicationId: String): List<OutreachDraftEntity>

    @Query("SELECT * FROM outreach_drafts WHERE draftId = :draftId")
    suspend fun byId(draftId: String): OutreachDraftEntity?

    @Query("DELETE FROM outreach_drafts WHERE applicationId = :applicationId")
    suspend fun deleteByApplication(applicationId: String)

    @Query("DELETE FROM outreach_drafts")
    suspend fun clear()
}

@Dao
interface InterviewNoteDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(note: InterviewNoteEntity)

    @Query("SELECT * FROM interview_notes WHERE applicationId = :applicationId ORDER BY updatedAt DESC")
    suspend fun byApplication(applicationId: String): List<InterviewNoteEntity>

    @Query("SELECT * FROM interview_notes WHERE interviewId = :interviewId")
    suspend fun byId(interviewId: String): InterviewNoteEntity?

    @Query("DELETE FROM interview_notes WHERE applicationId = :applicationId")
    suspend fun deleteByApplication(applicationId: String)

    @Query("DELETE FROM interview_notes")
    suspend fun clear()
}

@Dao
interface OfferDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(offer: OfferEntity)

    @Query("SELECT * FROM offers WHERE applicationId = :applicationId ORDER BY updatedAt DESC")
    suspend fun byApplication(applicationId: String): List<OfferEntity>

    @Query("SELECT * FROM offers WHERE offerId = :offerId")
    suspend fun byId(offerId: String): OfferEntity?

    @Query("DELETE FROM offers WHERE applicationId = :applicationId")
    suspend fun deleteByApplication(applicationId: String)

    @Query("DELETE FROM offers")
    suspend fun clear()
}

@Dao
interface HiringContactDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(contact: HiringContactEntity)

    @Query("SELECT * FROM hiring_contacts WHERE applicationId = :applicationId ORDER BY createdAt ASC")
    suspend fun byApplication(applicationId: String): List<HiringContactEntity>

    @Query("SELECT * FROM hiring_contacts WHERE contactId = :contactId")
    suspend fun byId(contactId: String): HiringContactEntity?

    @Query("DELETE FROM hiring_contacts WHERE applicationId = :applicationId")
    suspend fun deleteByApplication(applicationId: String)

    @Query("DELETE FROM hiring_contacts")
    suspend fun clear()
}

@Dao
interface InboxSignalDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(signal: InboxSignalEntity)

    @Query("SELECT * FROM inbox_signals WHERE applicationId = :applicationId ORDER BY createdAt DESC")
    suspend fun byApplication(applicationId: String): List<InboxSignalEntity>

    @Query("SELECT * FROM inbox_signals WHERE signalId = :signalId")
    suspend fun byId(signalId: String): InboxSignalEntity?

    @Query("DELETE FROM inbox_signals WHERE applicationId = :applicationId")
    suspend fun deleteByApplication(applicationId: String)

    @Query("DELETE FROM inbox_signals")
    suspend fun clear()
}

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

// -------------------------------------------------------------------- summaries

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

// ---------------------------------------------------------------------- codecs

object FieldProvenanceCodec {

    fun encode(list: List<FieldProvenance>): String = buildJsonArray {
        list.forEach { item ->
            add(
                buildJsonObject {
                    put("field", item.field)
                    item.page?.let { put("page", it) }
                    put("section", item.section)
                    put("pass", item.pass)
                    put("origin", item.origin.name)
                    put("value", item.value)
                    item.confidence?.let { put("confidence", it.toDouble()) }
                    put("validationStatus", item.validationStatus.name)
                    put("reconciliationStatus", item.reconciliationStatus.name)
                    put("parsers", item.parsers.asJsonArray())
                    put("evidence", item.evidence)
                    put("conflictingValues", item.conflictingValues.asJsonArray())
                    put("issue", item.issue)
                },
            )
        }
    }.toString()

    fun decode(element: kotlinx.serialization.json.JsonElement?): List<FieldProvenance> =
        runCatching {
            (element as? JsonArray)?.mapNotNull { entry ->
                val obj = (entry as? JsonObject) ?: return@mapNotNull null
                FieldProvenance(
                    field = obj.string("field").orEmpty(),
                    page = obj["page"]?.jsonPrimitive?.intOrNull,
                    section = obj.string("section").orEmpty(),
                    pass = obj.string("pass").orEmpty(),
                    origin = runCatching {
                        FieldOrigin.valueOf(obj.string("origin").orEmpty())
                    }.getOrDefault(FieldOrigin.EXPLICIT),
                    value = obj.string("value").orEmpty(),
                    confidence = obj["confidence"]?.jsonPrimitive?.doubleOrNull?.toFloat(),
                    validationStatus = runCatching {
                        FieldValidationStatus.valueOf(obj.string("validationStatus").orEmpty())
                    }.getOrDefault(FieldValidationStatus.HIGH_CONFIDENCE),
                    reconciliationStatus = runCatching {
                        ReconciliationStatus.valueOf(obj.string("reconciliationStatus").orEmpty())
                    }.getOrDefault(ReconciliationStatus.UNRESOLVED),
                    parsers = obj.strings("parsers"),
                    evidence = obj.string("evidence").orEmpty(),
                    conflictingValues = obj.strings("conflictingValues"),
                    issue = obj.string("issue").orEmpty(),
                )
            } ?: emptyList()
        }.getOrDefault(emptyList())
}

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
        put("verified_skills", profile.verifiedSkills.asJsonArray())
        put("inferred_skills", profile.inferredSkills.asJsonArray())
        put("uncertain_skills", profile.uncertainSkills.asJsonArray())
        put("career_domain", profile.careerDomain)
        put("ner_model_version", profile.nerModelVersion)
        put("reconciliation_version", profile.reconciliationVersion)
        put("user_decisions", profile.userDecisions.asJsonArray())
        profile.ocrQuality?.let { put("ocr_quality", it.toDouble()) }
        put("field_evidence", kotlinx.serialization.json.Json.parseToJsonElement(FieldProvenanceCodec.encode(profile.fieldEvidence)))
        put("parser_version", profile.parserVersion)
        put("degraded_stages", profile.degradedStages.asJsonArray())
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
                profile.persona.salaryCurrency?.let { put("salary_currency", it) }
                put("preferred_countries", profile.persona.preferredCountries.asJsonArray())
                put("selected_countries", profile.persona.selectedCountries.asJsonArray())
                put("selected_cities", profile.persona.selectedCities.asJsonArray())
                put("include_global_remote", profile.persona.includeGlobalRemote)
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
                salaryCurrency = personaObj.string("salary_currency")?.uppercase(),
                preferredCountries = personaObj.strings("preferred_countries")
                    .map { it.trim().uppercase() }
                    .filter { it.isNotBlank() },
                selectedCountries = personaObj.strings("selected_countries")
                    .map { it.trim().uppercase() }
                    .filter { it.isNotBlank() }
                    .ifEmpty {
                        // Backward-compatible fallback from legacy location/preferred countries.
                        personaObj.strings("preferred_countries").map { it.trim().uppercase() }.filter { it.isNotBlank() }
                            .ifEmpty {
                                DiscoveryClient.residenceCountryFromLocation(personaObj.string("location"))?.let { listOf(it) }.orEmpty()
                            }
                    },
                selectedCities = personaObj.strings("selected_cities")
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .ifEmpty {
                        DiscoveryClient.matchRawLocation(personaObj.string("location").orEmpty()).selectedCities
                    },
                includeGlobalRemote = personaObj.bool("include_global_remote"),
                demandSkills = personaObj.strings("demand_skills"),
                exclusions = personaObj.strings("exclusions"),
            ),
            skills = obj.strings("skills"),
            languages = obj.strings("languages"),
            verifiedSkills = obj.strings("verified_skills"),
            inferredSkills = obj.strings("inferred_skills"),
            uncertainSkills = obj.strings("uncertain_skills"),
            careerDomain = obj.string("career_domain").orEmpty(),
            nerModelVersion = obj.string("ner_model_version").orEmpty(),
            reconciliationVersion = obj.string("reconciliation_version").orEmpty(),
            userDecisions = obj.strings("user_decisions"),
            ocrQuality = obj["ocr_quality"]?.jsonPrimitive?.doubleOrNull?.toFloat(),
            fieldEvidence = FieldProvenanceCodec.decode(obj["field_evidence"]),
            parserVersion = obj.string("parser_version").orEmpty(),
            degradedStages = obj.strings("degraded_stages"),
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

// ---------------------------------------------------------------------- store

class ProfileStore(private val db: RadarDatabase) {

    private val versions = db.profileVersionDao()
    private val meta = db.radarMetaDao()
    private val drafts = db.cvDraftDao()
    private val snapshots = db.applySnapshotDao()
    private val exports = db.exportRecordDao()
    private val applications = db.applicationDao()
    private val applicationEvents = db.applicationEventDao()
    private val outreachDrafts = db.outreachDraftDao()
    private val interviewNotes = db.interviewNoteDao()
    private val offers = db.offerDao()
    private val hiringContacts = db.hiringContactDao()
    private val inboxSignals = db.inboxSignalDao()
    private val pipelineEntries = db.pipelineEntryDao()
    private val pipelineChecklist = db.pipelineChecklistDao()
    private val clientLeads = db.clientLeadDao()
    private val resumeDrafts = db.resumeDraftDao()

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
        drafts.clear()
        exports.all().forEach { record -> exports.delete(record.exportId) }
        snapshots.all().forEach { snapshot -> snapshots.delete(snapshot.snapshotId) }
        applications.all().forEach { row -> applications.delete(row.applicationId) }
        applicationEvents.clear()
        outreachDrafts.clear()
        interviewNotes.clear()
        offers.clear()
        hiringContacts.clear()
        inboxSignals.clear()
        pipelineChecklist.clear()
        pipelineEntries.clear()
        clientLeads.clear()
        resumeDrafts.clear()
        runCatching { db.listingCacheDao().clear() }
    }

    // ---- Discovery feed cache (Room) for cold-start/offline Radar
    suspend fun cachedListings(): List<Listing> = runCatching {
        db.listingCacheDao().all().map { it.toListing() }
    }.getOrDefault(emptyList())

    suspend fun saveCachedListings(listings: List<Listing>) = runCatching {
        val dao = db.listingCacheDao()
        dao.clear()
        dao.upsertAll(listings.map { ListingCacheEntity.fromListing(it) })
    }


    // ---- Phase 3 war room helpers

    suspend fun allApplications(): List<ApplicationEntity> = applications.all()

    suspend fun applicationById(id: String): ApplicationEntity? = applications.byId(id)

    suspend fun applicationByJob(jobId: String): ApplicationEntity? = applications.byJob(jobId)

    suspend fun saveApplication(application: ApplicationEntity) = applications.insert(application)

    suspend fun deleteApplication(id: String) = applications.delete(id)

    suspend fun applicationEvents(applicationId: String): List<ApplicationEventEntity> =
        applicationEvents.byApplication(applicationId)

    suspend fun addApplicationEvent(event: ApplicationEventEntity) = applicationEvents.insert(event)

    suspend fun outreachDrafts(applicationId: String): List<OutreachDraftEntity> =
        outreachDrafts.byApplication(applicationId)

    suspend fun saveOutreachDraft(draft: OutreachDraftEntity) = outreachDrafts.insert(draft)

    suspend fun outreachDraftById(id: String): OutreachDraftEntity? = outreachDrafts.byId(id)

    suspend fun interviewNotes(applicationId: String): List<InterviewNoteEntity> =
        interviewNotes.byApplication(applicationId)

    suspend fun saveInterviewNote(note: InterviewNoteEntity) = interviewNotes.insert(note)

    suspend fun interviewNoteById(id: String): InterviewNoteEntity? = interviewNotes.byId(id)

    suspend fun offers(applicationId: String): List<OfferEntity> = offers.byApplication(applicationId)

    suspend fun saveOffer(offer: OfferEntity) = offers.insert(offer)

    suspend fun offerById(id: String): OfferEntity? = offers.byId(id)

    // ---- Phase 4 inside track helpers

    suspend fun hiringContacts(applicationId: String): List<HiringContactEntity> =
        hiringContacts.byApplication(applicationId)

    suspend fun saveHiringContact(contact: HiringContactEntity) = hiringContacts.insert(contact)

    suspend fun hiringContactById(contactId: String): HiringContactEntity? =
        hiringContacts.byId(contactId)

    suspend fun inboxSignals(applicationId: String): List<InboxSignalEntity> =
        inboxSignals.byApplication(applicationId)

    suspend fun saveInboxSignal(signal: InboxSignalEntity) = inboxSignals.insert(signal)

    suspend fun inboxSignalById(signalId: String): InboxSignalEntity? = inboxSignals.byId(signalId)

    // ---- Action Hub helpers

    suspend fun allPipelineEntries(): List<PipelineEntryEntity> = pipelineEntries.all()

    suspend fun pipelineEntryById(id: String): PipelineEntryEntity? = pipelineEntries.byId(id)

    suspend fun pipelineEntriesByStage(stage: String): List<PipelineEntryEntity> =
        pipelineEntries.byStage(stage)

    suspend fun savePipelineEntry(entry: PipelineEntryEntity) = pipelineEntries.insert(entry)

    suspend fun deletePipelineEntry(id: String) = pipelineEntries.delete(id)

    suspend fun duePipelineEntries(endOfToday: Long): List<PipelineEntryEntity> =
        pipelineEntries.dueForReminder(endOfToday)

    suspend fun checklist(entryId: String): List<PipelineChecklistEntity> =
        pipelineChecklist.byEntry(entryId)

    suspend fun saveChecklistItem(item: PipelineChecklistEntity) = pipelineChecklist.insert(item)

    suspend fun setChecklistDone(id: String, isDone: Boolean) = pipelineChecklist.setDone(id, isDone)

    suspend fun deleteChecklistItem(id: String) = pipelineChecklist.delete(id)

    suspend fun deleteChecklistForEntry(entryId: String) = pipelineChecklist.deleteByEntry(entryId)

    suspend fun allClientLeads(): List<ClientLeadEntity> = clientLeads.all()

    suspend fun clientLeadById(id: String): ClientLeadEntity? = clientLeads.byId(id)

    suspend fun clientLeadByHash(externalHash: String): ClientLeadEntity? =
        clientLeads.byExternalHash(externalHash)

    suspend fun insertClientLeads(leads: List<ClientLeadEntity>) = clientLeads.insertAll(leads)

    suspend fun setClientLeadSaved(id: String, isSaved: Boolean) =
        clientLeads.setSaved(id, isSaved)

    suspend fun setClientLeadDismissed(id: String, isDismissed: Boolean) =
        clientLeads.setDismissed(id, isDismissed)

    suspend fun deleteClientLead(id: String) = clientLeads.delete(id)

    suspend fun allResumeDrafts(): List<ResumeDraftEntity> = resumeDrafts.all()

    suspend fun resumeDraftById(id: String): ResumeDraftEntity? = resumeDrafts.byId(id)

    suspend fun latestResumeDraftForListing(listingId: String): ResumeDraftEntity? =
        resumeDrafts.latestForListing(listingId)

    suspend fun saveResumeDraft(draft: ResumeDraftEntity) = resumeDrafts.insert(draft)

    suspend fun deleteResumeDraft(id: String) = resumeDrafts.delete(id)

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

// ---------------------------------------------------------------- json helpers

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
