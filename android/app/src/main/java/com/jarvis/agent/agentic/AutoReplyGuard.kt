package com.jarvis.agent.agentic

/**
 * Auto-reply safety gate — sirf asli insaan ke 1:1 personal chat ko reply.
 * Ads, sponsors, brand broadcasts, OTP/bank/transaction/delivery messages aur
 * group/channel notifications par kabhi auto-reply nahi bhejte.
 *
 * Pure JVM-safe logic (koi Android framework dependency nahi) taaki har rule
 * unit-test ho sake.
 */
object AutoReplyGuard {
    /** Apps jahan personal auto-reply ki izazat hai (work/channel apps nahi). */
    val PERSONAL_MESSAGING_PACKAGES = setOf(
        "com.whatsapp", "com.whatsapp.w4b",
        "org.telegram.messenger", "org.thunderdog.challegram",
        "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.instagram.android", "com.facebook.orca"
    )

    private val BRAND_AND_BROADCAST_WORDS = listOf(
        "zudio", "amazon", "flipkart", "myntra", "ajio", "nykaa", "meesho", "snapdeal",
        "swiggy", "zomato", "blinkit", "zepto", "instamart", "bigbasket", "dominos",
        "phonepe", "paytm", "gpay", "google pay", "paypal", "razorpay", "cred ",
        "netflix", "spotify", "prime video", "hotstar", "jiocinema", "sonyliv",
        "airtel", "jio", "vodafone", "idea cellular", "reliance", "tata ", "samsung",
        "apple", "oneplus", "xiaomi", "hdfc", "icici", "sbi ", "axis bank", "kotak",
        "bajaj", "suzuki", "hero moto", "titan", "tanishq", "zara", "h&m", "uniqlo",
        "westside", "pantaloons", "max fashion", "centro", "relay", "shoppers stop",
        "offers", "deals", "promo", "sponsor", "advert", "marketing", "broadcast",
        "no-reply", "noreply", "donotreply", "do not reply", "customer care", "support",
        "helpdesk", "official", "verified", "news", "times of india", "hindustan",
        "indiatoday", "ipl", "cricket", "newsletter", "updates", "notifications",
        "alerts", "info:", "service", "team ", "bot", "automated", "company",
        "pvt ltd", "ltd", "llp", "inc", "mall", "store", "shop", "sale", "discount",
        "coupon", "cashback", "rewards", "loyalty", "club", "bank", "insurance",
        "loan", "credit card", "emi", "booking", "tickets", "delivery", "courier",
        "whatsapp business", "business account", "channel", "community", "status",
        "group", "announcement", "broadcast list"
    )

    private val STRONG_PROMO_OR_AUTOMATED_TEXT = listOf(
        "unsubscribe", "opt out", "stop to opt out", "view in browser", "click here",
        "shop now", "buy now", "order now", "explore now", "book now", "register now",
        "limited time", "flat ", "% off", "upto ", "promo code", "use code",
        "coupon code", "free shipping", "cashback", "bank offer", "no cost emi",
        "new arrival", "new collection", "festive offer", "advertisement", "sponsored",
        "paid partnership", "giveaway", "contest", "win ₹", "win $", "refer & earn",
        "invite friends", "rate us", "download the app", "download app", "newsletter",
        "do not reply", "noreply", "automated message", "this is an automated",
        "bulk message", "broadcast message", "marketing message", "terms & conditions",
        "privacy policy", "t&c apply", "otp", "one time password", "verification code",
        "your order", "order #", "tracking", "out for delivery", "shipped", "invoice",
        "payment received", "payment failed", "refund", "recharge", "bill due",
        "subscription", "membership", "renew now", "price drop", "added to cart",
        "abandoned cart", "webinar", "survey", "feedback form", "loan approved",
        "zudio"
    )

    /** Brand / bot / short-code sender naam se pehchanna. */
    fun isPromotionalSender(sender: String): Boolean {
        val s = sender.trim()
        if (s.isBlank()) return true
        val lower = s.lowercase()
        if (BRAND_AND_BROADCAST_WORDS.any { lower.contains(it) }) return true
        // Sirf numbers/short-codes (jaise 9212345678, AD-1234) ko personal nahi maante.
        if (Regex("""^[\d\s+()\-]{5,}$""").containsMatchIn(s)) return true
        val prefixes = listOf("ad-", "ads-", "sms-", "msg-", "info-", "alert-", "offer-", "promo-", "deal-", "ad ", "sms ", "promo ")
        if (prefixes.any { lower.startsWith(it) }) return true
        if (Regex("""^[a-z]{1,4}\d{5,}$""").containsMatchIn(lower)) return true
        return false
    }

    /** Message text me strong advertising / automated / transactional signal. */
    fun isPromotionalText(title: String, text: String): Boolean {
        val lower = "$title $text".lowercase()
        return STRONG_PROMO_OR_AUTOMATED_TEXT.any { lower.contains(it) } ||
            Regex("""\b(?:flat|upto|up to|save)\s*\d{1,3}\s*%\b""").containsMatchIn(lower) ||
            Regex("""\b\d{1,3}\s*%\s*(?:off|discount)\b""").containsMatchIn(lower)
    }

    /**
     * Final decision: kya is notification ko auto-reply milna chahiye?
     * Allow-list hamesha jeetta hai, block-list hamesha rokta hai.
     */
    fun shouldAutoReply(
        pkg: String,
        sender: String,
        isGroup: Boolean,
        title: String = "",
        text: String = "",
        allowed: Set<String> = emptySet(),
        blocked: Set<String> = emptySet()
    ): Boolean {
        if (pkg !in PERSONAL_MESSAGING_PACKAGES || isGroup) return false
        val key = sender.trim().lowercase()
        if (key.isBlank()) return false
        if (blocked.any { key == it.lowercase() || key.contains(it.lowercase()) }) return false
        if (allowed.any { key == it.lowercase() || key.contains(it.lowercase()) }) return true
        return !isPromotionalSender(sender) && !isPromotionalText(title, text)
    }
}
