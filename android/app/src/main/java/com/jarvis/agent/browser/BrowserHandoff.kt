package com.jarvis.agent.browser

/**
 * Smart browser handoff: detects walls the agent must never try to bypass
 * (CAPTCHA, login/OTP, file upload, card payment, bot block) so the page can be
 * shown to Saif in the visible Jarvis Browser and the background task paused
 * with a checkpoint. Resume happens only after Saif says he is done.
 *
 * Pure detection logic — no Android dependency, JVM-testable, zero Brain tokens.
 */
object BrowserHandoff {
    enum class Kind { CAPTCHA, LOGIN, FILE_UPLOAD, PAYMENT, BOT_BLOCK }

    data class Hit(val kind: Kind, val evidence: String, val instruction: String) {
        fun render() = "Handoff needed (${kind.name}): $evidence. $instruction"
    }

    val captchaRx = Regex(
        """\b(captcha|g-recaptcha|hcaptcha|turnstile|verify you are human|are you a (?:robot|human)|challenge-platform|image verification)\b|data-sitekey=""",
        RegexOption.IGNORE_CASE
    )
    val loginRx = Regex(
        """\b(sign in|log in|login|one[- ]time password|\botp\b|verify (?:your )?identity|two[- ]factor|2fa|passcode|password)\b""",
        RegexOption.IGNORE_CASE
    )
    val fileRx = Regex(
        """["']?type["']?\s*[:=]\s*["']?file|file upload|choose file|upload (?:a )?file|select file|input[^>]*type\s*=\s*["']?file""",
        RegexOption.IGNORE_CASE
    )
    val paymentRx = Regex(
        """\b(card number|cvv|upi id|enter pin|payment method|pay now|complete payment|confirm payment)\b""",
        RegexOption.IGNORE_CASE
    )
    val blockRx = Regex(
        """\b(access denied|unusual traffic|too many requests|forbidden|bot detected|rate limit(?:ed)?)\b""",
        RegexOption.IGNORE_CASE
    )

    /** Returns the highest-priority wall found in DOM/page text, or null. */
    fun detect(content: String): Hit? = when {
        captchaRx.containsMatchIn(content) -> Hit(
            Kind.CAPTCHA, "CAPTCHA / human verification on the page",
            "Marcus never solves CAPTCHAs. Open the visible browser for Saif and pause this task until he finishes."
        )
        fileRx.containsMatchIn(content) -> Hit(
            Kind.FILE_UPLOAD, "File upload control",
            "File upload needs Saif in the visible browser. Show the page and pause this task."
        )
        paymentRx.containsMatchIn(content) -> Hit(
            Kind.PAYMENT, "Payment detail entry",
            "No card numbers, PINs or payments by Marcus. Show the page and let Saif finish."
        )
        loginRx.containsMatchIn(content) -> Hit(
            Kind.LOGIN, "Login / OTP / password wall",
            "Never type passwords or OTPs. Show the browser so Saif can sign in; cookies are shared with background tabs."
        )
        blockRx.containsMatchIn(content) -> Hit(
            Kind.BOT_BLOCK, "Access denied / bot check",
            "Show the browser for Saif to review; do not try to bypass the block."
        )
        else -> null
    }

    /** The state a task moves into after detection or after Saif resumes. */
    fun nextState(current: String, hit: Hit?): String = when {
        hit != null -> "waiting_user"
        current == "waiting_user" -> "running"
        else -> current
    }
}
