package com.jobradar.core.jobs

/**
 * Common contract for upstream sources. Implementations must honour conditional
 * GET semantics (ETag / Last-Modified) and treat 304 Not Modified as "no change".
 */
interface JobSource {
    val name: String
    fun fetch(etag: String? = null, lastModified: String? = null): JobSourceResult
}

data class JobSourceResult(
    val jobs: List<UnifiedJob> = emptyList(),
    val etag: String? = null,
    val lastModified: String? = null,
    val notModified: Boolean = false,
    val statusCode: Int = 200,
)
