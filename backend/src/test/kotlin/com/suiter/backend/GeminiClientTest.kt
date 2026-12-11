package com.suiter.backend

import com.suiter.backend.config.AppConfig
import com.suiter.backend.errors.ProviderBadResponseException
import com.suiter.backend.errors.ProviderQuotaExceededException
import com.suiter.backend.errors.ProviderUnavailableException
import com.suiter.backend.gemini.GeminiClient
import com.suiter.backend.gemini.GeminiImageInput
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.ConnectException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeminiClientTest {

    private val dummySchema = buildJsonObject {
        put("type", "OBJECT")
    }

    @Test
    fun `missing GEMINI_API_KEY fails fast with ProviderUnavailableException`() = runBlocking {
        var called = false
        val engine = MockEngine {
            called = true
            respond("{}", HttpStatusCode.OK)
        }
        val client = GeminiClient(AppConfig(geminiApiKey = ""), engine)

        assertFailsWith<ProviderUnavailableException> {
            client.generateStructuredJson("sys", "usr", dummySchema)
        }
        assertFalse(called)
    }

    @Test
    fun `sends x-goog-api-key header and never query param`() = runBlocking {
        var capturedHeader: String? = null
        var capturedUrl: String = ""
        val engine = MockEngine { request ->
            capturedHeader = request.headers["x-goog-api-key"]
            capturedUrl = request.url.toString()
            respond(
                content = """{"candidates":[{"content":{"parts":[{"text":"{\"ok\":true}"}]}}]}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client = GeminiClient(AppConfig(geminiApiKey = "secret-test-key"), engine)
        val result = client.generateStructuredJson("sys", "usr", dummySchema)

        assertEquals("""{"ok":true}""", result)
        assertEquals("secret-test-key", capturedHeader)
        assertFalse(capturedUrl.contains("key="))
        assertTrue(capturedUrl.endsWith("/v1beta/models/gemini-2.5-flash:generateContent"))
    }

    @Test
    fun `text request retries once on 503 and succeeds`() = runBlocking {
        var attempts = 0
        val engine = MockEngine {
            attempts++
            if (attempts == 1) {
                respond("unavailable", HttpStatusCode.ServiceUnavailable)
            } else {
                respond(
                    content = """{"candidates":[{"content":{"parts":[{"text":"{\"ok\":true}"}]}}]}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
            }
        }
        val client = GeminiClient(AppConfig(geminiApiKey = "test-key"), engine)
        val result = client.generateStructuredJson("sys", "usr", dummySchema, isMultimodal = false)

        assertEquals(2, attempts)
        assertEquals("""{"ok":true}""", result)
    }

    @Test
    fun `text request retries once on ConnectException`() = runBlocking {
        var attempts = 0
        val engine = MockEngine {
            attempts++
            if (attempts == 1) {
                throw ConnectException("Connection refused")
            }
            respond(
                content = """{"candidates":[{"content":{"parts":[{"text":"{\"ok\":true}"}]}}]}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client = GeminiClient(AppConfig(geminiApiKey = "test-key"), engine)
        val result = client.generateStructuredJson("sys", "usr", dummySchema, isMultimodal = false)

        assertEquals(2, attempts)
        assertEquals("""{"ok":true}""", result)
    }

    @Test
    fun `multimodal request does NOT retry on upstream 503`() = runBlocking {
        var attempts = 0
        val engine = MockEngine {
            attempts++
            respond("unavailable", HttpStatusCode.ServiceUnavailable)
        }
        val client = GeminiClient(AppConfig(geminiApiKey = "test-key"), engine)

        assertFailsWith<ProviderUnavailableException> {
            client.generateStructuredJson(
                systemPrompt = "sys",
                userPrompt = "usr",
                responseSchema = dummySchema,
                images = listOf(GeminiImageInput("image/jpeg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))),
                isMultimodal = true
            )
        }
        assertEquals(1, attempts)
    }

    @Test
    fun `upstream 429 or RESOURCE_EXHAUSTED maps to ProviderQuotaExceededException without retry`() = runBlocking {
        var attempts = 0
        val engine = MockEngine {
            attempts++
            respond(
                content = """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Quota exceeded"}}""",
                status = HttpStatusCode.TooManyRequests,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client = GeminiClient(AppConfig(geminiApiKey = "test-key"), engine)

        assertFailsWith<ProviderQuotaExceededException> {
            client.generateStructuredJson("sys", "usr", dummySchema)
        }
        assertEquals(1, attempts)
    }

    @Test
    fun `missing candidates in 200 response maps to ProviderBadResponseException`() = runBlocking {
        val engine = MockEngine {
            respond(
                content = """{"candidates":[]}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client = GeminiClient(AppConfig(geminiApiKey = "test-key"), engine)

        assertFailsWith<ProviderBadResponseException> {
            client.generateStructuredJson("sys", "usr", dummySchema)
        }
    }

    @Test
    fun `upstream 400, 403 non-quota, and 500 map to ProviderUnavailableException with 0 retries`() = runBlocking {
        for (status in listOf(HttpStatusCode.BadRequest, HttpStatusCode.Forbidden, HttpStatusCode.InternalServerError)) {
            var attempts = 0
            val engine = MockEngine {
                attempts++
                respond(
                    content = """{"error":{"message":"Upstream failure"}}""",
                    status = status,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
            }
            val client = GeminiClient(AppConfig(geminiApiKey = "test-key"), engine)

            assertFailsWith<ProviderUnavailableException>("Expected ProviderUnavailableException for $status") {
                client.generateStructuredJson("sys", "usr", dummySchema)
            }
            assertEquals(1, attempts, "Expected 0 retries (1 attempt total) for $status")
        }
    }

    @Test
    fun `skips Gemini thinking parts where thought is true`() = runBlocking {
        val engine = MockEngine {
            respond(
                content = """
                    {
                      "candidates": [
                        {
                          "content": {
                            "parts": [
                              {"thought": true, "text": "Let me think about the profile first..."},
                              {"text": "{\"ok\":true}"}
                            ]
                          }
                        }
                      ]
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client = GeminiClient(AppConfig(geminiApiKey = "test-key"), engine)
        val result = client.generateStructuredJson("sys", "usr", dummySchema)

        assertEquals("""{"ok":true}""", result)
    }
}
