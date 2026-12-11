package com.example.data.remote

import com.example.data.model.BioRewrite
import com.example.data.model.CopilotReply
import com.example.data.model.HingePromptResult
import com.example.data.model.PhotoAudit
import com.example.data.model.ProfileAuditResult
import com.example.data.model.UserBiography
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class ErrorDetailDto(
    val code: String,
    val message: String,
    val requestId: String? = null,
    val retryable: Boolean = false
)

@JsonClass(generateAdapter = true)
data class ErrorEnvelopeDto(
    val error: ErrorDetailDto
)

@JsonClass(generateAdapter = true)
data class HealthResponseDto(
    val status: String,
    val service: String,
    val version: String
)

@JsonClass(generateAdapter = true)
data class BiographyContextDto(
    val age: Int? = null,
    val genderIdentity: String? = null,
    val raceOrHeritage: String? = null,
    val jobTitle: String? = null,
    val hobbies: String? = null,
    val socialFun: String? = null,
    val favoriteFood: String? = null,
    val datingGoals: String? = null,
    val datingVibe: String? = null
)

@JsonClass(generateAdapter = true)
data class PhotoSlotMetadataDto(
    val index: Int,
    val detectedAspect: String,
    val isEdited: Boolean,
    val editBadges: List<String> = emptyList(),
    val hasImageAttachment: Boolean
)

@JsonClass(generateAdapter = true)
data class AnalyzeMetadataDto(
    val platform: String = "ALL",
    val currentBio: String = "",
    val biography: BiographyContextDto? = null,
    val photoSlots: List<PhotoSlotMetadataDto>
)

@JsonClass(generateAdapter = true)
data class PhotoAuditDto(
    val photoIndex: Int,
    val label: String,
    val isLeadPick: Boolean,
    val ratingScore: Int,
    val honestCritique: String = "",
    val strengths: List<String> = emptyList(),
    val flags: List<String> = emptyList(),
    val actionTip: String = ""
)

@JsonClass(generateAdapter = true)
data class ProfileAnalyzeResponseDto(
    val overallScore: Int,
    val photoQualityScore: Int,
    val diversityScore: Int,
    val bioHookScore: Int,
    val firstImpressionScore: Int,
    val leadPhotoIndex: Int,
    val recommendedOrder: List<Int> = emptyList(),
    val summaryTitle: String,
    val topStrength: String,
    val topFix: String,
    val freeInsight: String,
    val premiumLockedCount: Int = 4,
    val visualAnalysisPerformed: Boolean = true,
    val limitations: List<String> = emptyList(),
    val detailedPhotoAudits: List<PhotoAuditDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class BioRewritesRequestDto(
    val originalBio: String = "",
    val platform: String = "ALL",
    val biography: BiographyContextDto? = null
)

@JsonClass(generateAdapter = true)
data class BioRewriteDto(
    val id: String,
    val tone: String,
    val targetApp: String,
    val bioText: String,
    val whyItWorks: String
)

@JsonClass(generateAdapter = true)
data class BioRewritesResponseDto(
    val rewrites: List<BioRewriteDto>
)

@JsonClass(generateAdapter = true)
data class HingePromptsRequestDto(
    val bioText: String = "",
    val biography: BiographyContextDto? = null
)

@JsonClass(generateAdapter = true)
data class HingePromptDto(
    val promptQuestion: String,
    val promptAnswer: String,
    val category: String
)

@JsonClass(generateAdapter = true)
data class HingePromptsResponseDto(
    val prompts: List<HingePromptDto>
)

@JsonClass(generateAdapter = true)
data class CopilotRepliesRequestDto(
    val matchContext: String,
    val isReplyMode: Boolean,
    val tone: String? = null
)

@JsonClass(generateAdapter = true)
data class CopilotReplyDto(
    val id: String,
    val style: String,
    val text: String,
    val reason: String
)

@JsonClass(generateAdapter = true)
data class CopilotRepliesResponseDto(
    val replies: List<CopilotReplyDto>
)

fun UserBiography.hasContextForGeneration(): Boolean {
    return jobTitle.isNotBlank() ||
        hobbies.isNotBlank() ||
        socialFun.isNotBlank() ||
        favoriteFood.isNotBlank() ||
        datingGoals.isNotBlank()
}

fun UserBiography.toContextDtoOrNull(): BiographyContextDto? {
    val validAge = age?.takeIf { it in 18..100 }
    val gender = genderIdentity.trim().takeIf { it.isNotEmpty() }?.take(60)
    val heritage = raceOrHeritage.trim().takeIf { it.isNotEmpty() }?.take(80)
    val job = jobTitle.trim().takeIf { it.isNotEmpty() }?.take(100)
    val hobby = hobbies.trim().takeIf { it.isNotEmpty() }?.take(250)
    val social = socialFun.trim().takeIf { it.isNotEmpty() }?.take(250)
    val food = favoriteFood.trim().takeIf { it.isNotEmpty() }?.take(120)
    val goals = datingGoals.trim().takeIf { it.isNotEmpty() }?.take(200)
    val vibe = datingVibe.trim().takeIf { it.isNotEmpty() }?.take(80)

    val hasAny = validAge != null || gender != null || heritage != null || job != null ||
        hobby != null || social != null || food != null || goals != null || vibe != null
    if (!hasAny) return null

    return BiographyContextDto(
        age = validAge,
        genderIdentity = gender,
        raceOrHeritage = heritage,
        jobTitle = job,
        hobbies = hobby,
        socialFun = social,
        favoriteFood = food,
        datingGoals = goals,
        datingVibe = vibe
    )
}

fun ProfileAnalyzeResponseDto.toDomain(): ProfileAuditResult {
    return ProfileAuditResult(
        overallScore = overallScore.coerceIn(0, 100),
        photoQualityScore = photoQualityScore.coerceIn(0, 100),
        diversityScore = diversityScore.coerceIn(0, 100),
        bioHookScore = bioHookScore.coerceIn(0, 100),
        firstImpressionScore = firstImpressionScore.coerceIn(0, 100),
        leadPhotoIndex = leadPhotoIndex.coerceAtLeast(0),
        recommendedOrder = recommendedOrder,
        summaryTitle = summaryTitle,
        topStrength = topStrength,
        topFix = topFix,
        freeInsight = freeInsight,
        premiumLockedCount = premiumLockedCount,
        detailedPhotoAudits = detailedPhotoAudits.map { it.toDomain() },
        visualAnalysisPerformed = visualAnalysisPerformed,
        limitations = limitations
    )
}

fun PhotoAuditDto.toDomain(): PhotoAudit {
    return PhotoAudit(
        photoIndex = photoIndex,
        label = label,
        isLeadPick = isLeadPick,
        ratingScore = ratingScore.coerceIn(0, 100),
        honestCritique = honestCritique,
        strengths = strengths,
        flags = flags,
        actionTip = actionTip
    )
}

fun BioRewriteDto.toDomain(): BioRewrite {
    return BioRewrite(
        id = id,
        tone = tone,
        targetApp = targetApp,
        bioText = bioText,
        whyItWorks = whyItWorks
    )
}

fun HingePromptDto.toDomain(): HingePromptResult {
    return HingePromptResult(
        promptQuestion = promptQuestion,
        promptAnswer = promptAnswer,
        category = category
    )
}

fun CopilotReplyDto.toDomain(): CopilotReply {
    return CopilotReply(
        id = id,
        style = style,
        text = text,
        reason = reason
    )
}
