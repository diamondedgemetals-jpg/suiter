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

data class GeminiEditedImageResult(
    val bytes: ByteArray,
    val mimeType: String,
    val interactionId: String?,
    val modelUsed: String
)

interface AiTextClient {
    suspend fun generateStructuredJson(
        systemPrompt: String,
        userPrompt: String,
        responseSchema: JsonObject,
        images: List<GeminiImageInput> = emptyList(),
        isMultimodal: Boolean = images.isNotEmpty()
    ): String

    suspend fun editPhoto(
        image: GeminiImageInput,
        instruction: String,
        previousInteractionId: String? = null
    ): GeminiEditedImageResult {
        throw ProviderUnavailableException("AI photo editing is not configured.")
    }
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

    override suspend fun editPhoto(
        image: GeminiImageInput,
        instruction: String,
        previousInteractionId: String?
    ): GeminiEditedImageResult {
        val apiKey = config.geminiApiKey.trim()
        if (apiKey.isEmpty()) {
            throw ProviderUnavailableException("AI provider is not configured on the server.")
        }

        val effectiveTimeoutMs = maxOf(config.geminiTimeoutMs, 60_000L)
        val base64Input = Base64.getEncoder().encodeToString(image.bytes)
        val requestPayload = buildJsonObject {
            put("model", config.geminiImageModel)
            if (!previousInteractionId.isNullOrBlank()) {
                put("previous_interaction_id", previousInteractionId.trim())
            }
            put("input", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", instruction)
                })
                add(buildJsonObject {
                    put("type", "image")
                    put("mime_type", image.mimeType)
                    put("data", base64Input)
                })
            })
        }

        val serializedBody = json.encodeToString(JsonObject.serializer(), requestPayload)
        val url = "${baseUrl.trimEnd('/')}/v1beta/interactions"

        val response = try {
            httpClient.post(url) {
                header("x-goog-api-key", apiKey)
                header("Api-Revision", "2026-05-20")
                contentType(ContentType.Application.Json)
                timeout {
                    connectTimeoutMillis = 10_000L
                    requestTimeoutMillis = effectiveTimeoutMs
                    socketTimeoutMillis = effectiveTimeoutMs
                }
                setBody(serializedBody)
            }
        } catch (e: Exception) {
            throw ProviderUnavailableException("Unable to reach AI photo editor in time.")
        }

        val status = response.status
        val responseBody = response.bodyAsText()

        if (status == HttpStatusCode.TooManyRequests || isQuotaExhaustedBody(responseBody)) {
            throw ProviderQuotaExceededException()
        }
        if (status.value >= 500) {
            throw ProviderUnavailableException()
        }
        if (status.value >= 400) {
            throw ProviderUnavailableException("AI photo editor rejected the request.")
        }

        return extractInteractionEditedImage(responseBody, config.geminiImageModel)
    }

    private fun extractInteractionEditedImage(
        responseBody: String,
        modelUsed: String
    ): GeminiEditedImageResult {
        val root = try {
            json.parseToJsonElement(responseBody).jsonObject
        } catch (_: Exception) {
            throw ProviderBadResponseException()
        }

        val interactionId = (root["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

        // 1. Direct convenience field: output_image
        val directOutputImage = root["output_image"] as? JsonObject
        val directData = (directOutputImage?.get("data") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        val directMime = (directOutputImage?.get("mime_type") as? JsonPrimitive)?.content
            ?: (directOutputImage?.get("mimeType") as? JsonPrimitive)?.content

        var foundData: String? = directData
        var foundMime: String? = directMime

        // 2. Steps schema (Interactions API v1beta): steps[].content[] where type == "image"
        if (foundData == null) {
            val steps = root["steps"] as? JsonArray
            if (steps != null) {
                for (stepEl in steps) {
                    val stepObj = stepEl as? JsonObject ?: continue
                    val stepType = (stepObj["type"] as? JsonPrimitive)?.content
                    if (stepType != null && stepType != "model_output") continue
                    val contents = stepObj["content"] as? JsonArray ?: continue
                    for (contentEl in contents) {
                        val contentObj = contentEl as? JsonObject ?: continue
                        val cType = (contentObj["type"] as? JsonPrimitive)?.content
                        if (cType == "image") {
                            val dataStr = (contentObj["data"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                            if (dataStr != null) {
                                foundData = dataStr
                                foundMime = (contentObj["mime_type"] as? JsonPrimitive)?.content
                                    ?: (contentObj["mimeType"] as? JsonPrimitive)?.content
                            }
                        }
                    }
                }
            }
        }

        // 3. Outputs array fallback (legacy/alternate Interactions payload)
        if (foundData == null) {
            val outputs = root["outputs"] as? JsonArray
            if (outputs != null) {
                for (outEl in outputs) {
                    val outObj = outEl as? JsonObject ?: continue
                    val cType = (outObj["type"] as? JsonPrimitive)?.content
                    if (cType == "image") {
                        val dataStr = (outObj["data"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                        if (dataStr != null) {
                            foundData = dataStr
                            foundMime = (outObj["mime_type"] as? JsonPrimitive)?.content
                                ?: (outObj["mimeType"] as? JsonPrimitive)?.content
                        }
                    }
                }
            }
        }

        val encoded = foundData ?: throw ProviderBadResponseException("AI photo editor did not return an edited image.")
        val decodedBytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            throw ProviderBadResponseException("AI photo editor returned invalid image encoding.")
        }
        if (decodedBytes.isEmpty()) {
            throw ProviderBadResponseException("AI photo editor returned an empty image.")
        }

        return GeminiEditedImageResult(
            bytes = decodedBytes,
            mimeType = foundMime?.takeIf { it.startsWith("image/") } ?: "image/png",
            interactionId = interactionId,
            modelUsed = modelUsed
        )
    }

    fun close() {
        httpClient.close()
    }
}
