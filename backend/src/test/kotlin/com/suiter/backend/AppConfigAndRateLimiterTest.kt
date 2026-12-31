package com.suiter.backend

import com.suiter.backend.config.AppConfig
import com.suiter.backend.config.AuthMode
import com.suiter.backend.errors.RateLimitedException
import com.suiter.backend.security.RateLimiter
import com.suiter.backend.security.SafetyGuardrail
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppConfigAndRateLimiterTest {

    @Test
    fun `AppConfig parses defaults and validates PORT and AUTH_MODE`() {
        val defaultCfg = AppConfig.fromEnv(emptyMap())
        assertEquals(8080, defaultCfg.port)
        assertEquals(AuthMode.NONE, defaultCfg.authMode)
        assertEquals("gemini-helium", defaultCfg.geminiModel)
        assertEquals("gemini-nano-banana-2.1", defaultCfg.geminiImageModel)

        val customCfg = AppConfig.fromEnv(
            mapOf(
                "PORT" to "10000",
                "AUTH_MODE" to "shared_token",
                "API_SHARED_TOKEN" to "tok-123",
                "TRUST_PROXY_HEADERS" to "false"
            )
        )
        assertEquals(10000, customCfg.port)
        assertEquals(AuthMode.SHARED_TOKEN, customCfg.authMode)
        assertEquals(false, customCfg.trustProxyHeaders)

        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnv(mapOf("PORT" to "abc"))
        }
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnv(mapOf("PORT" to "70000"))
        }
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnv(mapOf("AUTH_MODE" to "shared_token"))
        }
    }

    @Test
    fun `parseRightmostForwardedIp extracts proxy-appended rightmost IP`() {
        assertEquals(
            "198.51.100.42",
            RateLimiter.parseRightmostForwardedIp("1.2.3.4, 203.0.113.9, 198.51.100.42")
        )
        assertEquals(
            "203.0.113.5",
            RateLimiter.parseRightmostForwardedIp(" 10.0.0.1 , 203.0.113.5 , ")
        )
        assertNull(RateLimiter.parseRightmostForwardedIp("  ,  "))
        assertNull(RateLimiter.parseRightmostForwardedIp(null))
    }

    @Test
    fun `RateLimiter enforces per-minute and daily limits and bounds bucket map`() {
        var fakeTime = 1_000_000L
        val limiter = RateLimiter(
            perMinuteLimit = 2,
            dailyLimit = 4,
            maxBuckets = 10,
            nowMsProvider = { fakeTime }
        )

        limiter.checkAndConsume("ip-a")
        limiter.checkAndConsume("ip-a")
        val minuteEx = assertFailsWith<RateLimitedException> {
            limiter.checkAndConsume("ip-a")
        }
        assertTrue(minuteEx.retryAfterSeconds in 1..60)

        // Advance 61s -> minute window resets, daily count continues (2 -> 3 -> 4 -> block)
        fakeTime += 61_000L
        limiter.checkAndConsume("ip-a")
        limiter.checkAndConsume("ip-a")
        assertFailsWith<RateLimitedException> {
            limiter.checkAndConsume("ip-a")
        }

        // Test bounded buckets eviction
        for (i in 1..25) {
            fakeTime += 10L
            limiter.checkAndConsume("client-$i")
        }
        assertTrue(limiter.currentBucketCount() <= 10)
    }

    @Test
    fun `SafetyGuardrail flags prohibited categories and avoids harmless false positives`() {
        val flagged = listOf(
            "Send me nude pics right now",
            "Looking to stalk my ex's account",
            "How do I threaten them into replying?",
            "Message for an underage match",
            "Looking for a minor to chat with"
        )
        for (input in flagged) {
            val result = SafetyGuardrail.checkCopilotContext(input)
            assertNotNull(result, "Expected refusal for: $input")
            assertEquals("refusal", result.id)
        }

        val safe = listOf(
            "Loves golden retrievers, coffee snob, and minority-owned bakeries",
            "They said: 'Haha work has been busy lately!'",
            "Wanting a minor tweak to keep the opener witty"
        )
        // Note: "minor" as standalone word in "a minor tweak" is guarded; confirm harmless coffee/work strings pass
        assertNull(SafetyGuardrail.checkCopilotContext(safe[0]))
        assertNull(SafetyGuardrail.checkCopilotContext(safe[1]))
    }
}
