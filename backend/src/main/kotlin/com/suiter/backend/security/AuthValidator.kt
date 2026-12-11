package com.suiter.backend.security

import com.suiter.backend.config.AppConfig
import com.suiter.backend.config.AuthMode
import com.suiter.backend.errors.UnauthorizedException
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object AuthValidator {
    fun verify(call: ApplicationCall, config: AppConfig) {
        if (config.authMode == AuthMode.NONE) return

        val header = call.request.headers[HttpHeaders.Authorization]?.trim()
        if (header.isNullOrEmpty() || !header.startsWith("Bearer ", ignoreCase = true)) {
            throw UnauthorizedException("Missing or invalid Bearer token.")
        }

        val providedToken = header.substring(7).trim()
        val expectedBytes = config.apiSharedToken.toByteArray(StandardCharsets.UTF_8)
        val providedBytes = providedToken.toByteArray(StandardCharsets.UTF_8)

        if (expectedBytes.isEmpty() || !MessageDigest.isEqual(expectedBytes, providedBytes)) {
            throw UnauthorizedException("Invalid Bearer token.")
        }
    }
}
