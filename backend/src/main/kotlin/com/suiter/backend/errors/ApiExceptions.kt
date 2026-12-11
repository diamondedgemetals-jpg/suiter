package com.suiter.backend.errors

import io.ktor.http.HttpStatusCode

sealed class ApiException(
    val statusCode: HttpStatusCode,
    val errorCode: String,
    val retryable: Boolean,
    override val message: String
) : RuntimeException(message)

class ValidationException(message: String) : ApiException(
    statusCode = HttpStatusCode.BadRequest,
    errorCode = "VALIDATION_ERROR",
    retryable = false,
    message = message
)

class UnauthorizedException(message: String = "Authentication required.") : ApiException(
    statusCode = HttpStatusCode.Unauthorized,
    errorCode = "UNAUTHORIZED",
    retryable = false,
    message = message
)

class PayloadTooLargeException(message: String) : ApiException(
    statusCode = HttpStatusCode.PayloadTooLarge,
    errorCode = "PAYLOAD_TOO_LARGE",
    retryable = false,
    message = message
)

class UnsupportedMediaTypeException(message: String) : ApiException(
    statusCode = HttpStatusCode.UnsupportedMediaType,
    errorCode = "UNSUPPORTED_MEDIA_TYPE",
    retryable = false,
    message = message
)

class RateLimitedException(
    val retryAfterSeconds: Long,
    message: String = "Rate limit exceeded. Please retry later."
) : ApiException(
    statusCode = HttpStatusCode.TooManyRequests,
    errorCode = "RATE_LIMITED",
    retryable = true,
    message = message
)

class ProviderBadResponseException(
    message: String = "Upstream AI provider returned an invalid response."
) : ApiException(
    statusCode = HttpStatusCode.BadGateway,
    errorCode = "PROVIDER_BAD_RESPONSE",
    retryable = true,
    message = message
)

class ProviderUnavailableException(
    message: String = "AI provider is currently unavailable."
) : ApiException(
    statusCode = HttpStatusCode.ServiceUnavailable,
    errorCode = "PROVIDER_UNAVAILABLE",
    retryable = true,
    message = message
)

class ProviderQuotaExceededException(
    message: String = "AI provider quota exceeded. Please try again later."
) : ApiException(
    statusCode = HttpStatusCode.ServiceUnavailable,
    errorCode = "PROVIDER_QUOTA_EXCEEDED",
    retryable = true,
    message = message
)
