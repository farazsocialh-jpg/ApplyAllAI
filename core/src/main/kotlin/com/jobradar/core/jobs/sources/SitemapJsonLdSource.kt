package com.jobradar.core.jobs.sources

import com.jobradar.core.jobs.JobSource
import com.jobradar.core.jobs.JobSourceResult
import com.jobradar.core.jobs.UnifiedJob

class SitemapJsonLdSource(val slug: String = "") : JobSource {
    override val name: String = "sitemapjsonld"
    override fun fetch(etag: String?, lastModified: String?): JobSourceResult = JobSourceResult()
}
