package com.jarvis.agent.agentic

/**
 * Zero-token, on-device self-learner.
 *
 * Learns automatically from signals Marcus already has on the phone — the
 * founder's own commands, local operator profile, 1:1 chat metadata and GPS
 * fixes already requested for other features. No LLM call, no network call,
 * no cloud upload, no message bodies stored, bounded memory.
 */
object LocalLearner {
    // Hard caps keep storage and per-notification CPU flat day after day.
    const val MAX_ANCHORS = 10
    const val MAX_TOPICS = 12
    const val MAX_COMMANDS = 24
    const val ANCHOR_RADIUS_METERS = 120.0
    const val MIN_SAMPLE_INTERVAL_MS = 30_000L

    /** "Saif kahan ho?" / "Saif, kal milenge?" → founder's own first name. */
    private val founderAliasRx = Regex(
        """\b(?:[-]?\s*)(?:hi\s+|hey\s+|namaste\s+|ji\s+|bhai\s+|sir\s+)?([A-Z][a-z]{2,18})(?:\s+(?:kahan|kaha|kidhar|bhai|ji|sir|kaise|kal|aaj)|[?,!])""",
        RegexOption.IGNORE_CASE
    )
    private val STOP_ALIASES = setOf(
        "kahan", "kaha", "kidhar", "kaise", "kal", "aaj", "bhai", "sir", "ji", "namaste",
        "hello", "hospital", "office", "home", "ghar", "phone", "time", "message", "whatsapp",
        "payment", "invoice", "meeting", "call", "package", "order", "delivery", "sponsored"
    )
    private val addressedRx = Regex(
        """\b([A-Z][a-z]{1,20}|Maa|Mom|Papa|Dad|Did[ií])\s+ko\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Learns from an allowed 1:1 incoming message using only metadata +
     * transient classification. Returns updated snapshot with zero I/O.
     */
    fun observeIncoming(snap: PersonalMemory.Snapshot, sender: String, text: String, now: Long): PersonalMemory.Snapshot {
        var s = PersonalMemory.observeIncoming(snap, sender, now)
        var gained = s.autoLearned != snap.autoLearned || s.styles != snap.styles

        // Founder alias from what family/friends call him ("Saif kahan ho?").
        if (s.founderName == "Sir" && text.isNotBlank()) {
            founderAliasRx.find(text)?.groupValues?.get(1)?.trim()?.let { raw ->
                val name = raw.replaceFirstChar { it.uppercase() }
                if (name.lowercase() !in STOP_ALIASES && !name.equals(sender.trim(), ignoreCase = true)) {
                    s = s.copy(founderName = name)
                    gained = true
                }
            }
        }

        // Topic frequency: bounded histogram, no message body retained.
        val topic = AutoReplyBrain.classify(sender, text).name
        val topics = (s.topics + (topic to (s.topics[topic] ?: 0) + 1))
            .toList().sortedByDescending { it.second }.take(MAX_TOPICS).toMap()
        s = s.copy(topics = topics)

        return if (gained || topics != snap.topics) s.copy(autoLearned = s.autoLearned + 1) else s
    }

    /** Learns from the founder's own commands without special teaching syntax. */
    fun observeCommand(snap: PersonalMemory.Snapshot, command: String, now: Long): PersonalMemory.Snapshot {
        val p = command.trim()
        if (p.isBlank()) return snap
        var s = snap
        var gained = false

        addressedRx.findAll(p).forEach { m ->
            val who = m.groupValues[1].trim()
            val key = PersonalMemory.contactKey(who)
            val old = s.styles[key]
            if (key.isNotBlank() && old == null) {
                val address = PersonalMemory.inferredAddress(who)
                s = s.copy(styles = s.styles + (key to PersonalMemory.ContactStyle(
                    name = who,
                    relation = if (address == "Maa" || address == "Papa") "family" else "",
                    address = address,
                    messages = 1,
                    updatedAt = now
                )))
                gained = true
            }
        }

        // Most-used local command stems — bounded, for UI stats and faster routing.
        val stem = p.lowercase().split(Regex("\\s+")).take(2).joinToString(" ").take(40)
        if (stem.isNotBlank() && stem !in STOP_ALIASES) {
            val commands = (s.commands + (stem to (s.commands[stem] ?: 0) + 1))
                .toList().sortedByDescending { it.second }.take(MAX_COMMANDS).toMap()
            s = s.copy(commands = commands)
        }
        return if (gained) s.copy(autoLearned = s.autoLearned + 1) else s
    }

    /** Learns the local operator profile name/call sign on-device, no prompt. */
    fun observeProfile(snap: PersonalMemory.Snapshot, name: String, callSign: String): PersonalMemory.Snapshot {
        val clean = name.trim().take(30)
        if (clean.isBlank() || clean.equals("Operator", ignoreCase = true) || clean.equals("Sir", ignoreCase = true)) return snap
        if (clean.equals(snap.founderName, ignoreCase = true)) return snap
        return snap.copy(founderName = clean.replaceFirstChar { it.uppercase() }, autoLearned = snap.autoLearned + 1)
    }

    /**
     * Clusters a GPS fix already obtained elsewhere within [ANCHOR_RADIUS_METERS].
     * Throttled to one tiny O(≤10) pass per 30s; creates no extra GPS request.
     */
    fun observeLocationSample(
        snap: PersonalMemory.Snapshot,
        lat: Double,
        lng: Double,
        now: Long
    ): PersonalMemory.Snapshot {
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return snap
        if (snap.lastSampleAt > 0L && now - snap.lastSampleAt < MIN_SAMPLE_INTERVAL_MS) return snap
        val anchors = snap.anchors.toMutableList()
        val idx = anchors.indexOfFirst {
            PersonalMemory.distanceMeters(lat, lng, it.lat, it.lng) <= ANCHOR_RADIUS_METERS
        }
        if (idx >= 0) {
            val a = anchors[idx]
            // Up to 10 named samples per anchor keeps the centroid stable with O(1) math.
            val n = (a.hits.coerceAtMost(10) + 1).let { if (it > 10) 10 else it }
            val w = 1.0 / n
            anchors[idx] = a.copy(
                lat = a.lat + (lat - a.lat) * w,
                lng = a.lng + (lng - a.lng) * w,
                hits = a.hits + 1,
                lastSeenAt = now
            )
        } else if (anchors.size < MAX_ANCHORS) {
            anchors.add(PersonalMemory.PlaceAnchor(lat, lng, 1, "", now))
        } else {
            // Replace the oldest, least-visited unnamed anchor.
            val victim = anchors.withIndex().minByOrNull { it.value.lastSeenAt - it.value.hits * 3_600_000L }?.index
            if (victim != null) anchors[victim] = PersonalMemory.PlaceAnchor(lat, lng, 1, "", now)
        }
        return snap.copy(anchors = anchors, lastSampleAt = now, autoLearned = snap.autoLearned + 1)
    }

    /** Founder-named saved place upgrades the matching offline anchor label. */
    fun labelAnchor(snap: PersonalMemory.Snapshot, name: String, lat: Double, lng: Double): PersonalMemory.Snapshot {
        val idx = snap.anchors.indexOfFirst {
            PersonalMemory.distanceMeters(lat, lng, it.lat, it.lng) <= ANCHOR_RADIUS_METERS
        }
        if (idx < 0) return snap
        val anchors = snap.anchors.toMutableList()
        anchors[idx] = anchors[idx].copy(label = name.take(40))
        return snap.copy(anchors = anchors)
    }

    /** Compact, honest summary of what Marcus learned locally (0 Brain tokens). */
    fun stats(snap: PersonalMemory.Snapshot): String {
        val topTopic = snap.topics.entries.maxByOrNull { it.value }
        val namedAnchors = snap.anchors.count { it.label.isNotBlank() }
        return "auto-learned ${snap.autoLearned} signals locally (0 Brain tokens, 0 cloud calls)" +
            (topTopic?.let { ", sabse common topic: ${it.key.lowercase()} (${it.value}x)" }.orEmpty()) +
            ", ${snap.anchors.size} frequent place clusters" +
            (if (namedAnchors > 0) " ($namedAnchors named)" else "") + "."
    }
}
