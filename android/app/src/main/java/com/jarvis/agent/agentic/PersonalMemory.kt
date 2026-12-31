package com.jarvis.agent.agentic

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure on-device personal learning logic. No Android framework, no network,
 * no cloud dependency — every rule runs in the phone's own process so JVM
 * unit tests can verify it directly.
 *
 * Learns the founder's name, persistent facts, saved places, contact
 * relationships and preferred forms of address from day-to-day commands and
 * 1:1 chats; confidence grows with repeated, consistent observations.
 */
object PersonalMemory {
    data class Place(
        val name: String,
        val lat: Double,
        val lng: Double,
        val savedAt: Long = 0L,
        val uses: Int = 0
    )

    data class Fact(
        val key: String,
        val value: String,
        val uses: Int = 1,
        val updatedAt: Long = 0L
    )

    data class ContactStyle(
        val name: String,
        val relation: String = "",
        val address: String = "",
        val messages: Int = 0,
        val updatedAt: Long = 0L
    )

    /** Offline cluster of repeated coordinates — named only by the founder. */
    data class PlaceAnchor(
        val lat: Double,
        val lng: Double,
        val hits: Int = 1,
        val label: String = "",
        val lastSeenAt: Long = 0L
    )

    data class Snapshot(
        val founderName: String = "Sir",
        val places: List<Place> = emptyList(),
        val facts: Map<String, Fact> = emptyMap(),
        val styles: Map<String, ContactStyle> = emptyMap(),
        val corrections: Int = 0,
        val observations: Int = 0,
        val autoLearned: Int = 0,
        val topics: Map<String, Int> = emptyMap(),
        val commands: Map<String, Int> = emptyMap(),
        val anchors: List<PlaceAnchor> = emptyList(),
        val lastSampleAt: Long = 0L
    ) {
        val learnedCount: Int
            get() = places.size + facts.size + styles.filter { it.value.address.isNotBlank() || it.value.relation.isNotBlank() }.size +
                (if (founderName != "Sir") 1 else 0) + anchors.count { it.hits >= 3 }
    }

    /** Haversine distance in meters — exact, offline, no geocoder/network call. */
    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Founder's own saved place within [maxMeters]; picks the closest match. */
    fun nearestPlace(lat: Double, lng: Double, places: List<Place>, maxMeters: Double = 250.0): Place? =
        places.map { it to distanceMeters(lat, lng, it.lat, it.lng) }
            .filter { it.second <= maxMeters }
            .minByOrNull { it.second }?.first

    /** Family/close-relation address inferred from a sender name, if any. */
    fun inferredAddress(sender: String): String {
        val s = sender.lowercase()
        return when {
            Regex("""\b(mom|maa|mata|mother|mummy)\b""").containsMatchIn(s) -> "Maa"
            Regex("""\b(dad|papa|pita|father|baba)\b""").containsMatchIn(s) -> "Papa"
            Regex("""\b(didi|sister|behen)\b""").containsMatchIn(s) -> "Didi"
            Regex("""\b(bhai|bro|brother)\b""").containsMatchIn(s) -> "Bhai"
            else -> ""
        }
    }

    fun isFamily(sender: String, snap: Snapshot): Boolean {
        val key = sender.trim().lowercase()
        val relation = snap.styles[key]?.relation?.lowercase().orEmpty()
        return relation in setOf("maa", "papa", "family", "didi", "bhai", "close") ||
            inferredAddress(sender) in setOf("Maa", "Papa", "Didi")
    }

    fun addressFor(sender: String, snap: Snapshot): String {
        val key = sender.trim().lowercase()
        return snap.styles[key]?.address?.takeIf { it.isNotBlank() }
            ?: inferredAddress(sender)
    }

    /** Canonical on-device contact key: "meri maa", "Maa" and "Mom" all map to "mom". */
    fun contactKey(sender: String): String {
        val s = sender.trim().lowercase().replace(Regex("""^(?:mera|meri|mere|my)\s+"""), "")
        return when {
            Regex("""\b(mom|maa|mata|mother|mummy)\b""").containsMatchIn(s) -> "mom"
            Regex("""\b(dad|papa|pita|father|baba)\b""").containsMatchIn(s) -> "dad"
            else -> s.take(60)
        }
    }

    /** Record a 1:1 incoming message: builds familiarity, never stores message body. */
    fun observeIncoming(snap: Snapshot, sender: String, now: Long): Snapshot {
        val key = contactKey(sender)
        if (key.isBlank()) return snap
        val old = snap.styles[key]
        val inferred = inferredAddress(sender)
        val next = old?.copy(
            messages = old.messages + 1,
            address = old.address.ifBlank { inferred },
            relation = old.relation.ifBlank { if (inferred == "Maa" || inferred == "Papa") "family" else "" },
            updatedAt = now
        ) ?: ContactStyle(
            name = sender.trim().take(60),
            relation = if (inferred == "Maa" || inferred == "Papa") "family" else "",
            address = inferred,
            messages = 1,
            updatedAt = now
        )
        return snap.copy(
            styles = snap.styles + (key to next),
            observations = snap.observations + 1
        )
    }

    /** Founder teaching Marcus in plain Hinglish → updated snapshot, or null. */
    fun learnFromCommand(snap: Snapshot, command: String, now: Long): Snapshot? {
        val p = command.trim()
        if (p.isBlank()) return null

        val nameRx = Regex("""^(?:mera\s+naam|my\s+name\s+is|main)\s+([A-Za-z][A-Za-z .'-]{1,28}?)(?:\s+hai)?$""", RegexOption.IGNORE_CASE)
        nameRx.matchEntire(p)?.let { m ->
            val name = m.groupValues[1].trim().take(30)
            if (name.isBlank() || name.lowercase() in setOf("busy", "ghar", "office", "thik", "theek")) return null
            return snap.copy(founderName = name.replaceFirstChar { it.uppercase() }, corrections = snap.corrections + 1)
        }

        val callMeRx = Regex("""^(?:mujhe|mere\s+ko)\s+([A-Za-z][A-Za-z .'-]{1,28}?)\s+(?:bulao|bulana|bolna|bolo)$""", RegexOption.IGNORE_CASE)
        callMeRx.matchEntire(p)?.let { m ->
            val name = m.groupValues[1].trim().take(30)
            if (name.isBlank()) return null
            return snap.copy(founderName = name.replaceFirstChar { it.uppercase() }, corrections = snap.corrections + 1)
        }

        // "meri maa ko Ji Maa bolna" / "Ravi ko Bhai bulao" / "Mom ko Mummy bolna"
        val addressRx = Regex(
            """^(?:(.+?)\s+ko)\s+["']?([A-Za-z][A-Za-z .'-]{1,24}?)["']?\s+(?:bolna|bolo|bulao|bulana|address\s+karo)$""",
            RegexOption.IGNORE_CASE
        )
        addressRx.matchEntire(p)?.let { m ->
            val who = m.groupValues[1].trim().trim('"', '\'').take(60)
            val address = m.groupValues[2].trim().take(24)
            val key = contactKey(who)
            if (key.isBlank() || address.isBlank()) return null
            val old = snap.styles[key] ?: ContactStyle(name = who)
            return snap.copy(
                styles = snap.styles + (key to old.copy(address = address, updatedAt = now)),
                corrections = snap.corrections + 1
            )
        }

        // "Ravi mera dost hai" / "Ravi mere closest friend hai"
        val relationRx = Regex(
            """^(.+?)\s+(?:mera|mere|meri)\s+(?:(?:closest|best|good)\s+)?(dost|friend|bhai|behen|didi|family|business\s+partner|client|colleague)\s+hai$""",
            RegexOption.IGNORE_CASE
        )
        relationRx.matchEntire(p)?.let { m ->
            val who = m.groupValues[1].trim().take(60)
            val rel = m.groupValues[2].lowercase()
            val key = contactKey(who)
            if (key.isBlank()) return null
            val old = snap.styles[key] ?: ContactStyle(name = who)
            val address = old.address.ifBlank {
                when {
                    rel.contains("dost") || rel.contains("friend") || rel == "bhai" -> "Bhai"
                    rel.contains("behen") || rel == "didi" -> "Didi"
                    else -> ""
                }
            }
            return snap.copy(
                styles = snap.styles + (key to old.copy(relation = rel, address = address, updatedAt = now)),
                corrections = snap.corrections + 1
            )
        }

        // Secrets are never memorised, even on-device.
        if (Regex("""\b(otp|pin|password|passcode|cvv|card\s+number|upi\s+pin|bank\s+account)\b""").containsMatchIn(p)) return null

        // "yaad rakh blood group = O+" / "yaad rakh office = Patna" / "yaad rakh mera office Patna me hai"
        val factRx = Regex(
            """^(?:yaad\s+rakh|remember(?:\s+that)?)\s+(?:mera\s+|meri\s+|mere\s+)?(.+?)(?:\s*[:=]\s*|\s+hai\s*[:=]?\s*)(.+)$""",
            RegexOption.IGNORE_CASE
        )
        factRx.matchEntire(p)?.let { m ->
            val key = m.groupValues[1].trim().take(50).lowercase()
            val value = m.groupValues[2].trim().trim('.').take(180)
            if (key.isBlank() || value.isBlank() || value.length < 2 || key == "naam") return null
            val old = snap.facts[key]
            val updated = Fact(key, value, uses = (old?.uses ?: 0) + 1, updatedAt = now)
            return snap.copy(facts = snap.facts + (key to updated), corrections = snap.corrections + 1)
        }
        return null
    }

    /** Short local answer when the founder asks what Marcus remembers about him. */
    fun recallAnswer(snap: Snapshot, prompt: String): String? {
        val p = prompt.trim().lowercase()
        if (Regex("""^(?:mera\s+naam\s+kya\s+hai|tum\s+mujhe\s+kis\s+naam\s+se\s+jaanti\s+ho|who\s+am\s+i)$""").matches(p)) {
            return "Sir, aapka naam '${snap.founderName}' hai — main yahi yaad rakhunga."
        }
        val styleRx = Regex("""^(?:(.+?)\s+ko)\s+(?:kya\s+bolna|kaise\s+bolna|kis\s+naam\s+se\s+bolna)$""")
        styleRx.matchEntire(p)?.let { m ->
            val key = contactKey(m.groupValues[1])
            val style = snap.styles[key]
            return if (style?.address != null) {
                "Sir, '${style.name}' ko main '${style.address}' bolunga${style.relation.let { if (it.isNotBlank()) " (${it})" else "" }}."
            } else "Sir, '${m.groupValues[1].trim()}' ke liye abhi koi khaas address yaad nahi hai. Bolo \"${m.groupValues[1].trim()} ko Ji bulao\"."
        }
        val factRx = Regex("""^(?:mera|meri|mere)?\s*(.+?)\s+kya\s+hai$""")
        factRx.matchEntire(p)?.let { m ->
            val key = m.groupValues[1].trim().lowercase()
            val fact = snap.facts[key] ?: snap.facts.entries.firstOrNull { it.key.contains(key) || key.contains(it.key) }?.value
            return if (fact != null) "Sir, '$key': ${fact.value}." else null
        }
        return null
    }
}
