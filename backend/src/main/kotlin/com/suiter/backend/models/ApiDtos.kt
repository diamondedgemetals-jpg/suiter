package com.suiter.backend.models

import kotlinx.serialization.Serializable

@Serializable
data class HealthResponseDto(
    val status: String = "ok",
    val service: String = "suiter-backend",
    val version: String = "v1"
)

@Serializable
data class ErrorDetailDto(
    val code: String,
    val message: String,
    val requestId: String,
    val retryable: Boolean
)

@Serializable
data class ErrorEnvelopeDto(
    val error: ErrorDetailDto
)

enum class DatingPlatformDto(val displayName: String) {
    HINGE("Hinge"),
    TINDER("Tinder"),
    BUMBLE("Bumble"),
    GRINDR("Grindr"),
    SCRUFF("Scruff"),
    HER("HER"),
    FEELD("Feeld"),
    ALL("All Dating Apps");

    companion object {
        fun parseOrNull(raw: String?): DatingPlatformDto? {
            if (raw.isNullOrBlank()) return ALL
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = false) }
        }
    }
}

@Serializable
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

@Serializable
data class PhotoSlotMetadataDto(
    val index: Int,
    val detectedAspect: String = "Portrait",
    val isEdited: Boolean = false,
    val editBadges: List<String> = emptyList(),
    val hasImageAttachment: Boolean = false
)

@Serializable
data class ProfileAnalyzeMetadataDto(
    val platform: String = "ALL",
    val currentBio: String = "",
    val biography: BiographyContextDto? = null,
    val photoSlots: List<PhotoSlotMetadataDto>
)

@Serializable
data class PhotoAuditDto(
    val photoIndex: Int,
    val label: String,
    val isLeadPick: Boolean,
    val ratingScore: Int,
    val honestCritique: String,
    val strengths: List<String>,
    val flags: List<String>,
    val actionTip: String
)

@Serializable
data class ProfileAnalyzeResponseDto(
    val overallScore: Int,
    val photoQualityScore: Int,
    val diversityScore: Int,
    val bioHookScore: Int,
    val firstImpressionScore: Int,
    val leadPhotoIndex: Int,
    val recommendedOrder: List<Int>,
    val summaryTitle: String,
    val topStrength: String,
    val topFix: String,
    val freeInsight: String,
    val premiumLockedCount: Int = 4,
    val visualAnalysisPerformed: Boolean,
    val limitations: List<String> = emptyList(),
    val detailedPhotoAudits: List<PhotoAuditDto>
)

@Serializable
data class BioRewritesRequestDto(
    val originalBio: String = "",
    val platform: String = "ALL",
    val biography: BiographyContextDto? = null
)

@Serializable
data class BioRewriteDto(
    val id: String,
    val tone: String,
    val targetApp: String,
    val bioText: String,
    val whyItWorks: String
)

@Serializable
data class BioRewritesResponseDto(
    val rewrites: List<BioRewriteDto>
)

@Serializable
data class HingePromptsRequestDto(
    val bioText: String = "",
    val biography: BiographyContextDto? = null
)

@Serializable
data class HingePromptDto(
    val promptQuestion: String,
    val promptAnswer: String,
    val category: String
)

@Serializable
data class HingePromptsResponseDto(
    val prompts: List<HingePromptDto>
)

@Serializable
data class CopilotRepliesRequestDto(
    val matchContext: String,
    val isReplyMode: Boolean = false,
    val tone: String? = null
)

@Serializable
data class CopilotReplyDto(
    val id: String,
    val style: String,
    val text: String,
    val reason: String
)

@Serializable
data class CopilotRepliesResponseDto(
    val replies: List<CopilotReplyDto>
)

@Serializable
data class PhotoEditMetadataDto(
    val preset: String = "STUDIO_ENHANCE",
    val customPrompt: String = "",
    val previousInteractionId: String? = null
)

@Serializable
data class PhotoEditResponseDto(
    val imageBase64: String,
    val mimeType: String,
    val interactionId: String? = null,
    val appliedSummary: String,
    val modelUsed: String
)
