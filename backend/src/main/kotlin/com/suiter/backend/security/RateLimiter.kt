package com.suiter.backend.security

import com.suiter.backend.errors.RateLimitedException
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

class RateLimiter(
    private val perMinuteLimit: Int,
    private val dailyLimit: Int,
    private val maxBuckets: Int = 10_000,
    private val nowMsProvider: () -> Long = System::currentTimeMillis
) {
    private data class Bucket(
        var minuteWindowStartMs: Long,
        var minuteCount: Int,
        var dayWindowStartMs: Long,
        var dayCount: Int,
        var lastSeenMs: Long
    )

    private val buckets = ConcurrentHashMap<String, Bucket>()
    private val opCounter = AtomicInteger(0)

    fun checkAndConsume(clientKey: String) {
        val now = nowMsProvider()
        if (opCounter.incrementAndGet() % 256 == 0 || buckets.size >= maxBuckets) {
            evictStaleOrOverflow(now)
        }

        val bucket = buckets.compute(clientKey) { _, existing ->
            if (existing == null) {
                Bucket(
                    minuteWindowStartMs = now,
                    minuteCount = 1,
                    dayWindowStartMs = now,
                    dayCount = 1,
                    lastSeenMs = now
                )
            } else {
                synchronized(existing) {
                    existing.lastSeenMs = now
                    if (now - existing.minuteWindowStartMs >= MINUTE_WINDOW_MS) {
                        existing.minuteWindowStartMs = now
                        existing.minuteCount = 0
                    }
                    if (now - existing.dayWindowStartMs >= DAY_WINDOW_MS) {
                        existing.dayWindowStartMs = now
                        existing.dayCount = 0
                    }

                    if (existing.minuteCount >= perMinuteLimit) {
                        val retrySec = max(1L, ((existing.minuteWindowStartMs + MINUTE_WINDOW_MS - now) + 999L) / 1000L)
                        throw RateLimitedException(
                            retryAfterSeconds = retrySec,
                            message = "Per-minute rate limit exceeded. Please retry in $retrySec seconds."
                        )
                    }
                    if (existing.dayCount >= dailyLimit) {
                        val retrySec = max(1L, ((existing.dayWindowStartMs + DAY_WINDOW_MS - now) + 999L) / 1000L)
                        throw RateLimitedException(
                            retryAfterSeconds = retrySec,
                            message = "Daily request quota exceeded. Please retry later."
                        )
                    }

                    existing.minuteCount += 1
                    existing.dayCount += 1
                    existing
                }
            }
        }
        checkNotNull(bucket)
    }

    internal fun currentBucketCount(): Int = buckets.size

    private fun evictStaleOrOverflow(now: Long) {
        val iterator = buckets.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val expired = synchronized(entry.value) {
                now - entry.value.lastSeenMs >= DAY_WINDOW_MS
            }
            if (expired) {
                iterator.remove()
            }
        }

        if (buckets.size >= maxBuckets) {
            val toRemove = buckets.size - (maxBuckets * 9 / 10)
            if (toRemove > 0) {
                val oldestKeys = buckets.entries
                    .map { entry ->
                        val lastSeen = synchronized(entry.value) { entry.value.lastSeenMs }
                        entry.key to lastSeen
                    }
                    .sortedBy { it.second }
                    .take(toRemove)
                for ((key, _) in oldestKeys) {
                    buckets.remove(key)
                }
            }
        }
    }

    companion object {
        private const val MINUTE_WINDOW_MS = 60_000L
        private const val DAY_WINDOW_MS = 86_400_000L

        fun extractClientIp(call: ApplicationCall, trustProxyHeaders: Boolean): String {
            if (trustProxyHeaders) {
                val rightmostIp = call.request.headers.getAll("X-Forwarded-For")
                    ?.asReversed()
                    ?.firstNotNullOfOrNull { parseRightmostForwardedIp(it) }
                if (rightmostIp != null) {
                    return rightmostIp
                }
            }
            return call.request.origin.remoteHost.ifBlank { "unknown" }
        }

        fun parseRightmostForwardedIp(headerValue: String?): String? {
            if (headerValue.isNullOrBlank()) return null
            val parts = headerValue.split(',')
            for (i in parts.indices.reversed()) {
                val candidate = parts[i].trim()
                if (candidate.isNotEmpty()) {
                    return candidate
                }
            }
            return null
        }
    }
}
