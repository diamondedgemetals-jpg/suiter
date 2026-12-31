package com.suiter.backend.config

enum class AuthMode {
    NONE,
    SHARED_TOKEN;

    companion object {
        fun parse(raw: String?): AuthMode {
            return when (raw?.trim()?.lowercase()) {
                null, "", "none" -> NONE
                "shared_token" -> SHARED_TOKEN
                else -> throw IllegalArgumentException("Unsupported AUTH_MODE value: '$raw'. Expected 'none' or 'shared_token'.")
            }
        }
    }
}

data class AppConfig(
    val port: Int = 8080,
    val geminiApiKey: String = "",
    val geminiModel: String = "gemini-helium",
    val geminiImageModel: String = "gemini-nano-banana-2.1",
    val geminiTimeoutMs: Long = 35_000L,
    val rateLimitPerMinute: Int = 20,
    val rateLimitDailyMax: Int = 200,
    val trustProxyHeaders: Boolean = true,
    val authMode: AuthMode = AuthMode.NONE,
    val apiSharedToken: String = ""
) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): AppConfig {
            val portRaw = env["PORT"]?.trim()
            val port = if (portRaw.isNullOrEmpty()) {
                8080
            } else {
                val parsed = portRaw.toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid PORT environment variable: '$portRaw'")
                require(parsed in 1..65535) { "PORT must be between 1 and 65535, got $parsed" }
                parsed
            }

            val geminiApiKey = env["GEMINI_API_KEY"]?.trim().orEmpty()
            val geminiModel = env["GEMINI_MODEL"]?.trim()?.takeIf { it.isNotEmpty() } ?: "gemini-helium"
            val geminiImageModel = env["GEMINI_IMAGE_MODEL"]?.trim()?.takeIf { it.isNotEmpty() } ?: "gemini-nano-banana-2.1"

            val geminiTimeoutMs = env["GEMINI_TIMEOUT_MS"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                val parsed = raw.toLongOrNull()
                    ?: throw IllegalArgumentException("Invalid GEMINI_TIMEOUT_MS: '$raw'")
                parsed.coerceIn(1_000L, 120_000L)
            } ?: 35_000L

            val rateLimitPerMinute = env["RATE_LIMIT_PER_MINUTE"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                val parsed = raw.toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid RATE_LIMIT_PER_MINUTE: '$raw'")
                parsed.coerceAtLeast(1)
            } ?: 20

            val rateLimitDailyMax = env["RATE_LIMIT_DAILY_MAX"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                val parsed = raw.toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid RATE_LIMIT_DAILY_MAX: '$raw'")
                parsed.coerceAtLeast(1)
            } ?: 200

            val trustProxyHeaders = env["TRUST_PROXY_HEADERS"]?.trim()?.lowercase()?.let {
                when (it) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> throw IllegalArgumentException("Invalid TRUST_PROXY_HEADERS: '$it'")
                }
            } ?: true

            val authMode = AuthMode.parse(env["AUTH_MODE"])
            val apiSharedToken = env["API_SHARED_TOKEN"]?.trim().orEmpty()
            if (authMode == AuthMode.SHARED_TOKEN && apiSharedToken.isEmpty()) {
                throw IllegalArgumentException("API_SHARED_TOKEN must be configured when AUTH_MODE=shared_token")
            }

            return AppConfig(
                port = port,
                geminiApiKey = geminiApiKey,
                geminiModel = geminiModel,
                geminiImageModel = geminiImageModel,
                geminiTimeoutMs = geminiTimeoutMs,
                rateLimitPerMinute = rateLimitPerMinute,
                rateLimitDailyMax = rateLimitDailyMax,
                trustProxyHeaders = trustProxyHeaders,
                authMode = authMode,
                apiSharedToken = apiSharedToken
            )
        }
    }
}
