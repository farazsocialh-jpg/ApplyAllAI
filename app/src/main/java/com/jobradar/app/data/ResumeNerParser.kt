package com.jobradar.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.LongBuffer
import kotlin.math.exp

data class NerEntity(
    val label: String,
    val text: String,
    val confidence: Float,
    /** Short source excerpt that contains the entity. */
    val evidence: String = "",
    /** Page of the source excerpt; null when no source line was found. */
    val page: Int? = null,
)

/** A relationship found in the original CV text, never guessed from list order. */
data class NerRelationship(
    val type: String,
    val sourceLabel: String,
    val sourceText: String,
    val targetLabel: String,
    val targetText: String,
    val confidence: Float,
    val evidence: String = "",
    val page: Int? = null,
)

/** NER output only. It is not merged into a profile until reconciliation. */
data class NerAnalysis(
    val entities: List<NerEntity> = emptyList(),
    val relationships: List<NerRelationship> = emptyList(),
    val avgConfidence: Float? = null,
    val completed: Boolean = true,
    val failureReason: String = "",
    val modelVersion: String = "resume-ner-1",
)

object ResumeNerParser {

    private const val PRIMARY_BASE_URL =
        "https://huggingface.co/Ferax12/applyallai-models/resolve/main/resume-ner"
    private const val FALLBACK_BASE_URL =
        "https://huggingface.co/oksomu/resume-ner/resolve/main"

    private fun openWithRedirects(startUrl: String): HttpURLConnection {
        var current = startUrl
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "ApplyAllAI/0.3")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val next = conn.getHeaderField("Location") ?: return conn
                conn.disconnect()
                current = URL(URL(current), next).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects for $startUrl")
    }
    private val MODEL_FILES = listOf(
        "onnx/model_quantized.onnx",
        "config.json",
        "tokenizer.json",
        "tokenizer_config.json",
        "vocab.txt",
    )

    fun modelDir(context: Context): File = File(context.filesDir, "models/resume-ner")

    fun isModelReady(context: Context): Boolean =
        MODEL_FILES.all { File(modelDir(context), it).let { f -> f.exists() && f.length() > 16 } }

    fun canRunOnDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val totalGb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val freeBytes = StatFs(context.filesDir.absolutePath).availableBytes
        return totalGb >= 1.8 && !info.lowMemory && freeBytes >= 120L * 1024L * 1024L
    }

    fun ensureBundledModelReady(context: Context): Boolean {
        if (isModelReady(context)) return true
        val root = modelDir(context)
        return runCatching {
            MODEL_FILES.forEach { rel ->
                val target = File(root, rel)
                target.parentFile?.mkdirs()
                if (target.exists() && target.length() > 16) return@forEach
                context.assets.open("models/resume-ner/$rel").use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }
            isModelReady(context)
        }.getOrDefault(false)
    }

    suspend fun ensureModelDownloaded(
        context: Context,
        onProgress: (Float) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        onProgress(1f)
        if (ensureBundledModelReady(context)) Result.success(Unit)
        else Result.failure(IllegalStateException("Bundled Resume-NER model missing"))
    }

    /**
     * Runs NER on the original CV lines. [fastContext] is available as extra
     * context for interpretation, but the entities come from the source text
     * and are returned separately for reconciliation. This function never
     * writes a merged profile.
     */
    suspend fun parseAndClose(
        context: Context,
        lines: List<StyledLine>,
        fastContext: StructuredCvProfile? = null,
    ): NerAnalysis = withContext(Dispatchers.Default) {
        if (!isModelReady(context) || !canRunOnDevice(context)) {
            return@withContext NerAnalysis(
                completed = false,
                failureReason = "The on-device NER model is not ready on this device.",
            )
        }
        return@withContext analyzeModel(modelDir(context), lines, fastContext)
    }

    /**
     * Model-only runner with no Android dependency. The JVM benchmark uses the
     * same bundled files to measure the real NER stage.
     */
    internal fun analyzeModel(
        dir: File,
        lines: List<StyledLine>,
        fastContext: StructuredCvProfile? = null,
    ): NerAnalysis {
        val vocab = loadVocab(File(dir, "vocab.txt"))
        val id2label = loadId2Label(File(dir, "config.json"))
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
        }

        val fullText = lines.joinToString("\n") { it.text }
        val rawEntities = mutableListOf<NerEntity>()
        env.createSession(File(dir, "onnx/model_quantized.onnx").absolutePath, opts).use { session ->
            val words = fullText.split(Regex("""\s+""")).filter { it.isNotBlank() }
            var start = 0
            while (start < words.size) {
                val end = minOf(start + 280, words.size)
                val chunk = words.subList(start, end).joinToString(" ")
                rawEntities += runChunk(env, session, chunk, vocab, id2label)
                if (end == words.size) break
                // Chunks overlap by 40 words; deduplicate to drop double reads.
                start += 240
            }
        }

        val entities = attachEvidence(deduplicateEntities(rawEntities), lines, fullText)
        val relationships = buildRelationships(entities, fullText, lines, fastContext)
        val avgConf = entities.map { it.confidence }.average().toFloat().takeIf { entities.isNotEmpty() }
        return NerAnalysis(
            entities = entities,
            relationships = relationships,
            avgConfidence = avgConf,
            completed = true,
        )
    }

    /** Finds the source line and page for every entity. Missing evidence stays empty. */
    internal fun attachEvidence(
        entities: List<NerEntity>,
        lines: List<StyledLine>,
        fullText: String = lines.joinToString("\n") { it.text },
    ): List<NerEntity> {
        val lowerFull = fullText.lowercase()
        return entities.map { entity ->
            val needle = entity.text.trim().lowercase()
            if (needle.isEmpty()) return@map entity.copy(evidence = "", page = null)
            val lineIndex = lines.indexOfFirst { it.text.lowercase().contains(needle) }
            if (lineIndex >= 0) {
                val line = lines[lineIndex]
                entity.copy(
                    evidence = line.text.trim().take(180),
                    page = line.page,
                )
            } else {
                val offset = lowerFull.indexOf(needle)
                if (offset >= 0) {
                    entity.copy(
                        evidence = fullText.substring(offset, minOf(fullText.length, offset + 180))
                            .replace(Regex("""\s+"""), " ").trim(),
                        page = null,
                    )
                } else {
                    entity.copy(evidence = "", page = null)
                }
            }
        }
    }

    /** Builds only relationships that are close together in the original text. */
    internal fun buildRelationships(
        entities: List<NerEntity>,
        fullText: String,
        lines: List<StyledLine>,
        fastContext: StructuredCvProfile? = null,
    ): List<NerRelationship> {
        if (entities.isEmpty()) return emptyList()
        val lower = fullText.lowercase()
        data class Placed(val entity: NerEntity, val offset: Int)
        val placed = entities.mapNotNull { entity ->
            val at = lower.indexOf(entity.text.trim().lowercase())
            if (at >= 0 && entity.evidence.isNotBlank()) Placed(entity, at) else null
        }
        val out = mutableListOf<NerRelationship>()
        fun nearest(origin: Placed, label: String, maxDistance: Int): Placed? = placed
            .filter { it.entity.label.equals(label, true) && it.entity !== origin.entity }
            .filter { kotlin.math.abs(it.offset - origin.offset) <= maxDistance }
            .minByOrNull { kotlin.math.abs(it.offset - origin.offset) }

        for (title in placed.filter { it.entity.label.equals("TITLE", true) }) {
            val employer = nearest(title, "COMPANY", 220) ?: continue
            out += NerRelationship(
                type = "title_at_employer",
                sourceLabel = "COMPANY",
                sourceText = employer.entity.text,
                targetLabel = "TITLE",
                targetText = title.entity.text,
                confidence = minOf(title.entity.confidence, employer.entity.confidence),
                evidence = listOf(employer.entity.evidence, title.entity.evidence)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" | ").take(220),
                page = title.entity.page ?: employer.entity.page,
            )
        }
        for (degree in placed.filter { it.entity.label.equals("DEGREE", true) }) {
            val institution = nearest(degree, "INSTITUTION", 220) ?: continue
            out += NerRelationship(
                type = "degree_at_institution",
                sourceLabel = "INSTITUTION",
                sourceText = institution.entity.text,
                targetLabel = "DEGREE",
                targetText = degree.entity.text,
                confidence = minOf(degree.entity.confidence, institution.entity.confidence),
                evidence = listOf(institution.entity.evidence, degree.entity.evidence)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" | ").take(220),
                page = degree.entity.page ?: institution.entity.page,
            )
        }
        // Fast output is context only: it must not invent an NER relationship.
        // Keep the parameter in the signature so callers pass it explicitly and
        // the pipeline contract stays visible in tests.
        @Suppress("UNUSED_VARIABLE")
        val contextSize = fastContext?.experiences?.size ?: 0
        @Suppress("UNUSED_VARIABLE")
        val lineCount = lines.size
        return out.distinctBy {
            listOf(it.type, it.sourceText.lowercase(), it.targetText.lowercase()).joinToString("|")
        }
    }

    internal fun deduplicateEntities(entities: List<NerEntity>): List<NerEntity> {
        val byKey = linkedMapOf<Pair<String, String>, NerEntity>()
        for (entity in entities) {
            val normText = entity.text.trim().replace(Regex("""\s+"""), " ")
            if (normText.length < 2) continue
            val key = entity.label.uppercase() to normText.lowercase()
            val existing = byKey[key]
            if (existing == null || entity.confidence > existing.confidence) {
                byKey[key] = entity.copy(text = normText)
            }
        }
        return byKey.values.toList()
    }

    private fun loadVocab(file: File): Map<String, Long> =
        file.readLines().withIndex().associate { (i, tok) -> tok to i.toLong() }

    private fun loadId2Label(file: File): Map<Int, String> {
        val obj = Json.parseToJsonElement(file.readText()).jsonObject
            .getValue("id2label").jsonObject
        return obj.entries.associate { (key, value) -> key.toInt() to value.jsonPrimitive.content }
    }

    private fun wordPieceTokenize(text: String, vocab: Map<String, Long>): Pair<List<Long>, List<String>> {
        val unk = vocab["[UNK]"] ?: 100L
        val cls = vocab["[CLS]"] ?: 101L
        val sep = vocab["[SEP]"] ?: 102L
        val ids = mutableListOf(cls)
        val pieces = mutableListOf("[CLS]")

        val preTokens = Regex("""\w+|[^\w\s]""").findAll(text).map { it.value }
        for (tok in preTokens) {
            if (ids.size >= 510) break
            var start = 0
            var bad = false
            val subIds = mutableListOf<Long>()
            val subPieces = mutableListOf<String>()
            while (start < tok.length) {
                var end = tok.length
                var found: Pair<Long, String>? = null
                while (start < end) {
                    val sub = (if (start > 0) "##" else "") + tok.substring(start, end)
                    val id = vocab[sub]
                    if (id != null) {
                        found = id to sub
                        break
                    }
                    end--
                }
                if (found == null) {
                    bad = true
                    break
                }
                subIds += found.first
                subPieces += found.second
                start = end
            }
            if (bad) {
                ids += unk
                pieces += tok
            } else {
                ids += subIds
                pieces += subPieces
            }
        }
        ids += sep
        pieces += "[SEP]"
        return ids to pieces
    }

    private fun runChunk(
        env: OrtEnvironment,
        session: OrtSession,
        text: String,
        vocab: Map<String, Long>,
        id2label: Map<Int, String>,
    ): List<NerEntity> {
        val (ids, pieces) = wordPieceTokenize(text, vocab)
        val seqLen = ids.size
        val mask = LongArray(seqLen) { 1L }
        val numLabels = id2label.size

        val inputIds = OnnxTensor.createTensor(env, LongBuffer.wrap(ids.toLongArray()), longArrayOf(1, seqLen.toLong()))
        val attnMask = OnnxTensor.createTensor(env, LongBuffer.wrap(mask), longArrayOf(1, seqLen.toLong()))
        val typeIds = if ("token_type_ids" in session.inputNames) {
            OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(seqLen) { 0L }), longArrayOf(1, seqLen.toLong()))
        } else null

        try {
            val inputs = buildMap<String, OnnxTensor> {
                put("input_ids", inputIds)
                put("attention_mask", attnMask)
                if (typeIds != null) put("token_type_ids", typeIds)
            }
            return session.run(inputs).use { out ->
                val tensor = out[0] as OnnxTensor
                val fb = tensor.floatBuffer
                val logits = Array(seqLen) {
                    FloatArray(numLabels).also { row -> fb.get(row) }
                }
                decodeBioSpans(pieces, logits, id2label)
            }
        } finally {
            inputIds.close()
            attnMask.close()
            typeIds?.close()
        }
    }

    private fun decodeBioSpans(
        pieces: List<String>,
        logits: Array<FloatArray>,
        id2label: Map<Int, String>,
    ): List<NerEntity> {
        val out = mutableListOf<NerEntity>()
        var curLabel: String? = null
        val curTokens = mutableListOf<String>()
        val curScores = mutableListOf<Float>()

        fun flush() {
            if (curLabel != null && curTokens.isNotEmpty()) {
                val text = detokenize(curTokens)
                if (text.length >= 2) {
                    out += NerEntity(curLabel!!, text, curScores.average().toFloat())
                }
            }
            curLabel = null
            curTokens.clear()
            curScores.clear()
        }

        for (i in 1 until pieces.size - 1) {
            val row = logits[i]
            var bestIdx = 0
            var maxLogit = row[0]
            for (j in 1 until row.size) {
                if (row[j] > maxLogit) {
                    maxLogit = row[j]
                    bestIdx = j
                }
            }
            val sumExp = row.sumOf { exp((it - maxLogit).toDouble()) }
            val prob = (1.0 / sumExp).toFloat()
            val tag = id2label[bestIdx] ?: "O"

            when {
                tag == "O" -> flush()
                tag.startsWith("B-") -> {
                    flush()
                    curLabel = tag.removePrefix("B-")
                    curTokens += pieces[i]
                    curScores += prob
                }
                tag.startsWith("I-") -> {
                    val lbl = tag.removePrefix("I-")
                    if (curLabel == lbl) {
                        curTokens += pieces[i]
                        curScores += prob
                    } else {
                        flush()
                        curLabel = lbl
                        curTokens += pieces[i]
                        curScores += prob
                    }
                }
            }
        }
        flush()
        return out
    }

    /** Joins WordPiece pieces without spaces before punctuation or inside SEM-EDX / GC-MS. */
    internal fun detokenize(pieces: List<String>): String {
        val sb = StringBuilder()
        for (raw in pieces) {
            val piece = raw.removePrefix("##")
            if (piece.isBlank()) continue
            val closing = piece.all { it in ",.;:)]}%!?" } || piece in setOf("-", "–", "—", "/")
            val afterOpening = sb.isNotEmpty() && sb.last() in "([{"
            if (sb.isNotEmpty() && !closing && !afterOpening) sb.append(' ')
            sb.append(piece)
        }
        return sb.toString()
            .replace(Regex("""\s+([,.;:)\]}%!?])"""), "\$1")
            .replace(Regex("""([(\[{])\s+"""), "\$1")
            .replace(Regex("""\s*([–—\-/])\s*"""), "\$1")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trim(',', ';', ':')
    }

    /** Fills gaps in the stage-1 profile; never drops stage-1 skills. */
    internal fun mergeIntoProfile(
        base: StructuredCvProfile,
        entities: List<NerEntity>,
    ): StructuredCvProfile {
        val byLabel = entities.filter { it.confidence >= 0.55f }.groupBy { it.label.uppercase() }
        val nerName = byLabel["NAME"]?.maxByOrNull { it.confidence }?.text.orEmpty()
        val nerEmail = byLabel["EMAIL"]?.firstOrNull { "@" in it.text }?.text.orEmpty()
        val nerPhone = byLabel["PHONE"]?.firstOrNull { it.text.count(Char::isDigit) >= 7 }?.text.orEmpty()
        val nerLocation = byLabel["LOCATION"]?.maxByOrNull { it.confidence }?.text.orEmpty()
        val nerSkills = byLabel["SKILL"].orEmpty().map { it.text }.distinctBy { it.lowercase() }
        val nerCerts = byLabel["CERT"].orEmpty().map { it.text }.distinctBy { it.lowercase() }

        val mergedExps = if (base.experiences.isNotEmpty()) {
            base.experiences
        } else {
            val titles = byLabel["TITLE"].orEmpty().map { it.text }
            val companies = byLabel["COMPANY"].orEmpty().map { it.text }
            titles.mapIndexed { idx, title ->
                ExperienceEntry(title = title, employer = companies.getOrElse(idx) { "" })
            }
        }

        val mergedEdu = if (base.education.isNotEmpty()) {
            base.education
        } else {
            val degrees = byLabel["DEGREE"].orEmpty().map { it.text }
            val institutions = byLabel["INSTITUTION"].orEmpty().map { it.text }
            val fields = byLabel["FIELD"].orEmpty().map { it.text }
            val count = maxOf(degrees.size, institutions.size)
            (0 until count).map { idx ->
                val cred = listOf(degrees.getOrElse(idx) { "" }, fields.getOrElse(idx) { "" })
                    .filter { it.isNotBlank() }
                    .joinToString(" in ")
                EducationEntry(
                    institution = institutions.getOrElse(idx) { "" },
                    credential = cred,
                )
            }.filter { it.institution.isNotBlank() || it.credential.isNotBlank() }
        }

        // Preserve every stage-1 skill; only append new NER skills.
        val mergedSkills = (base.skills + nerSkills)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }

        val mergedCerts = (base.certifications + nerCerts)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }

        return base.copy(
            fullName = base.fullName.ifBlank { nerName },
            contactEmail = base.contactEmail.ifBlank { nerEmail },
            phone = base.phone.ifBlank { nerPhone },
            location = if (base.location.isBlank() || base.location.equals(base.fullName, true)) nerLocation else base.location,
            skills = mergedSkills,
            certifications = mergedCerts,
            experiences = mergedExps,
            education = mergedEdu,
        )
    }
}