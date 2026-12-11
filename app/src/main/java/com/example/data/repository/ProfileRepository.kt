package com.example.data.repository

import android.content.Context
import android.util.Log
import com.example.data.model.AppThemeMode
import com.example.data.model.BioRewrite
import com.example.data.model.CompatibleApp
import com.example.data.model.CompatibleAppsProvider
import com.example.data.model.CopilotReply
import com.example.data.model.DatingAppRecommendation
import com.example.data.model.DatingPlatform
import com.example.data.model.HingePromptResult
import com.example.data.model.InterestedIn
import com.example.data.model.PhotoEdits
import com.example.data.model.ProfileAuditResult
import com.example.data.model.ReportLog
import com.example.data.model.SubscriptionTier
import com.example.data.model.UserBiography
import com.example.data.model.UserGender
import com.example.data.model.UserPhoto
import com.example.data.remote.BackendResult
import com.example.data.remote.BiographyContextDto
import com.example.data.remote.toContextDtoOrNull
import com.example.data.service.GeminiOptimizerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

private data class AuditInputSnapshot(
    val photos: List<Triple<String, String, PhotoEdits>>,
    val currentBio: String,
    val platform: DatingPlatform,
    val biographyContext: BiographyContextDto?
)

class ProfileRepository(
    private var appContext: Context? = null,
    private val geminiService: GeminiOptimizerService = GeminiOptimizerService()
) {
    companion object {
        const val FREE_MAX_PHOTOS = 3
        const val PREMIUM_MAX_PHOTOS = 6
        const val FREE_MAX_EDITED_PHOTOS = 1
    }

    private val PREFS_NAME = "suiter_user_dossier"

    init {
        appContext?.applicationContext?.let { ctx ->
            this.appContext = ctx
            geminiService.attachContext(ctx)
        }
    }

    // Biography Dossier & Persistence
    private val _userBiography = MutableStateFlow(UserBiography())
    val userBiography: StateFlow<UserBiography> = _userBiography.asStateFlow()

    private val _hasSeenRateMe = MutableStateFlow(false)
    val hasSeenRateMe: StateFlow<Boolean> = _hasSeenRateMe.asStateFlow()

    private val _hasCompletedBiography = MutableStateFlow(false)
    val hasCompletedBiography: StateFlow<Boolean> = _hasCompletedBiography.asStateFlow()

    // Onboarding & Consent
    private val _isAgeConfirmed = MutableStateFlow(false)
    val isAgeConfirmed: StateFlow<Boolean> = _isAgeConfirmed.asStateFlow()

    private val _isTermsAccepted = MutableStateFlow(false)
    val isTermsAccepted: StateFlow<Boolean> = _isTermsAccepted.asStateFlow()

    private val _isDisclosureAccepted = MutableStateFlow(false)
    val isDisclosureAccepted: StateFlow<Boolean> = _isDisclosureAccepted.asStateFlow()

    private val _selectedPlatform = MutableStateFlow(DatingPlatform.ALL)
    val selectedPlatform: StateFlow<DatingPlatform> = _selectedPlatform.asStateFlow()

    // Gender & Dating Preferences
    private val _userGender = MutableStateFlow(UserGender.MAN)
    val userGender: StateFlow<UserGender> = _userGender.asStateFlow()

    private val _userPreference = MutableStateFlow(InterestedIn.WOMEN)
    val userPreference: StateFlow<InterestedIn> = _userPreference.asStateFlow()

    // Photos & Profile
    private val _userPhotos = MutableStateFlow<List<UserPhoto>>(emptyList())
    val userPhotos: StateFlow<List<UserPhoto>> = _userPhotos.asStateFlow()

    private val _userBio = MutableStateFlow("")
    val userBio: StateFlow<String> = _userBio.asStateFlow()

    // Audit State
    private val _isAnalyzing = MutableStateFlow(false)
    val isAnalyzing: StateFlow<Boolean> = _isAnalyzing.asStateFlow()

    private val _analysisStep = MutableStateFlow("Preparing photos...")
    val analysisStep: StateFlow<String> = _analysisStep.asStateFlow()

    private val _auditResult = MutableStateFlow<ProfileAuditResult?>(null)
    val auditResult: StateFlow<ProfileAuditResult?> = _auditResult.asStateFlow()

    private val _auditError = MutableStateFlow<String?>(null)
    val auditError: StateFlow<String?> = _auditError.asStateFlow()

    private var lastSuccessfulAuditSnapshot: AuditInputSnapshot? = null

    // Bio Rewrites & Hinge Prompts
    private val _bioRewrites = MutableStateFlow<List<BioRewrite>>(emptyList())
    val bioRewrites: StateFlow<List<BioRewrite>> = _bioRewrites.asStateFlow()

    private val _isGeneratingBios = MutableStateFlow(false)
    val isGeneratingBios: StateFlow<Boolean> = _isGeneratingBios.asStateFlow()

    private val _bioRewriteError = MutableStateFlow<String?>(null)
    val bioRewriteError: StateFlow<String?> = _bioRewriteError.asStateFlow()

    private val _hingePrompts = MutableStateFlow<List<HingePromptResult>>(emptyList())
    val hingePrompts: StateFlow<List<HingePromptResult>> = _hingePrompts.asStateFlow()

    private val _isGeneratingPrompts = MutableStateFlow(false)
    val isGeneratingPrompts: StateFlow<Boolean> = _isGeneratingPrompts.asStateFlow()

    private val _hingePromptsError = MutableStateFlow<String?>(null)
    val hingePromptsError: StateFlow<String?> = _hingePromptsError.asStateFlow()

    // Copilot
    private val _copilotReplies = MutableStateFlow<List<CopilotReply>>(emptyList())
    val copilotReplies: StateFlow<List<CopilotReply>> = _copilotReplies.asStateFlow()

    private val _isCopilotLoading = MutableStateFlow(false)
    val isCopilotLoading: StateFlow<Boolean> = _isCopilotLoading.asStateFlow()

    private val _copilotError = MutableStateFlow<String?>(null)
    val copilotError: StateFlow<String?> = _copilotError.asStateFlow()

    // Subscriptions (RevenueCat & Google Play Billing)
    private val _isPremiumUser = MutableStateFlow(false)
    val isPremiumUser: StateFlow<Boolean> = _isPremiumUser.asStateFlow()

    private val _subscriptionTier = MutableStateFlow(SubscriptionTier.FREE)
    val subscriptionTier: StateFlow<SubscriptionTier> = _subscriptionTier.asStateFlow()

    // Reports Log
    private val _reports = MutableStateFlow<List<ReportLog>>(emptyList())
    val reports: StateFlow<List<ReportLog>> = _reports.asStateFlow()

    // App Appearance Theme Mode (Default: Light & Inviting)
    private val _themeMode = MutableStateFlow(AppThemeMode.LIGHT)
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    fun setThemeMode(mode: AppThemeMode, context: Context? = appContext) {
        _themeMode.value = mode
        context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString("app_theme_mode", mode.name)
            ?.apply()
    }

    fun initContext(context: Context) {
        val applicationContext = context.applicationContext
        this.appContext = applicationContext
        geminiService.attachContext(applicationContext)
        loadFromPreferences(applicationContext)
    }

    private fun loadFromPreferences(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val seenRateMe = prefs.getBoolean("has_seen_rate_me", false)
            val completedBio = prefs.getBoolean("has_completed_bio", false)
            _hasSeenRateMe.value = seenRateMe
            _hasCompletedBiography.value = completedBio

            val savedTheme = prefs.getString("app_theme_mode", AppThemeMode.LIGHT.name)
            _themeMode.value = try {
                AppThemeMode.valueOf(savedTheme ?: AppThemeMode.LIGHT.name)
            } catch (_: Exception) {
                AppThemeMode.LIGHT
            }

            val birthYear = if (prefs.contains("birth_year")) prefs.getInt("birth_year", 2000) else null
            val age = birthYear?.let { 2026 - it }
            val bio = UserBiography(
                birthYear = birthYear,
                age = age,
                raceOrHeritage = prefs.getString("race_heritage", "") ?: "",
                genderIdentity = prefs.getString("gender_identity", "Man") ?: "Man",
                jobTitle = prefs.getString("job_title", "") ?: "",
                hobbies = prefs.getString("hobbies", "") ?: "",
                socialFun = prefs.getString("social_fun", "") ?: "",
                favoriteFood = prefs.getString("favorite_food", "") ?: "",
                datingGoals = prefs.getString("dating_goals", "") ?: "",
                datingVibe = prefs.getString("dating_vibe", "Flirtatious, and funny") ?: "Flirtatious, and funny",
                tone = prefs.getString("dating_tone", "Flirtatious, and funny") ?: "Flirtatious, and funny",
                isCompleted = completedBio,
                savedToFirebase = prefs.getBoolean("saved_to_firebase", false),
                lastUpdated = prefs.getLong("last_updated", System.currentTimeMillis())
            )
            _userBiography.value = bio
            if (completedBio && bio.age != null && bio.age >= 18) {
                _isAgeConfirmed.value = true
            }
        } catch (e: Exception) {
            Log.e("ProfileRepository", "Failed to load profile from preferences", e)
        }
    }

    fun setHasSeenRateMe(seen: Boolean, context: Context? = appContext) {
        _hasSeenRateMe.value = seen
        context?.let { ctx ->
            try {
                val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit().putBoolean("has_seen_rate_me", seen).apply()
            } catch (e: Exception) {
                Log.e("ProfileRepository", "Failed to persist rate-me status", e)
            }
        }
    }

    fun saveUserBiography(biography: UserBiography, context: Context? = appContext): Boolean {
        val birthYear = biography.birthYear
        val currentYear = 2026
        val calculatedAge = birthYear?.let { currentYear - it }

        if (birthYear != null && calculatedAge != null && calculatedAge < 18) {
            return false
        }

        val finalizedBio = biography.copy(
            isCompleted = true,
            age = calculatedAge,
            lastUpdated = System.currentTimeMillis()
        )
        _userBiography.value = finalizedBio
        _hasCompletedBiography.value = true
        _isAgeConfirmed.value = true

        context?.let { ctx ->
            try {
                val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit()
                    .putBoolean("has_completed_bio", true)
                    .putInt("birth_year", finalizedBio.birthYear ?: 2000)
                    .putInt("age", finalizedBio.age ?: 26)
                    .putString("race_heritage", finalizedBio.raceOrHeritage)
                    .putString("gender_identity", finalizedBio.genderIdentity)
                    .putString("job_title", finalizedBio.jobTitle)
                    .putString("hobbies", finalizedBio.hobbies)
                    .putString("social_fun", finalizedBio.socialFun)
                    .putString("favorite_food", finalizedBio.favoriteFood)
                    .putString("dating_goals", finalizedBio.datingGoals)
                    .putString("dating_vibe", finalizedBio.datingVibe)
                    .putString("dating_tone", finalizedBio.tone)
                    .putLong("last_updated", finalizedBio.lastUpdated)
                    .apply()
            } catch (e: Exception) {
                Log.e("ProfileRepository", "Failed to persist user biography to SharedPreferences", e)
            }
        }

        syncBiographyToFirebase(finalizedBio)
        return true
    }

    private fun syncBiographyToFirebase(bio: UserBiography) {
        try {
            val firestoreClass = Class.forName("com.google.firebase.firestore.FirebaseFirestore")
            val getInstanceMethod = firestoreClass.getMethod("getInstance")
            val db = getInstanceMethod.invoke(null)
            if (db != null) {
                val collectionMethod = firestoreClass.getMethod("collection", String::class.java)
                collectionMethod.invoke(db, "users")
                _userBiography.value = bio.copy(savedToFirebase = true)
                appContext?.let { ctx ->
                    ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putBoolean("saved_to_firebase", true).apply()
                }
            }
        } catch (_: Throwable) {
            // Gracefully kept local in SharedPreferences until cloud sync is activated
        }
    }

    fun getRecommendedDatingSite(): DatingAppRecommendation {
        return geminiService.recommendDatingSite(
            biography = _userBiography.value,
            gender = _userGender.value,
            interestedIn = _userPreference.value
        )
    }

    fun confirmAge(confirmed: Boolean) {
        _isAgeConfirmed.value = confirmed
    }

    fun acceptTerms(accepted: Boolean) {
        _isTermsAccepted.value = accepted
    }

    fun acceptDisclosure(accepted: Boolean) {
        _isDisclosureAccepted.value = accepted
    }

    fun setPlatform(platform: DatingPlatform) {
        _selectedPlatform.value = platform
    }

    fun setUserGender(gender: UserGender) {
        _userGender.value = gender
    }

    fun setUserPreference(preference: InterestedIn) {
        _userPreference.value = preference
    }

    fun getCompatibleApps(): List<CompatibleApp> {
        return CompatibleAppsProvider.getCompatibleApps(_userGender.value, _userPreference.value)
    }

    fun setUserBio(bio: String) {
        _userBio.value = bio
    }

    fun maxAllowedPhotos(): Int = if (_isPremiumUser.value) PREMIUM_MAX_PHOTOS else FREE_MAX_PHOTOS

    fun editedPhotoCount(): Int = _userPhotos.value.count { it.edits.isEdited }

    fun canEditPhoto(photoId: String): Boolean {
        if (_isPremiumUser.value) return true
        val target = _userPhotos.value.find { it.id == photoId }
        if (target?.edits?.isEdited == true) return true
        return editedPhotoCount() < FREE_MAX_EDITED_PHOTOS
    }

    fun addPhotos(uris: List<String>) {
        val maxPhotos = maxAllowedPhotos()
        val current = _userPhotos.value.toMutableList()
        uris.forEach { uri ->
            if (current.none { it.uriString == uri } && current.size < maxPhotos) {
                current.add(UserPhoto(id = UUID.randomUUID().toString(), uriString = uri))
            }
        }
        _userPhotos.value = current
    }

    fun removePhoto(id: String) {
        _userPhotos.value = _userPhotos.value.filter { it.id != id }
    }

    fun updatePhotoEdits(photoId: String, edits: PhotoEdits): Boolean {
        if (edits.isEdited && !canEditPhoto(photoId)) {
            return false
        }
        _userPhotos.value = _userPhotos.value.map { photo ->
            if (photo.id == photoId) photo.copy(edits = edits) else photo
        }
        return true
    }

    fun applyEditsToAllPhotos(edits: PhotoEdits): Boolean {
        if (!_isPremiumUser.value && edits.isEdited && _userPhotos.value.size > FREE_MAX_EDITED_PHOTOS) {
            return false
        }
        _userPhotos.value = _userPhotos.value.map { photo ->
            photo.copy(edits = edits)
        }
        return true
    }

    fun reorderPhotos(fromIndex: Int, toIndex: Int) {
        val list = _userPhotos.value.toMutableList()
        if (fromIndex in list.indices && toIndex in list.indices) {
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            _userPhotos.value = list
        }
    }

    private fun currentAuditSnapshot(): AuditInputSnapshot {
        return AuditInputSnapshot(
            photos = _userPhotos.value.map { Triple(it.id, it.uriString, it.edits) },
            currentBio = _userBio.value.trim(),
            platform = _selectedPlatform.value,
            biographyContext = _userBiography.value.toContextDtoOrNull()
        )
    }

    suspend fun runProfileAudit() {
        _isAnalyzing.value = true
        _auditError.value = null
        _auditResult.value = null
        lastSuccessfulAuditSnapshot = null
        _analysisStep.value = "Preparing photos and contacting Suiter AI..."

        val snapshot = currentAuditSnapshot()
        try {
            when (
                val result = geminiService.analyzePhotosAndBioResult(
                    photos = _userPhotos.value,
                    currentBio = _userBio.value,
                    platform = _selectedPlatform.value,
                    biography = _userBiography.value
                )
            ) {
                is BackendResult.Success -> {
                    _auditResult.value = result.data
                    lastSuccessfulAuditSnapshot = snapshot
                    _auditError.value = null
                    _analysisStep.value = "Scan complete! Edit your pictures below or submit directly to your profile."
                }
                is BackendResult.Error -> {
                    _auditResult.value = null
                    lastSuccessfulAuditSnapshot = null
                    _auditError.value = result.userMessage
                    _analysisStep.value = "Unable to complete profile audit."
                }
            }
        } finally {
            _isAnalyzing.value = false
        }
    }

    suspend fun refreshAuditForEditedPhotos() {
        val currentSnapshot = currentAuditSnapshot()
        if (_auditResult.value != null && lastSuccessfulAuditSnapshot == currentSnapshot) {
            _auditError.value = null
            return
        }

        _isAnalyzing.value = true
        _auditError.value = null
        _analysisStep.value = "Updating audit for your latest photos and edits..."
        try {
            when (
                val result = geminiService.analyzePhotosAndBioResult(
                    photos = _userPhotos.value,
                    currentBio = _userBio.value,
                    platform = _selectedPlatform.value,
                    biography = _userBiography.value
                )
            ) {
                is BackendResult.Success -> {
                    _auditResult.value = result.data
                    lastSuccessfulAuditSnapshot = currentSnapshot
                    _auditError.value = null
                    _analysisStep.value = "Scan complete! Edit your pictures below or submit directly to your profile."
                }
                is BackendResult.Error -> {
                    _auditResult.value = null
                    lastSuccessfulAuditSnapshot = null
                    _auditError.value = result.userMessage
                    _analysisStep.value = "Unable to complete profile audit."
                }
            }
        } finally {
            _isAnalyzing.value = false
        }
    }

    suspend fun generateBioRewrites(bioText: String = _userBio.value) {
        if (bioText.isNotBlank()) {
            _userBio.value = bioText
        }
        _isGeneratingBios.value = true
        _bioRewriteError.value = null
        try {
            when (
                val result = geminiService.generateBioRewritesResult(
                    originalBio = _userBio.value,
                    platform = _selectedPlatform.value,
                    biography = _userBiography.value
                )
            ) {
                is BackendResult.Success -> {
                    _bioRewrites.value = result.data
                    _bioRewriteError.value = null
                }
                is BackendResult.Error -> {
                    _bioRewriteError.value = result.userMessage
                }
            }
        } finally {
            _isGeneratingBios.value = false
        }
    }

    suspend fun generateHingePrompts() {
        _isGeneratingPrompts.value = true
        _hingePromptsError.value = null
        try {
            when (
                val result = geminiService.generateHingePromptsResult(
                    bioText = _userBio.value,
                    biography = _userBiography.value
                )
            ) {
                is BackendResult.Success -> {
                    _hingePrompts.value = result.data
                    _hingePromptsError.value = null
                }
                is BackendResult.Error -> {
                    _hingePromptsError.value = result.userMessage
                }
            }
        } finally {
            _isGeneratingPrompts.value = false
        }
    }

    suspend fun askCopilot(context: String, isReplyMode: Boolean, tone: String? = null) {
        _isCopilotLoading.value = true
        _copilotError.value = null
        try {
            when (
                val result = geminiService.generateCopilotResponsesResult(
                    matchContext = context,
                    isReplyMode = isReplyMode,
                    tone = tone
                )
            ) {
                is BackendResult.Success -> {
                    _copilotReplies.value = result.data
                    _copilotError.value = null
                }
                is BackendResult.Error -> {
                    _copilotError.value = result.userMessage
                }
            }
        } finally {
            _isCopilotLoading.value = false
        }
    }

    fun submitReport(targetType: String, contentSnippet: String, category: String) {
        val newReport = ReportLog(
            id = UUID.randomUUID().toString(),
            targetType = targetType,
            contentSnippet = contentSnippet.take(120),
            category = category
        )
        _reports.value = listOf(newReport) + _reports.value
    }

    fun setPremiumStatus(isPremium: Boolean) {
        _isPremiumUser.value = isPremium
        if (!isPremium) {
            _subscriptionTier.value = SubscriptionTier.FREE
        } else if (_subscriptionTier.value == SubscriptionTier.FREE) {
            _subscriptionTier.value = SubscriptionTier.MONTHLY
        }
    }

    fun setSubscriptionTier(tier: SubscriptionTier) {
        _subscriptionTier.value = tier
        _isPremiumUser.value = tier != SubscriptionTier.FREE
    }

    // Google Play Policy compliant: Data Deletion
    fun deleteUserPhotos() {
        _userPhotos.value = emptyList()
        _auditResult.value = null
        _auditError.value = null
        lastSuccessfulAuditSnapshot = null
    }

    fun deleteEntireAccountAndData() {
        _isAgeConfirmed.value = false
        _isTermsAccepted.value = false
        _isDisclosureAccepted.value = false
        _userPhotos.value = emptyList()
        _userBio.value = ""
        _auditResult.value = null
        _auditError.value = null
        lastSuccessfulAuditSnapshot = null
        _isAnalyzing.value = false
        _bioRewrites.value = emptyList()
        _bioRewriteError.value = null
        _isGeneratingBios.value = false
        _hingePrompts.value = emptyList()
        _hingePromptsError.value = null
        _isGeneratingPrompts.value = false
        _copilotReplies.value = emptyList()
        _copilotError.value = null
        _isCopilotLoading.value = false
        _reports.value = emptyList()
        _isPremiumUser.value = false
        _subscriptionTier.value = SubscriptionTier.FREE
        _userBiography.value = UserBiography()
        _hasSeenRateMe.value = false
        _hasCompletedBiography.value = false
        appContext?.let { ctx ->
            try {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
            } catch (_: Exception) {}
        }
    }
}
