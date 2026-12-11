package com.suiter.backend

import com.suiter.backend.config.AppConfig
import com.suiter.backend.config.AuthMode
import com.suiter.backend.gemini.GeminiClient
import com.suiter.backend.models.*
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ApiIntegrationTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun wrapGeminiResponse(innerJson: String): String {
        val escaped = json.encodeToString(kotlinx.serialization.serializer<String>(), innerJson)
        return """{"candidates":[{"content":{"parts":[{"text":$escaped}]}}]}"""
    }

    private fun sampleJpegBytes(size: Int = 64): ByteArray {
        val bytes = ByteArray(size)
        bytes[0] = 0xFF.toByte()
        bytes[1] = 0xD8.toByte()
        bytes[2] = 0xFF.toByte()
        bytes[3] = 0xE0.toByte()
        return bytes
    }

    private fun samplePngBytes(size: Int = 64): ByteArray {
        val bytes = ByteArray(size)
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        sig.copyInto(bytes)
        return bytes
    }

    private fun sampleWebpBytes(size: Int = 64): ByteArray {
        val bytes = ByteArray(size)
        "RIFF".toByteArray().copyInto(bytes, 0)
        "WEBP".toByteArray().copyInto(bytes, 8)
        return bytes
    }

    @Test
    fun `GET health returns 200 ok JSON even without GEMINI_API_KEY and with AUTH_MODE shared_token`() = testApplication {
        val cfg = AppConfig(
            geminiApiKey = "",
            authMode = AuthMode.SHARED_TOKEN,
            apiSharedToken = "secret-token"
        )
        application {
            configureApplication(cfg, GeminiClient(cfg, MockEngine { respond("{}", HttpStatusCode.OK) }))
        }

        val response = client.get("/health")
        assertEquals(HttpStatusCode.OK, response.status)
        val body = json.decodeFromString<HealthResponseDto>(response.bodyAsText())
        assertEquals("ok", body.status)
        assertEquals("suiter-backend", body.service)
        assertEquals("v1", body.version)
    }

    @Test
    fun `POST bio rewrites returns 400 on empty payload and invalid platform and 200 on success`() = testApplication {
        val geminiPayload = """
            {
              "rewrites": [
                {
                  "id": "bio-1",
                  "tone": "Flirtatious, and funny",
                  "targetApp": "Hinge",
                  "bioText": "Engineer by day, taco critic by night.",
                  "whyItWorks": "Playful opener hook."
                },
                {
                  "id": "bio-2",
                  "tone": "Confident & Direct",
                  "targetApp": "Hinge",
                  "bioText": "Always down for climbing and espresso.",
                  "whyItWorks": "Clear lifestyle signal."
                },
                {
                  "id": "bio-3",
                  "tone": "Thoughtful & Genuine",
                  "targetApp": "Hinge",
                  "bioText": "Tell me your favorite hidden spot in the city.",
                  "whyItWorks": "Easy question prompt."
                }
              ]
            }
        """.trimIndent()
        val cfg = AppConfig(geminiApiKey = "test-key")
        val mockEngine = MockEngine {
            respond(
                content = wrapGeminiResponse(geminiPayload),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }

        // Empty bio and no biography -> 400 VALIDATION_ERROR
        val emptyResp = client.post("/v1/bio/rewrites") {
            contentType(ContentType.Application.Json)
            setBody("""{"originalBio":"   ","platform":"HINGE"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, emptyResp.status)
        assertEquals("VALIDATION_ERROR", json.decodeFromString<ErrorEnvelopeDto>(emptyResp.bodyAsText()).error.code)

        // Unknown platform -> 400 VALIDATION_ERROR
        val badPlatform = client.post("/v1/bio/rewrites") {
            contentType(ContentType.Application.Json)
            setBody("""{"originalBio":"Hello world","platform":"UNKNOWN_APP"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, badPlatform.status)

        // Underage biography -> 400 VALIDATION_ERROR
        val underageResp = client.post("/v1/bio/rewrites") {
            contentType(ContentType.Application.Json)
            setBody("""{"originalBio":"Hello","platform":"HINGE","biography":{"age":17}}""")
        }
        assertEquals(HttpStatusCode.BadRequest, underageResp.status)

        // Success -> 200 OK
        val okResp = client.post("/v1/bio/rewrites") {
            contentType(ContentType.Application.Json)
            setBody("""{"originalBio":"Engineer who loves tacos","platform":"HINGE"}""")
        }
        assertEquals(HttpStatusCode.OK, okResp.status)
        val parsed = json.decodeFromString<BioRewritesResponseDto>(okResp.bodyAsText())
        assertEquals(3, parsed.rewrites.size)
        assertEquals("bio-1", parsed.rewrites[0].id)
    }

    @Test
    fun `POST hinge-prompts returns 200 DTO`() = testApplication {
        val geminiPayload = """
            {
              "prompts": [
                {
                  "promptQuestion": "Together, we could...",
                  "promptAnswer": "Rank the city's best tacos.",
                  "category": "Instant First Date Concept"
                },
                {
                  "promptQuestion": "Dating me is like...",
                  "promptAnswer": "Finding $20 in your winter coat.",
                  "category": "Charming Humor"
                },
                {
                  "promptQuestion": "I'll pick up the first round if...",
                  "promptAnswer": "You bring a wild travel story.",
                  "category": "Low-Stakes Hook"
                }
              ]
            }
        """.trimIndent()
        val cfg = AppConfig(geminiApiKey = "test-key")
        val mockEngine = MockEngine {
            respond(
                content = wrapGeminiResponse(geminiPayload),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }

        val resp = client.post("/v1/hinge-prompts") {
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"","biography":{"hobbies":"Tacos and climbing"}}""")
        }
        assertEquals(HttpStatusCode.OK, resp.status)
        val parsed = json.decodeFromString<HingePromptsResponseDto>(resp.bodyAsText())
        assertEquals(3, parsed.prompts.size)
    }

    @Test
    fun `POST copilot replies runs safety guardrail before Gemini and returns refusal`() = testApplication {
        var geminiCalled = false
        val geminiPayload = """
            {
              "replies": [
                {
                  "id": "reply-1",
                  "style": "Flirtatious, and Funny Opener",
                  "text": "Bold claim on best sourdough!",
                  "reason": "Playful curiosity."
                }
              ]
            }
        """.trimIndent()
        val cfg = AppConfig(geminiApiKey = "test-key")
        val mockEngine = MockEngine {
            geminiCalled = true
            respond(
                content = wrapGeminiResponse(geminiPayload),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }

        // Guardrail triggered -> 200 OK with id="refusal", Gemini NOT called
        val refusalResp = client.post("/v1/copilot/replies") {
            contentType(ContentType.Application.Json)
            setBody("""{"matchContext":"Send nude explicit messages","isReplyMode":false}""")
        }
        assertEquals(HttpStatusCode.OK, refusalResp.status)
        assertFalse(geminiCalled)
        val refusalDto = json.decodeFromString<CopilotRepliesResponseDto>(refusalResp.bodyAsText())
        assertEquals(1, refusalDto.replies.size)
        assertEquals("refusal", refusalDto.replies[0].id)

        // Blank matchContext -> 400 VALIDATION_ERROR
        val blankResp = client.post("/v1/copilot/replies") {
            contentType(ContentType.Application.Json)
            setBody("""{"matchContext":"   ","isReplyMode":true}""")
        }
        assertEquals(HttpStatusCode.BadRequest, blankResp.status)

        // Valid request -> calls Gemini
        val okResp = client.post("/v1/copilot/replies") {
            contentType(ContentType.Application.Json)
            setBody("""{"matchContext":"Loves golden retrievers and sourdough","isReplyMode":false,"tone":"Funny"}""")
        }
        assertEquals(HttpStatusCode.OK, okResp.status)
        assertTrue(geminiCalled)
        val okDto = json.decodeFromString<CopilotRepliesResponseDto>(okResp.bodyAsText())
        assertEquals("reply-1", okDto.replies[0].id)
    }

    @Test
    fun `POST profile analyze validates multipart, magic bytes, visualAnalysisPerformed, and clamps scores`() = testApplication {
        val geminiAnalyzeResponse = """
            {
              "overallScore": 120,
              "photoQualityScore": 85,
              "diversityScore": -5,
              "bioHookScore": 77,
              "firstImpressionScore": 80,
              "leadPhotoIndex": 99,
              "recommendedOrder": [1, 1, 5],
              "summaryTitle": "Strong Lead Potential",
              "topStrength": "Natural outdoor smile.",
              "topFix": "Add a full-body shot.",
              "freeInsight": "Keep slot 1 bright.",
              "premiumLockedCount": 4,
              "visualAnalysisPerformed": true,
              "limitations": [],
              "detailedPhotoAudits": [
                {
                  "photoIndex": 0,
                  "label": "Photo #1",
                  "isLeadPick": false,
                  "ratingScore": 150,
                  "honestCritique": "Great smile.",
                  "strengths": ["Warm light"],
                  "flags": [],
                  "actionTip": "Crop slightly closer."
                },
                {
                  "photoIndex": 1,
                  "label": "Photo #2",
                  "isLeadPick": false,
                  "ratingScore": 70,
                  "honestCritique": "Good context.",
                  "strengths": ["Active hobby"],
                  "flags": ["Slightly blurry"],
                  "actionTip": "Use higher shutter speed."
                },
                {
                  "photoIndex": 2,
                  "label": "Photo #3",
                  "isLeadPick": true,
                  "ratingScore": 65,
                  "honestCritique": "Social proof.",
                  "strengths": ["Group vibe"],
                  "flags": [],
                  "actionTip": "Keep as slot 3."
                }
              ]
            }
        """.trimIndent()
        val cfg = AppConfig(geminiApiKey = "test-key")
        val mockEngine = MockEngine {
            respond(
                content = wrapGeminiResponse(geminiAnalyzeResponse),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }

        // 1. Valid JPEG, PNG, WebP upload -> 200 OK with clamped scores & normalized permutation
        val metaWithImages = """
            {
              "platform": "HINGE",
              "currentBio": "Coffee and climbing.",
              "photoSlots": [
                {"index": 0, "detectedAspect": "Portrait", "isEdited": true, "editBadges": ["Warm Glow +20%"], "hasImageAttachment": true},
                {"index": 1, "detectedAspect": "Portrait", "isEdited": false, "editBadges": [], "hasImageAttachment": true},
                {"index": 2, "detectedAspect": "Landscape", "isEdited": false, "editBadges": [], "hasImageAttachment": true}
              ]
            }
        """.trimIndent()
        val okResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", metaWithImages)
                        append("photos", sampleJpegBytes(1_500_000), Headers.build {
                            append(HttpHeaders.ContentType, "image/jpeg")
                            append(HttpHeaders.ContentDisposition, "filename=\"p0.jpg\"")
                        })
                        append("photos", samplePngBytes(), Headers.build {
                            append(HttpHeaders.ContentType, "image/png")
                            append(HttpHeaders.ContentDisposition, "filename=\"p1.png\"")
                        })
                        append("photos", sampleWebpBytes(), Headers.build {
                            append(HttpHeaders.ContentType, "image/webp")
                            append(HttpHeaders.ContentDisposition, "filename=\"p2.webp\"")
                        })
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.OK, okResp.status)
        val parsed = json.decodeFromString<ProfileAnalyzeResponseDto>(okResp.bodyAsText())
        assertTrue(parsed.visualAnalysisPerformed)
        assertEquals(100, parsed.overallScore)
        assertEquals(0, parsed.diversityScore)
        assertEquals(2, parsed.leadPhotoIndex) // clamped from 99 to 2
        assertEquals(listOf(1, 0, 2), parsed.recommendedOrder)
        assertEquals(3, parsed.detailedPhotoAudits.size)
        assertEquals(100, parsed.detailedPhotoAudits[0].ratingScore)
        assertTrue(parsed.detailedPhotoAudits[2].isLeadPick)

        // 2. No image attachments -> 200 OK with visualAnalysisPerformed=false and explicit limitations
        val metaNoImages = """
            {
              "platform": "HINGE",
              "currentBio": "Coffee and climbing.",
              "photoSlots": [
                {"index": 0, "detectedAspect": "Portrait", "isEdited": false, "editBadges": [], "hasImageAttachment": false},
                {"index": 1, "detectedAspect": "Portrait", "isEdited": false, "editBadges": [], "hasImageAttachment": false},
                {"index": 2, "detectedAspect": "Portrait", "isEdited": false, "editBadges": [], "hasImageAttachment": false}
              ]
            }
        """.trimIndent()
        val noImgResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", metaNoImages)
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.OK, noImgResp.status)
        val noImgDto = json.decodeFromString<ProfileAnalyzeResponseDto>(noImgResp.bodyAsText())
        assertFalse(noImgDto.visualAnalysisPerformed)
        assertTrue(noImgDto.limitations.any { it.contains("Pixel-level", ignoreCase = true) })

        // 3. Invalid magic bytes despite image/jpeg Content-Type -> 415 UNSUPPORTED_MEDIA_TYPE
        val metaOneImage = """
            {
              "platform": "HINGE",
              "currentBio": "Coffee",
              "photoSlots": [
                {"index": 0, "detectedAspect": "Portrait", "isEdited": false, "editBadges": [], "hasImageAttachment": true}
              ]
            }
        """.trimIndent()
        val badMagicResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", metaOneImage)
                        append("photos", "NOT_AN_IMAGE_PAYLOAD".toByteArray(), Headers.build {
                            append(HttpHeaders.ContentType, "image/jpeg")
                            append(HttpHeaders.ContentDisposition, "filename=\"fake.jpg\"")
                        })
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.UnsupportedMediaType, badMagicResp.status)
        assertEquals("UNSUPPORTED_MEDIA_TYPE", json.decodeFromString<ErrorEnvelopeDto>(badMagicResp.bodyAsText()).error.code)

        // 4. Empty photoSlots -> 400 VALIDATION_ERROR
        val emptySlotsResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", """{"platform":"HINGE","currentBio":"Coffee","photoSlots":[]}""")
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.BadRequest, emptySlotsResp.status)
        assertEquals("VALIDATION_ERROR", json.decodeFromString<ErrorEnvelopeDto>(emptySlotsResp.bodyAsText()).error.code)

        // 5. Mismatched attachment count -> 400 VALIDATION_ERROR
        val mismatchResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", metaOneImage)
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.BadRequest, mismatchResp.status)
        assertEquals("VALIDATION_ERROR", json.decodeFromString<ErrorEnvelopeDto>(mismatchResp.bodyAsText()).error.code)
    }

    @Test
    fun `rejects oversized JSON and oversized multipart payloads with 413 PAYLOAD_TOO_LARGE`() = testApplication {
        val cfg = AppConfig(geminiApiKey = "test-key")
        application {
            configureApplication(cfg, GeminiClient(cfg, MockEngine { respond("{}", HttpStatusCode.OK) }))
        }

        // JSON > 64 KB
        val hugeBio = "a".repeat(70_000)
        val hugeJsonResp = client.post("/v1/bio/rewrites") {
            contentType(ContentType.Application.Json)
            setBody("""{"originalBio":"$hugeBio","platform":"HINGE"}""")
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, hugeJsonResp.status)
        assertEquals("PAYLOAD_TOO_LARGE", json.decodeFromString<ErrorEnvelopeDto>(hugeJsonResp.bodyAsText()).error.code)

        // Single photo > 2 MB
        val metaOneImage = """
            {
              "platform": "HINGE",
              "currentBio": "Coffee",
              "photoSlots": [
                {"index": 0, "detectedAspect": "Portrait", "isEdited": false, "editBadges": [], "hasImageAttachment": true}
              ]
            }
        """.trimIndent()
        val oversizedPhoto = sampleJpegBytes(2_100_000)
        val hugePhotoResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", metaOneImage)
                        append("photos", oversizedPhoto, Headers.build {
                            append(HttpHeaders.ContentType, "image/jpeg")
                            append(HttpHeaders.ContentDisposition, "filename=\"big.jpg\"")
                        })
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, hugePhotoResp.status)
        assertEquals("PAYLOAD_TOO_LARGE", json.decodeFromString<ErrorEnvelopeDto>(hugePhotoResp.bodyAsText()).error.code)

        // Total multipart > 10 MB (6 photos * 1.8 MB = 10.8 MB)
        val sixSlotsMeta = """
            {
              "platform": "HINGE",
              "currentBio": "Coffee",
              "photoSlots": [
                {"index": 0, "hasImageAttachment": true},
                {"index": 1, "hasImageAttachment": true},
                {"index": 2, "hasImageAttachment": true},
                {"index": 3, "hasImageAttachment": true},
                {"index": 4, "hasImageAttachment": true},
                {"index": 5, "hasImageAttachment": true}
              ]
            }
        """.trimIndent()
        val eachPhoto = sampleJpegBytes(1_800_000)
        val hugeTotalResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", sixSlotsMeta)
                        for (i in 0..5) {
                            append("photos", eachPhoto, Headers.build {
                                append(HttpHeaders.ContentType, "image/jpeg")
                                append(HttpHeaders.ContentDisposition, "filename=\"p$i.jpg\"")
                            })
                        }
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, hugeTotalResp.status)

        // Multipart metadata > 64 KB -> 413 PAYLOAD_TOO_LARGE
        val hugeMeta = """{"platform":"HINGE","currentBio":"${"x".repeat(70_000)}","photoSlots":[{"index":0,"hasImageAttachment":false}]}"""
        val hugeMetaResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", hugeMeta)
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, hugeMetaResp.status)
        assertEquals("PAYLOAD_TOO_LARGE", json.decodeFromString<ErrorEnvelopeDto>(hugeMetaResp.bodyAsText()).error.code)
    }

    @Test
    fun `maps missing API key, upstream 429, and malformed Gemini JSON to 503 and 502`() = testApplication {
        // 1. Missing key -> 503 PROVIDER_UNAVAILABLE
        val missingKeyCfg = AppConfig(geminiApiKey = "")
        application {
            configureApplication(missingKeyCfg, GeminiClient(missingKeyCfg, MockEngine { respond("{}", HttpStatusCode.OK) }))
        }
        val missingResp = client.post("/v1/hinge-prompts") {
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee lover"}""")
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, missingResp.status)
        assertEquals("PROVIDER_UNAVAILABLE", json.decodeFromString<ErrorEnvelopeDto>(missingResp.bodyAsText()).error.code)
    }

    @Test
    fun `maps upstream 429 quota to 503 PROVIDER_QUOTA_EXCEEDED`() = testApplication {
        val cfg = AppConfig(geminiApiKey = "test-key")
        val mockEngine = MockEngine {
            respond(
                content = """{"error":{"status":"RESOURCE_EXHAUSTED"}}""",
                status = HttpStatusCode.TooManyRequests,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }
        val resp = client.post("/v1/hinge-prompts") {
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee lover"}""")
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, resp.status)
        assertEquals("PROVIDER_QUOTA_EXCEEDED", json.decodeFromString<ErrorEnvelopeDto>(resp.bodyAsText()).error.code)
    }

    @Test
    fun `maps malformed Gemini JSON to 502 PROVIDER_BAD_RESPONSE`() = testApplication {
        val cfg = AppConfig(geminiApiKey = "test-key")
        val mockEngine = MockEngine {
            respond(
                content = wrapGeminiResponse("{not valid json"),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }
        val resp = client.post("/v1/hinge-prompts") {
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee lover"}""")
        }
        assertEquals(HttpStatusCode.BadGateway, resp.status)
        assertEquals("PROVIDER_BAD_RESPONSE", json.decodeFromString<ErrorEnvelopeDto>(resp.bodyAsText()).error.code)
    }

    @Test
    fun `rate limiter uses rightmost X-Forwarded-For IP and returns 429 with Retry-After`() = testApplication {
        val cfg = AppConfig(
            geminiApiKey = "test-key",
            rateLimitPerMinute = 2,
            rateLimitDailyMax = 10,
            trustProxyHeaders = true
        )
        val promptsJson = """{"prompts":[{"promptQuestion":"Q","promptAnswer":"A","category":"C"}]}"""
        val mockEngine = MockEngine {
            respond(
                content = wrapGeminiResponse(promptsJson),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }

        // Attacker tries spoofing leftmost IP while rightmost proxy-appended IP stays 198.51.100.77
        val r1 = client.post("/v1/hinge-prompts") {
            header("X-Forwarded-For", "1.1.1.1, 198.51.100.77")
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.OK, r1.status)

        val r2 = client.post("/v1/hinge-prompts") {
            header("X-Forwarded-For", "2.2.2.2, 198.51.100.77")
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.OK, r2.status)

        val r3 = client.post("/v1/hinge-prompts") {
            header("X-Forwarded-For", "3.3.3.3, 198.51.100.77")
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.TooManyRequests, r3.status)
        assertNotNull(r3.headers[HttpHeaders.RetryAfter])
        assertEquals("RATE_LIMITED", json.decodeFromString<ErrorEnvelopeDto>(r3.bodyAsText()).error.code)

        // Different rightmost IP succeeds
        val rOther = client.post("/v1/hinge-prompts") {
            header("X-Forwarded-For", "3.3.3.3, 198.51.100.88")
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.OK, rOther.status)
    }

    @Test
    fun `optional AUTH_MODE shared_token enforces Bearer token on v1 routes`() = testApplication {
        val cfg = AppConfig(
            geminiApiKey = "test-key",
            authMode = AuthMode.SHARED_TOKEN,
            apiSharedToken = "super-secret-staging-token"
        )
        val promptsJson = """{"prompts":[{"promptQuestion":"Q","promptAnswer":"A","category":"C"}]}"""
        val mockEngine = MockEngine {
            respond(
                content = wrapGeminiResponse(promptsJson),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }

        // Missing token -> 401 UNAUTHORIZED
        val noAuth = client.post("/v1/hinge-prompts") {
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, noAuth.status)
        assertEquals("UNAUTHORIZED", json.decodeFromString<ErrorEnvelopeDto>(noAuth.bodyAsText()).error.code)

        // Wrong token -> 401 UNAUTHORIZED
        val badAuth = client.post("/v1/hinge-prompts") {
            header(HttpHeaders.Authorization, "Bearer wrong-token")
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, badAuth.status)

        // Valid token -> 200 OK
        val okAuth = client.post("/v1/hinge-prompts") {
            header(HttpHeaders.Authorization, "Bearer super-secret-staging-token")
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.OK, okAuth.status)
    }

    @Test
    fun `multipart edge cases - duplicate metadata, metadata after photos, over 6 photos, truncated WebP, oversized FormItem`() = testApplication {
        val analyzeJson = """
            {
              "overallScore": 75,
              "photoQualityScore": 78,
              "diversityScore": 65,
              "bioHookScore": 80,
              "firstImpressionScore": 76,
              "leadPhotoIndex": 0,
              "recommendedOrder": [0],
              "summaryTitle": "Solid Lead",
              "topStrength": "Natural smile",
              "topFix": "Add variety",
              "freeInsight": "Keep slot 1 bright",
              "premiumLockedCount": 4,
              "visualAnalysisPerformed": true,
              "limitations": [],
              "detailedPhotoAudits": [
                {
                  "photoIndex": 0,
                  "label": "Photo #1",
                  "isLeadPick": true,
                  "ratingScore": 78,
                  "honestCritique": "Clean framing",
                  "strengths": ["Good lighting"],
                  "flags": [],
                  "actionTip": "Keep as lead"
                }
              ]
            }
        """.trimIndent()
        val cfg = AppConfig(geminiApiKey = "test-key")
        val mockEngine = MockEngine {
            respond(
                content = wrapGeminiResponse(analyzeJson),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }

        val oneSlotMeta = """{"platform":"HINGE","currentBio":"Coffee","photoSlots":[{"index":0,"hasImageAttachment":true}]}"""

        // 1. metadata sent AFTER photos -> 200 OK
        val metaAfterPhotos = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("photos", sampleJpegBytes(), Headers.build {
                            append(HttpHeaders.ContentType, "image/jpeg")
                            append(HttpHeaders.ContentDisposition, "filename=\"p0.jpg\"")
                        })
                        append("metadata", oneSlotMeta)
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.OK, metaAfterPhotos.status)
        assertTrue(json.decodeFromString<ProfileAnalyzeResponseDto>(metaAfterPhotos.bodyAsText()).visualAnalysisPerformed)

        // 2. Duplicate metadata parts -> 400 VALIDATION_ERROR
        val dupMetaResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", oneSlotMeta)
                        append("metadata", oneSlotMeta)
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.BadRequest, dupMetaResp.status)
        assertEquals("VALIDATION_ERROR", json.decodeFromString<ErrorEnvelopeDto>(dupMetaResp.bodyAsText()).error.code)

        // 3. > 6 photos parts -> 400 VALIDATION_ERROR
        val sevenPhotosResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", oneSlotMeta)
                        for (i in 0..6) {
                            append("photos", sampleJpegBytes(), Headers.build {
                                append(HttpHeaders.ContentType, "image/jpeg")
                                append(HttpHeaders.ContentDisposition, "filename=\"p$i.jpg\"")
                            })
                        }
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.BadRequest, sevenPhotosResp.status)
        assertEquals("VALIDATION_ERROR", json.decodeFromString<ErrorEnvelopeDto>(sevenPhotosResp.bodyAsText()).error.code)

        // 4. Truncated < 12-byte RIFF WebP header -> 415 UNSUPPORTED_MEDIA_TYPE
        val truncatedWebp = "RIFF1234WEB".toByteArray() // 11 bytes
        val truncatedWebpResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", oneSlotMeta)
                        append("photos", truncatedWebp, Headers.build {
                            append(HttpHeaders.ContentType, "image/webp")
                            append(HttpHeaders.ContentDisposition, "filename=\"short.webp\"")
                        })
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.UnsupportedMediaType, truncatedWebpResp.status)
        assertEquals("UNSUPPORTED_MEDIA_TYPE", json.decodeFromString<ErrorEnvelopeDto>(truncatedWebpResp.bodyAsText()).error.code)

        // 5. Oversized unknown FormItem (> 64 KB) -> 413 PAYLOAD_TOO_LARGE
        val hugeUnknownFieldResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", oneSlotMeta)
                        append("extra", "z".repeat(70_000))
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, hugeUnknownFieldResp.status)
        assertEquals("PAYLOAD_TOO_LARGE", json.decodeFromString<ErrorEnvelopeDto>(hugeUnknownFieldResp.bodyAsText()).error.code)

        // 6. Oversized photos sent as FormItem without filename (> 64 KB) -> 413 PAYLOAD_TOO_LARGE
        val hugePhotosFormItemResp = client.post("/v1/profile/analyze") {
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append("metadata", oneSlotMeta)
                        append("photos", "z".repeat(70_000))
                    }
                )
            )
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, hugePhotosFormItemResp.status)
        assertEquals("PAYLOAD_TOO_LARGE", json.decodeFromString<ErrorEnvelopeDto>(hugePhotosFormItemResp.bodyAsText()).error.code)
    }

    @Test
    fun `rate limiter evaluates multiple X-Forwarded-For headers from last header to first`() = testApplication {
        val cfg = AppConfig(
            geminiApiKey = "test-key",
            rateLimitPerMinute = 1,
            rateLimitDailyMax = 10,
            trustProxyHeaders = true
        )
        val promptsJson = """{"prompts":[{"promptQuestion":"Q","promptAnswer":"A","category":"C"}]}"""
        val mockEngine = MockEngine {
            respond(
                content = wrapGeminiResponse(promptsJson),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        application {
            configureApplication(cfg, GeminiClient(cfg, mockEngine))
        }

        // First request with two X-Forwarded-For headers -> rightmost header's rightmost IP (198.51.100.99)
        val r1 = client.post("/v1/hinge-prompts") {
            header("X-Forwarded-For", "1.1.1.1, 203.0.113.10")
            header("X-Forwarded-For", "2.2.2.2, 198.51.100.99")
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.OK, r1.status)

        // Second request changing first XFF header only, keeping rightmost header IP 198.51.100.99 -> 429 RATE_LIMITED
        val r2 = client.post("/v1/hinge-prompts") {
            header("X-Forwarded-For", "9.9.9.9, 203.0.113.20")
            header("X-Forwarded-For", "3.3.3.3, 198.51.100.99")
            contentType(ContentType.Application.Json)
            setBody("""{"bioText":"Coffee"}""")
        }
        assertEquals(HttpStatusCode.TooManyRequests, r2.status)
        assertEquals("RATE_LIMITED", json.decodeFromString<ErrorEnvelopeDto>(r2.bodyAsText()).error.code)
    }
}
