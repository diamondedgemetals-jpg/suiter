package com.example.data.remote

import com.example.BuildConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

object SuiterBackendConfig {

    private val LOOPBACK_HOSTS = setOf("10.0.2.2", "localhost", "127.0.0.1")

    fun isLoopbackHost(host: String): Boolean {
        return host.trim().lowercase(Locale.ROOT) in LOOPBACK_HOSTS
    }

    /**
     * Validates and normalizes the backend base URL for Retrofit.
     * - Trims whitespace and normalizes a trailing '/'.
     * - Requires https:// in release builds.
     * - Allows http:// ONLY for loopback hosts (10.0.2.2, localhost, 127.0.0.1) in debug builds.
     * - Rejects blank URLs, non-http(s) schemes, embedded credentials, and query/fragment parts.
     *
     * Returns null when blank or invalid.
     */
    fun validateBaseUrl(url: String?, isDebug: Boolean): String? {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (parsed.host.isBlank()) return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        if (parsed.query != null || parsed.fragment != null) return null

        val schemeAllowed = when (parsed.scheme) {
            "https" -> true
            "http" -> isDebug && isLoopbackHost(parsed.host)
            else -> false
        }
        if (!schemeAllowed) return null

        val rendered = parsed.toString()
        return if (rendered.endsWith("/")) rendered else "$rendered/"
    }

    fun buildConfigBaseUrl(): String = BuildConfig.SUITER_BACKEND_URL

    fun isDebugBuild(): Boolean = BuildConfig.DEBUG
}
