package com.suiter.backend.gemini

import com.suiter.backend.config.AppConfig
import com.suiter.backend.errors.ProviderBadResponseException
import com.suiter.backend.errors.ProviderQuotaExceededException
import com.suiter.backend.errors.ProviderUnavailableException
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.ConnectException
import java.util.Base64

data class GeminiImageInput(
    val mimeType: String,
    val bytes: ByteArray
)

interface AiTextClient {
    suspend fun generateStructuredJson(
        systemPrompt: String,
        userPrompt: String,
        responseSchema: JsonObject,
        images: List<GeminiImageInput> = emptyList(),
        isMultimodal: Boolean = images.isNotEmpty()
    ): String
}

class GeminiClient(
    private val config: AppConfig,
    engine: HttpClientEngine = CIO.create(),
    private val baseUrl: String = "https://generativelanguage.googleapis.com"
) : AiTextClient {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private val httpClient = HttpClient(engine) {
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000L
            requestTimeoutMillis = config.geminiTimeoutMs
            socketTimeoutMillis = config.geminiTimeoutMs
        }
    }

    override suspend fun generateStructuredJson(
        systemPrompt: String,
        userPrompt: String,
        responseSchema: JsonObject,
        images: List<GeminiImageInput>,
        isMultimodal: Boolean
    ): String {
        val apiKey = config.geminiApiKey.trim()
        if (apiKey.isEmpty()) {
            throw ProviderUnavailableException("AI provider is not configured on the server.")
        }

        val effectiveTimeoutMs = if (isMultimodal) {
            config.geminiTimeoutMs
        } else {
            minOf(config.geminiTimeoutMs, 25_000L)
        }

        val requestPayload = buildRequestPayload(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            responseSchema = responseSchema,
            images = images
        )
        val serializedBody = json.encodeToString(JsonObject.serializer(), requestPayload)
        val url = "${baseUrl.trimEnd('/')}/v1beta/models/${config.geminiModel}:generateContent"

        val maxAttempts = 2
        var attempt = 0
        while (true) {
            attempt++
            val canRetryTransportConnect = attempt < maxAttempts
            val canRetryUpstream5xx = !isMultimodal && attempt < maxAttempts

            try {
                val response = httpClient.post(url) {
                    header("x-goog-api-key", apiKey)
                    contentType(ContentType.Application.Json)
                    timeout {
                        connectTimeoutMillis = 10_000L
                        requestTimeoutMillis = effectiveTimeoutMs
                        socketTimeoutMillis = effectiveTimeoutMs
                    }
                    setBody(serializedBody)
                }

                val status = response.status
                val responseBody = response.bodyAsText()

                if (status == HttpStatusCode.TooManyRequests || isQuotaExhaustedBody(responseBody)) {
                    throw ProviderQuotaExceededException()
                }

                if (status == HttpStatusCode.BadGateway || status == HttpStatusCode.ServiceUnavailable) {
                    if (canRetryUpstream5xx) {
                        continue
                    }
                    throw ProviderUnavailableException()
                }

                if (status.value >= 500) {
                    throw ProviderUnavailableException()
                }

                if (status.value >= 400) {
                    throw ProviderUnavailableException("AI provider rejected the request.")
                }

                return extractCandidateJsonText(responseBody)
            } catch (e: ProviderQuotaExceededException) {
                throw e
            } catch (e: ProviderBadResponseException) {
                throw e
            } catch (e: ProviderUnavailableException) {
                throw e
            } catch (e: Exception) {
                if (canRetryTransportConnect && isConnectFailureOnly(e)) {
                    continue
                }
                throw ProviderUnavailableException("Unable to reach AI provider in time.")
            }
        }
    }

    private fun isConnectFailureOnly(e: Exception): Boolean {
        var current: Throwable? = e
        while (current != null) {
            if (current is ConnectTimeoutException || current is ConnectException) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun isQuotaExhaustedBody(body: String): Boolean {
        if (body.isBlank()) return false
        return body.contains("RESOURCE_EXHAUSTED", ignoreCase = false)
    }

    private fun extractCandidateJsonText(responseBody: String): String {
        val root = try {
            json.parseToJsonElement(responseBody).jsonObject
        } catch (_: Exception) {
            throw ProviderBadResponseException()
        }

        val candidates = root["candidates"] as? JsonArray
            ?: throw ProviderBadResponseException()
        if (candidates.isEmpty()) {
            throw ProviderBadResponseException()
        }

        val firstCandidate = candidates[0] as? JsonObject
            ?: throw ProviderBadResponseException()
        val content = firstCandidate["content"] as? JsonObject
            ?: throw ProviderBadResponseException()
        val parts = content["parts"] as? JsonArray
            ?: throw ProviderBadResponseException()
        if (parts.isEmpty()) {
            throw ProviderBadResponseException()
        }

        val textBuilder = StringBuilder()
        for (partElement in parts) {
            val partObj = partElement as? JsonObject ?: continue
            val isThought = (partObj["thought"] as? JsonPrimitive)?.content?.equals("true", ignoreCase = true) == true
            if (isThought) continue
            val textPrimitive = partObj["text"] as? JsonPrimitive ?: continue
            textBuilder.append(textPrimitive.content)
        }

        val extracted = textBuilder.toString().trim()
        if (extracted.isEmpty()) {
            throw ProviderBadResponseException()
        }
        return extracted
    }

    private fun buildRequestPayload(
        systemPrompt: String,
        userPrompt: String,
        responseSchema: JsonObject,
        images: List<GeminiImageInput>
    ): JsonObject {
        val partsArray = buildJsonArray {
            add(buildJsonObject {
                put("text", userPrompt)
            })
            for (img in images) {
                val base64Data = Base64.getEncoder().encodeToString(img.bytes)
                add(buildJsonObject {
                    put("inlineData", buildJsonObject {
                        put("mimeType", img.mimeType)
                        put("data", base64Data)
                    })
                })
            }
        }

        return buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("text", systemPrompt)
                    })
                })
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", partsArray)
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.6)
                put("responseMimeType", "application/json")
                put("responseSchema", responseSchema)
            })
        }
    }

    fun close() {
        httpClient.close()
    }
}
