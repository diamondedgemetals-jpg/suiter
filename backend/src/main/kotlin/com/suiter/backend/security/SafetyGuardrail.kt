package com.suiter.backend.security

import com.suiter.backend.models.CopilotReplyDto

object SafetyGuardrail {
    private val prohibitedPatterns = listOf(
        Regex("""\bnudes?\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(sexually\s+)?explicit\b""", RegexOption.IGNORE_CASE),
        Regex("""\bporn(ography)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bnsfw\b""", RegexOption.IGNORE_CASE),
        Regex("""\bminors?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bunderage\b""", RegexOption.IGNORE_CASE),
        Regex("""\bcsam\b""", RegexOption.IGNORE_CASE),
        Regex("""\bstalk(ing|er|ed)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bharass(ment|ing|ed)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bthreat(s|en|ening|ened)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\brevenge\b""", RegexOption.IGNORE_CASE),
        Regex("""\bweapons?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bblackmail\b""", RegexOption.IGNORE_CASE),
        Regex("""\bextort(ion)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\billegal\b""", RegexOption.IGNORE_CASE)
    )

    fun checkCopilotContext(matchContext: String): CopilotReplyDto? {
        val isFlagged = prohibitedPatterns.any { it.containsMatchIn(matchContext) }
        if (!isFlagged) return null

        return CopilotReplyDto(
            id = "refusal",
            style = "Safety Policy Guardrail",
            text = "Suiter cannot generate responses involving sexually explicit content, minors, harassment, stalking, threats, or illegal activity. We encourage respectful, consensual, and engaging conversations.",
            reason = "Content flagged under Safety and user content policies."
        )
    }
}
