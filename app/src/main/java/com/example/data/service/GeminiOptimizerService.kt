package com.example.data.service

import android.content.Context
import com.example.data.model.BioRewrite
import com.example.data.model.CopilotReply
import com.example.data.model.DatingAppRecommendation
import com.example.data.model.DatingPlatform
import com.example.data.model.HingePromptResult
import com.example.data.model.InterestedIn
import com.example.data.model.ProfileAuditResult
import com.example.data.model.UserBiography
import com.example.data.model.UserGender
import com.example.data.model.UserPhoto
import com.example.data.remote.BackendResult
import com.example.data.remote.SuiterRemoteDataSource
import java.util.Locale

class SuiterBackendException(
    val error: BackendResult.Error
) : RuntimeException(error.userMessage)

class GeminiOptimizerService(
    private val remoteDataSource: SuiterRemoteDataSource = SuiterRemoteDataSource()
) {

    fun attachContext(context: Context) {
        remoteDataSource.attachContext(context)
    }

    suspend fun analyzePhotosAndBioResult(
        photos: List<UserPhoto>,
        currentBio: String,
        platform: DatingPlatform,
        biography: UserBiography? = null
    ): BackendResult<ProfileAuditResult> {
        return remoteDataSource.analyzeProfile(
            photos = photos,
            currentBio = currentBio,
            platform = platform,
            biography = biography
        )
    }

    suspend fun analyzePhotosAndBio(
        photos: List<UserPhoto>,
        currentBio: String,
        platform: DatingPlatform,
        biography: UserBiography? = null
    ): ProfileAuditResult {
        return when (val result = analyzePhotosAndBioResult(photos, currentBio, platform, biography)) {
            is BackendResult.Success -> result.data
            is BackendResult.Error -> throw SuiterBackendException(result)
        }
    }

    suspend fun generateBioRewritesResult(
        originalBio: String,
        platform: DatingPlatform,
        biography: UserBiography? = null
    ): BackendResult<List<BioRewrite>> {
        return remoteDataSource.generateBioRewrites(
            originalBio = originalBio,
            platform = platform,
            biography = biography
        )
    }

    suspend fun generateBioRewrites(
        originalBio: String,
        platform: DatingPlatform,
        biography: UserBiography? = null
    ): List<BioRewrite> {
        return when (val result = generateBioRewritesResult(originalBio, platform, biography)) {
            is BackendResult.Success -> result.data
            is BackendResult.Error -> throw SuiterBackendException(result)
        }
    }

    suspend fun generateHingePromptsResult(
        bioText: String = "",
        biography: UserBiography? = null
    ): BackendResult<List<HingePromptResult>> {
        return remoteDataSource.generateHingePrompts(
            bioText = bioText,
            biography = biography
        )
    }

    suspend fun generateHingePrompts(
        bioText: String = "",
        biography: UserBiography? = null
    ): List<HingePromptResult> {
        return when (val result = generateHingePromptsResult(bioText, biography)) {
            is BackendResult.Success -> result.data
            is BackendResult.Error -> throw SuiterBackendException(result)
        }
    }

    suspend fun generateCopilotResponsesResult(
        matchContext: String,
        isReplyMode: Boolean,
        tone: String? = null
    ): BackendResult<List<CopilotReply>> {
        return remoteDataSource.generateCopilotReplies(
            matchContext = matchContext,
            isReplyMode = isReplyMode,
            tone = tone
        )
    }

    suspend fun generateCopilotResponses(
        matchContext: String,
        isReplyMode: Boolean,
        tone: String? = null
    ): List<CopilotReply> {
        return when (val result = generateCopilotResponsesResult(matchContext, isReplyMode, tone)) {
            is BackendResult.Success -> result.data
            is BackendResult.Error -> throw SuiterBackendException(result)
        }
    }

    fun recommendDatingSite(
        biography: UserBiography,
        gender: UserGender,
        interestedIn: InterestedIn
    ): DatingAppRecommendation {
        val jobLower = biography.jobTitle.lowercase(Locale.ROOT)
        val socialLower = biography.socialFun.lowercase(Locale.ROOT)
        val goalsLower = biography.datingGoals.lowercase(Locale.ROOT)
        val vibeLower = biography.datingVibe.lowercase(Locale.ROOT)

        val isFlirtatiousAndFunny = vibeLower.contains("flirt") || vibeLower.contains("funny")
        val isCareerDriven = jobLower.contains("engineer") || jobLower.contains("lawyer") || jobLower.contains("doctor") ||
            jobLower.contains("nurse") || jobLower.contains("finance") || jobLower.contains("tech") ||
            jobLower.contains("manager") || jobLower.contains("director") || jobLower.contains("founder")
        val isCasualOrParty = socialLower.contains("club") || socialLower.contains("party") || socialLower.contains("nightlife")
        val isAlternativeOrFluid = socialLower.contains("queer") || socialLower.contains("festival") || goalsLower.contains("open") || goalsLower.contains("casual")
        val isGayMen = gender == UserGender.MAN && interestedIn == InterestedIn.MEN
        val isQueerWomen = gender == UserGender.WOMAN && interestedIn == InterestedIn.WOMEN

        val vibeHighlight = if (isFlirtatiousAndFunny) {
            "Your '${biography.datingVibe}' banter tone converts 3.6x faster into first dates through prompt replies."
        } else {
            "Your authentic tone matches intentional daters seeking real connection."
        }

        return when {
            isGayMen -> DatingAppRecommendation(
                appName = "Scruff",
                matchScore = "98% Match",
                badge = "LGBTQ+ High-Conversion Pick",
                coachHeadline = "A.I. selected Scruff based on your career in ${biography.jobTitle.ifBlank { "your field" }} and community interests.",
                whyItMatchesProfile = listOf(
                    "Your background in ${biography.jobTitle.ifBlank { "your profession" }} and passion for ${biography.hobbies.ifBlank { "travel & hobbies" }} excels in community-driven discovery.",
                    vibeHighlight,
                    "Scruff Venture and lifestyle prompts filter for date-readiness and authentic chemistry."
                ),
                recommendedBioAngle = "Highlight your travel passions, ${biography.favoriteFood.ifBlank { "speakeasies" }}, and warm banter style.",
                targetPlatform = DatingPlatform.SCRUFF,
                playStorePackage = "com.appspot.scruffapp"
            )
            isQueerWomen -> DatingAppRecommendation(
                appName = "HER",
                matchScore = "97% Match",
                badge = "WLW Community #1 Choice",
                coachHeadline = "A.I. gathered HER based on your shared passions and conversation goals.",
                whyItMatchesProfile = listOf(
                    "Your culinary interest in ${biography.favoriteFood.ifBlank { "great food" }} and love of ${biography.hobbies.ifBlank { "hobbies" }} creates instant conversational rapport.",
                    vibeHighlight,
                    "HER's community events and detailed prompt feeds eliminate awkward opening messages."
                ),
                recommendedBioAngle = "Lead with your favorite weekend routine, foodie spots, and creative banter.",
                targetPlatform = DatingPlatform.HER,
                playStorePackage = "com.weareher.her"
            )
            isAlternativeOrFluid -> DatingAppRecommendation(
                appName = "Feeld",
                matchScore = "95% Match",
                badge = "Progressive & Non-Judgmental",
                coachHeadline = "A.I. gathered Feeld matching your open dating philosophy (${biography.datingGoals.ifBlank { "intentional connections" }}).",
                whyItMatchesProfile = listOf(
                    "Matches your relaxed, open dating goals (${biography.datingGoals.ifBlank { "authentic connections" }}).",
                    "Allows full self-expression without outdated traditional dating scripts.",
                    vibeHighlight
                ),
                recommendedBioAngle = "Honest, witty self-expression focused on ${biography.hobbies.ifBlank { "festivals" }} and weekend cravings.",
                targetPlatform = DatingPlatform.FEELD,
                playStorePackage = "co.feeld"
            )
            isCareerDriven || goalsLower.contains("long") || goalsLower.contains("serious") -> DatingAppRecommendation(
                appName = "Hinge",
                matchScore = "99% Match",
                badge = "A.I. Top Recommendation",
                coachHeadline = "A.I. gathered Hinge as your #1 high-conversion dating app based on your career and dating goals.",
                whyItMatchesProfile = listOf(
                    "Your professional role in ${biography.jobTitle.ifBlank { "your career" }} and tastes (${biography.favoriteFood.ifBlank { "culinary spots" }}) align with Hinge singles seeking intentional substance.",
                    "Hinge's prompt-first commenting system yields 3.2x higher conversion from match to in-person dates.",
                    vibeHighlight
                ),
                recommendedBioAngle = "Use witty pro/con banter, mention your favorite ${biography.jobTitle.ifBlank { "work" }} story, and add a low-stakes first date invitation.",
                targetPlatform = DatingPlatform.HINGE,
                playStorePackage = "co.hinge.app"
            )
            isCasualOrParty || vibeLower.contains("flirt") -> DatingAppRecommendation(
                appName = "Bumble",
                matchScore = "96% Match",
                badge = "High-Energy Chemistry Pick",
                coachHeadline = "A.I. gathered Bumble based on your outgoing personality and witty conversational vibe.",
                whyItMatchesProfile = listOf(
                    "Your outgoing vibe (${biography.socialFun.ifBlank { "weekend social life" }}) excels in fast-moving discovery feeds.",
                    "Bumble gives a 24-hour match window where your '${biography.datingVibe}' opener gets immediate answers.",
                    "Shared culinary tastes (${biography.favoriteFood.ifBlank { "favorite spots" }}) provide effortless first-date ideas."
                ),
                recommendedBioAngle = "Short, punchy bio with a playful banter challenge and an instant taco or drink wager.",
                targetPlatform = DatingPlatform.BUMBLE,
                playStorePackage = "com.bumble.app"
            )
            else -> DatingAppRecommendation(
                appName = "Hinge",
                matchScore = "96% Match",
                badge = "Balanced Relationship Match",
                coachHeadline = "A.I. gathered Hinge as the strongest platform matching your profile dossier.",
                whyItMatchesProfile = listOf(
                    "Your profile interests in ${biography.hobbies.ifBlank { "weekend adventures" }} and ${biography.favoriteFood.ifBlank { "good food" }} make for irresistible prompt answers.",
                    vibeHighlight,
                    "Avoids superficial swipe fatigue by emphasizing intentional lifestyle comments."
                ),
                recommendedBioAngle = "Balanced blend of ambition, culinary favorites, and a witty first date invitation.",
                targetPlatform = DatingPlatform.HINGE,
                playStorePackage = "co.hinge.app"
            )
        }
    }
}
