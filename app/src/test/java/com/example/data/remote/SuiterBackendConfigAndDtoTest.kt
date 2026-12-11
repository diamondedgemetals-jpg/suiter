package com.example.data.remote

import com.example.data.model.DatingPlatform
import com.example.data.model.PhotoEdits
import com.example.data.model.UserBiography
import com.example.data.model.UserPhoto
import com.squareup.moshi.Moshi
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class SuiterBackendConfigAndDtoTest {

    private lateinit var server: MockWebServer
    private val moshi: Moshi = Moshi.Builder().build()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `validateBaseUrl enforces https in release and loopback http only in debug`() {
        // Release mode
        assertEquals(
            "https://suiter-api.onrender.com/",
            SuiterBackendConfig.validateBaseUrl("  https://suiter-api.onrender.com  ", isDebug = false)
        )
        assertEquals(
            "https://suiter-api.onrender.com/v1/",
            SuiterBackendConfig.validateBaseUrl("https://suiter-api.onrender.com/v1", isDebug = false)
        )
        assertNull(SuiterBackendConfig.validateBaseUrl("http://10.0.2.2:8080/", isDebug = false))
        assertNull(SuiterBackendConfig.validateBaseUrl("http://localhost:8080/", isDebug = false))
        assertNull(SuiterBackendConfig.validateBaseUrl("http://127.0.0.1:8080/", isDebug = false))
        assertNull(SuiterBackendConfig.validateBaseUrl("http://example.com/", isDebug = false))
        assertNull(SuiterBackendConfig.validateBaseUrl("", isDebug = false))
        assertNull(SuiterBackendConfig.validateBaseUrl("   ", isDebug = false))

        // Debug mode
        assertEquals(
            "http://10.0.2.2:8080/",
            SuiterBackendConfig.validateBaseUrl("http://10.0.2.2:8080", isDebug = true)
        )
        assertEquals(
            "http://localhost:8080/",
            SuiterBackendConfig.validateBaseUrl("http://localhost:8080/", isDebug = true)
        )
        assertEquals(
            "http://127.0.0.1:8080/",
            SuiterBackendConfig.validateBaseUrl("http://127.0.0.1:8080", isDebug = true)
        )
        assertNull(SuiterBackendConfig.validateBaseUrl("http://example.com:8080/", isDebug = true))
        assertNull(SuiterBackendConfig.validateBaseUrl("ftp://localhost:8080/", isDebug = true))
        assertNull(SuiterBackendConfig.validateBaseUrl("https://user:pass@example.com/", isDebug = true))
        assertNull(SuiterBackendConfig.validateBaseUrl("https://example.com/?token=123", isDebug = true))
    }

    @Test
    fun `blank or invalid base url returns BACKEND_NOT_CONFIGURED without crashing at init`() = runTest {
        val dataSource = SuiterRemoteDataSource(
            baseUrlProvider = { "" },
            isDebug = false
        )

        val result = dataSource.generateBioRewrites("Coffee lover", DatingPlatform.HINGE, null)
        assertTrue(result is BackendResult.Error)
        val error = result as BackendResult.Error
        assertEquals("BACKEND_NOT_CONFIGURED", error.code)
        assertFalse(error.retryable)
    }

    @Test
    fun `release mode cleartext http url returns BACKEND_NOT_CONFIGURED`() = runTest {
        val releaseCleartextSource = SuiterRemoteDataSource(
            baseUrlProvider = { "http://example.com/" },
            isDebug = false
        )

        val result = releaseCleartextSource.checkHealth()
        assertTrue(result is BackendResult.Error)
        val error = result as BackendResult.Error
        assertEquals("BACKEND_NOT_CONFIGURED", error.code)
        assertFalse(error.retryable)
    }

    @Test
    fun `moshi serializes and deserializes all v1 DTOs accurately`() {
        val analyzeRequest = AnalyzeMetadataDto(
            platform = "HINGE",
            currentBio = "Coffee and trail runs",
            biography = BiographyContextDto(age = 29, jobTitle = "Designer", datingVibe = "Flirtatious, and funny"),
            photoSlots = listOf(
                PhotoSlotMetadataDto(
                    index = 0,
                    detectedAspect = "Portrait",
                    isEdited = true,
                    editBadges = listOf("Warm Glow +40%"),
                    hasImageAttachment = false
                )
            )
        )
        val metadataAdapter = moshi.adapter(AnalyzeMetadataDto::class.java)
        val roundTrippedMetadata = metadataAdapter.fromJson(metadataAdapter.toJson(analyzeRequest))
        assertEquals(analyzeRequest, roundTrippedMetadata)

        val responseJson = """
            {
              "overallScore": 74,
              "photoQualityScore": 72,
              "diversityScore": 70,
              "bioHookScore": 80,
              "firstImpressionScore": 75,
              "leadPhotoIndex": 0,
              "recommendedOrder": [0],
              "summaryTitle": "Strong Start",
              "topStrength": "Warm bio hook",
              "topFix": "Add more lifestyle variety",
              "freeInsight": "Pair bio with an action shot",
              "premiumLockedCount": 4,
              "visualAnalysisPerformed": false,
              "limitations": ["No local image bytes attached; metadata-only audit performed."],
              "detailedPhotoAudits": [
                {
                  "photoIndex": 0,
                  "label": "Photo #1",
                  "isLeadPick": true,
                  "ratingScore": 72,
                  "honestCritique": "Metadata-based tip",
                  "strengths": ["Portrait framing"],
                  "flags": ["Pixel inspection skipped"],
                  "actionTip": "Upload a local photo for visual inspection."
                }
              ]
            }
        """.trimIndent()
        val parsed = moshi.adapter(ProfileAnalyzeResponseDto::class.java).fromJson(responseJson)
        assertNotNull(parsed)
        val domain = parsed!!.toDomain()
        assertEquals(74, domain.overallScore)
        assertFalse(domain.visualAnalysisPerformed)
        assertEquals(1, domain.limitations.size)
        assertEquals(1, domain.detailedPhotoAudits.size)
    }

    @Test
    fun `analyzeProfile with remote https URIs marks hasImageAttachment false and never leaks URIs`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "overallScore": 68,
                      "photoQualityScore": 66,
                      "diversityScore": 65,
                      "bioHookScore": 75,
                      "firstImpressionScore": 67,
                      "leadPhotoIndex": 0,
                      "recommendedOrder": [0, 1],
                      "summaryTitle": "Metadata-Assisted Audit",
                      "topStrength": "Specific foodie hook",
                      "topFix": "Upload local photos for visual critique",
                      "freeInsight": "Keep slot 1 smiling",
                      "premiumLockedCount": 4,
                      "visualAnalysisPerformed": false,
                      "limitations": ["Pixel-level inspection skipped for remote gallery URLs."],
                      "detailedPhotoAudits": [
                        {
                          "photoIndex": 0,
                          "label": "Photo #1",
                          "isLeadPick": true,
                          "ratingScore": 66,
                          "honestCritique": "Metadata only",
                          "strengths": ["Portrait aspect"],
                          "flags": [],
                          "actionTip": "Use local gallery image"
                        },
                        {
                          "photoIndex": 1,
                          "label": "Photo #2",
                          "isLeadPick": false,
                          "ratingScore": 65,
                          "honestCritique": "Metadata only",
                          "strengths": ["Secondary slot"],
                          "flags": [],
                          "actionTip": "Add candid shot"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val dataSource = createDataSource()
        val photos = listOf(
            UserPhoto(id = "1", uriString = "https://images.unsplash.com/photo-123", edits = PhotoEdits(skinWarmth = 0.4f)),
            UserPhoto(id = "2", uriString = "content://media/external/images/media/999")
        )

        val result = dataSource.analyzeProfile(
            photos = photos,
            currentBio = "Weekend hiker & taco fan",
            platform = DatingPlatform.HINGE,
            biography = UserBiography(birthYear = 1996, age = 30, jobTitle = "Engineer")
        )

        assertTrue(result is BackendResult.Success)
        val audit = (result as BackendResult.Success).data
        assertFalse(audit.visualAnalysisPerformed)
        assertTrue(audit.limitations.isNotEmpty())

        val recorded = server.takeRequest()
        assertEquals("/v1/profile/analyze", recorded.path)
        val bodyString = recorded.body.readUtf8()
        assertFalse("Remote URL must not be sent", bodyString.contains("unsplash.com"))
        assertFalse("content:// URI must never be sent", bodyString.contains("content://"))
        assertTrue(bodyString.contains("\"hasImageAttachment\":false"))
        assertTrue(bodyString.contains("\"Warm Glow +40%\""))
    }

    @Test
    fun `http 4xx and 5xx error envelopes are parsed cleanly without fabricating results`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"code":"VALIDATION_ERROR","message":"originalBio or biography context is required.","requestId":"req-1","retryable":false}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"error":{"code":"RATE_LIMITED","message":"Rate limit exceeded. Try again shortly.","requestId":"req-2","retryable":true}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody("""{"error":{"code":"PROVIDER_UNAVAILABLE","message":"AI service temporarily unavailable.","requestId":"req-3","retryable":true}}""")
        )

        val dataSource = createDataSource()

        val err400 = dataSource.generateBioRewrites("", DatingPlatform.ALL, null) as BackendResult.Error
        assertEquals("VALIDATION_ERROR", err400.code)
        assertEquals(400, err400.httpStatus)
        assertFalse(err400.retryable)

        val err429 = dataSource.generateHingePrompts("Hiking", null) as BackendResult.Error
        assertEquals("RATE_LIMITED", err429.code)
        assertEquals(429, err429.httpStatus)
        assertTrue(err429.retryable)

        val err503 = dataSource.generateCopilotReplies("Hey!", false, "Funny") as BackendResult.Error
        assertEquals("PROVIDER_UNAVAILABLE", err503.code)
        assertEquals(503, err503.httpStatus)
        assertTrue(err503.retryable)
    }

    @Test
    fun `malformed error json and malformed 200 json do not crash`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("<html>Bad Gateway</html>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{not valid json"))

        val dataSource = createDataSource()

        val err500 = dataSource.generateBioRewrites("Hi", DatingPlatform.TINDER, null) as BackendResult.Error
        assertEquals("INTERNAL_ERROR", err500.code)
        assertEquals(500, err500.httpStatus)
        assertTrue(err500.retryable)

        val malformed200 = dataSource.generateHingePrompts("Hi", null) as BackendResult.Error
        assertEquals("INVALID_RESPONSE", malformed200.code)
        assertTrue(malformed200.retryable)
    }

    @Test
    fun `timeout and offline network failures return retryable errors without crashing`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val shortTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(500, TimeUnit.MILLISECONDS)
            .readTimeout(250, TimeUnit.MILLISECONDS)
            .writeTimeout(500, TimeUnit.MILLISECONDS)
            .callTimeout(500, TimeUnit.MILLISECONDS)
            .build()

        val timeoutSource = SuiterRemoteDataSource(
            baseUrlProvider = { server.url("/").toString() },
            isDebug = true,
            moshi = moshi,
            okHttpClient = shortTimeoutClient
        )

        val timeoutResult = timeoutSource.generateCopilotReplies("Loves dogs", false, "Funny")
        assertTrue(timeoutResult is BackendResult.Error)
        val timeoutErr = timeoutResult as BackendResult.Error
        assertTrue(timeoutErr.code == "TIMEOUT" || timeoutErr.code == "NETWORK_ERROR")
        assertTrue(timeoutErr.retryable)

        // Shutdown server to simulate offline/unreachable host
        server.shutdown()
        val offlineResult = timeoutSource.checkHealth()
        assertTrue(offlineResult is BackendResult.Error)
        val offlineErr = offlineResult as BackendResult.Error
        assertTrue(offlineErr.code == "NETWORK_UNAVAILABLE" || offlineErr.code == "NETWORK_ERROR")
        assertTrue(offlineErr.retryable)
    }

    private fun createDataSource(): SuiterRemoteDataSource {
        return SuiterRemoteDataSource(
            baseUrlProvider = { server.url("/").toString() },
            isDebug = true,
            moshi = moshi,
            okHttpClient = OkHttpClient.Builder().build()
        )
    }
}
