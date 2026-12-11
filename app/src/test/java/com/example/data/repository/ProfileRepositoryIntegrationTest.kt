package com.example.data.repository

import com.example.data.model.DatingPlatform
import com.example.data.model.PhotoEdits
import com.example.data.remote.SuiterRemoteDataSource
import com.example.data.service.GeminiOptimizerService
import com.example.ui.ProfileViewModel
import com.example.ui.ScreenState
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileRepositoryIntegrationTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun createRepository(): ProfileRepository {
        val dataSource = SuiterRemoteDataSource(
            baseUrlProvider = { server.url("/").toString() },
            isDebug = true,
            moshi = Moshi.Builder().build(),
            okHttpClient = OkHttpClient.Builder().build(),
            photoAttachmentHelper = com.example.data.remote.PhotoAttachmentHelper(ioDispatcher = testDispatcher),
            ioDispatcher = testDispatcher
        )
        return ProfileRepository(geminiService = GeminiOptimizerService(dataSource))
    }

    @Test
    fun `refreshAuditForEditedPhotos reuses cached audit when inputs unchanged and refetches after edits`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(validAnalyzeJson(overall = 71)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(validAnalyzeJson(overall = 79)))

        val repo = createRepository()
        repo.setPlatform(DatingPlatform.HINGE)
        repo.setUserBio("Trail runner & pasta maker")
        repo.addPhotos(listOf("https://example.com/p1.jpg"))

        repo.runProfileAudit()
        assertEquals(1, server.requestCount)
        assertEquals(71, repo.auditResult.value?.overallScore)

        // No edits or input changes -> must reuse existing audit without a second HTTP call
        repo.refreshAuditForEditedPhotos()
        assertEquals(1, server.requestCount)
        assertEquals(71, repo.auditResult.value?.overallScore)

        // Apply photo edit -> must call /v1/profile/analyze again
        val photoId = repo.userPhotos.value.first().id
        repo.updatePhotoEdits(photoId, PhotoEdits(skinWarmth = 0.5f))
        repo.refreshAuditForEditedPhotos()
        assertEquals(2, server.requestCount)
        assertEquals(79, repo.auditResult.value?.overallScore)
    }

    @Test
    fun `submitPhotosToProfile stays on ANALYZING when audit failed and clears error on retry`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody("""{"error":{"code":"PROVIDER_UNAVAILABLE","message":"Gemini temporarily down","retryable":true}}""")
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(validAnalyzeJson(overall = 84)))

        val repo = createRepository()
        val viewModel = ProfileViewModel(
            repository = repo,
            onDeviceCoachPromptService = com.example.data.service.OnDeviceCoachPromptService(ioDispatcher = testDispatcher)
        )
        viewModel.completeOnboarding(DatingPlatform.HINGE)
        viewModel.addPhotos(listOf("https://example.com/p1.jpg"))

        // Initial audit fails
        viewModel.startProfileAnalysis()
        awaitAuditFinished(viewModel)

        assertEquals(ScreenState.ANALYZING, viewModel.screenState.value)
        assertNull(viewModel.auditResult.value)
        assertEquals("Gemini temporarily down", viewModel.auditError.value)
        assertFalse(viewModel.isAnalyzing.value)

        // Retry succeeds (via submitPhotosToProfile or retryProfileAudit)
        viewModel.retryProfileAudit()
        awaitAuditFinished(viewModel)

        assertNull(viewModel.auditError.value)
        assertNotNull(viewModel.auditResult.value)
        assertEquals(84, viewModel.auditResult.value?.overallScore)

        viewModel.submitPhotosToProfile()
        awaitAuditFinished(viewModel)
        assertEquals(ScreenState.SCORE_REVEAL, viewModel.screenState.value)
    }

    private fun kotlinx.coroutines.test.TestScope.awaitAuditFinished(viewModel: ProfileViewModel) {
        val deadline = System.currentTimeMillis() + 5_000L
        advanceUntilIdle()
        while (viewModel.isAnalyzing.value && System.currentTimeMillis() < deadline) {
            Thread.sleep(15)
            advanceUntilIdle()
        }
    }

    @Test
    fun `copilot passes tone parameter and clears error on subsequent success`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setBody("""{"error":{"code":"INTERNAL_ERROR","message":"Unexpected error","retryable":false}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "replies": [
                        {
                          "id": "reply-1",
                          "style": "High Banter",
                          "text": "Bold sourdough claim—prove it.",
                          "reason": "Playful challenge"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val repo = createRepository()
        repo.askCopilot("Best sourdough in town", isReplyMode = false, tone = "High Banter")
        assertEquals("Unexpected error", repo.copilotError.value)
        assertTrue(repo.copilotReplies.value.isEmpty())
        assertFalse(repo.isCopilotLoading.value)

        repo.askCopilot("Best sourdough in town", isReplyMode = false, tone = "High Banter")
        assertNull(repo.copilotError.value)
        assertEquals(1, repo.copilotReplies.value.size)
        assertFalse(repo.isCopilotLoading.value)

        server.takeRequest()
        val secondReq = server.takeRequest()
        val body = secondReq.body.readUtf8()
        assertTrue(body.contains("\"tone\":\"High Banter\""))
        assertTrue(body.contains("\"matchContext\":\"Best sourdough in town\""))
    }

    private fun validAnalyzeJson(overall: Int): String {
        return """
            {
              "overallScore": $overall,
              "photoQualityScore": $overall,
              "diversityScore": 70,
              "bioHookScore": 75,
              "firstImpressionScore": $overall,
              "leadPhotoIndex": 0,
              "recommendedOrder": [0],
              "summaryTitle": "Audit Title",
              "topStrength": "Great warmth",
              "topFix": "Add variety",
              "freeInsight": "Keep smiling",
              "premiumLockedCount": 4,
              "visualAnalysisPerformed": false,
              "limitations": ["Metadata only"],
              "detailedPhotoAudits": [
                {
                  "photoIndex": 0,
                  "label": "Photo #1",
                  "isLeadPick": true,
                  "ratingScore": $overall,
                  "honestCritique": "Critique",
                  "strengths": ["Smile"],
                  "flags": [],
                  "actionTip": "Tip"
                }
              ]
            }
        """.trimIndent()
    }
}
