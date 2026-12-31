package com.suiter.backend.routes

import com.suiter.backend.config.AppConfig
import com.suiter.backend.models.*
import com.suiter.backend.security.AuthValidator
import com.suiter.backend.security.RateLimiter
import com.suiter.backend.service.CoachingService
import com.suiter.backend.validation.RequestValidator
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

fun Route.registerApiRoutes(
    config: AppConfig,
    rateLimiter: RateLimiter,
    coachingService: CoachingService
) {
    get("/health") {
        call.respond(HttpStatusCode.OK, HealthResponseDto())
    }

    route("/v1") {
        post("/profile/analyze") {
            guardAiEndpoint(call, config, rateLimiter)
            val parsed = RequestValidator.receiveBoundedProfileAnalyzeMultipart(call)
            val response = coachingService.analyzeProfile(parsed)
            call.respond(HttpStatusCode.OK, response)
        }

        post("/bio/rewrites") {
            guardAiEndpoint(call, config, rateLimiter)
            val request = RequestValidator.receiveBoundedJson<BioRewritesRequestDto>(call)
            val platform = RequestValidator.validateBioRewritesRequest(request)
            val response = coachingService.generateBioRewrites(request, platform)
            call.respond(HttpStatusCode.OK, response)
        }

        post("/hinge-prompts") {
            guardAiEndpoint(call, config, rateLimiter)
            val request = RequestValidator.receiveBoundedJson<HingePromptsRequestDto>(call)
            RequestValidator.validateHingePromptsRequest(request)
            val response = coachingService.generateHingePrompts(request)
            call.respond(HttpStatusCode.OK, response)
        }

        post("/copilot/replies") {
            guardAiEndpoint(call, config, rateLimiter)
            val request = RequestValidator.receiveBoundedJson<CopilotRepliesRequestDto>(call)
            RequestValidator.validateCopilotRepliesRequest(request)
            val response = coachingService.generateCopilotReplies(request)
            call.respond(HttpStatusCode.OK, response)
        }

        post("/photo/edit") {
            guardAiEndpoint(call, config, rateLimiter)
            val parsed = RequestValidator.receiveBoundedPhotoEditMultipart(call)
            val response = coachingService.editPhoto(parsed)
            call.respond(HttpStatusCode.OK, response)
        }
    }
}

private fun guardAiEndpoint(
    call: ApplicationCall,
    config: AppConfig,
    rateLimiter: RateLimiter
) {
    AuthValidator.verify(call, config)
    val clientIp = RateLimiter.extractClientIp(call, config.trustProxyHeaders)
    rateLimiter.checkAndConsume(clientIp)
}
