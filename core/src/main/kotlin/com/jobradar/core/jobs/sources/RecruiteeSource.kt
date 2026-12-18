package com.jobradar.core.jobs.sources

import com.jobradar.core.jobs.JobSource
import com.jobradar.core.jobs.JobSourceResult
import com.jobradar.core.jobs.UnifiedJob

class RecruiteeSource(val slug: String = "") : JobSource {
    override val name: String = "recruitee"
    override fun fetch(etag: String?, lastModified: String?): JobSourceResult = JobSourceResult()
}
