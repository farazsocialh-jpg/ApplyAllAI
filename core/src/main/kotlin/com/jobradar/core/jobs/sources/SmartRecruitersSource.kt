package com.jobradar.core.jobs.sources

import com.jobradar.core.jobs.JobSource
import com.jobradar.core.jobs.JobSourceResult
import com.jobradar.core.jobs.UnifiedJob

class SmartRecruitersSource(val slug: String = "") : JobSource {
    override val name: String = "smartrecruiters"
    override fun fetch(etag: String?, lastModified: String?): JobSourceResult = JobSourceResult()
}
