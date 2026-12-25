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
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream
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
    ) : DiscoveryResult
    data class Failure(val error: String) : DiscoveryResult
}

/**
 * Client-side discovery: the Hugging Face dataset CDN (`Ferax12/applyallai-jobs`)
 * gzipped edge shards plus the zero-key Remotive/Arbeitnow public feeds.
 *
 * There is no backend: no /api/… endpoint, no auth token and no server URL.
 */
object DiscoveryClient {

    private data class CachedShard(val listings: List<Listing>, val total: Int, val fetchedAt: Long)
    private val shardCacheLock = Any()
    private val shardCache = LinkedHashMap<Triple<String, String, Int>, CachedShard>(16, 0.75f, true)

    private fun cacheShard(key: Triple<String, String, Int>, listings: List<Listing>, total: Int) {
        synchronized(shardCacheLock) {
            shardCache[key] = CachedShard(listings, total, System.currentTimeMillis())
            val now = System.currentTimeMillis()
            val it = shardCache.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (now - e.value.fetchedAt > 10 * 60 * 1000L) it.remove()
            }
            while (shardCache.size > 12) {
                val first = shardCache.entries.firstOrNull() ?: break
                shardCache.remove(first.key)
            }
        }
    }

    private fun isHttps(url: URL): Boolean = url.protocol == "https" && url.host.isNotBlank()

    sealed interface EdgeShardResult {
        data class Updated(
            val listings: List<Listing>,
            val total: Int = listings.size,
            /** When these rows were last confirmed fresh, in epoch millis. */
            val fetchedAtMillis: Long = System.currentTimeMillis(),
        ) : EdgeShardResult
        data object NotModified : EdgeShardResult
        data class Failure(val error: String) : EdgeShardResult
    }

    private fun regionForCountry(cc: String): String? = when (cc.uppercase()) {
        "PK", "IN", "BD", "LK", "NP", "SG", "MY", "PH", "ID", "VN", "TH", "AU", "NZ", "JP", "KR" -> "apac"
        "AE", "SA", "QA", "KW", "BH", "OM", "EG", "JO", "LB", "MA", "TN", "TR" -> "mena"
        "NG", "KE", "ZA", "GH", "RW", "UG", "ET", "TZ", "MU", "SN" -> "africa_remote"
        "BR", "MX", "CO", "AR", "CL", "PE", "CR", "PA", "EC", "UY" -> "americas"
        "GB", "IE", "FR", "DE", "ES", "IT", "PT", "NL", "BE", "CH", "AT", "SE", "NO", "DK", "FI", "PL", "CZ", "RO", "GR", "HU" -> "europe"
        else -> null
    }

    val REGION_COUNTRIES: Map<String, List<String>> = mapOf(
        "apac" to listOf("PK", "IN", "BD", "LK", "NP", "SG", "MY", "PH", "ID", "VN", "TH", "AU", "NZ", "JP", "KR"),
        "mena" to listOf("AE", "SA", "QA", "KW", "BH", "OM", "EG", "JO", "LB", "MA", "TN", "TR"),
        "africa_remote" to listOf("NG", "KE", "ZA", "GH", "RW", "UG", "ET", "TZ", "MU", "SN"),
        "americas" to listOf("BR", "MX", "CO", "AR", "CL", "PE", "CR", "PA", "EC", "UY"),
        "europe" to listOf("GB", "IE", "FR", "DE", "ES", "IT", "PT", "NL", "BE", "CH", "AT", "SE", "NO", "DK", "FI", "PL", "CZ", "RO", "GR", "HU"),
    )

    private fun regionCodesForSlug(slug: String?): List<String> =
        REGION_COUNTRIES[slug.orEmpty()].orEmpty()

    val COUNTRY_NAMES: Map<String, String> = mapOf(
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

    /** Canonical country catalog derived from the existing alias map. */
    val COUNTRY_CATALOG: List<GeoCountry> by lazy {
        COUNTRY_NAMES.entries
            .groupBy { it.value }
            .map { (code, entries) ->
                val alias = entries.maxByOrNull { it.key.length }?.key.orEmpty()
                val name = alias.split(' ').joinToString(" ") { part ->
                    part.replaceFirstChar { ch -> ch.uppercase() }
                }
                GeoCountry(code, name.ifBlank { code })
            }
            .sortedBy { it.name }
    }

    /** Canonical major cities per country (single source of truth for the dropdown). */
    val MAJOR_CITIES: Map<String, List<String>> = mapOf(
        "QA" to listOf("Doha", "Al Wakrah", "Lusail"),
        "AE" to listOf("Dubai", "Abu Dhabi", "Sharjah"),
        "SA" to listOf("Riyadh", "Jeddah"),
        "BH" to listOf("Manama"),
        "KW" to listOf("Kuwait City"),
        "OM" to listOf("Muscat"),
        "PK" to listOf("Islamabad", "Rawalpindi", "Lahore", "Karachi"),
        "IN" to listOf("Bangalore", "Mumbai", "Delhi"),
        "GB" to listOf("London", "Manchester"),
        "DE" to listOf("Berlin", "Munich", "Frankfurt"),
        "NL" to listOf("Amsterdam"),
        "FR" to listOf("Paris"),
        "IE" to listOf("Dublin"),
        "US" to listOf("New York", "San Francisco"),
        "CA" to listOf("Toronto"),
        "SG" to listOf("Singapore"),
        "AU" to listOf("Sydney"),
    )

    private val CITY_TO_COUNTRY: Map<String, Pair<String, String>> by lazy {
        MAJOR_CITIES.flatMap { (code, cities) ->
            cities.map { city -> normalizeKey(city) to (code to city) }
        }.toMap()
    }

    private fun normalizeKey(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun countryName(code: String): String =
        COUNTRY_CATALOG.firstOrNull { it.code == code }?.name ?: code

    /** Type-to-open search: empty query returns no suggestions. */
    fun searchLocations(query: String, limit: Int = 8): List<LocationSuggestion> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val nq = normalizeKey(q)
        val cap = limit.coerceIn(1, 8)
        val countryMatches = COUNTRY_CATALOG.mapNotNull { country ->
            val name = country.name
            if (normalizeKey(name).contains(nq) || country.code.lowercase().contains(nq)) {
                LocationSuggestion("country", country.code, name, country.code, name)
            } else null
        }
        val cityMatches = MAJOR_CITIES.flatMap { (code, cities) ->
            val cname = countryName(code)
            cities.mapNotNull { city ->
                if (normalizeKey(city).contains(nq)) {
                    LocationSuggestion("city", city, city, code, cname)
                } else null
            }
        }
        val ranked = (countryMatches + cityMatches).sortedWith(
            compareBy<LocationSuggestion> { if (normalizeKey(it.name).startsWith(nq)) 0 else 1 }
                .thenBy { it.name }
        )
        return ranked.distinctBy { it.type + it.code + it.countryCode }.take(cap)
    }

    /** Aliases for callers using different names. */
    fun searchGeo(query: String, limit: Int = 8): List<LocationSuggestion> = searchLocations(query, limit)
    fun locationSearch(query: String, limit: Int = 8): List<LocationSuggestion> = searchLocations(query, limit)
    fun autocompleteLocations(query: String, limit: Int = 8): List<LocationSuggestion> = searchLocations(query, limit)
    fun locationSuggestions(query: String, limit: Int = 8): List<LocationSuggestion> = searchLocations(query, limit)

    /** Match a raw CV location string to canonical countries/cities. */
    fun matchRawLocation(raw: String): LocationSelection {
        val text = raw.trim()
        if (text.isEmpty()) return LocationSelection()
        val countries = linkedSetOf<String>()
        val cities = linkedSetOf<String>()
        val parts = text.split(',', ';', '/', '|', '·', '\n').map { it.trim() }.filter { it.isNotBlank() }
        val toMatch = if (parts.size > 1) parts else listOf(text)
        toMatch.forEach { part ->
            val n = normalizeKey(part)
            val cityHit = CITY_TO_COUNTRY[n]
                ?: CITY_TO_COUNTRY.entries.firstOrNull { (key, _) -> key.isNotBlank() && (n == key || n.contains(key)) }?.value
            if (cityHit != null) {
                cities += cityHit.second
                countries += cityHit.first
                return@forEach
            }
            val code = normalizeCountryCode(part)
                ?: residenceCountryFromLocation(part)
            if (code != null) countries += code.uppercase()
            else {
                // Try alias words inside the part.
                COUNTRY_NAMES.entries
                    .filter { it.key.length >= 3 }
                    .firstOrNull { (name, _) -> Regex("(?<![a-z])" + Regex.escape(name) + "(?![a-z])").containsMatchIn(part.lowercase()) }
                    ?.value?.let { countries += it.uppercase() }
            }
        }
        // Whole-string fallback for ISO aliases like "QA".
        if (countries.isEmpty() && cities.isEmpty()) {
            val code = normalizeCountryCode(text) ?: residenceCountryFromLocation(text)
            if (code != null) countries += code.uppercase()
        }
        return LocationSelection(
            selectedCountries = countries.toList(),
            selectedCities = cities.toList(),
            includeGlobalRemote = text.contains("remote", ignoreCase = true) && text.contains("global", ignoreCase = true),
        )
    }

    /** Alias used by some callers/tests. */
    fun matchLocation(raw: String): LocationSelection = matchRawLocation(raw)
    fun canonicalLocation(raw: String): LocationSelection = matchRawLocation(raw)
    fun parseLocation(raw: String): LocationSelection = matchRawLocation(raw)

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
        val scope = when {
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
        val shardPage = page.coerceAtLeast(0)

        // In-memory cache (TTL 10 min, max 12 shards).
        val cacheKey = Triple(scope, category, shardPage)
        synchronized(shardCacheLock) {
            val entry = shardCache[cacheKey]
            if (entry != null && System.currentTimeMillis() - entry.fetchedAt < 10 * 60 * 1000L) {
                return@withContext EdgeShardResult.Updated(entry.listings, entry.total, entry.fetchedAt)
            }
        }

        val pageFile = if (shardPage <= 0) "$category.json.gz" else "${category}_p${shardPage}.json.gz"
        val urlStr = "https://huggingface.co/datasets/Ferax12/applyallai-jobs/resolve/main/shards/$scope/$pageFile"
        val url = runCatching { URL(urlStr) }.getOrNull()
            ?: return@withContext EdgeShardResult.Failure("Invalid shard URL.")

        val shardDir = cacheDir?.let { java.io.File(it, "edge_shards").apply { mkdirs() } }
        val key = urlStr.hashCode().toString()
        val etagKey = "edge_etag_$key"
        val cacheFile = ShardStorage.shardFile(shardDir, key)
        val savedEtag = if (cacheFile?.exists() == true) preferences.getString(etagKey, null) else null

        var connection: HttpURLConnection? = null
        try {
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 edge-shard")
                if (!savedEtag.isNullOrBlank()) setRequestProperty("If-None-Match", savedEtag)
            }
            val code = connection.responseCode
            if (code == 404) {
                cacheShard(cacheKey, emptyList(), 0)
                return@withContext EdgeShardResult.Updated(emptyList(), 0)
            }
            if (code == 304 && cacheFile != null) {
                val bytes = ShardStorage.readVerified(cacheFile)
                if (bytes != null) {
                    val (listings, total) = parseGzipShard(bytes)
                    cacheShard(cacheKey, listings, total)
                    return@withContext EdgeShardResult.Updated(listings, total)
                }
            }
            if (code !in 200..299) {
                return@withContext EdgeShardResult.Failure("Shard fetch failed (HTTP $code).")
            }
            val gzBytes = connection.inputStream.use { it.readBytes() }
            val (listings, total) = parseGzipShard(gzBytes)
            cacheFile?.let { ShardStorage.save(it, gzBytes) }
            connection.getHeaderField("ETag")?.let { etag ->
                preferences.edit().putString(etagKey, etag).apply()
            }
            cacheShard(cacheKey, listings, total)
            return@withContext EdgeShardResult.Updated(listings, total)
        } catch (e: Exception) {
            return@withContext EdgeShardResult.Failure(e.message ?: "Could not fetch shard.")
        } finally {
            connection?.disconnect()
        }
    }

    internal fun parseExploreListing(obj: JsonObject): Listing? {
        val title = obj.str("title") ?: return null
        val applyUrl = obj.str("apply_url")
            ?: obj.str("job_url")
            ?: obj.str("url")
            ?: return null
        val company = obj.str("company") ?: "Company"
        val location = obj.str("location")
            ?: obj.str("location_text")
            ?: obj.str("country")
            ?: "Remote"
        val rowCountry = obj.str("country")?.uppercase().orEmpty()
        val postedAt = obj.str("posted_at")
        val remoteFlag = obj.bool("remote") ?: location.contains("remote", ignoreCase = true)
        val workMode = if (remoteFlag) "remote" else "unknown"
        val skills = when (val st = obj["skills_tags"]) {
            is JsonArray -> st.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            is JsonPrimitive -> st.content.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            else -> emptyList()
        }
        val (scope, remoteCountries) = if (workMode == "remote") {
            scopeForRemoteRow(
                rowCountry,
                location,
                RemoteScope.fromWire(obj.str("remote_scope")),
            )
        } else {
            RemoteScope.UNCLEAR to emptyList()
        }
        val sourceName = deriveSourceName(applyUrl, obj.str("source_name"))
        return Listing(
            id = obj.str("job_id") ?: obj.str("id") ?: applyUrl,
            title = title,
            employer = company,
            location = location,
            remote = workMode == "remote",
            workMode = workMode,
            employmentType = "Full-Time",
            salaryMin = obj.num("salary_min")?.toInt()?.takeIf { it > 0 },
            salaryMax = obj.num("salary_max")?.toInt()?.takeIf { it > 0 },
            description = "$title at $company",
            skills = skills,
            postedHoursAgo = hoursSince(postedAt) ?: 24.0,
            sourceTier = 2,
            sourceLabel = sourceName,
            sourceName = sourceName,
            applyUrl = applyUrl,
            trust = TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = ListingAuthenticity.PLAUSIBLE,
                activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
                evidence = listOf("Explore via Hugging Face catalog"),
            ),
            postedAt = postedAt,
            closingAt = obj.str("closing_date") ?: obj.str("closing_at"),
            remoteScope = scope,
            remoteCountries = remoteCountries,
        )
    }

    internal fun parseGzipShard(gzBytes: ByteArray): Pair<List<Listing>, Int> {
        val body = GZIPInputStream(gzBytes.inputStream()).use { gz ->
            String(gz.readBytes(), Charsets.UTF_8)
        }
        val root = Json.parseToJsonElement(body).jsonObject
        val items = (root["listings"] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let(::parseSearchListing)
        }
        val uniqueItems = items.distinctBy { it.id }
        val total = (root["total"] as? JsonPrimitive)?.content?.toIntOrNull() ?: uniqueItems.size
        return uniqueItems to total
    }

    /**
     * Local geographic suggestions. The former backend country service was
     * removed, so filters use the codes already published in the dataset.
     */
    suspend fun fetchCountries(
        preferences: SharedPreferences,
        query: String = "",
        allowHttp: Boolean,
    ): List<GeoCountry> = COUNTRY_NAMES.entries
        .map { (name, code) -> GeoCountry(code, name.replaceFirstChar { it.uppercase() }) }
        .distinctBy { it.code }
        .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }

    /**
     * City suggestions derived from the country shard itself: the first part of
     * each listing location. No city list is hardcoded and no service is called.
     */
    suspend fun fetchCities(
        preferences: SharedPreferences,
        country: String,
        query: String = "",
        allowHttp: Boolean,
        cacheDir: java.io.File? = null,
    ): List<GeoCity> {
        val code = country.trim().uppercase()
        if (code.isEmpty()) return emptyList()
        val shard = fetchEdgeShard(
            preferences = preferences,
            country = code,
            roleText = "",
            allJobs = true,
            cacheDir = cacheDir,
        )
        val listings = (shard as? EdgeShardResult.Updated)?.listings.orEmpty()
        return citiesFromListings(listings, code, query)
    }

    /** Turn listing locations into unique, sorted city names for one country. */
    internal fun citiesFromListings(
        listings: List<Listing>,
        countryCode: String,
        query: String = "",
    ): List<GeoCity> {
        val code = countryCode.trim().uppercase()
        if (code.isEmpty()) return emptyList()
        val countryName = COUNTRY_NAMES.entries
            .firstOrNull { it.value == code }?.key
            ?.replaceFirstChar { it.uppercase() }
            ?: code
        val excluded = COUNTRY_NAMES.entries.filter { it.value == code }.map { it.key } + code
        return listings
            .mapNotNull { cityFromLocation(it.location, excluded) }
            .distinctBy { it.lowercase() }
            .sorted()
            .filter { query.isBlank() || it.contains(query.trim(), ignoreCase = true) }
            .map { GeoCity(it, code, countryName) }
    }

    private fun cityFromLocation(location: String?, excluded: List<String>): String? {
        val text = location?.trim().orEmpty()
        if (text.isEmpty()) return null
        val first = text.split(',', '|', '/', '·')[0].trim()
        if (first.isEmpty() || first.length > 40) return null
        if (!first.first().isLetter()) return null
        val lower = first.lowercase()
        if (lower in NON_CITY_VALUES) return null
        if (excluded.any { first.equals(it, ignoreCase = true) }) return null
        return first
    }

    private val NON_CITY_VALUES = setOf(
        "remote", "remote only", "anywhere", "worldwide", "global", "global remote",
        "unknown", "unspecified", "multiple locations", "various", "n/a", "-",
    )

    private val GCC_COUNTRY_CODES = setOf("QA", "AE", "SA", "KW", "BH", "OM")
    private val GCC_REMOTE_TERMS = listOf(
        "qatar", "doha", "united arab emirates", "uae", "dubai", "abu dhabi",
        "saudi", "ksa", "riyadh", "jeddah", "kuwait", "bahrain", "oman", "muscat",
        "gcc", "middle east", "mena",
    )

    /**
     * On-device LinkedIn Guest job search. This uses the phone IP only and
     * never uploads or republishes anything to Hugging Face.
     */
    suspend fun fetchLinkedInGuestJobs(
        country: String?,
        roleText: String,
        limit: Int = 25,
    ): List<Listing> = withContext(Dispatchers.IO) {
        val code = normalizeCountryCode(country) ?: return@withContext emptyList()
        val locationName = COUNTRY_NAMES.entries
            .filter { it.value == code && it.key.length >= 3 }
            .maxByOrNull { it.key.length }?.key
            ?: code
        val keywords = roleText.trim().ifBlank { "jobs" }
        val urlStr = "https://www.linkedin.com/jobs-guest/jobs/api/seeMoreJobPostings/search" +
            "?keywords=" + URLEncoder.encode(keywords, "UTF-8") +
            "&location=" + URLEncoder.encode(locationName, "UTF-8") +
            "&start=0"
        supervisorScope {
            val deferred = async {
                runCatching {
                    val url = URL(urlStr)
                    if (!isHttps(url)) return@runCatching emptyList()
                    withTimeoutOrNull(8_000L) {
                        val html = fetchGuestHtml(url)
                        parseLinkedInGuestHtml(html, locationName)
                    } ?: emptyList()
                }.getOrDefault(emptyList())
            }
            deferred.await().take(limit.coerceAtLeast(1))
        }
    }

    /** Parse LinkedIn Guest search HTML cards into the shared Listing model. */
    internal fun parseLinkedInGuestHtml(html: String, fallbackLocation: String = ""): List<Listing> {
        if (html.isBlank()) return emptyList()
        val results = mutableListOf<Listing>()
        val titleRe = Regex("""<h3[^>]*base-search-card__title[^>]*>(.*?)</h3>""", RegexOption.DOT_MATCHES_ALL)
        val companyRe = Regex("""<h4[^>]*base-search-card__subtitle[^>]*>(.*?)</h4>""", RegexOption.DOT_MATCHES_ALL)
        val locationRe = Regex("""job-search-card__location[^>]*>(.*?)</span>""", RegexOption.DOT_MATCHES_ALL)
        val linkRe = Regex("""base-card__full-link[^>]*href="([^"]+)"""", RegexOption.DOT_MATCHES_ALL)
        val timeRe = Regex("""<time[^>]*datetime="([^"]+)"""", RegexOption.DOT_MATCHES_ALL)
        for (block in html.split("data-entity-urn=\"urn:li:jobPosting:").drop(1)) {
            val id = block.substringBefore('"').trim()
            val segment = block.substringBefore("</li>")
            val rawLink = linkRe.find(segment)?.groupValues?.get(1)
                ?: Regex("""href="([^"]*linkedin\.com/jobs/view/[^"]+)"""").find(segment)?.groupValues?.get(1)
                ?: continue
            val applyUrl = rawLink.replace("&amp;", "&").trim()
            val title = linkedInText(titleRe.find(segment)?.groupValues?.get(1).orEmpty())
            if (title.isEmpty()) continue
            val company = linkedInText(companyRe.find(segment)?.groupValues?.get(1).orEmpty())
                .ifBlank { "Unspecified employer" }
            val location = linkedInText(locationRe.find(segment)?.groupValues?.get(1).orEmpty())
                .ifBlank { fallbackLocation }
            val postedAt = timeRe.find(segment)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
            val isRemote = location.contains("remote", ignoreCase = true)
            results += Listing(
                id = "linkedin-guest-$id",
                title = title,
                employer = company,
                location = location.ifBlank { "Remote" },
                remote = isRemote,
                workMode = if (isRemote) "remote" else "unknown",
                employmentType = "Full-Time",
                salaryMin = null,
                salaryMax = null,
                description = "$title at $company",
                skills = emptyList(),
                postedHoursAgo = hoursSince(postedAt) ?: 24.0,
                postedAt = postedAt,
                sourceTier = 2,
                sourceLabel = "linkedin_guest",
                sourceName = "LinkedIn",
                applyUrl = applyUrl,
                trust = TrustDraft(
                    employer = EmployerLegitimacy.PROBABLE,
                    listing = ListingAuthenticity.CORROBORATED_BOARD,
                    activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
                    evidence = listOf("LinkedIn guest job search (on-device, never republished)"),
                ),
            )
        }
        return results.distinctBy { it.id }
    }

    private fun linkedInText(raw: String): String =
        stripHtml(raw).replace(Regex("\\s+"), " ").trim()

    /**
     * Merge extra on-device rows with the HF shard, reusing the same URL and
     * employer|title fingerprint rules as RadarRanker.
     */
    internal fun mergeAndDedupListings(primary: List<Listing>, extra: List<Listing>): List<Listing> {
        val seenIds = mutableSetOf<String>()
        val seenUrls = mutableSetOf<String>()
        val seenFingerprints = mutableSetOf<String>()
        val out = mutableListOf<Listing>()
        for (listing in primary + extra) {
            if (listing.id in seenIds) continue
            val urlKey = RadarRanker.normalizeApplyUrl(listing.applyUrl)
            val fpKey = RadarRanker.fingerprint(listing)
            if (urlKey.isNotEmpty() && urlKey in seenUrls) continue
            if (fpKey in seenFingerprints) continue
            seenIds += listing.id
            if (urlKey.isNotEmpty()) seenUrls += urlKey
            seenFingerprints += fpKey
            out += listing
        }
        return out
    }

    /** True when a GLOBAL_REMOTE role targets the selected GCC country or region. */
    internal fun targetsGccRemote(listing: Listing, targetCountry: String): Boolean {
        val code = targetCountry.trim().uppercase()
        if (code !in GCC_COUNTRY_CODES) return false
        val countryName = COUNTRY_NAMES.entries
            .filter { it.value == code && it.key.length >= 3 }
            .maxByOrNull { it.key.length }?.key.orEmpty()
        val haystack = listOf(
            listing.location,
            listing.title,
            listing.description,
            listing.remoteCountries.joinToString(" "),
        ).joinToString(" ").lowercase()
        if (Regex("(?<![a-z])" + Regex.escape(code.lowercase()) + "(?![a-z])").containsMatchIn(haystack)) return true
        if (countryName.isNotEmpty() && haystack.contains(countryName)) return true
        return GCC_REMOTE_TERMS.any { haystack.contains(it) }
    }

    private fun fetchGuestHtml(url: URL): String {
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5_000
            readTimeout = 8_000
            useCaches = false
            instanceFollowRedirects = true
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36",
            )
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Shard fetch plus fail-soft on-device LinkedIn Guest merge, and optional
     * GCC-targeted GLOBAL_REMOTE rows when the user has remote enabled.
     */
    suspend fun fetchMergedShard(
        preferences: SharedPreferences,
        country: String?,
        roleText: String,
        allJobs: Boolean = false,
        cacheDir: java.io.File? = null,
        page: Int = 0,
        includeLinkedInGuest: Boolean = true,
        includeGccRemote: Boolean = false,
    ): EdgeShardResult = withContext(Dispatchers.IO) {
        supervisorScope {
            val shardDeferred = async {
                fetchEdgeShard(preferences, country, roleText, allJobs, cacheDir, page)
            }
            val guestDeferred = async {
                if (includeLinkedInGuest && page <= 0 && !country.isNullOrBlank()) {
                    runCatching { fetchLinkedInGuestJobs(country, roleText) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }
            val remoteDeferred = async {
                val code = normalizeCountryCode(country)
                if (includeGccRemote && page <= 0 && code in GCC_COUNTRY_CODES) {
                    when (val remoteShard = fetchEdgeShard(preferences, "GLOBAL_REMOTE", roleText, allJobs, cacheDir, page)) {
                        is EdgeShardResult.Updated -> remoteShard.listings.filter { targetsGccRemote(it, code!!) }
                        else -> emptyList()
                    }
                } else {
                    emptyList()
                }
            }
            val shard = shardDeferred.await()
            val guest = runCatching { guestDeferred.await() }.getOrDefault(emptyList())
            val remote = runCatching { remoteDeferred.await() }.getOrDefault(emptyList())
            val extras = mergeAndDedupListings(remote, guest)
            when (shard) {
                is EdgeShardResult.Updated -> {
                    val merged = mergeAndDedupListings(shard.listings, extras)
                    EdgeShardResult.Updated(merged, merged.size, shard.fetchedAtMillis)
                }
                is EdgeShardResult.Failure -> {
                    if (extras.isNotEmpty()) EdgeShardResult.Updated(extras, extras.size) else shard
                }
                else -> shard
            }
        }
    }

    /**
     * On-device fallback: the zero-key Remotive and Arbeitnow feeds, normalized
     * into the same Listing model.
     */
    suspend fun fetchPublicFeed(): DiscoveryResult = withContext(Dispatchers.IO) {
        val listings = mutableListOf<Listing>()
        val remotiveUrl = runCatching { URL("https://remotive.com/api/remote-jobs?limit=100") }.getOrNull()
        if (remotiveUrl != null && isHttps(remotiveUrl)) {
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
                        label = "Remotive",
                    )?.let(listings::add)
                }
            }
        }
        val arbeitnowUrl = runCatching { URL("https://www.arbeitnow.com/api/job-board-api") }.getOrNull()
        if (arbeitnowUrl != null && isHttps(arbeitnowUrl)) {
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
        val sourceName = deriveSourceName(url, obj.str("source_name") ?: source)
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
                    when (item) {
                        is JsonObject -> item.str("source")?.let { source ->
                            val quote = item.str("quote")
                            val where = item.str("location")
                            when {
                                quote != null && where != null -> "$source · $where: \"$quote\""
                                quote != null -> "$source: \"$quote\""
                                else -> item.str("observed_at")?.let { "$source ($it)" } ?: source
                            }
                        }
                        is JsonPrimitive -> item.takeIf { it.isString }?.content
                        else -> null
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
            sourceName = sourceName,
            parseStatus = obj.str("parse_status") ?: "unparsed",
            parseConfidence = obj.num("parse_confidence") ?: 0.0,
            parserEnginesRun = when (val engines = obj["parser_engines_run"]) {
                is JsonArray -> engines.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                is JsonPrimitive -> engines.content.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                else -> emptyList()
            },
            minYearsExp = obj.num("min_years_exp")?.toInt(),
            visaSponsorship = obj.str("visa_sponsorship") ?: "unknown",
            requiredSkills = obj.strList("required_skills_json").ifEmpty { obj.strList("required_skills") },
            preferredSkills = obj.strList("preferred_skills_json"),
            domainTags = obj.strList("domain_tags_json"),
            freshnessDays = obj.num("freshness_days")?.toInt() ?: 0,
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

    /** User-facing source name derived from the apply URL. Never expose huggingface. */
    internal fun deriveSourceName(url: String?, fallback: String? = null): String {
        val host = runCatching { java.net.URI(url?.trim().orEmpty()).host }.getOrNull()
            ?.lowercase()
            .orEmpty()
        val hostLabels = listOf(
            "greenhouse.io" to "Greenhouse",
            "greenhouse.com" to "Greenhouse",
            "lever.co" to "Lever",
            "myworkdayjobs.com" to "Workday",
            "workday.com" to "Workday",
            "ashbyhq.com" to "Ashby",
            "smartrecruiters.com" to "SmartRecruiters",
            "icims.com" to "iCIMS",
            "taleo.net" to "Taleo",
            "bamboohr.com" to "BambooHR",
            "linkedin.com" to "LinkedIn",
            "indeed.com" to "Indeed",
            "jobvite.com" to "Jobvite",
            "teamtailor.com" to "Teamtailor",
            "recruitee.com" to "Recruitee",
            "personio.de" to "Personio",
            "personio.com" to "Personio",
            "workable.com" to "Workable",
            "breezy.hr" to "Breezy HR",
        )
        hostLabels.firstOrNull { (domain, _) ->
            host == domain || host.endsWith(".$domain")
        }?.let { return it.second }
        val existing = fallback?.trim().orEmpty()
        val existingLower = existing.lowercase()
        if (existing.isNotEmpty() &&
            "huggingface" !in existingLower &&
            existingLower != "hf_catalog" &&
            existingLower !in setOf("source", "catalog", "unknown", "schema_jsonld")
        ) {
            return existing
        }
        if (host.isNotEmpty()) {
            val parts = host.split('.').filter {
                it.isNotEmpty() && it !in setOf("www", "jobs", "job", "careers", "apply")
            }
            if (parts.isNotEmpty()) {
                val name = if (parts.size >= 2) parts[parts.size - 2] else parts[0]
                return name.replace('-', ' ').split(' ')
                    .joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
            }
        }
        return "Direct employer"
    }

    private fun normalizeWorkMode(value: String?, location: String?): String = when (value?.trim()?.lowercase()) {
        "remote" -> "remote"
        "hybrid" -> "hybrid"
        "onsite", "on-site", "on_site", "office" -> "onsite"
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

    private fun JsonObject.strList(key: String): List<String> = when (val el = this[key]) {
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
        is JsonPrimitive -> {
            val raw = el.content.trim()
            if (raw.startsWith("[")) {
                runCatching {
                    (Json.parseToJsonElement(raw) as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                        .orEmpty()
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        }
        else -> emptyList()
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
