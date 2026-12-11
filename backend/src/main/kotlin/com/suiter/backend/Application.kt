package com.suiter.backend

import com.suiter.backend.config.AppConfig
import com.suiter.backend.errors.ApiException
import com.suiter.backend.errors.RateLimitedException
import com.suiter.backend.gemini.AiTextClient
import com.suiter.backend.gemini.GeminiClient
import com.suiter.backend.models.ErrorDetailDto
import com.suiter.backend.models.ErrorEnvelopeDto
import com.suiter.backend.routes.registerApiRoutes
import com.suiter.backend.security.RateLimiter
import com.suiter.backend.service.CoachingService
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.calllogging.processingTimeMillis
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import java.util.UUID

val REQUEST_ID_KEY = AttributeKey<String>("requestId")
private val appLogger = LoggerFactory.getLogger("SuiterBackend")

fun main() {
    val config = AppConfig.fromEnv()
    embeddedServer(
        factory = Netty,
        port = config.port,
        host = "0.0.0.0",
        module = { configureApplication(config) }
    ).start(wait = true)
}

fun Application.configureApplication(
    config: AppConfig = AppConfig.fromEnv(),
    aiClientOverride: AiTextClient? = null,
    rateLimiterOverride: RateLimiter? = null
) {
    val aiClient = aiClientOverride ?: GeminiClient(config)
    val rateLimiter = rateLimiterOverride ?: RateLimiter(
        perMinuteLimit = config.rateLimitPerMinute,
        dailyLimit = config.rateLimitDailyMax
    )
    val coachingService = CoachingService(aiClient)

    intercept(ApplicationCallPipeline.Setup) {
        val requestId = UUID.randomUUID().toString()
        call.attributes.put(REQUEST_ID_KEY, requestId)
        call.response.header("X-Request-Id", requestId)
    }

    install(DefaultHeaders) {
        header("X-Content-Type-Options", "nosniff")
        header("Cache-Control", "no-store")
    }

    install(ContentNegotiation) {
        json(
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
                explicitNulls = false
            }
        )
    }

    install(CallLogging) {
        level = Level.INFO
        format { call ->
            val requestId = call.attributes.getOrNull(REQUEST_ID_KEY) ?: "-"
            val status = call.response.status()?.value ?: 0
            val method = call.request.httpMethod.value
            val path = call.request.path()
            val durationMs = call.processingTimeMillis()
            "requestId=$requestId method=$method path=$path status=$status durationMs=$durationMs"
        }
    }

    install(StatusPages) {
        exception<ApiException> { call, cause ->
            val requestId = call.attributes.getOrNull(REQUEST_ID_KEY) ?: UUID.randomUUID().toString()
            if (cause is RateLimitedException) {
                call.response.header(HttpHeaders.RetryAfter, cause.retryAfterSeconds.toString())
            }
            call.respond(
                status = cause.statusCode,
                message = ErrorEnvelopeDto(
                    error = ErrorDetailDto(
                        code = cause.errorCode,
                        message = cause.message,
                        requestId = requestId,
                        retryable = cause.retryable
                    )
                )
            )
        }

        exception<Throwable> { call, cause ->
            val requestId = call.attributes.getOrNull(REQUEST_ID_KEY) ?: UUID.randomUUID().toString()
            if (cause is java.io.IOException &&
                cause.message?.contains("Multipart content length exceeds limit", ignoreCase = true) == true
            ) {
                call.respond(
                    status = HttpStatusCode.PayloadTooLarge,
                    message = ErrorEnvelopeDto(
                        error = ErrorDetailDto(
                            code = "PAYLOAD_TOO_LARGE",
                            message = "Multipart upload exceeds allowed size limit.",
                            requestId = requestId,
                            retryable = false
                        )
                    )
                )
            } else {
                appLogger.error("Unhandled exception requestId={} type={}", requestId, cause::class.simpleName)
                call.respond(
                    status = HttpStatusCode.InternalServerError,
                    message = ErrorEnvelopeDto(
                        error = ErrorDetailDto(
                            code = "INTERNAL_ERROR",
                            message = "An unexpected internal error occurred.",
                            requestId = requestId,
                            retryable = false
                        )
                    )
                )
            }
        }

        status(HttpStatusCode.NotFound) { call, status ->
            val requestId = call.attributes.getOrNull(REQUEST_ID_KEY) ?: UUID.randomUUID().toString()
            call.respond(
                status = status,
                message = ErrorEnvelopeDto(
                    error = ErrorDetailDto(
                        code = "NOT_FOUND",
                        message = "Requested endpoint was not found.",
                        requestId = requestId,
                        retryable = false
                    )
                )
            )
        }

        status(HttpStatusCode.MethodNotAllowed) { call, status ->
            val requestId = call.attributes.getOrNull(REQUEST_ID_KEY) ?: UUID.randomUUID().toString()
            call.respond(
                status = status,
                message = ErrorEnvelopeDto(
                    error = ErrorDetailDto(
                        code = "METHOD_NOT_ALLOWED",
                        message = "HTTP method is not allowed for this endpoint.",
                        requestId = requestId,
                        retryable = false
                    )
                )
            )
        }
    }

    routing {
        registerApiRoutes(config, rateLimiter, coachingService)
    }
}
