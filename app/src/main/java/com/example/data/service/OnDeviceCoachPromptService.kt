package com.example.data.service

import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.Generation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Optional on-device Gemini Nano coach helper powered by ML Kit GenAI Prompt API.
 * Checks device FeatureStatus.AVAILABLE before running inference and cleanly releases
 * native resources via [close] when the owning ViewModel is cleared.
 */
class OnDeviceCoachPromptService(
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO
) {

    @Volatile
    private var generativeModel: GenerativeModel? = null

    private fun getOrCreateModel(): GenerativeModel? {
        generativeModel?.let { return it }
        return try {
            Generation.getClient().also { generativeModel = it }
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun isOnDeviceModelAvailable(): Boolean = withContext(ioDispatcher) {
        val model = getOrCreateModel() ?: return@withContext false
        try {
            model.checkStatus() == FeatureStatus.AVAILABLE
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Generates a brief, warm, encouraging dating-confidence tip on-device when Gemini Nano
     * is AVAILABLE on the user's device; returns null cleanly on unsupported devices.
     */
    suspend fun generateEncouragingTip(
        platformName: String,
        vibe: String
    ): String? = withContext(ioDispatcher) {
        val model = getOrCreateModel() ?: return@withContext null
        try {
            if (model.checkStatus() != FeatureStatus.AVAILABLE) {
                return@withContext null
            }
            val safePlatform = platformName.trim().ifBlank { "online dating" }.take(40)
            val safeVibe = vibe.trim().ifBlank { "warm and authentic" }.take(40)
            val prompt =
                "Give one warm, encouraging 1-sentence confidence tip for someone setting up a $safePlatform profile with a $safeVibe vibe."
            val response = model.generateContent(prompt)
            response.candidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    fun close() {
        try {
            generativeModel?.close()
        } catch (_: Throwable) {
        } finally {
            generativeModel = null
        }
    }
}
