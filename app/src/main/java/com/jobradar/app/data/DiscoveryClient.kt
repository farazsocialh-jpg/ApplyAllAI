package com.jobradar.app.data

import android.content.SharedPreferences
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.contracts.SponsorLicence
import com.jobradar.core.contracts.SponsorshipState
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class GeoCountry(val code: String, val name: String)

data class GeoCity(val name: String, val countryCode: String, val countryName: String)

sealed interface DiscoveryResult {
    data class Success(
        val listings: List<Listing>,
        val total: Int = listings.size,
        val hasMore: Boolean = false,
        val nextCursor: Int? = null,
        /** Backend is discovering companies/crawling jobs for this market. */
        val crawlInProgress: Boolean = false,
    ) : DiscoveryResult
    data class Failure(val error: String) : DiscoveryResult
}

object DiscoveryClient {
    private const val ENDPOINT = "/api/v1/discovery/scan"

    suspend fun scan(
        preferences: SharedPreferences,
        connector: String,
        board: String,
        allowHttp: Boolean,
    ): DiscoveryResult = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val encConnector = URLEncoder.encode(connector.trim(), "UTF-8")
        val encBoard = URLEncoder.encode(board.trim(), "UTF-8")
        val parsedUrl = runCatching { URL("$base$ENDPOINT?connector=$encConnector&board=$encBoard") }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext DiscoveryResult.Failure(
                if (allowHttp) "Invalid API base URL." else "Release builds require an https:// API base URL.",
            )
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 20_000
                doInput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 discovery")
                val token = CvImportClient.authToken(preferences)
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext DiscoveryResult.Failure("Board scan failed (HTTP $code).")
            }
            val body = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
            val root = Json.parseToJsonElement(body).jsonObject
            val items = (root["listings"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                parseListing(obj, connector, board)
            }
            DiscoveryResult.Success(items)
        } catch (_: Exception) {
            DiscoveryResult.Failure("Could not reach discovery service.")
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun fetchFeed(
        preferences: SharedPreferences,
        allowHttp: Boolean,
    ): DiscoveryResult = withContext(Dispatchers.IO) {
        val token = CvImportClient.authToken(preferences)
        if (token.isBlank()) {
            return@withContext DiscoveryResult.Success(emptyList())
        }
        val base = CvImportClient.baseUrl(preferences)
        val parsedUrl = runCatching { URL("$base/api/v1/radar/feed") }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext DiscoveryResult.Failure(
                if (allowHttp) "Invalid API base URL." else "Release builds require an https:// API base URL.",
            )
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                doInput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 discovery")
                setRequestProperty("Authorization", "Bearer $token")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext DiscoveryResult.Failure("Feed fetch failed (HTTP $code).")
            }
            val body = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
            val root = Json.parseToJsonElement(body).jsonObject
            val items = (root["listings"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val prov = obj["provenance"] as? JsonObject
                val connector = prov?.str("connector") ?: obj.str("connector") ?: "live"
                val board = prov?.str("board") ?: obj.str("board") ?: connector
                parseListing(obj, connector, board)
            }
            DiscoveryResult.Success(items)
        } catch (_: Exception) {
            DiscoveryResult.Failure("Could not reach discovery service.")
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Multi-engine catalog search: local FTS/ranking plus the backend's feeds,
     * boards and (on the pro tier) paid API results.
     */
    suspend fun searchJobs(
        preferences: SharedPreferences,
        roles: List<String> = emptyList(),
        skills: List<String> = emptyList(),
        location: String? = null,
        country: String? = null,
        city: String? = null,
        workModes: List<String> = emptyList(),
        employmentTypes: List<String> = emptyList(),
        remoteScopes: List<String> = emptyList(),
        seniorities: List<String> = emptyList(),
        postedWithinDays: Int = 0,
        query: String? = null,
        closingSoon: Boolean = false,
        tier: String = "free",
        limit: Int = 25,
        offset: Int = 0,
        allJobs: Boolean = false,
        mode: String = "matched",
        needsSponsorship: Boolean = false,
        allowHttp: Boolean,
        residenceCountry: String? = null,
    ): DiscoveryResult = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val parsedUrl = runCatching { URL("$base/api/v1/jobs/search") }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext DiscoveryResult.Failure(
                if (allowHttp) "Invalid API base URL." else "Release builds require an https:// API base URL.",
            )
        }
        val payload = buildJsonObject {
            put("roles", buildJsonArray { roles.forEach { add(it) } })
            put("skills", buildJsonArray { skills.forEach { add(it) } })
            put("work_modes", buildJsonArray { workModes.forEach { add(it) } })
            put("employment_types", buildJsonArray { employmentTypes.forEach { add(it) } })
            put("remote_scopes", buildJsonArray { remoteScopes.forEach { add(it) } })
            put("seniorities", buildJsonArray { seniorities.forEach { add(it) } })
            put("posted_within_days", postedWithinDays)
            put("tier", tier)
            put("limit", limit)
            put("offset", offset)
            put("all_jobs", allJobs)
            put("mode", mode)
            // Eligibility facts: the backend decides, the client only states them.
            put("needs_sponsorship", needsSponsorship)
            residenceCountry?.trim()?.uppercase()?.takeIf { it.length == 2 && it.all { c -> c.isLetter() } }
                ?.let { put("residence_country", it) }
            location?.trim()?.takeIf { it.isNotEmpty() }?.let { put("location", it) }
            country?.trim()?.takeIf { it.isNotEmpty() }?.let { put("country", it) }
            city?.trim()?.takeIf { it.isNotEmpty() }?.let { put("city", it) }
            if (closingSoon) put("closing_soon", true)
            query?.trim()?.takeIf { it.isNotEmpty() }?.let { put("query", it) }
        }
        val backoffs = longArrayOf(4_000L, 8_000L, 12_000L)
        var lastError = "Could not reach the job search service."
        for (attempt in 0..3) {
            var connection: HttpURLConnection? = null
            try {
                connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10_000
                    readTimeout = 45_000
                    doInput = true
                    doOutput = true
                    useCaches = false
                    instanceFollowRedirects = false
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("User-Agent", "APPLYALLAI/0.3 jobs-search")
                    val token = CvImportClient.authToken(preferences)
                    if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
                }
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                if (code in 200..299) {
                    val body = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
                    val root = Json.parseToJsonElement(body).jsonObject
                    val items = (root["listings"] as? JsonArray).orEmpty().mapNotNull { el ->
                        val obj = el as? JsonObject ?: return@mapNotNull null
                        parseSearchListing(obj)
                    }
                    val total = (root["total"] as? JsonPrimitive)?.content?.toIntOrNull()
                        ?: (root["total_count"] as? JsonPrimitive)?.content?.toIntOrNull()
                        ?: items.size
                    val hasMore = (root["has_more"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
                    val nextCursor = (root["next_cursor"] as? JsonPrimitive)?.content?.toIntOrNull()
                    val crawlInProgress = (root["crawl_in_progress"] as? JsonPrimitive)
                        ?.content?.toBooleanStrictOrNull() ?: false
                    return@withContext DiscoveryResult.Success(
                        items,
                        total = total,
                        hasMore = hasMore,
                        nextCursor = nextCursor,
                        crawlInProgress = crawlInProgress,
                    )
                }
                if (code in setOf(502, 503, 504) && attempt < 3) {
                    lastError = "Job search failed (HTTP $code)."
                    Thread.sleep(backoffs[attempt])
                    continue
                }
                return@withContext DiscoveryResult.Failure("Job search failed (HTTP $code).")
            } catch (e: Exception) {
                val retryable = e is java.net.SocketTimeoutException
                lastError = e.message ?: "Could not reach the job search service."
                if (retryable && attempt < 3) {
                    Thread.sleep(backoffs[attempt])
                    continue
                }
                return@withContext DiscoveryResult.Failure("Could not reach the job search service.")
            } finally {
                connection?.disconnect()
            }
        }
        return@withContext DiscoveryResult.Failure(lastError)
    }

    sealed interface EdgeShardResult {
        data class Updated(val listings: List<Listing>) : EdgeShardResult
        data object NotModified : EdgeShardResult
        data class Failure(val error: String) : EdgeShardResult
    }

    /** Region bucket for the geo-ring shard fallback. */
    private fun regionForCountry(cc: String): String? = when (cc.uppercase()) {
        "PK", "IN", "BD", "LK", "NP", "SG", "MY", "PH", "ID", "VN", "TH", "AU", "NZ", "JP", "KR" -> "apac"
        "AE", "SA", "QA", "KW", "BH", "OM", "EG", "JO", "LB", "MA", "TN", "TR" -> "mena"
        "NG", "KE", "ZA", "GH", "RW", "UG", "ET", "TZ", "MU", "SN" -> "africa_remote"
        "BR", "MX", "CO", "AR", "CL", "PE", "CR", "PA", "EC", "UY" -> "americas"
        "GB", "IE", "FR", "DE", "ES", "IT", "PT", "NL", "BE", "CH", "AT", "SE", "NO", "DK", "FI", "PL", "CZ", "RO", "GR", "HU" -> "europe"
        else -> null
    }

    private val REGION_COUNTRIES: Map<String, List<String>> = mapOf(
        "apac" to listOf("PK", "IN", "BD", "LK", "NP", "SG", "MY", "PH", "ID", "VN", "TH", "AU", "NZ", "JP", "KR"),
        "mena" to listOf("AE", "SA", "QA", "KW", "BH", "OM", "EG", "JO", "LB", "MA", "TN", "TR"),
        "africa_remote" to listOf("NG", "KE", "ZA", "GH", "RW", "UG", "ET", "TZ", "MU", "SN"),
        "americas" to listOf("BR", "MX", "CO", "AR", "CL", "PE", "CR", "PA", "EC", "UY"),
        "europe" to listOf("GB", "IE", "FR", "DE", "ES", "IT", "PT", "NL", "BE", "CH", "AT", "SE", "NO", "DK", "FI", "PL", "CZ", "RO", "GR", "HU"),
    )

    private fun regionCodesForSlug(slug: String?): List<String> =
        REGION_COUNTRIES[slug.orEmpty()].orEmpty()

    private val COUNTRY_NAMES: Map<String, String> = mapOf(
        "united kingdom" to "GB", "great britain" to "GB", "uk" to "GB",
        "united states" to "US", "usa" to "US",
        "united arab emirates" to "AE", "uae" to "AE",
        "saudi arabia" to "SA", "south africa" to "ZA", "south korea" to "KR",
        "new zealand" to "NZ",
        "germany" to "DE", "france" to "FR", "spain" to "ES", "italy" to "IT",
        "netherlands" to "NL", "ireland" to "IE", "portugal" to "PT", "poland" to "PL",
        "sweden" to "SE", "norway" to "NO", "denmark" to "DK", "finland" to "FI",
        "switzerland" to "CH", "austria" to "AT", "belgium" to "BE",
        "qatar" to "QA", "bahrain" to "BH", "kuwait" to "KW", "oman" to "OM",
        "pakistan" to "PK", "india" to "IN", "canada" to "CA", "australia" to "AU",
        "singapore" to "SG", "japan" to "JP", "brazil" to "BR", "mexico" to "MX",
    )

    private fun normalizeCountryCode(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return null
        if (v.length == 2 && v.all { it.isLetter() } && !v.equals("uk", ignoreCase = true)) {
            return v.uppercase()
        }
        return COUNTRY_NAMES[v.lowercase()]
    }

    /** Derive an ISO country from a stated profile location, or null when unclear. */
    internal fun residenceCountryFromLocation(location: String?): String? {
        val raw = location?.trim().orEmpty()
        if (raw.isEmpty()) return null
        normalizeCountryCode(raw)?.let { return it }
        val parts = raw.split(',', '|', '/', '·').map { it.trim() }.filter { it.isNotEmpty() }
        for (part in parts.asReversed()) {
            normalizeCountryCode(part)?.let { return it }
        }
        val lower = raw.lowercase()
        return COUNTRY_NAMES.entries
            .filter { it.key.length >= 3 }
            .firstOrNull { (name, _) ->
                Regex("(?<![a-z])" + Regex.escape(name) + "(?![a-z])").containsMatchIn(lower)
            }
            ?.value
    }

    private fun regionCodesInText(text: String): List<String>? {
        val lower = text.lowercase()
        return when {
            Regex("\\b(europe|eu|eea|emea)\\b").containsMatchIn(lower) -> REGION_COUNTRIES.getValue("europe")
            Regex("\\b(apac|asia[ -]pacific|asia)\\b").containsMatchIn(lower) -> REGION_COUNTRIES.getValue("apac")
            Regex("\\b(middle east|mena)\\b").containsMatchIn(lower) -> REGION_COUNTRIES.getValue("mena")
            Regex("\\b(north america|latam|latin america)\\b").containsMatchIn(lower) -> REGION_COUNTRIES.getValue("americas")
            Regex("\\bafrica\\b").containsMatchIn(lower) -> REGION_COUNTRIES.getValue("africa_remote")
            else -> null
        }
    }

    private fun scopeForRemoteRow(
        rowCountry: String,
        location: String,
        explicit: RemoteScope,
    ): Pair<RemoteScope, List<String>> {
        val lower = location.lowercase()
        val worldwide = Regex("\\b(worldwide|work from anywhere|anywhere in the world|global remote|remote anywhere)\\b")
            .containsMatchIn(lower)
        if (explicit != RemoteScope.UNCLEAR) {
            return explicit to emptyList()
        }
        if (rowCountry == "GLOBAL_REMOTE" || worldwide) return RemoteScope.WORLDWIDE to emptyList()
        val regionCodes = regionCodesInText(location)
        if (regionCodes != null) return RemoteScope.REGION to regionCodes
        if (rowCountry.length == 2) return RemoteScope.COUNTRY to listOf(rowCountry)
        return RemoteScope.UNCLEAR to emptyList()
    }

    suspend fun fetchEdgeShard(
        preferences: SharedPreferences,
        country: String?,
        roleText: String,
        allJobs: Boolean = false,
        cacheDir: java.io.File? = null,
        page: Int = 0,
    ): EdgeShardResult = withContext(Dispatchers.IO) {
        val rawCountry = country?.trim().orEmpty()
        val cc = when {
            rawCountry.isEmpty() || rawCountry.equals("GLOBAL_REMOTE", ignoreCase = true) -> "GLOBAL_REMOTE"
            rawCountry.length == 2 && rawCountry.all { it.isLetter() } -> rawCountry.uppercase()
            else -> when (rawCountry.lowercase()) {
                "qatar", "doha" -> "QA"
                "united arab emirates", "uae", "dubai", "abu dhabi" -> "AE"
                "saudi arabia", "ksa", "riyadh" -> "SA"
                "bahrain" -> "BH"
                "kuwait" -> "KW"
                "oman" -> "OM"
                "united states", "usa" -> "US"
                "united kingdom", "uk" -> "GB"
                "germany" -> "DE"
                "canada" -> "CA"
                "india" -> "IN"
                "pakistan" -> "PK"
                "singapore" -> "SG"
                "australia" -> "AU"
                else -> rawCountry.uppercase()
            }
        }
        val lower = roleText.lowercase()
        val category = when {
            allJobs -> "all"
            Regex("\\b(data|analytics|bi|ml|machine learning|sql|warehouse|etl)\\b").containsMatchIn(lower) -> "data_ai"
            Regex("\\b(nurse|doctor|physician|medical|clinical|healthcare|hospital|pharmacist)\\b").containsMatchIn(lower) -> "healthcare"
            Regex("\\b(accountant|finance|financial|banker|auditor|tax|payroll|treasury)\\b").containsMatchIn(lower) -> "finance"
            Regex("\\b(designer|ux|ui|graphic|product design|illustrator)\\b").containsMatchIn(lower) -> "design"
            Regex("\\b(sales|marketing|growth|account executive|business development|seo|brand)\\b").containsMatchIn(lower) -> "sales_marketing"
            Regex("\\b(electrician|plumber|carpenter|mechanic|welder|technician|maintenance)\\b").containsMatchIn(lower) -> "trades_manual"
            Regex("\\b(operations|project coordinator|logistics|supply chain|humanitarian|ngo|program officer)\\b").containsMatchIn(lower) -> "operations_ngo"
            Regex("\\b(software|developer|programmer|devops|backend|frontend|fullstack|sre|cloud|cyber|systems? admin)\\b").containsMatchIn(lower) -> "it_software"
            else -> "all"
        }

        fun pageFile(cat: String) = if (page <= 0) "$cat.json.gz" else "${cat}_p${page}.json.gz"
        val base = "https://huggingface.co/datasets/Ferax12/applyallai-jobs/resolve/main/shards"
        val regionSlug = regionForCountry(cc)
        val regionCodes = regionCodesForSlug(regionSlug)
        // Explicit country -> region -> worldwide rings.  Region/worldwide
        // rows are remote roles with an explicit scope label; they never
        // replace the country constraint silently.
        val candidates = buildList<Pair<String, String>> {
            if (cc != "GLOBAL_REMOTE") {
                add("$base/countries/$cc/${pageFile(category)}" to "country")
                if (category != "all") {
                    add("$base/countries/$cc/${pageFile("all")}" to "country")
                }
            }
            if (regionSlug != null) {
                add("$base/regions/$regionSlug/${pageFile(category)}" to "region")
                add("$base/regions/$regionSlug/${pageFile("all")}" to "region")
            }
            add("$base/GLOBAL_REMOTE/${pageFile(category)}" to "worldwide")
            add("$base/GLOBAL_REMOTE/${pageFile("all")}" to "worldwide")
        }

        fun acceptForStage(items: List<Listing>, stage: String): List<Listing> = items.mapNotNull { item ->
            when (stage) {
                "country" -> {
                    if (item.remote && item.remoteScope == RemoteScope.UNCLEAR) {
                        item.copy(remoteScope = RemoteScope.COUNTRY, remoteCountries = listOf(cc))
                    } else {
                        item
                    }
                }
                "region" -> {
                    if (!item.remote) {
                        null
                    } else if (item.remoteScope == RemoteScope.WORLDWIDE) {
                        item
                    } else if (item.remoteScope == RemoteScope.COUNTRY && item.remoteCountries.isNotEmpty() && cc !in item.remoteCountries) {
                        null
                    } else if (item.remoteScope == RemoteScope.COUNTRY) {
                        item
                    } else {
                        item.copy(remoteScope = RemoteScope.REGION, remoteCountries = regionCodes)
                    }
                }
                else -> if (!item.remote) null else item.copy(remoteScope = RemoteScope.WORLDWIDE, remoteCountries = emptyList())
            }
        }

        // Keep the last downloaded shard on disk so a 304 Not Modified (or a
        // network failure) still fills the feed after a country/mode switch.
        val shardDir = cacheDir?.let { java.io.File(it, "edge_shards").apply { mkdirs() } }

        val collected = mutableListOf<Listing>()
        for ((urlStr, stage) in candidates) {
            if (collected.size >= 20) break
            val url = runCatching { URL(urlStr) }.getOrNull() ?: continue
            val key = urlStr.hashCode().toString()
            val etagKey = "edge_etag_$key"
            val cacheFile = ShardStorage.shardFile(shardDir, key)
            val savedEtag = if (cacheFile?.exists() == true) {
                preferences.getString(etagKey, null)
            } else {
                null
            }
            var connection: HttpURLConnection? = null
            try {
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5_000
                    readTimeout = 10_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "APPLYALLAI/0.3 edge-shard")
                    if (!savedEtag.isNullOrBlank()) {
                        setRequestProperty("If-None-Match", savedEtag)
                    }
                }
                val code = connection.responseCode
                if (code == 304 && cacheFile != null) {
                    val bytes = ShardStorage.readVerified(cacheFile)
                    if (bytes != null) {
                        val parsed = runCatching { parseGzipShard(bytes) }.getOrNull()
                        if (parsed != null) {
                            val items = acceptForStage(parsed, stage)
                            if (items.isNotEmpty()) collected += items
                        }
                    }
                    continue
                }
                if (code !in 200..299) continue

                val gzBytes = connection.inputStream.use { it.readBytes() }
                val items = parseGzipShard(gzBytes)
                if (items.isNotEmpty()) {
                    cacheFile?.let { ShardStorage.save(it, gzBytes) }
                    connection.getHeaderField("ETag")?.let { etag ->
                        preferences.edit().putString(etagKey, etag).apply()
                    }
                    val accepted = acceptForStage(items, stage)
                    if (accepted.isNotEmpty()) collected += accepted
                }
            } catch (_: Exception) {
                if (cacheFile != null) {
                    val bytes = ShardStorage.readVerified(cacheFile)
                    if (bytes != null) {
                        val items = runCatching { acceptForStage(parseGzipShard(bytes), stage) }.getOrDefault(emptyList())
                        if (items.isNotEmpty()) collected += items
                    }
                }
            } finally {
                connection?.disconnect()
            }
        }
        val deduped = collected.distinctBy { it.id }.take(120)
        if (deduped.isNotEmpty()) {
            EdgeShardResult.Updated(deduped)
        } else {
            EdgeShardResult.Failure("No edge shard available.")
        }
    }

    /**
     * Zero-backend deep search over the full Hugging Face Parquet catalog using
     * the free hosted datasets-server. The `.json.gz` shards only hold the
     * newest rows, so a typed query goes here to reach every indexed job.
     */
    suspend fun searchHuggingFaceCatalog(
        query: String,
        country: String? = null,
        limit: Int = 50,
        offset: Int = 0,
    ): DiscoveryResult = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext DiscoveryResult.Success(emptyList(), hasMore = false, total = 0)
        val encodedQ = URLEncoder.encode(q, "UTF-8")
        val ccFilter = normalizeCountryCode(country)
        val queryTokens = Regex("[a-z0-9+#.]+").findAll(q.lowercase())
            .map { it.value }
            .filter { it.length > 1 }
            .toList()
        val endpoint = buildString {
            if (ccFilter != null) {
                append("https://datasets-server.huggingface.co/filter")
                append("?dataset=Ferax12%2Fapplyallai-jobs&config=default&split=train")
                append("&where=").append(URLEncoder.encode("\"country\"='$ccFilter'", "UTF-8").replace("+", "%20"))
            } else {
                append("https://datasets-server.huggingface.co/search")
                append("?dataset=Ferax12%2Fapplyallai-jobs&config=default&split=train")
                append("&query=").append(encodedQ)
            }
            append("&offset=").append(offset.coerceAtLeast(0))
            append("&length=").append(limit.coerceIn(1, 100))
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 hf-search")
                setRequestProperty("Accept", "application/json")
            }
            if (connection.responseCode !in 200..299) {
                return@withContext DiscoveryResult.Failure("HF catalog search returned ${connection.responseCode}")
            }
            val body = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
            val root = Json.parseToJsonElement(body).jsonObject
            val rows = (root["rows"] as? JsonArray).orEmpty()
            val items = rows.mapNotNull { element ->
                val row = ((element as? JsonObject)?.get("row") as? JsonObject) ?: return@mapNotNull null
                val rowCountry = row.str("country").orEmpty().uppercase()
                // Country restriction is strict: never accept another country
                // or a blank country row under a country filter.
                if (ccFilter != null && rowCountry != ccFilter) {
                    return@mapNotNull null
                }
                val title = row.str("title") ?: return@mapNotNull null
                val applyUrl = row.str("apply_url")
                    ?: row.str("job_url")
                    ?: row.str("canonical_url")
                    ?: row.str("url")
                    ?: return@mapNotNull null
                val employer = row.str("company") ?: row.str("employer") ?: "Company"
                val location = row.str("location")
                    ?: row.str("location_text")
                    ?: rowCountry.takeIf { it.isNotBlank() }
                    ?: "Remote"
                val description = row.str("description_text") ?: row.str("description")
                    ?: "$title at $employer"
                // Keyword constraint is enforced on the /filter path too.
                if (queryTokens.isNotEmpty()) {
                    val haystack = "$title $employer $location $description".lowercase()
                    if (queryTokens.none { haystack.contains(it) }) {
                        return@mapNotNull null
                    }
                }
                val postedAt = row.str("posted_at")
                val rawWorkMode = row.str("work_mode")?.lowercase()
                val explicitRemote = row.bool("remote")
                val locationRemote = location.contains("remote", ignoreCase = true) ||
                    rowCountry == "GLOBAL_REMOTE"
                val remote = when {
                    rawWorkMode == "remote" -> true
                    rawWorkMode == "hybrid" || rawWorkMode == "onsite" || rawWorkMode == "on-site" -> false
                    else -> explicitRemote ?: locationRemote
                }
                val workMode = when {
                    rawWorkMode == "hybrid" -> "hybrid"
                    rawWorkMode == "onsite" || rawWorkMode == "on-site" -> "onsite"
                    remote -> "remote"
                    explicitRemote == false -> "onsite"
                    location.contains("hybrid", ignoreCase = true) -> "hybrid"
                    else -> "unknown"
                }
                val (scope, remoteCountries) = if (workMode == "remote") {
                    scopeForRemoteRow(
                        rowCountry,
                        location,
                        RemoteScope.fromWire(row.str("remote_scope")),
                    )
                } else {
                    RemoteScope.UNCLEAR to emptyList()
                }
                Listing(
                    id = row.str("job_id") ?: row.str("id") ?: applyUrl,
                    title = title,
                    employer = employer,
                    location = location,
                    remote = workMode == "remote",
                    workMode = workMode,
                    employmentType = row.str("employment_type")
                        ?.let(::displayEmploymentType) ?: "Full-Time",
                    salaryMin = row.num("salary_min")?.toInt()?.takeIf { it > 0 },
                    salaryMax = row.num("salary_max")?.toInt()?.takeIf { it > 0 },
                    description = description,
                    skills = emptyList(),
                    postedHoursAgo = hoursSince(postedAt) ?: 24.0,
                    sourceTier = 2,
                    sourceLabel = "hf_catalog",
                    applyUrl = applyUrl,
                    trust = TrustDraft(
                        employer = EmployerLegitimacy.PROBABLE,
                        listing = ListingAuthenticity.PLAUSIBLE,
                        activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
                        evidence = listOf("Full-catalog search via Hugging Face datasets-server"),
                    ),
                    postedAt = postedAt,
                    closingAt = row.str("closing_date") ?: row.str("closing_at"),
                    remoteScope = scope,
                    remoteCountries = remoteCountries,
                )
            }
            // Never fall back to an unfiltered search: when a country filter
            // returns no matches, the correct result is an empty page.
            val total = (root["num_rows_total"] as? JsonPrimitive)?.content?.toIntOrNull() ?: rows.size
            DiscoveryResult.Success(
                items,
                hasMore = offset + rows.size < total,
                total = total,
            )
        } catch (e: Exception) {
            DiscoveryResult.Failure(e.message ?: "HF catalog search failed")
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Fetch exactly one Explore page from the Hugging Face datasets-server.
     *
     * - Non-blank query: `/search` for the query. Country rows are still
     *   checked strictly when a country is selected.
     * - Blank query with a country and/or work mode: `/filter` with a `where`
     *   expression such as `country='QA' AND work_mode='remote'`.
     * - Blank query, Worldwide with no work mode: `/rows`.
     *
     * The response carries the real `num_rows_total` so the UI can show the
     * full result count and true page count without loading the whole split.
     */
    suspend fun fetchExplorePage(
        query: String,
        country: String? = null,
        workMode: String? = null,
        page: Int = 1,
        pageSize: Int = 20,
    ): DiscoveryResult = withContext(Dispatchers.IO) {
        val q = query.trim()
        val ccFilter = normalizeCountryCode(country)
        val wm = workMode?.trim()?.lowercase()?.takeIf { it in setOf("remote", "hybrid", "onsite") }
        val length = pageSize.coerceIn(1, 100)
        val offset = (page.coerceAtLeast(1) - 1) * length
        val whereClauses = buildList {
            if (ccFilter != null) add("\"country\"='$ccFilter'")
            if (wm == "remote") add("\"remote\"=true")
            else if (wm == "onsite") add("\"remote\"=false")
        }
        val whereExpr = whereClauses.joinToString(" AND ")
        val encodedWhere = URLEncoder.encode(whereExpr, "UTF-8").replace("+", "%20")

        val endpoint = buildString {
            when {
                q.isNotEmpty() -> {
                    append("https://datasets-server.huggingface.co/search")
                    append("?dataset=Ferax12%2Fapplyallai-jobs&config=default&split=train")
                    append("&query=").append(URLEncoder.encode(q, "UTF-8").replace("+", "%20"))
                }
                whereExpr.isNotEmpty() -> {
                    append("https://datasets-server.huggingface.co/filter")
                    append("?dataset=Ferax12%2Fapplyallai-jobs&config=default&split=train")
                    append("&where=").append(encodedWhere)
                }
                else -> {
                    append("https://datasets-server.huggingface.co/rows")
                    append("?dataset=Ferax12%2Fapplyallai-jobs&config=default&split=train")
                }
            }
            append("&offset=").append(offset)
            append("&length=").append(length)
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 hf-explore")
                setRequestProperty("Accept", "application/json")
            }
            if (connection.responseCode !in 200..299) {
                val errBody = connection.errorStream?.use {
                    String(it.readBytes(), Charsets.UTF_8)
                }.orEmpty()
                val hfError = runCatching {
                    Json.parseToJsonElement(errBody).jsonObject["error"]?.let {
                        (it as? JsonPrimitive)?.content
                    }
                }.getOrNull()
                val msg = when {
                    !hfError.isNullOrBlank() -> "HF (${connection.responseCode}): $hfError"
                    connection.responseCode == 422 -> "HF catalog index unavailable (422). Try refreshing later."
                    else -> "HF catalog page returned ${connection.responseCode}"
                }
                return@withContext DiscoveryResult.Failure(msg)
            }
            val body = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
            val root = Json.parseToJsonElement(body).jsonObject
            val rows = (root["rows"] as? JsonArray).orEmpty()
            val items = rows.mapNotNull { element ->
                val row = ((element as? JsonObject)?.get("row") as? JsonObject) ?: return@mapNotNull null
                val rowCountry = row.str("country").orEmpty().uppercase()
                if (ccFilter != null && rowCountry != ccFilter) return@mapNotNull null
                val title = row.str("title") ?: return@mapNotNull null
                val applyUrl = row.str("apply_url")
                    ?: row.str("job_url")
                    ?: row.str("canonical_url")
                    ?: row.str("url")
                    ?: return@mapNotNull null
                val employer = row.str("company") ?: row.str("employer") ?: "Company"
                val location = row.str("location")
                    ?: row.str("location_text")
                    ?: rowCountry.takeIf { it.isNotBlank() }
                    ?: "Remote"
                val description = row.str("description_text") ?: row.str("description")
                    ?: "$title at $employer"
                val postedAt = row.str("posted_at")
                val rawWorkMode = row.str("work_mode")?.lowercase()
                val explicitRemote = row.bool("remote")
                val locationRemote = location.contains("remote", ignoreCase = true) ||
                    rowCountry == "GLOBAL_REMOTE"
                val remote = when {
                    rawWorkMode == "remote" -> true
                    rawWorkMode == "hybrid" || rawWorkMode == "onsite" || rawWorkMode == "on-site" -> false
                    else -> explicitRemote ?: locationRemote
                }
                val workMode = when {
                    rawWorkMode == "hybrid" -> "hybrid"
                    rawWorkMode == "onsite" || rawWorkMode == "on-site" -> "onsite"
                    remote -> "remote"
                    explicitRemote == false -> "onsite"
                    location.contains("hybrid", ignoreCase = true) -> "hybrid"
                    else -> "unknown"
                }
                val (scope, remoteCountries) = if (workMode == "remote") {
                    scopeForRemoteRow(
                        rowCountry,
                        location,
                        RemoteScope.fromWire(row.str("remote_scope")),
                    )
                } else {
                    RemoteScope.UNCLEAR to emptyList()
                }
                Listing(
                    id = row.str("job_id") ?: row.str("id") ?: applyUrl,
                    title = title,
                    employer = employer,
                    location = location,
                    remote = workMode == "remote",
                    workMode = workMode,
                    employmentType = row.str("employment_type")
                        ?.let(::displayEmploymentType) ?: "Full-Time",
                    salaryMin = row.num("salary_min")?.toInt()?.takeIf { it > 0 },
                    salaryMax = row.num("salary_max")?.toInt()?.takeIf { it > 0 },
                    description = description,
                    skills = emptyList(),
                    postedHoursAgo = hoursSince(postedAt) ?: 24.0,
                    sourceTier = 2,
                    sourceLabel = "hf_catalog",
                    applyUrl = applyUrl,
                    trust = TrustDraft(
                        employer = EmployerLegitimacy.PROBABLE,
                        listing = ListingAuthenticity.PLAUSIBLE,
                        activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
                        evidence = listOf("Full-catalog page via Hugging Face datasets-server"),
                    ),
                    postedAt = postedAt,
                    closingAt = row.str("closing_date") ?: row.str("closing_at"),
                    remoteScope = scope,
                    remoteCountries = remoteCountries,
                )
            }
            if (rows.isNotEmpty() && items.isEmpty()) {
                return@withContext DiscoveryResult.Failure(
                    "Parsed 0 of ${rows.size} HF rows (countryFilter=$ccFilter)"
                )
            }
            val parsedTotal = (root["num_rows_total"] as? JsonPrimitive)?.content?.toIntOrNull()
                ?: (root["num_rows"] as? JsonPrimitive)?.content?.toIntOrNull()
            val pageFull = rows.size >= length
            val total = when {
                parsedTotal != null && parsedTotal > 0 -> parsedTotal
                // Unknown total on a full page: report at least one more page so Next stays active.
                pageFull -> offset + rows.size + 1
                else -> offset + rows.size
            }
            DiscoveryResult.Success(
                listings = items,
                total = total,
                hasMore = (parsedTotal != null && offset + rows.size < parsedTotal) || pageFull,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            DiscoveryResult.Failure(e.message ?: "HF catalog page failed")
        } finally {
            connection?.disconnect()
        }
    }

    private fun parseGzipShard(gzBytes: ByteArray): List<Listing> {
        val body = GZIPInputStream(gzBytes.inputStream()).use { gz ->
            String(gz.readBytes(), Charsets.UTF_8)
        }
        val root = Json.parseToJsonElement(body).jsonObject
        return (root["listings"] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let(::parseSearchListing)
        }
    }

    /**
     * Pre-warm the search service for the startup gate. A cold Render instance
     * often times out on the first request, so one retry is allowed here.
     */
    suspend fun wakeService(
        preferences: SharedPreferences,
        allowHttp: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val parsedUrl = runCatching { URL("$base/api/v1/health") }.getOrNull()
            ?: return@withContext false
        if (!CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) return@withContext false
        val token = CvImportClient.authToken(preferences)
        if (probeHealth(parsedUrl, token)) return@withContext true
        Thread.sleep(2_000L)
        if (probeHealth(parsedUrl, token)) return@withContext true
        Thread.sleep(3_000L)
        probeHealth(parsedUrl, token)
    }

    /** One HEAD-style liveness probe against `/api/v1/health`. */
    private fun probeHealth(url: URL, token: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                doInput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 startup")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            connection.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    /** Dynamic country list from the backend (GeoNames + live catalog). */
    suspend fun fetchCountries(
        preferences: SharedPreferences,
        query: String = "",
        allowHttp: Boolean,
    ): List<GeoCountry> = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val parsedUrl = runCatching { URL("$base/api/v1/geo/countries?q=$encoded") }.getOrNull()
            ?: return@withContext emptyList()
        if (!CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) return@withContext emptyList()
        getJson(parsedUrl, preferences)?.let { root ->
            (root["countries"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val code = obj.str("code") ?: return@mapNotNull null
                val name = obj.str("name") ?: code
                GeoCountry(code, name)
            }
        } ?: emptyList()
    }

    /** Dynamic city list for one country code. */
    suspend fun fetchCities(
        preferences: SharedPreferences,
        country: String,
        query: String = "",
        allowHttp: Boolean,
    ): List<GeoCity> = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val encCountry = URLEncoder.encode(country.trim(), "UTF-8")
        val encQuery = URLEncoder.encode(query.trim(), "UTF-8")
        val parsedUrl = runCatching {
            URL("$base/api/v1/geo/cities?country=$encCountry&q=$encQuery")
        }.getOrNull() ?: return@withContext emptyList()
        if (!CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) return@withContext emptyList()
        getJson(parsedUrl, preferences)?.let { root ->
            (root["cities"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val name = obj.str("name") ?: return@mapNotNull null
                GeoCity(name, obj.str("country_code") ?: country, obj.str("country_name") ?: "")
            }
        } ?: emptyList()
    }

    private suspend fun getJson(url: URL, preferences: SharedPreferences): JsonObject? {
        val token = CvImportClient.authToken(preferences)
        var attempt = 0
        while (true) {
            attempt++
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 25_000
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 geo")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                val code = connection.responseCode
                if (code in 200..299) {
                    val body = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
                    return Json.parseToJsonElement(body).jsonObject
                }
                if (code in listOf(502, 503, 504) && attempt == 1) {
                    connection.disconnect()
                    kotlinx.coroutines.delay(2_000L)
                    continue
                }
                return null
            } catch (e: java.net.SocketTimeoutException) {
                if (attempt == 1) {
                    connection.disconnect()
                    kotlinx.coroutines.delay(2_000L)
                    continue
                }
                return null
            } catch (_: Exception) {
                return null
            } finally {
                connection.disconnect()
            }
        }
    }

    /**
     * On-device fallback used when the backend is unreachable: the zero-key
     * Remotive and Arbeitnow feeds, normalized into the same Listing model.
     */
    suspend fun fetchPublicFeed(): DiscoveryResult = withContext(Dispatchers.IO) {
        val listings = mutableListOf<Listing>()
        val remotiveUrl = runCatching { URL("https://remotive.com/api/remote-jobs?limit=100") }.getOrNull()
        if (remotiveUrl != null && CvImportClient.isAllowedUrl(remotiveUrl, allowHttp = true)) {
            runCatching {
                val root = Json.parseToJsonElement(getText(remotiveUrl)).jsonObject
                (root["jobs"] as? JsonArray).orEmpty().forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    feedListing(
                        externalId = obj.str("id") ?: obj.str("url"),
                        title = obj.str("title"),
                        employer = obj.str("company_name"),
                        location = obj.str("candidate_required_location"),
                        url = obj.str("url"),
                        description = obj.str("description"),
                        postedAt = obj.str("publication_date"),
                        employmentType = obj.str("job_type"),
                        remote = true,
                        salary = obj.str("salary"),
                        label = "Remotive",
                    )?.let(listings::add)
                }
            }
        }
        val arbeitnowUrl = runCatching { URL("https://www.arbeitnow.com/api/job-board-api") }.getOrNull()
        if (arbeitnowUrl != null && CvImportClient.isAllowedUrl(arbeitnowUrl, allowHttp = true)) {
            runCatching {
                val root = Json.parseToJsonElement(getText(arbeitnowUrl)).jsonObject
                (root["data"] as? JsonArray).orEmpty().take(100).forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    feedListing(
                        externalId = obj.str("slug") ?: obj.str("url"),
                        title = obj.str("title"),
                        employer = obj.str("company_name"),
                        location = obj.str("location"),
                        url = obj.str("url"),
                        description = obj.str("description"),
                        postedAt = obj.str("created_at"),
                        employmentType = (obj["job_types"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.content },
                        remote = (obj["remote"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false,
                        salary = null,
                        label = "Arbeitnow",
                    )?.let(listings::add)
                }
            }
        }
        if (listings.isEmpty()) {
            DiscoveryResult.Failure("Public feeds unavailable.")
        } else {
            DiscoveryResult.Success(listings.distinctBy { it.id })
        }
    }

    private fun getText(url: URL): String {
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 20_000
            useCaches = false
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "APPLYALLAI/0.3 public-feeds")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    private fun feedListing(
        externalId: String?,
        title: String?,
        employer: String?,
        location: String?,
        url: String?,
        description: String?,
        postedAt: String?,
        employmentType: String?,
        remote: Boolean,
        salary: String?,
        label: String,
    ): Listing? {
        val cleanTitle = title?.trim().orEmpty()
        val cleanUrl = url?.trim().orEmpty()
        if (cleanTitle.isEmpty() || cleanUrl.isEmpty()) return null
        val cleanLocation = location?.trim()?.takeIf { it.isNotEmpty() } ?: "Remote"
        val isRemote = remote || cleanLocation.contains("remote", ignoreCase = true)
        return Listing(
            id = "public-$label-${externalId ?: cleanUrl}",
            title = cleanTitle,
            employer = employer?.trim()?.takeIf { it.isNotEmpty() } ?: "Unspecified employer",
            location = cleanLocation,
            remote = isRemote,
            workMode = if (isRemote) "remote" else "unknown",
            employmentType = displayEmploymentType(employmentType),
            salaryMin = null,
            salaryMax = null,
            description = description?.let { stripHtml(it) } ?: "$cleanTitle · $label",
            skills = emptyList(),
            postedHoursAgo = hoursSince(postedAt) ?: 24.0,
            postedAt = postedAt,
            sourceTier = 1,
            sourceLabel = "$label · public feed",
            applyUrl = cleanUrl,
            trust = TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = ListingAuthenticity.CORROBORATED_BOARD,
                activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
                evidence = listOf("Public $label feed (no login required)"),
            ),
        )
    }

    internal fun parseSearchListing(obj: JsonObject): Listing? {
        val title = obj.str("title") ?: return null
        val url = obj.str("job_url") ?: return null
        val source = obj.str("source") ?: "catalog"
        val company = obj.str("company") ?: "Unspecified employer"
        val location = obj.str("location_text") ?: "Unspecified"
        val workMode = normalizeWorkMode(obj.str("work_mode"), location)
        val direct = source.startsWith("ats_") || source == "schema_jsonld"
        val description = obj.str("description") ?: "$title at $company"
        val reasons = (obj["match_reasons"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            .orEmpty()
        return Listing(
            id = obj.str("id") ?: obj.str("canonical_url") ?: url,
            title = title,
            employer = company,
            location = location,
            remote = workMode == "remote" || location.contains("remote", ignoreCase = true),
            workMode = workMode,
            employmentType = displayEmploymentType(obj.str("employment_type")),
            salaryMin = obj.num("salary_min")?.toInt(),
            salaryMax = obj.num("salary_max")?.toInt(),
            salaryCurrency = obj.str("salary_currency")?.uppercase(),
            description = description,
            skills = (obj["skills"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                .orEmpty(),
            postedHoursAgo = hoursSince(obj.str("posted_at")) ?: 24.0,
            postedAt = obj.str("posted_at"),
            closingAt = obj.str("closing_at") ?: obj.str("expires_at"),
            // Canonical contract fields; absent values stay neutral (never positive).
            sponsorship = SponsorshipState.fromWire(obj.str("sponsorship")),
            sponsorLicence = SponsorLicence.fromWire(obj.str("sponsor_licence")),
            remoteScope = RemoteScope.fromWire(obj.str("remote_scope")),
            remoteCountries = (obj["remote_countries"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                ?.map { it.trim().uppercase() }
                ?.filter { it.isNotBlank() }
                .orEmpty(),
            remoteRegion = obj.str("remote_region")?.trim()?.takeIf { it.isNotEmpty() },
            eligibility = EligibilityState.fromWire(obj.str("eligibility")),
            eligibilityEvidence = (obj["eligibility_evidence"] as? JsonArray)
                ?.mapNotNull { item ->
                    val evidence = item as? JsonObject
                    evidence?.str("source")?.let { source ->
                        val quote = evidence.str("quote")
                        val where = evidence.str("location")
                        when {
                            quote != null && where != null -> "$source · $where: \"$quote\""
                            quote != null -> "$source: \"$quote\""
                            else -> evidence.str("observed_at")?.let { "$source ($it)" } ?: source
                        }
                    }
                }
                .orEmpty(),
            eligibilityBlockers = (obj["eligibility_blockers"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                .orEmpty(),
            firstSeenAt = obj.str("first_seen_at"),
            lastVerifiedAt = obj.str("last_verified_at"),
            sourceTier = if (direct) 1 else 2,
            sourceLabel = source,
            applyUrl = url,
            trust = TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = if (direct) ListingAuthenticity.OFFICIAL_DIRECT else ListingAuthenticity.PLAUSIBLE,
                activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
                evidence = buildList {
                    add("Indexed from $source")
                    reasons.take(3).forEach { add(it) }
                },
            ),
        )
    }

    /** Normalize a backend work-mode string to `remote`/`hybrid`/`onsite`/`unknown`. */
    private fun normalizeWorkMode(value: String?, location: String?): String = when (value?.trim()?.lowercase()) {
        "remote" -> "remote"
        "hybrid" -> "hybrid"
        "onsite", "on-site", "office" -> "onsite"
        else -> when {
            location.orEmpty().contains("remote", ignoreCase = true) -> "remote"
            else -> "unknown"
        }
    }

    private fun displayEmploymentType(value: String?): String = when (value?.lowercase()) {
        "full-time" -> "Full-Time"
        "part-time" -> "Part-Time"
        "contract" -> "Contract"
        "fractional" -> "Fractional"
        "internship" -> "Internship"
        else -> "Full-Time"
    }

    private fun hoursSince(value: String?): Double? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val instant = runCatching { Instant.parse(text) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
            ?: runCatching { LocalDate.parse(text).atStartOfDay().toInstant(ZoneOffset.UTC) }.getOrNull()
            ?: return null
        return ((System.currentTimeMillis() - instant.toEpochMilli()) / 3_600_000.0).coerceAtLeast(0.0)
    }

    /**
     * Structure-preserving HTML-to-text for the on-device feed fallback: keeps
     * headings, paragraph breaks and bullets so the Job Deep Dive can render
     * sections instead of one flattened sentence.
     */
    private fun stripHtml(value: String): String =
        value.replace(Regex("(?is)<(script|style|head|noscript|template|svg)\\b[^>]*>.*?</\\1\\s*>"), " ")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)<li[^>]*>"), "\n• ")
            .replace(Regex("(?i)</(p|div|li|ul|ol|h[1-6]|tr|section|article|blockquote)>"), "\n\n")
            .replace(Regex("(?i)<h[1-6][^>]*>"), "\n\n## ")
            .replace(Regex("(?s)<[^>]+>"), "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("\\r\\n?"), "\n")
            .lines()
            .joinToString("\n") { line ->
                line.replace(Regex("[\\t\\u00a0\\u200b]+"), " ")
                    .replace(Regex(" {2,}"), " ")
                    .trimEnd()
            }
            .replace(Regex("•\\s*\\n+"), "• ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()

    private fun JsonObject.num(key: String): Double? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.content.toDoubleOrNull()
    }

    private fun parseListing(obj: JsonObject, connector: String, board: String): Listing? {
        val extId = obj.str("external_id") ?: return null
        val title = obj.str("title") ?: return null
        val url = obj.str("url") ?: return null
        val location = obj.str("location") ?: "Unspecified"
        val isRemote = location.contains("remote", ignoreCase = true)
        val employer = obj.str("employer") ?: obj.str("company") ?: board.replaceFirstChar { it.uppercase() }
        val description = obj.str("description") ?: "$title at $employer ($location)"
        val employmentType = displayEmploymentType(obj.str("employment_type"))
        val sourceUrl = obj.str("source_url") ?: url
        val skills = (obj["skills"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            .orEmpty()
        return Listing(
            id = "live-$connector-$board-$extId",
            title = title,
            employer = employer,
            location = location,
            remote = isRemote,
            workMode = if (isRemote) "remote" else "unknown",
            employmentType = employmentType,
            salaryMin = obj.num("salary_min")?.toInt(),
            salaryMax = obj.num("salary_max")?.toInt(),
            salaryCurrency = obj.str("salary_currency")?.uppercase(),
            description = description,
            skills = skills,
            postedHoursAgo = 1.0,
            sourceTier = 1,
            sourceLabel = "$connector · $board",
            applyUrl = sourceUrl,
            trust = TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = ListingAuthenticity.OFFICIAL_DIRECT,
                activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
                evidence = listOf("Scanned live from $connector ($board)"),
            ),
        )
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotBlank() }

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.let { primitive ->
            if (primitive.isString) {
                when (primitive.content.trim().lowercase()) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> null
                }
            } else {
                primitive.content.trim().toBooleanStrictOrNull()
            }
        }
}
