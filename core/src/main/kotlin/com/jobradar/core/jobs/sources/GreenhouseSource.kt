package com.jobradar.core.jobs.sources

import com.jobradar.core.jobs.JobSource
import com.jobradar.core.jobs.JobSourceResult
import com.jobradar.core.jobs.UnifiedJob

class GreenhouseSource(val slug: String) : JobSource {
    override val name: String = "greenhouse"
    override fun fetch(etag: String?, lastModified: String?): JobSourceResult = JobSourceResult()
    fun endpoint(): String = "https://boards-api.greenhouse.io/v1/boards/$slug/jobs?content=true"
}
