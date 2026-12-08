package com.jobradar.core.jobs.sources

import com.jobradar.core.jobs.JobSource
import com.jobradar.core.jobs.JobSourceResult
import com.jobradar.core.jobs.UnifiedJob

class BackendFeedSource(val slug: String = "") : JobSource {
    override val name: String = "backendfeed"
    override fun fetch(etag: String?, lastModified: String?): JobSourceResult = JobSourceResult()
}
