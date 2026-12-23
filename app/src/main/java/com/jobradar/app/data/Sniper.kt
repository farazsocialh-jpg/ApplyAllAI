package com.jobradar.app.data

import com.jobradar.core.tailor.ChangeKind
import com.jobradar.core.tailor.CoverTone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

enum class RadarTab { RADAR, CV_LAB, WAR_ROOM, INTEL, ACTION }

/** Per-change decision inside the Inline Sniper Review sheet. */
enum class ReviewDecision { PROPOSED, KEEP, REVERTED, SKIPPED }

enum class SniperTab { CHANGES, COVER_LETTER, PDF }

data class SniperBulletState(
    val sourceIndex: Int,
    val original: String,
    val proposed: String,
    val decision: ReviewDecision = ReviewDecision.PROPOSED,
    val edited: String? = null,
) {
    val effectiveText: String
        get() = when (decision) {
            ReviewDecision.REVERTED, ReviewDecision.SKIPPED -> original
            else -> edited?.takeIf { it.isNotBlank() } ?: proposed
        }
}

data class SniperReorderState(
    val sourceIndex: Int,
    val fromPosition: Int,
    val toPosition: Int,
    val decision: ReviewDecision = ReviewDecision.PROPOSED,
)

data class SniperParagraphState(
    val index: Int,
    val text: String,
    val decision: ReviewDecision = ReviewDecision.PROPOSED,
    val edited: String? = null,
) {
    val effectiveText: String?
        get() = when (decision) {
            ReviewDecision.REVERTED, ReviewDecision.SKIPPED -> null
            else -> edited?.takeIf { it.isNotBlank() } ?: text
        }
}

/** One card in the Changes (Diff) tab. */
data class SniperCard(
    val id: String,
    val label: String,
    val original: String,
    val proposed: String,
    val decision: ReviewDecision,
    val kind: ChangeKind,
)

data class SniperState(
    val jobId: String,
    val jobTitle: String,
    val jobVersion: Long,
    val masterVersionId: String,
    val applyUrl: String,
    val fitBefore: Int,
    val fitAfter: Int,
    val summaryProposed: String,
    val summaryDecision: ReviewDecision = ReviewDecision.PROPOSED,
    val summaryEdited: String? = null,
    val bullets: List<SniperBulletState>,
    val reorders: List<SniperReorderState> = emptyList(),
    val emphasizedSkills: List<String> = emptyList(),
    val skillsDecision: ReviewDecision = ReviewDecision.PROPOSED,
    val skillsEdited: String? = null,
    val coverParagraphs: List<SniperParagraphState>,
    val tone: CoverTone = CoverTone.CONCISE,
    val templateId: String = "swiss-classic",
    val questions: List<String> = emptyList(),
    val tab: SniperTab = SniperTab.CHANGES,
    val cvRevision: Int = 1,
    val coverRevision: Int = 1,
    val cvPdfPath: String? = null,
    val coverPdfPath: String? = null,
) {
    fun cards(): List<SniperCard> = buildList {
        if (summaryProposed.isNotBlank()) {
            add(
                SniperCard(
                    id = "summary",
                    label = "Summary",
                    original = "",
                    proposed = summaryProposed,
                    decision = summaryDecision,
                    kind = ChangeKind.SUMMARY,
                ),
            )
        }
        bullets.filter { it.proposed != it.original }.forEach { bullet ->
            add(
                SniperCard(
                    id = "bullet-${bullet.sourceIndex}",
                    label = "Bullet ${bullet.sourceIndex + 1}",
                    original = bullet.original,
                    proposed = bullet.edited ?: bullet.proposed,
                    decision = bullet.decision,
                    kind = ChangeKind.WORDING,
                ),
            )
        }
        reorders.forEach { reorder ->
            add(
                SniperCard(
                    id = "reorder-${reorder.sourceIndex}",
                    label = "Reordered bullet ${reorder.sourceIndex + 1}",
                    original = "position ${reorder.fromPosition + 1}",
                    proposed = "position ${reorder.toPosition + 1}",
                    decision = reorder.decision,
                    kind = ChangeKind.REORDER,
                ),
            )
        }
        if (emphasizedSkills.isNotEmpty()) {
            add(
                SniperCard(
                    id = "skills",
                    label = "Skills",
                    original = "",
                    proposed = emphasizedSkills.joinToString(", "),
                    decision = skillsDecision,
                    kind = ChangeKind.SKILLS,
                ),
            )
        }
    }
}

object SniperCodec {

    fun encode(state: SniperState): String = buildJsonObject {
        put("summary", state.summaryProposed)
        state.summaryEdited?.let { put("summary_edited", it) }
        put("summary_decision", state.summaryDecision.name)
        put(
            "bullets",
            buildJsonArray {
                state.bullets.forEach { bullet ->
                    add(
                        buildJsonObject {
                            put("source_index", bullet.sourceIndex)
                            put("original", bullet.original)
                            put("proposed", bullet.proposed)
                            put("decision", bullet.decision.name)
                            bullet.edited?.let { put("edited", it) }
                        },
                    )
                }
            },
        )
        put(
            "reorders",
            buildJsonArray {
                state.reorders.forEach { reorder ->
                    add(
                        buildJsonObject {
                            put("source_index", reorder.sourceIndex)
                            put("from_position", reorder.fromPosition)
                            put("to_position", reorder.toPosition)
                            put("decision", reorder.decision.name)
                        },
                    )
                }
            },
        )
        put("emphasized", JsonArray(state.emphasizedSkills.map { JsonPrimitive(it) }))
        state.skillsEdited?.let { put("skills_edited", it) }
        put("skills_decision", state.skillsDecision.name)
        put(
            "cover",
            buildJsonArray {
                state.coverParagraphs.forEach { paragraph ->
                    add(
                        buildJsonObject {
                            put("index", paragraph.index)
                            put("text", paragraph.text)
                            put("decision", paragraph.decision.name)
                            paragraph.edited?.let { put("edited", it) }
                        },
                    )
                }
            },
        )
        put("tone", state.tone.name)
        put("template", state.templateId)
        put("questions", JsonArray(state.questions.map { JsonPrimitive(it) }))
        put("tab", state.tab.name)
        put("cv_revision", state.cvRevision)
        put("cover_revision", state.coverRevision)
        state.cvPdfPath?.let { put("cv_pdf", it) }
        state.coverPdfPath?.let { put("cover_pdf", it) }
    }.toString()

    fun decode(json: String): SniperState? = runCatching {
        val obj = Json.parseToJsonElement(json).jsonObject
        SniperState(
            jobId = obj.string("job_id").orEmpty(),
            jobTitle = obj.string("job_title").orEmpty(),
            jobVersion = obj["job_version"]?.jsonPrimitive?.content?.toLongOrNull() ?: 1L,
            masterVersionId = obj.string("master_version").orEmpty(),
            applyUrl = obj.string("apply_url").orEmpty(),
            fitBefore = obj["fit_before"]?.jsonPrimitive?.intOrNull ?: 0,
            fitAfter = obj["fit_after"]?.jsonPrimitive?.intOrNull ?: 0,
            summaryProposed = obj.string("summary").orEmpty(),
            summaryEdited = obj.string("summary_edited"),
            summaryDecision = obj.decision("summary_decision"),
            bullets = (obj["bullets"] as? JsonArray)?.mapNotNull { element ->
                val bullet = element.jsonObject
                SniperBulletState(
                    sourceIndex = bullet["source_index"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null,
                    original = bullet.string("original").orEmpty(),
                    proposed = bullet.string("proposed").orEmpty(),
                    decision = bullet.decision("decision"),
                    edited = bullet.string("edited"),
                )
            } ?: emptyList(),
            reorders = (obj["reorders"] as? JsonArray)?.mapNotNull { element ->
                val reorder = element.jsonObject
                SniperReorderState(
                    sourceIndex = reorder["source_index"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null,
                    fromPosition = reorder["from_position"]?.jsonPrimitive?.intOrNull ?: 0,
                    toPosition = reorder["to_position"]?.jsonPrimitive?.intOrNull ?: 0,
                    decision = reorder.decision("decision"),
                )
            } ?: emptyList(),
            emphasizedSkills = (obj["emphasized"] as? JsonArray)?.mapNotNull { element ->
                (element as? JsonPrimitive)?.content
            } ?: emptyList(),
            skillsEdited = obj.string("skills_edited"),
            skillsDecision = obj.decision("skills_decision"),
            coverParagraphs = (obj["cover"] as? JsonArray)?.mapNotNull { element ->
                val paragraph = element.jsonObject
                SniperParagraphState(
                    index = paragraph["index"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null,
                    text = paragraph.string("text").orEmpty(),
                    decision = paragraph.decision("decision"),
                    edited = paragraph.string("edited"),
                )
            } ?: emptyList(),
            tone = runCatching { CoverTone.valueOf(obj.string("tone").orEmpty()) }
                .getOrDefault(CoverTone.CONCISE),
            templateId = obj.string("template") ?: "swiss-classic",
            questions = (obj["questions"] as? JsonArray)?.mapNotNull { element ->
                (element as? JsonPrimitive)?.content
            } ?: emptyList(),
            tab = runCatching { SniperTab.valueOf(obj.string("tab").orEmpty()) }
                .getOrDefault(SniperTab.CHANGES),
            cvRevision = obj["cv_revision"]?.jsonPrimitive?.intOrNull ?: 1,
            coverRevision = obj["cover_revision"]?.jsonPrimitive?.intOrNull ?: 1,
            cvPdfPath = obj.string("cv_pdf"),
            coverPdfPath = obj.string("cover_pdf"),
        )
    }.getOrNull()

    /** Persist the job identity alongside the review decisions. */
    fun encodeDraft(state: SniperState): String = buildJsonObject {
        put("job_id", state.jobId)
        put("job_title", state.jobTitle)
        put("job_version", state.jobVersion)
        put("master_version", state.masterVersionId)
        put("apply_url", state.applyUrl)
        put("fit_before", state.fitBefore)
        put("fit_after", state.fitAfter)
        put("review", encode(state))
    }.toString()

    fun decodeDraft(json: String): SniperState? = runCatching {
        val obj = Json.parseToJsonElement(json).jsonObject
        val review = obj.string("review") ?: return null
        decode(review)?.copy(
            jobId = obj.string("job_id").orEmpty(),
            jobTitle = obj.string("job_title").orEmpty(),
            jobVersion = obj["job_version"]?.jsonPrimitive?.content?.toLongOrNull() ?: 1L,
            masterVersionId = obj.string("master_version").orEmpty(),
            applyUrl = obj.string("apply_url").orEmpty(),
            fitBefore = obj["fit_before"]?.jsonPrimitive?.intOrNull ?: 0,
            fitAfter = obj["fit_after"]?.jsonPrimitive?.intOrNull ?: 0,
        )
    }.getOrNull()
}

/** Effective CV content after Keep / Revert / Edit, used for preview and PDFs. */
object SniperContent {

    fun summary(state: SniperState): String =
        if (state.summaryDecision == ReviewDecision.REVERTED ||
            state.summaryDecision == ReviewDecision.SKIPPED
        ) "" else state.summaryEdited?.takeIf { it.isNotBlank() } ?: state.summaryProposed

    fun bullets(state: SniperState): List<String> {
        val byIndex = state.bullets.associateBy { it.sourceIndex }
        // Start from master order, so Revert genuinely restores the original position.
        val order = state.bullets.map { it.sourceIndex }.sorted().toMutableList()
        state.reorders.filter { it.decision == ReviewDecision.KEEP }
            .sortedBy { it.toPosition }
            .forEach { reorder ->
                if (order.remove(reorder.sourceIndex)) {
                    order.add(reorder.toPosition.coerceIn(0, order.size), reorder.sourceIndex)
                }
            }
        return order.mapNotNull { index -> byKeyText(byIndex, index) }
    }

    private fun byKeyText(byIndex: Map<Int, SniperBulletState>, index: Int): String? =
        byIndex[index]?.effectiveText?.takeIf { it.isNotBlank() }

    fun skills(state: SniperState): List<String> =
        if (state.skillsDecision == ReviewDecision.REVERTED ||
            state.skillsDecision == ReviewDecision.SKIPPED
        ) emptyList() else state.skillsEdited?.takeIf { it.isNotBlank() }
            ?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
            ?: state.emphasizedSkills

    fun coverLetter(state: SniperState): List<String> =
        state.coverParagraphs.mapNotNull { paragraph -> paragraph.effectiveText?.takeIf { it.isNotBlank() } }
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.decision(key: String): ReviewDecision =
    runCatching { ReviewDecision.valueOf(string(key).orEmpty()) }
        .getOrDefault(ReviewDecision.PROPOSED)
