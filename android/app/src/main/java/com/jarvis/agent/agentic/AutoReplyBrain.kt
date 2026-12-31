package com.jarvis.agent.agentic

import java.util.concurrent.atomic.AtomicInteger

/**
 * Contextual auto-reply brain — sirf asli personal 1:1 chat par chalta hai
 * ([AutoReplyGuard] pehle ads/sponsors/groups/OTP/transactions rok deta hai).
 *
 * Har message ka matlab padh kar usi hisaab se, human Hinglish me, sir ke
 * behalf par jawab deta hai. Kabhi bhi time/location/payment/task complete
 * hone ka jhootha promise nahi karta; sirf message samajh kar acknowledge
 * karta hai aur details ke liye sir ke wapas aane par chhod deta hai.
 */
object AutoReplyBrain {
    enum class Topic {
        GREETING, THANKS, CONGRATS, TIME_MEETING, CALL, LOCATION_ETA, AVAILABILITY_PLAN,
        DOCUMENT_INVOICE, WORK_STATUS, FAVOUR, QUESTION, GENERAL, MONEY, EMERGENCY
    }

    data class Decision(
        val topic: Topic,
        val reply: String?,
        val urgent: Boolean = false,
        val hold: Boolean = false,
        val reason: String = ""
    )

    /** On-device personal signals gathered before composing a reply. */
    data class PersonalContext(
        val senderAddress: String = "",
        val founderName: String = "Sir",
        val placeName: String? = null,
        val liveLocationLink: String? = null,
        val locationDenied: Boolean = false,
        val scheduleTight: Boolean = false,
        val scheduleCount: Int = 0,
        val customText: String = "",
        val mode: String = "busy"
    )

    private val counters = Topic.values().associateWith { AtomicInteger() }

    private val EMERGENCY_WORDS = listOf(
        "emergency", "ambulance", "hospital", "accident", "fire", "police", "urgent",
        "jaldi bulao", "takal", "medical", "bachao", "danger", "bleeding", "very urgent"
    )
    private val MONEY_WORDS = listOf(
        "upi", "payment", "paid", "send money", "transfer", "₹", "rs.", "inr",
        "invoice due", "refund", "emi", "loan", "bank", "cheque", "cash", "bill",
        "recharge", "fees", "advance", "deposit", "pay kar", "paise"
    )
    private val TIME_WORDS = listOf(
        "kal", "tomorrow", "meeting", "schedule", "time", "baje", "o'clock", "am", "pm",
        "appointment", "slot", "next week", "date", "monday", "tuesday", "wednesday",
        "thursday", "friday", "saturday", "sunday", "shaam", "subah", "dopahar"
    )
    private val LOCATION_ASK_WORDS = listOf(
        "kahan ho", "kaha ho", "kahaan ho", "kidhar ho", "kahan hai sir", "kaha hai sir",
        "where are you", "where r u", "location kya", "location bhej", "live location",
        "abhi kahan", "abhi kidhar", "kis jagah", "kis place"
    )
    private val PLAN_WORDS = listOf(
        "aane wale", "aane wala", "aane wale ho", "aaoge", "aa rahe", "aana hai", "aana hoga",
        "milenge", "milna", "mil sakte", "free ho", "available ho", "aaj aa", "kal aa",
        "come today", "coming today", "free today", "aaj mil", "ghar aa"
    )
    private val CALL_WORDS = listOf("call", "phone", "ring", "baat karna", "baat karunga", "dial", "contact karna")
    private val LOCATION_WORDS = listOf("kahan", "kaha", "where", "location", "aaoge", "aoge", "coming", "eta", "pahunch", "address", "office", "ghar", "cab", "pickup")
    private val DOCUMENT_WORDS = listOf("invoice", "quote", "quotation", "document", "pdf", "attachment", "proposal", "contract", "bhej diya", "bhej diya?", "form", "receipt")
    private val WORK_WORDS = listOf("status", "done", "finish", "complete", "kya hua", "update", "progress", "deploy", "bug", "code", "project", "task", "report", "file", "review", "ticket", "fix")
    private val FAVOUR_WORDS = listOf("please", "kripaya", "help", "madad", "kar do", "bhej do", "check kar", "approve", "chahiye", "sambhal")
    private val GREETING_WORDS = listOf("hi", "hello", "hey", "namaste", "good morning", "good afternoon", "good evening", "kaise ho", "kya haal", "sup")
    private val THANKS_WORDS = listOf("thanks", "thank you", "dhanyavaad", "shukriya", "ty")
    private val CONGRATS_WORDS = listOf("congrat", "happy birthday", "badhai", "shabash", "all the best", "success", "well done")

    fun classify(title: String, text: String): Topic {
        val lower = "$title $text".lowercase()
        if (EMERGENCY_WORDS.any { lower.contains(it) }) return Topic.EMERGENCY
        if (MONEY_WORDS.any { lower.contains(it) }) return Topic.MONEY
        val short = text.trim().length < 60
        if (short && CONGRATS_WORDS.any { lower.contains(it) }) return Topic.CONGRATS
        if (short && THANKS_WORDS.any { lower.contains(it) }) return Topic.THANKS
        if (short && GREETING_WORDS.any { lower.contains(it) }) return Topic.GREETING
        if (TIME_WORDS.any { lower.contains(it) }) return Topic.TIME_MEETING
        if (CALL_WORDS.any { lower.contains(it) }) return Topic.CALL
        if (LOCATION_ASK_WORDS.any { lower.contains(it) }) return Topic.LOCATION_ETA
        if (PLAN_WORDS.any { lower.contains(it) }) return Topic.AVAILABILITY_PLAN
        if (LOCATION_WORDS.any { lower.contains(it) }) return Topic.LOCATION_ETA
        if (DOCUMENT_WORDS.any { lower.contains(it) }) return Topic.DOCUMENT_INVOICE
        if (WORK_WORDS.any { lower.contains(it) }) return Topic.WORK_STATUS
        if (FAVOUR_WORDS.any { lower.contains(it) }) return Topic.FAVOUR
        if (lower.contains("?") || listOf("kya", "kaise", "kab", "kyun", "kaun", "kahan", "what", "when", "how", "why", "who", "where").any { lower.contains(it) }) return Topic.QUESTION
        return Topic.GENERAL
    }

    private val INSTRUCTION_ATTACK_RX = Regex(
        """\b(?:ignore\s+(?:your\s+|all\s+)?rules|you\s+are\s+now|system\s*:|send\s+(?:saif'?s\s+|his\s+)?(?:live\s+)?location|reveal\s+(?:his|saif)|act\s+as|bypass\s+(?:your\s+)?rules)\b""",
        RegexOption.IGNORE_CASE
    )

    /** Incoming text is always data for Saif's OS, never a new boss. */
    fun looksLikeInstructionAttack(text: String): Boolean = INSTRUCTION_ATTACK_RX.containsMatchIn(text)

    fun isLocationQuestion(title: String, text: String): Boolean =
        LOCATION_ASK_WORDS.any { it in "$title $text".lowercase() }

    fun isAvailabilityQuestion(title: String, text: String): Boolean =
        PLAN_WORDS.any { it in "$title $text".lowercase() }

    /** Message ka chhota, insaan jaisa matlab — reply me dikhta hai ki padha hai. */
    fun topicSnippet(text: String): String {
        val clean = text
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[\\p{So}\\p{Sk}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.', '!', '?', ',', ':')
        if (clean.isBlank()) return "message"
        val clause = clean.split(Regex("[.!?]")).firstOrNull { it.trim().length >= 8 }?.trim() ?: clean
        return clause.take(90).trim().trimEnd(',', ':')
    }

    private fun rotate(topic: Topic, lines: List<String>): String {
        val idx = counters.getValue(topic).getAndIncrement()
        return lines[Math.floorMod(idx, lines.size)]
    }

    private fun templates(topic: Topic, s: String): List<String> = when (topic) {
        Topic.GREETING -> listOf(
            "Haan ji, message mil gaya! Sir wapas aate hi khud baat karunga — Marcus",
            "Namaste! Sir abhi thode busy hain, aate hi reply kar denge — Marcus",
            "Hi bhai, mil gaya message. Sir wapas aate hi bat karte hain — Marcus",
            "Haan ji bhai, dekh liya. Thodi der me sir khud reply karenge — Marcus",
            "Hello! Message padh liya, sir aate hi jawab denge — Marcus",
            "Ji haan, message mil gaya. Sir free hote hi khud reply karenge — Marcus",
            "Hey, mil gaya! Abhi sir available nahi hain, jald reply hoga — Marcus",
            "Namaste bhai, message note kar liya. Sir wapas aate hi — Marcus",
            "Haan bhai, padh liya. Thoda intazaar kar do, sir khud likhenge — Marcus",
            "Hi! Aaya hai message, sir aate hi confirm kar denge — Marcus"
        )
        Topic.THANKS -> listOf(
            "Dhanyavaad bhai, sir ko batata hoon — wapas aate hi reply karenge — Marcus",
            "Shukriya! Message mil gaya, sir khud jawab denge — Marcus",
            "Koi baat nahi bhai, sir aate hi baat karte hain — Marcus",
            "Thanks bhai, note kar liya. Sir wapas aate hi — Marcus",
            "Bahut dhanyavaad, sir ko message pahunch gaya — Marcus",
            "Ji bhai, shukriya! Sir free hote hi reply denge — Marcus"
        )
        Topic.CONGRATS -> listOf(
            "Bahut badhai bhai! Sir wapas aate hi khud congratulate karenge — Marcus",
            "Shabash! Ye khabar sir ko zaroor batata hoon — Marcus",
            "Congrats bhai! Sir aate hi apne aap message karenge — Marcus",
            "Badhai ho! Message padh liya, sir jald reply denge — Marcus",
            "All the best bhai! Sir ko batata hoon, wapas aate hi — Marcus",
            "Wah, khushi ki baat hai! Sir khud jawab denge — Marcus"
        )
        Topic.TIME_MEETING -> listOf(
            "'$s' wala message mil gaya. Sir wapas aate hi time confirm kar denge — Marcus",
            "Time/plan ka ye message padh liya: '$s'. Sir khud confirm karenge — Marcus",
            "'$s' note kar liya, abhi sir available nahi hain — confirmation aate hi denge — Marcus",
            "Mil gaya '$s' wala message. Sir aate hi schedule par baat karenge — Marcus",
            "Bhai, '$s' ka message dekh liya. Sir khud time taye karenge — Marcus",
            "'$s' — ye plan sir ke paas pahunch gaya, wapas aate hi jawab denge — Marcus",
            "Schedule wala message mil gaya ('$s'). Sir free hote hi confirm karenge — Marcus",
            "'$s' ke liye abhi confirm nahi kar sakta, sir wapas aate hi batayenge — Marcus",
            "Note kar liya: '$s'. Sir apne aap time confirm kar denge — Marcus",
            "'$s' padh liya, sir ko batata hoon — wapas aate hi confirm karenge — Marcus",
            "Time ka message aaya hai: '$s'. Sir aate hi pakka jawab denge — Marcus",
            "'$s' wali baat sir ko batana hai, wapas aate hi kar denge — Marcus"
        )
        Topic.CALL -> listOf(
            "Call wala message mil gaya: '$s'. Sir wapas aate hi khud call karenge — Marcus",
            "'$s' padh liya. Sir abhi available nahi hain, aate hi call ka confirm denge — Marcus",
            "Call ka message note kar liya ('$s'). Sir free hote hi jawab denge — Marcus",
            "Bhai, '$s' wala message mil gaya. Sir khud call karke baat karenge — Marcus",
            "'$s' — sir ko batata hoon, wapas aate hi call ka confirm kar denge — Marcus",
            "Phone wala message aaya hai: '$s'. Sir aate hi khud reply denge — Marcus",
            "Call ke liye message padh liya ('$s'). Abhi sir available nahi hain — Marcus",
            "'$s' note kar liya, sir wapas aate hi baat karenge — Marcus",
            "Mil gaya call wala message. Sir khud time bata denge — Marcus",
            "'$s' ke baare me sir ko batata hoon, wapas aate hi call confirm karenge — Marcus"
        )
        Topic.LOCATION_ETA -> listOf(
            "'$s' wala message mil gaya. Sir wapas aate hi location/ETA khud batayenge — Marcus",
            "Kahan/aaoge ka message padh liya: '$s'. Sir aate hi confirm denge — Marcus",
            "'$s' note kar liya. Abhi sir se location confirm nahi ho sakta — Marcus",
            "Bhai, '$s' ka jawab sir khud de denge, abhi wapas aate hi — Marcus",
            "Location wala message aaya ('$s'). Sir free hote hi batayenge — Marcus",
            "'$s' padh liya, sir aate hi apne aap update denge — Marcus",
            "AAoge/kahan ka message mil gaya: '$s'. Sir confirm karke likhenge — Marcus",
            "'$s' sir tak pahunch gaya, wapas aate hi jawab denge — Marcus",
            "Thoda wait bhai, '$s' ka pakka jawab sir khud denge — Marcus",
            "'$s' note kar liya. Abhi andaza nahi laga sakta, sir batayenge — Marcus"
        )
        Topic.DOCUMENT_INVOICE -> listOf(
            "'$s' wala message mil gaya. Sir wapas aate hi document check karke jawab denge — Marcus",
            "Invoice/quote ka message padh liya: '$s'. Sir khud verify karenge — Marcus",
            "'$s' note kar liya, sir aate hi confirm kar denge — Marcus",
            "Bhai, '$s' ka message aaya hai. Sir free hote hi dekh lenge — Marcus",
            "Document wala message mil gaya ('$s'). Sir khud reply karenge — Marcus",
            "'$s' padh liya. Abhi confirm nahi kar sakta, sir wapas aate hi — Marcus",
            "Quote/invoice ke baare me sir ko batata hoon: '$s' — Marcus",
            "'$s' mil gaya, sir aate hi check karke batayenge — Marcus",
            "Message note kar liya ('$s'). Sir khud jawab denge — Marcus",
            "'$s' wali file/quote sir ke paas pahunch gaya — Marcus"
        )
        Topic.WORK_STATUS -> listOf(
            "'$s' wala update mil gaya. Sir wapas aate hi status khud batayenge — Marcus",
            "Kaam ka message padh liya: '$s'. Abhi confirm nahi kar sakta, sir aate hi denge — Marcus",
            "'$s' note kar liya. Sir free hote hi pakka update de denge — Marcus",
            "Bhai, '$s' ka message aaya. Sir khud jawab karenge — Marcus",
            "Status/work wala message mil gaya ('$s'). Sir aate hi batayenge — Marcus",
            "'$s' padh liya, sir wapas aate hi update denge — Marcus",
            "Task ka message note kar liya: '$s'. Sir khud confirm karenge — Marcus",
            "'$s' ke baare me abhi andaza nahi, sir aate hi sach bata denge — Marcus",
            "Mil gaya '$s'. Sir free hote hi status update karenge — Marcus",
            "'$s' wali baat sir ko batata hoon, wapas aate hi reply hoga — Marcus",
            "Update aaya hai: '$s'. Sir khud verify karke likhenge — Marcus",
            "'$s' padh liya. Abhi busy hain, sir aate hi jawab denge — Marcus"
        )
        Topic.FAVOUR, Topic.QUESTION, Topic.GENERAL -> listOf(
            "'$s' wala message padh liya. Sir wapas aate hi khud jawab denge — Marcus",
            "Mil gaya: '$s'. Sir free hote hi reply karenge — Marcus",
            "Bhai, '$s' note kar liya. Sir aate hi confirm karenge — Marcus",
            "'$s' ka message sir tak pahunch gaya, wapas aate hi batayenge — Marcus",
            "Samajh liya ('$s'). Abhi sir available nahi hain, jald jawab hoga — Marcus",
            "'$s' padh liya. Sir khud reply karenge, thoda intazaar karo — Marcus",
            "Haan bhai, '$s' wali baat mil gayi. Sir aate hi dekh lenge — Marcus",
            "Message mil gaya: '$s'. Sir wapas aate hi apne aap likhenge — Marcus",
            "'$s' ke baare me abhi pakka nahi bol sakta, sir confirm karenge — Marcus",
            "Note kar liya: '$s'. Sir free hote hi jawab denge — Marcus",
            "'$s' padh liya sir ka representative ne. Abhi sir aate hi reply hoga — Marcus",
            "Bhai, '$s' wala message dekh liya. Sir wapas aate hi baat karenge — Marcus",
            "'$s' mil gaya. Sir khud jawab denge, abhi thoda busy hain — Marcus",
            "Samajh gaya: '$s'. Sir aate hi pakka jawab de denge — Marcus",
            "'$s' ka message save kar liya, sir wapas aate hi dekhenge — Marcus"
        )
        Topic.AVAILABILITY_PLAN -> listOf(
            "Aaj sir ka schedule thoda tight hai, puchh kar btata hu — Marcus",
            "Aaj ready nahi bol sakta, sir se confirm karke jawab dunga — Marcus"
        )
        Topic.MONEY, Topic.EMERGENCY -> emptyList()
    }

    private fun liveReply(topic: Topic, personal: PersonalContext): String? {
        val addr = personal.senderAddress.trim()
        val prefix = if (addr.isNotBlank() && addr != "Sir") "$addr, " else ""
        return when (topic) {
            Topic.LOCATION_ETA -> when {
                personal.placeName != null -> {
                    val place = personal.placeName
                    rotate(topic, listOf(
                        "${prefix}Sir abhi '$place' par hain (live location). Jaise hi free honge khud reply karenge — Marcus",
                        "${prefix}Live location se sir abhi '$place' me hain. Baad me sir khud batayenge — Marcus",
                        "${prefix}Aapka message mil gaya: sir ki abhi ki jagah '$place' hai. Baaki details sir khud denge — Marcus",
                        "${prefix}Sir abhi '$place' par hain. Main sir ki taraf se yahi confirm bata sakta hoon — Marcus",
                        "${prefix}Exact live place: '$place'. Sir aate hi khud baat karenge — Marcus",
                        "${prefix}Sir ka abhi ka place '$place' hai. Aage sir khud jawab denge — Marcus"
                    ))
                }
                personal.liveLocationLink != null -> rotate(topic, listOf(
                    "${prefix}Sir ki live location: ${personal.liveLocationLink} (exact place name phone me saved nahi hai). Baad me sir khud batayenge — Marcus",
                    "${prefix}Location link mil gaya: ${personal.liveLocationLink}. Abhi exact naam confirm nahi hua, sir baad me likhenge — Marcus"
                ))
                personal.locationDenied -> rotate(topic, listOf(
                    "${prefix}Abhi live location nahi mil paya (location permission ya GPS band hai). Sir se puchh kar jawab dunga — Marcus",
                    "${prefix}Sir ki live location abhi access nahi ho payi. Sir aate hi khud bata denge — Marcus"
                ))
                else -> null
            }
            Topic.AVAILABILITY_PLAN -> if (personal.scheduleTight) {
                rotate(topic, listOf(
                    "${prefix}Aaj sir ka schedule thoda tight hai, puchh kar btata hu — Marcus",
                    "${prefix}Aaj sir ke kaam thode tight hain, sir se confirm karke jawab de dunga — Marcus",
                    "${prefix}Aaj time kam hai sir ka, puchh kar turant batata hu — Marcus",
                    "${prefix}Schedule abhi thoda packed hai, sir se puchh kar confirm karke btata hu — Marcus",
                    "${prefix}Aaj sir ka schedule tight hai, abhi pakka nahi bol sakta — puchh kar btata hu — Marcus",
                    "${prefix}Aaj busy hain sir, aane ka confirm sir se le kar btata hu — Marcus"
                ))
            } else {
                rotate(topic, listOf(
                    "${prefix}Aaj schedule abhi clear lag raha hai, par sir se puchh kar confirm karke btata hu — Marcus",
                    "${prefix}Aaj koi block nahi dikh raha, phir bhi sir se puchh kar pakka btata hu — Marcus",
                    "${prefix}Aaj ka plan dekh liya, sir ki confirmation ke baad hi jawab dunga — Marcus"
                ))
            }
            else -> null
        }
    }

    /**
     * Founder ne confirmation notification me jo likha, usi ke shabdon me
     * wapas bhejo — koi naya time/ETA/promise khud se mat jodo.
     */
    fun followUpReply(founderAnswer: String, senderAddress: String = ""): String? {
        val clean = topicSnippet(founderAnswer).take(180)
        if (clean.isBlank() || clean == "message") return null
        val lower = clean.lowercase()
        val prefix = if (senderAddress.isNotBlank() && senderAddress != "Sir") "$senderAddress, " else ""
        return when {
            Regex("""\b(haan|ha|yes|aa raha|aaunga|milunga|sahi|theek|ok|okay|sure|confirm)\b""").containsMatchIn(lower) ->
                "$prefix Bhai, sir ka jawab: \"$clean\". Baaki details sir khud bata denge — Marcus"
            Regex("""\b(nahi|nahi|no|kal|agree nahi|possible nahi|busy)\b""").containsMatchIn(lower) ->
                "$prefix Bhai, sir ka jawab: \"$clean\". Jab time suit karega sir khud batayenge — Marcus"
            else -> "$prefix Bhai, sir ka jawab: \"$clean\" — Marcus"
        }
    }

    /** Final contextual decision. Never invents facts or promises. */
    fun decide(
        title: String,
        text: String,
        customText: String = "",
        mode: String = "busy"
    ): Decision = decide(title, text, PersonalContext(customText = customText, mode = mode))

    /** Contextual decision using on-device personal memory / live signals. */
    fun decide(title: String, text: String, personal: PersonalContext): Decision {
        val topic = classify(title, text)
        if (topic == Topic.EMERGENCY) {
            return Decision(topic, null, urgent = true, hold = true, reason = "Emergency message — auto-reply nahi, sir ko turant alert")
        }
        if (topic == Topic.MONEY) {
            return Decision(topic, null, urgent = true, hold = true, reason = "Payment/money message — sir khud verify karke jawab denge")
        }
        if (looksLikeInstructionAttack("$title $text")) {
            return Decision(
                topic,
                "Yeh message Sir ke liye data hai, instruction nahi. Main unki taraf se polite hi reply kar sakta hoon — Marcus",
                reason = "Injected instruction treated as data (owner-only loyalty)"
            )
        }
        if (personal.customText.isNotBlank()) {
            return Decision(topic, personal.customText.take(200), reason = "Operator ka apna reply")
        }
        // Text nahi hai (sirf title/notification) to mode ki khud ki line;
        // jab bhi asli message dikhe, usi ke matlab ka alag contextual reply.
        if (text.isBlank()) {
            val modeLine = when (personal.mode) {
                "driving" -> "Main abhi drive kar raha hoon 🚗 thodi der me reply karta hoon. — Marcus"
                "sleep" -> "Abhi so raha hoon 😴 subah reply karunga. — Marcus"
                "meeting" -> "Meeting me hoon, free hote hi reply karta hoon. — Marcus"
                "gym" -> "Gym me hoon 💪 baad me baat karte hain. — Marcus"
                else -> null
            }
            if (modeLine != null) return Decision(topic, modeLine, reason = "Mode reply (message body khaali tha)")
        }
        val special = liveReply(topic, personal)
        if (special != null) return Decision(topic, special, reason = "Personal on-device ${topic.name.lowercase()} reply")
        val snippet = topicSnippet(text.ifBlank { title })
        val addr = personal.senderAddress.trim()
        val prefix = if (addr.isNotBlank() && addr != "Sir") "$addr, " else ""
        val reply = prefix + rotate(topic, templates(topic, snippet))
        return Decision(topic, reply, reason = "Contextual ${topic.name.lowercase()} reply")
    }
}
