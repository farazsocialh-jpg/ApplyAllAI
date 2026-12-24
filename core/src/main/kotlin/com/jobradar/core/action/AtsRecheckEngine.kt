package com.jobradar.core.action

import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.match.MatchEngine
import com.jobradar.core.match.MatchResult
import com.jobradar.core.match.SkillTaxonomy

/**
 * Target posting facts for the ATS Fix-and-Recheck loop. The same fields feed
 * [MatchEngine] from the Jobs Hub, so the two screens can never disagree.
 */
data class AtsTarget(
    val requiredSkills: List<String>,
    val preferredSkills: List<String> = emptyList(),
    val domainTags: List<String> = emptyList(),
    val minYearsExp: Int? = null,
    val cvYearsExp: Int? = null,
    val cvDomains: List<String> = emptyList(),
    val jobDescription: String = "",
    val parseStatus: String? = "parsed",
    val eligibility: EligibilityState = EligibilityState.UNCLEAR,
    /** Target job title used by the Role & Experience Fit check. */
    val jobTitle: String = "",
)

/**
 * Local re-scoring for the ATS Check tab. Resume text is turned into CV skills
 * with the existing skill taxonomy and scored by the existing [MatchEngine].
 * No network call is made.
 */
object AtsRecheckEngine {

    fun score(target: AtsTarget, resumeText: String): MatchResult = MatchEngine.match(
        parseStatus = target.parseStatus,
        requiredSkills = target.requiredSkills,
        preferredSkills = target.preferredSkills,
        domainTags = target.domainTags,
        minYearsExp = target.minYearsExp,
        cvSkills = SkillTaxonomy.recognised(resumeText),
        cvYearsExp = target.cvYearsExp,
        cvDomains = target.cvDomains,
        eligibility = target.eligibility,
    )

    /**
     * Score the baseline and the edited resume, then rebuild the fix list
     * against the current result so closed gaps drop off immediately.
     */
    fun recheck(
        target: AtsTarget,
        baselineResumeText: String,
        editedResumeText: String,
        appliedFixIds: Set<String> = emptySet(),
    ): AtsRecheckState {
        val baseline = score(target, baselineResumeText)
        val current = score(target, editedResumeText)
        val fixes = AtsFixGenerator.generate(
            result = current,
            resumeText = editedResumeText,
            jobDescription = target.jobDescription,
            appliedIds = appliedFixIds,
        )
        val baselineAudit = AtsAuditEngine.audit(target, baselineResumeText)
        val currentAudit = AtsAuditEngine.audit(target, editedResumeText)
        return AtsRecheckState(
            baseline = baseline,
            current = current,
            fixes = fixes,
            baselineAudit = baselineAudit,
            currentAudit = currentAudit,
        )
    }
}
