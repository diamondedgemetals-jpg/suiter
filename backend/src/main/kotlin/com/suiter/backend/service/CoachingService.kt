package com.suiter.backend.service

import com.suiter.backend.errors.ProviderBadResponseException
import com.suiter.backend.errors.ValidationException
import com.suiter.backend.gemini.AiTextClient
import com.suiter.backend.gemini.GeminiImageInput
import com.suiter.backend.models.*
import com.suiter.backend.security.SafetyGuardrail
import com.suiter.backend.validation.ParsedPhotoEditRequest
import com.suiter.backend.validation.ParsedProfileAnalyzeRequest
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class CoachingService(
    private val aiClient: AiTextClient
) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    suspend fun analyzeProfile(request: ParsedProfileAnalyzeRequest): ProfileAnalyzeResponseDto {
        val slotCount = request.metadata.photoSlots.size
        val hasAnyImages = request.attachedPhotos.isNotEmpty()
        val hasPartialMissingImages = hasAnyImages && request.metadata.photoSlots.any { !it.hasImageAttachment }

        val systemPrompt = """
            You are Suiter's real-world dating coach for ${request.platform.displayName}.
            Give honest, practical, direct, candid feedback, opinions, and recommendations based on what actually works to get real dates.
            No lies, no fluff, no empty flattery, and no exaggerated claims about match rates.
            Tell it straight about realistic likelihood, effort required, and concrete next best actions.
            If you are unsure or lack visual/profile context, explicitly say so in limitations/honestCritique and explain what specific photo or detail would change your answer.
            Respond ONLY with valid JSON matching the provided schema.
            Never fabricate visual observations for photos where image bytes are not attached.
            Keep all scores integers from 0 to 100.
            detailedPhotoAudits must contain exactly $slotCount items, one for each photoIndex 0..${slotCount - 1}.
            recommendedOrder must be a permutation of [0..${slotCount - 1}].
            leadPhotoIndex must be in 0..${slotCount - 1}.
        """.trimIndent()

        val slotsDescription = request.metadata.photoSlots.joinToString("\n") { slot ->
            val badges = if (slot.editBadges.isEmpty()) "none" else slot.editBadges.joinToString(", ")
            "- Slot index=${slot.index}: aspect=${slot.detectedAspect}, isEdited=${slot.isEdited}, editBadges=[$badges], hasImageAttachment=${slot.hasImageAttachment}"
        }

        val attachedImageOrder = if (request.attachedPhotos.isEmpty()) {
            "No image binaries are attached for pixel inspection."
        } else {
            "Attached images in exact order correspond to slot indices: ${request.attachedPhotos.joinToString(", ") { it.slotIndex.toString() }}."
        }

        val userPrompt = buildString {
            appendLine("Target dating platform: ${request.platform.displayName} (${request.platform.name})")
            appendLine("Current bio: ${request.metadata.currentBio.ifBlank { "(empty)" }}")
            appendLine(formatBiographyContext(request.metadata.biography))
            appendLine("Photo slots ($slotCount total):")
            appendLine(slotsDescription)
            appendLine(attachedImageOrder)
            if (!hasAnyImages) {
                appendLine("IMPORTANT: Zero image binaries were uploaded. Do NOT claim to see lighting, faces, backgrounds, or expressions. Coach based strictly on bio, dossier, slot count, aspect, and edits, and set visualAnalysisPerformed=false.")
            }
        }

        val geminiImages = request.attachedPhotos.map {
            GeminiImageInput(mimeType = it.mimeType, bytes = it.bytes)
        }

        val rawJson = aiClient.generateStructuredJson(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            responseSchema = profileAnalyzeSchema(),
            images = geminiImages,
            isMultimodal = hasAnyImages
        )

        val parsed = try {
            json.decodeFromString<ProfileAnalyzeResponseDto>(rawJson)
        } catch (_: Exception) {
            throw ProviderBadResponseException()
        }

        return normalizeProfileAnalyzeResponse(
            raw = parsed,
            slotCount = slotCount,
            hasAnyImages = hasAnyImages,
            hasPartialMissingImages = hasPartialMissingImages
        )
    }

    suspend fun generateBioRewrites(
        request: BioRewritesRequestDto,
        platform: DatingPlatformDto
    ): BioRewritesResponseDto {
        val systemPrompt = """
            You are Suiter's candid real-world dating coach and profile copywriter for ${platform.displayName}.
            Write 4 to 5 distinct, practical dating bio rewrites that actually earn replies and dates — no clichés, no fluff, and no exaggerated promises.
            In whyItWorks, be direct and realistic about why it works, what kind of match it attracts, and what detail would make it even stronger if the user's input was thin.
            Respond ONLY with valid JSON matching the schema.
            Each rewrite should have a unique id (e.g. "bio-1", "bio-2"), distinct tone, targetApp="${platform.displayName}", concise bioText, and candid whyItWorks explanation.
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("Target dating platform: ${platform.displayName}")
            appendLine("Original bio: ${request.originalBio.ifBlank { "(none provided)" }}")
            appendLine(formatBiographyContext(request.biography))
        }

        val rawJson = aiClient.generateStructuredJson(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            responseSchema = bioRewritesSchema(),
            isMultimodal = false
        )

        val parsed = try {
            json.decodeFromString<BioRewritesResponseDto>(rawJson)
        } catch (_: Exception) {
            throw ProviderBadResponseException()
        }

        if (parsed.rewrites.isEmpty()) {
            throw ProviderBadResponseException()
        }

        val normalized = parsed.rewrites.take(5).mapIndexed { index, item ->
            if (item.bioText.isBlank() || item.tone.isBlank() || item.whyItWorks.isBlank()) {
                throw ProviderBadResponseException()
            }
            item.copy(
                id = item.id.trim().ifEmpty { "bio-${index + 1}" },
                tone = item.tone.trim(),
                targetApp = item.targetApp.trim().ifEmpty { platform.displayName },
                bioText = item.bioText.trim(),
                whyItWorks = item.whyItWorks.trim()
            )
        }

        return BioRewritesResponseDto(rewrites = normalized)
    }

    suspend fun generateHingePrompts(request: HingePromptsRequestDto): HingePromptsResponseDto {
        val systemPrompt = """
            You are Suiter's candid Hinge prompt strategist. Generate 3 to 4 direct, conversational Hinge prompt pairs that give matches an easy, specific hook to reply to.
            No filler, no generic clichés, and no exaggerated claims. Focus on practical dating outcomes.
            Respond ONLY with valid JSON matching the schema.
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("Current bio text: ${request.bioText.ifBlank { "(none provided)" }}")
            appendLine(formatBiographyContext(request.biography))
        }

        val rawJson = aiClient.generateStructuredJson(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            responseSchema = hingePromptsSchema(),
            isMultimodal = false
        )

        val parsed = try {
            json.decodeFromString<HingePromptsResponseDto>(rawJson)
        } catch (_: Exception) {
            throw ProviderBadResponseException()
        }

        if (parsed.prompts.isEmpty()) {
            throw ProviderBadResponseException()
        }

        val normalized = parsed.prompts.take(4).map { item ->
            if (item.promptQuestion.isBlank() || item.promptAnswer.isBlank() || item.category.isBlank()) {
                throw ProviderBadResponseException()
            }
            item.copy(
                promptQuestion = item.promptQuestion.trim(),
                promptAnswer = item.promptAnswer.trim(),
                category = item.category.trim()
            )
        }

        return HingePromptsResponseDto(prompts = normalized)
    }

    suspend fun generateCopilotReplies(request: CopilotRepliesRequestDto): CopilotRepliesResponseDto {
        val refusal = SafetyGuardrail.checkCopilotContext(request.matchContext)
        if (refusal != null) {
            return CopilotRepliesResponseDto(replies = listOf(refusal))
        }

        val modeLabel = if (request.isReplyMode) {
            "What to Say Next (continuing an existing chat and smoothly bridging toward a date)"
        } else {
            "Match Openers (engaging first message based on their profile/prompt/photo)"
        }

        val systemPrompt = """
            You are Suiter's candid, real-world Dating Copilot for $modeLabel.
            Generate 3 to 4 practical, direct, respectful message options that move toward an actual date.
            No fluff, no cheesy pickup lines, no exaggerated claims. In each reason field, give an honest take on likelihood, effort, and the next best move (and if the match context is too vague to be sure, say what missing context would change the recommendation).
            Respond ONLY with valid JSON matching the schema.
            Keep messages playful, consensual, and free of harassment or explicit content.
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("Mode: $modeLabel")
            appendLine("Requested tone: ${request.tone?.takeIf { it.isNotBlank() } ?: "Flirtatious, and funny"}")
            appendLine("Match context: ${request.matchContext.trim()}")
        }

        val rawJson = aiClient.generateStructuredJson(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            responseSchema = copilotRepliesSchema(),
            isMultimodal = false
        )

        val parsed = try {
            json.decodeFromString<CopilotRepliesResponseDto>(rawJson)
        } catch (_: Exception) {
            throw ProviderBadResponseException()
        }

        if (parsed.replies.isEmpty()) {
            throw ProviderBadResponseException()
        }

        val normalized = parsed.replies.take(4).mapIndexed { index, item ->
            if (item.style.isBlank() || item.text.isBlank() || item.reason.isBlank()) {
                throw ProviderBadResponseException()
            }
            val safeId = item.id.trim().let { rawId ->
                if (rawId.isEmpty() || rawId == "refusal") "reply-${index + 1}" else rawId
            }
            item.copy(
                id = safeId,
                style = item.style.trim(),
                text = item.text.trim(),
                reason = item.reason.trim()
            )
        }

        return CopilotRepliesResponseDto(replies = normalized)
    }

    suspend fun editPhoto(request: ParsedPhotoEditRequest): PhotoEditResponseDto {
        val presetKey = request.metadata.preset.trim().uppercase().ifEmpty { "STUDIO_ENHANCE" }
        val customPrompt = request.metadata.customPrompt.trim()

        if (customPrompt.isNotEmpty() && SafetyGuardrail.checkCopilotContext(customPrompt) != null) {
            throw ValidationException("Photo edit prompt violates safety guidelines. Keep edits focused on lighting, framing, color, or background.")
        }

        val (presetDirective, summaryLabel) = when (presetKey) {
            "GOLDEN_HOUR" ->
                "Apply warm, natural golden-hour sunlight across the scene with soft catchlights in the eyes and balanced shadows." to
                    "AI Golden Hour Lighting"
            "DSLR_BOKEH" ->
                "Give the photo a crisp 85mm DSLR portrait look with subtle, realistic background bokeh depth-of-field while keeping the subject razor sharp." to
                    "AI DSLR Portrait Bokeh"
            "CLEAN_BACKGROUND" ->
                "Clean up distracting clutter, stray objects, or messy background elements behind the subject while keeping the setting natural and believable." to
                    "AI Clean Background"
            "EDITORIAL_CRISP" ->
                "Apply balanced editorial color grading, gentle exposure lift, natural skin-tone balance, and crisp micro-contrast suitable for a lead dating profile photo." to
                    "AI Editorial Color Grade"
            "CUSTOM" ->
                (customPrompt.ifEmpty { "Enhance lighting, color balance, and clarity naturally." }) to
                    "AI Custom Studio Edit"
            else ->
                "Subtly enhance lighting, exposure, natural skin warmth, and background clarity so this looks like a candid, well-lit portrait." to
                    "AI Studio Enhance"
        }

        val instruction = buildString {
            append("You are an authentic dating-profile photo editor. ")
            append("STRICT RULE: Preserve the person's exact face, facial structure, identity, hair, expression, and body — never fabricate features or make them look artificial or unrecognizable. ")
            append(presetDirective)
            if (presetKey != "CUSTOM" && customPrompt.isNotEmpty()) {
                append(" Additional user direction: ")
                append(customPrompt)
            }
            append(" Output a clean, photorealistic edited portrait with no watermarks or text.")
        }

        val result = aiClient.editPhoto(
            image = GeminiImageInput(mimeType = request.photo.mimeType, bytes = request.photo.bytes),
            instruction = instruction,
            previousInteractionId = request.metadata.previousInteractionId
        )

        return PhotoEditResponseDto(
            imageBase64 = Base64.getEncoder().encodeToString(result.bytes),
            mimeType = result.mimeType,
            interactionId = result.interactionId,
            appliedSummary = summaryLabel,
            modelUsed = result.modelUsed
        )
    }

    private fun normalizeProfileAnalyzeResponse(
        raw: ProfileAnalyzeResponseDto,
        slotCount: Int,
        hasAnyImages: Boolean,
        hasPartialMissingImages: Boolean
    ): ProfileAnalyzeResponseDto {
        if (raw.summaryTitle.isBlank() || raw.topStrength.isBlank() || raw.topFix.isBlank() || raw.freeInsight.isBlank()) {
            throw ProviderBadResponseException()
        }
        if (raw.detailedPhotoAudits.isEmpty()) {
            throw ProviderBadResponseException()
        }

        val leadIndex = raw.leadPhotoIndex.coerceIn(0, slotCount - 1)

        val seen = LinkedHashSet<Int>()
        for (idx in raw.recommendedOrder) {
            if (idx in 0 until slotCount) {
                seen.add(idx)
            }
        }
        for (idx in 0 until slotCount) {
            seen.add(idx)
        }
        val normalizedOrder = seen.toList()

        val auditsByIndex = raw.detailedPhotoAudits.associateBy { it.photoIndex }
        val normalizedAudits = (0 until slotCount).map { slotIdx ->
            val candidate = auditsByIndex[slotIdx]
                ?: raw.detailedPhotoAudits.getOrNull(slotIdx)
                ?: throw ProviderBadResponseException()
            if (candidate.label.isBlank() || candidate.honestCritique.isBlank() || candidate.actionTip.isBlank()) {
                throw ProviderBadResponseException()
            }
            candidate.copy(
                photoIndex = slotIdx,
                label = candidate.label.trim(),
                isLeadPick = slotIdx == leadIndex,
                ratingScore = candidate.ratingScore.coerceIn(0, 100),
                honestCritique = candidate.honestCritique.trim(),
                strengths = candidate.strengths.map { it.trim() }.filter { it.isNotEmpty() },
                flags = candidate.flags.map { it.trim() }.filter { it.isNotEmpty() },
                actionTip = candidate.actionTip.trim()
            )
        }

        val limitations = raw.limitations.map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (!hasAnyImages) {
            val noVisualNote = "Pixel-level image inspection was not performed because image bytes were not uploaded for these photo slots. Coaching reflects bio, dossier, and slot metadata only."
            if (limitations.none { it.contains("image bytes", ignoreCase = true) || it.contains("pixel-level", ignoreCase = true) }) {
                limitations.add(0, noVisualNote)
            }
        } else if (hasPartialMissingImages) {
            val partialNote = "Some photo slots did not include image bytes and were evaluated from slot metadata only."
            if (limitations.none { it.contains("did not include image", ignoreCase = true) }) {
                limitations.add(partialNote)
            }
        }

        return ProfileAnalyzeResponseDto(
            overallScore = raw.overallScore.coerceIn(0, 100),
            photoQualityScore = raw.photoQualityScore.coerceIn(0, 100),
            diversityScore = raw.diversityScore.coerceIn(0, 100),
            bioHookScore = raw.bioHookScore.coerceIn(0, 100),
            firstImpressionScore = raw.firstImpressionScore.coerceIn(0, 100),
            leadPhotoIndex = leadIndex,
            recommendedOrder = normalizedOrder,
            summaryTitle = raw.summaryTitle.trim(),
            topStrength = raw.topStrength.trim(),
            topFix = raw.topFix.trim(),
            freeInsight = raw.freeInsight.trim(),
            premiumLockedCount = raw.premiumLockedCount.coerceIn(0, 10),
            visualAnalysisPerformed = hasAnyImages,
            limitations = limitations,
            detailedPhotoAudits = normalizedAudits
        )
    }

    private fun formatBiographyContext(bio: BiographyContextDto?): String {
        if (bio == null) return "Dossier context: (none provided)"
        val fields = listOfNotNull(
            bio.age?.let { "age=$it" },
            bio.genderIdentity?.takeIf { it.isNotBlank() }?.let { "gender=$it" },
            bio.raceOrHeritage?.takeIf { it.isNotBlank() }?.let { "heritage=$it" },
            bio.jobTitle?.takeIf { it.isNotBlank() }?.let { "job=$it" },
            bio.hobbies?.takeIf { it.isNotBlank() }?.let { "hobbies=$it" },
            bio.socialFun?.takeIf { it.isNotBlank() }?.let { "socialFun=$it" },
            bio.favoriteFood?.takeIf { it.isNotBlank() }?.let { "favoriteFood=$it" },
            bio.datingGoals?.takeIf { it.isNotBlank() }?.let { "datingGoals=$it" },
            bio.datingVibe?.takeIf { it.isNotBlank() }?.let { "datingVibe=$it" }
        )
        return if (fields.isEmpty()) "Dossier context: (none provided)" else "Dossier context: ${fields.joinToString("; ")}"
    }

    private fun profileAnalyzeSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put("properties", buildJsonObject {
            put("overallScore", intProp())
            put("photoQualityScore", intProp())
            put("diversityScore", intProp())
            put("bioHookScore", intProp())
            put("firstImpressionScore", intProp())
            put("leadPhotoIndex", intProp())
            put("recommendedOrder", buildJsonObject {
                put("type", "ARRAY")
                put("items", intProp())
            })
            put("summaryTitle", strProp())
            put("topStrength", strProp())
            put("topFix", strProp())
            put("freeInsight", strProp())
            put("premiumLockedCount", intProp())
            put("visualAnalysisPerformed", boolProp())
            put("limitations", strArrayProp())
            put("detailedPhotoAudits", buildJsonObject {
                put("type", "ARRAY")
                put("items", buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", buildJsonObject {
                        put("photoIndex", intProp())
                        put("label", strProp())
                        put("isLeadPick", boolProp())
                        put("ratingScore", intProp())
                        put("honestCritique", strProp())
                        put("strengths", strArrayProp())
                        put("flags", strArrayProp())
                        put("actionTip", strProp())
                    })
                    put("required", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("photoIndex"))
                        add(kotlinx.serialization.json.JsonPrimitive("label"))
                        add(kotlinx.serialization.json.JsonPrimitive("isLeadPick"))
                        add(kotlinx.serialization.json.JsonPrimitive("ratingScore"))
                        add(kotlinx.serialization.json.JsonPrimitive("honestCritique"))
                        add(kotlinx.serialization.json.JsonPrimitive("strengths"))
                        add(kotlinx.serialization.json.JsonPrimitive("flags"))
                        add(kotlinx.serialization.json.JsonPrimitive("actionTip"))
                    })
                })
            })
        })
        put("required", buildJsonArray {
            listOf(
                "overallScore", "photoQualityScore", "diversityScore", "bioHookScore",
                "firstImpressionScore", "leadPhotoIndex", "recommendedOrder",
                "summaryTitle", "topStrength", "topFix", "freeInsight",
                "premiumLockedCount", "visualAnalysisPerformed", "limitations",
                "detailedPhotoAudits"
            ).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
        })
    }

    private fun bioRewritesSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put("properties", buildJsonObject {
            put("rewrites", buildJsonObject {
                put("type", "ARRAY")
                put("items", buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", buildJsonObject {
                        put("id", strProp())
                        put("tone", strProp())
                        put("targetApp", strProp())
                        put("bioText", strProp())
                        put("whyItWorks", strProp())
                    })
                    put("required", buildJsonArray {
                        listOf("id", "tone", "targetApp", "bioText", "whyItWorks")
                            .forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    })
                })
            })
        })
        put("required", buildJsonArray {
            add(kotlinx.serialization.json.JsonPrimitive("rewrites"))
        })
    }

    private fun hingePromptsSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put("properties", buildJsonObject {
            put("prompts", buildJsonObject {
                put("type", "ARRAY")
                put("items", buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", buildJsonObject {
                        put("promptQuestion", strProp())
                        put("promptAnswer", strProp())
                        put("category", strProp())
                    })
                    put("required", buildJsonArray {
                        listOf("promptQuestion", "promptAnswer", "category")
                            .forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    })
                })
            })
        })
        put("required", buildJsonArray {
            add(kotlinx.serialization.json.JsonPrimitive("prompts"))
        })
    }

    private fun copilotRepliesSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put("properties", buildJsonObject {
            put("replies", buildJsonObject {
                put("type", "ARRAY")
                put("items", buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", buildJsonObject {
                        put("id", strProp())
                        put("style", strProp())
                        put("text", strProp())
                        put("reason", strProp())
                    })
                    put("required", buildJsonArray {
                        listOf("id", "style", "text", "reason")
                            .forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    })
                })
            })
        })
        put("required", buildJsonArray {
            add(kotlinx.serialization.json.JsonPrimitive("replies"))
        })
    }

    private fun intProp(): JsonObject = buildJsonObject { put("type", "INTEGER") }
    private fun strProp(): JsonObject = buildJsonObject { put("type", "STRING") }
    private fun boolProp(): JsonObject = buildJsonObject { put("type", "BOOLEAN") }
    private fun strArrayProp(): JsonObject = buildJsonObject {
        put("type", "ARRAY")
        put("items", strProp())
    }
}
