package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device personal memory for Marcus — SharedPreferences only
 * (`allowBackup=false`, no network, no cloud upload).
 *
 * Learns continuously from the founder's commands and 1:1 chats, so the
 * assistant recognises family/friends, remembers saved places by exact name,
 * and gets sharper every day without leaking a single message off the phone.
 */
object OnDeviceMemory {
    private const val PREFS = "marcus_on_device_memory"
    private const val KEY_STATE = "state"
    private const val KEY_POLICY = "location_share_policy" // FAMILY (default) | ALL | OFF
    private const val KEY_GEOCODE = "system_geocode"       // opt-in only; system Geocoder may use network
    private const val MAX_PLACES = 40
    private const val MAX_FACTS = 80
    private const val MAX_STYLES = 80

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun snapshot(c: Context): PersonalMemory.Snapshot {
        val rawState = OnDeviceVault.getString(c, KEY_STATE)
            ?: prefs(c).getString(KEY_STATE, "{}") ?: "{}"
        val root = runCatching { JSONObject(rawState) }.getOrDefault(JSONObject())
        val rawFounder = root.optString("founderName", "Sir") as String?
        val founderName = rawFounder?.takeIf { it.isNotBlank() } ?: "Sir"
        val places = mutableListOf<PersonalMemory.Place>()
        runCatching {
            val arr = root.optJSONArray("places") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                places.add(
                    PersonalMemory.Place(
                        name = o.optString("name"),
                        lat = o.optDouble("lat"),
                        lng = o.optDouble("lng"),
                        savedAt = o.optLong("savedAt"),
                        uses = o.optInt("uses")
                    )
                )
            }
        }
        val facts = mutableMapOf<String, PersonalMemory.Fact>()
        runCatching {
            val obj = root.optJSONObject("facts") ?: JSONObject()
            obj.keys().forEach { k ->
                val o = obj.optJSONObject(k) ?: return@forEach
                facts[k] = PersonalMemory.Fact(
                    key = k,
                    value = o.optString("value"),
                    uses = o.optInt("uses", 1),
                    updatedAt = o.optLong("updatedAt")
                )
            }
        }
        val styles = mutableMapOf<String, PersonalMemory.ContactStyle>()
        runCatching {
            val obj = root.optJSONObject("styles") ?: JSONObject()
            obj.keys().forEach { k ->
                val o = obj.optJSONObject(k) ?: return@forEach
                styles[k] = PersonalMemory.ContactStyle(
                    name = o.optString("name", k),
                    relation = o.optString("relation"),
                    address = o.optString("address"),
                    messages = o.optInt("messages"),
                    updatedAt = o.optLong("updatedAt")
                )
            }
        }
        val topics = mutableMapOf<String, Int>()
        runCatching {
            val obj = root.optJSONObject("topics") ?: JSONObject()
            obj.keys().forEach { k -> topics[k] = obj.optInt(k) }
        }
        val commands = mutableMapOf<String, Int>()
        runCatching {
            val obj = root.optJSONObject("commands") ?: JSONObject()
            obj.keys().forEach { k -> commands[k] = obj.optInt(k) }
        }
        val anchors = mutableListOf<PersonalMemory.PlaceAnchor>()
        runCatching {
            val arr = root.optJSONArray("anchors") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                anchors.add(
                    PersonalMemory.PlaceAnchor(
                        lat = o.optDouble("lat"),
                        lng = o.optDouble("lng"),
                        hits = o.optInt("hits", 1),
                        label = o.optString("label"),
                        lastSeenAt = o.optLong("lastSeenAt")
                    )
                )
            }
        }
        return PersonalMemory.Snapshot(
            founderName = founderName,
            places = places,
            facts = facts,
            styles = styles,
            corrections = root.optInt("corrections"),
            observations = root.optInt("observations"),
            autoLearned = root.optInt("autoLearned"),
            topics = topics,
            commands = commands,
            anchors = anchors,
            lastSampleAt = root.optLong("lastSampleAt")
        )
    }

    private fun save(c: Context, snap: PersonalMemory.Snapshot) {
        val root = JSONObject()
            .put("founderName", snap.founderName)
            .put("corrections", snap.corrections)
            .put("observations", snap.observations)
            .put("autoLearned", snap.autoLearned)
            .put("lastSampleAt", snap.lastSampleAt)
        val topicsObj = JSONObject()
        snap.topics.forEach { (k, v) -> topicsObj.put(k, v) }
        val commandsObj = JSONObject()
        snap.commands.forEach { (k, v) -> commandsObj.put(k, v) }
        val anchorsArr = JSONArray()
        snap.anchors.take(LocalLearner.MAX_ANCHORS).forEach {
            anchorsArr.put(
                JSONObject().put("lat", it.lat).put("lng", it.lng)
                    .put("hits", it.hits).put("label", it.label).put("lastSeenAt", it.lastSeenAt)
            )
        }
        root.put("topics", topicsObj).put("commands", commandsObj).put("anchors", anchorsArr)
        val places = JSONArray()
        snap.places.take(MAX_PLACES).forEach {
            places.put(
                JSONObject().put("name", it.name).put("lat", it.lat).put("lng", it.lng)
                    .put("savedAt", it.savedAt).put("uses", it.uses)
            )
        }
        val facts = JSONObject()
        snap.facts.entries.take(MAX_FACTS).forEach { (k, v) ->
            facts.put(k, JSONObject().put("value", v.value).put("uses", v.uses).put("updatedAt", v.updatedAt))
        }
        val styles = JSONObject()
        snap.styles.entries.take(MAX_STYLES).forEach { (k, v) ->
            styles.put(k, JSONObject().put("name", v.name).put("relation", v.relation)
                .put("address", v.address).put("messages", v.messages).put("updatedAt", v.updatedAt))
        }
        root.put("places", places).put("facts", facts).put("styles", styles)
        val encoded = root.toString()
        if (OnDeviceVault.putString(c, KEY_STATE, encoded)) prefs(c).edit().remove(KEY_STATE).apply()
        else prefs(c).edit().putString(KEY_STATE, encoded).apply()
    }

    /** Learns from every founder command; returns a short receipt for teaching commands. */
    fun observeFounderCommand(c: Context, command: String): String? {
        val snap = snapshot(c)
        val locationPolicy = locationPolicy(c)
        val p = command.trim()
        val policyRx = Regex("""^(?:location\s+share|share\s+location)\s+(on|off|family|all)$""", RegexOption.IGNORE_CASE)
        policyRx.matchEntire(p)?.let { m ->
            setLocationPolicy(c, when (m.groupValues[1].lowercase()) {
                "on", "all" -> "ALL"
                "family" -> "FAMILY"
                else -> "OFF"
            })
            return "Sir, live location sharing ${if (locationPolicy(c) == "OFF") "band" else "chalu"} kar diya (sirf phone par, ${locationPolicy(c)})."
        }
        val geocodeRx = Regex("""^(?:system\s+)?(?:geocode|reverse\s+geocode)\s+(on|off)$""", RegexOption.IGNORE_CASE)
        geocodeRx.matchEntire(p)?.let { m ->
            val on = m.groupValues[1].lowercase() == "on"
            prefs(c).edit().putBoolean(KEY_GEOCODE, on).apply()
            return if (on) {
                "Sir, system reverse-geocode chalu kar diya. Dhyaan se: isme phone ka system service coordinates dekh sakta hai; default band hi rakha tha."
            } else "Sir, system reverse-geocode band kar diya. Ab sirf aapke phone me save kiye gaye place names use honge."
        }
        val now = System.currentTimeMillis()
        val auto = LocalLearner.observeCommand(snap, p, now)
        val learned = PersonalMemory.learnFromCommand(auto, p, now)
        save(c, learned ?: auto)
        return when {
            learned?.founderName != null && learned.founderName != snap.founderName ->
                "Sir, yaad rakh liya: aapka naam '${learned.founderName}' hai."
            learned != null && learned.corrections > snap.corrections ->
                "Ji sir, yaad rakh liya — aage se isi hisaab se bolunga."
            else -> null
        }
    }

    /** Local operator profile → learns founder name/call sign with zero prompts. */
    fun observeOperatorProfile(c: Context, name: String, callSign: String) {
        val snap = snapshot(c)
        val next = LocalLearner.observeProfile(snap, name, callSign)
        if (next.founderName != snap.founderName) save(c, next)
    }

    /** Called for every allowed 1:1 message: learns locally, stores no message body. */
    fun observeIncoming(c: Context, sender: String, text: String = "") {
        val snap = snapshot(c)
        val next = LocalLearner.observeIncoming(snap, sender, text, System.currentTimeMillis())
        if (next != snap) save(c, next)
    }

    /** Feeding an existing GPS fix (no extra request, no network): offline place clustering. */
    fun observeLocationSample(c: Context, lat: Double, lng: Double, now: Long = System.currentTimeMillis()) {
        val snap = snapshot(c)
        val next = LocalLearner.observeLocationSample(snap, lat, lng, now)
        if (next != snap) save(c, next)
    }

    fun addressFor(c: Context, sender: String): String = PersonalMemory.addressFor(sender, snapshot(c))
    fun founderName(c: Context): String = snapshot(c).founderName

    fun locationPolicy(c: Context): String = prefs(c).getString(KEY_POLICY, "FAMILY") ?: "FAMILY"
    private fun setLocationPolicy(c: Context, value: String) {
        prefs(c).edit().putString(KEY_POLICY, value).apply()
    }

    /** System Geocoder may contact a network service: strictly opt-in, default off. */
    fun systemGeocodeEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_GEOCODE, false)

    fun shareLocationWith(c: Context, sender: String, allowed: Set<String> = emptySet()): Boolean {
        val policy = locationPolicy(c)
        if (policy == "OFF") return false
        if (policy == "ALL" || allowed.any { it.equals(sender.trim(), ignoreCase = true) }) return true
        return PersonalMemory.isFamily(sender, snapshot(c))
    }

    fun nearestPlace(c: Context, lat: Double, lng: Double): PersonalMemory.Place? {
        val snap = snapshot(c)
        val place = PersonalMemory.nearestPlace(lat, lng, snap.places) ?: return null
        val bumped = place.copy(uses = place.uses + 1)
        save(c, snap.copy(places = snap.places.map { if (it.name == place.name && it.lat == place.lat) bumped else it }))
        return bumped
    }

    fun savePlace(c: Context, name: String, lat: Double, lng: Double): String {
        val clean = name.trim().take(40)
        if (clean.isBlank() || lat !in -90.0..90.0 || lng !in -180.0..180.0) return "Sir, place ka naam ya coordinates theek nahi lage."
        val snap = snapshot(c)
        val existing = snap.places.filter { !it.name.equals(clean, ignoreCase = true) }
        val updated = existing + PersonalMemory.Place(clean, lat, lng, System.currentTimeMillis())
        val labelled = LocalLearner.labelAnchor(snap, clean, lat, lng)
        save(c, labelled.copy(places = updated.takeLast(MAX_PLACES)))
        return "Sir, '$clean' phone me save kar liya (sirf isi device par, cloud par nahi). Ab jab koi 'kahan ho' puchega to yahi exact naam bhejunga."
    }

    fun placesText(c: Context): String {
        val places = snapshot(c).places
        return if (places.isEmpty()) {
            "Sir, abhi koi saved place nahi hai. Bolo \"yahan Home save karo\" ya \"save place Office 25.5941,85.1376\"."
        } else "Sir, phone me ${places.size} saved places: " +
            places.joinToString(", ") { "${it.name} (${"%.4f".format(it.lat)}, ${"%.4f".format(it.lng)})" } +
            " — sab sirf isi device par."
    }

    fun summary(c: Context): String {
        val s = snapshot(c)
        return "Sir, on-device personal memory: ${s.learnedCount} cheezein yaad hain " +
            "(naam: '${s.founderName}', ${s.places.size} places, ${s.facts.size} facts, ${s.styles.size} logon ke style), " +
            "${s.observations} messages se seekha, ${s.corrections} baar aapne sikhaya. " +
            "Khud se: ${LocalLearner.stats(s)} " +
            "Location sharing: ${locationPolicy(c)}, system geocode: ${if (systemGeocodeEnabled(c)) "on" else "band"}. " +
            "Sab data sirf isi phone me hai — cloud par kuch nahi bheja."
    }

    // --- Founder controls for the personal memory screen (local-only) ---

    fun setFounderName(c: Context, name: String) {
        val snap = snapshot(c)
        val clean = name.trim().take(30)
        save(c, snap.copy(founderName = clean.ifBlank { "Sir" }.replaceFirstChar { it.uppercase() }))
    }

    fun deleteFact(c: Context, key: String) {
        val snap = snapshot(c)
        save(c, snap.copy(facts = snap.facts - key.trim().lowercase()))
    }

    fun deletePlace(c: Context, name: String) {
        val snap = snapshot(c)
        save(c, snap.copy(places = snap.places.filterNot { it.name.equals(name.trim(), ignoreCase = true) }))
    }

    fun deleteStyle(c: Context, key: String) {
        val snap = snapshot(c)
        save(c, snap.copy(styles = snap.styles - key.trim().lowercase()))
    }

    fun clearAll(c: Context) {
        prefs(c).edit().remove(KEY_STATE).apply()
    }

    fun factsText(c: Context): String {
        val facts = snapshot(c).facts
        return if (facts.isEmpty()) "Koi personal fact yaad nahi hai." else
            facts.entries.sortedBy { it.key }.joinToString("\n") { "• ${it.key}: ${it.value.value}" }
    }

    fun stylesText(c: Context): String {
        val styles = snapshot(c).styles
        return if (styles.isEmpty()) "Koi contact style yaad nahi hai." else
            styles.entries.sortedBy { it.value.name }.joinToString("\n") { "• ${it.value.name}: ${it.value.address.ifBlank { "-" }}${it.value.relation.let { r -> if (r.isNotBlank()) " ($r)" else "" }} · ${it.value.messages} messages" }
    }

    fun anchorsText(c: Context): String {
        val anchors = snapshot(c).anchors
        return if (anchors.isEmpty()) "Koi frequent place cluster abhi nahi bana." else
            anchors.joinToString("\n") { "• ${it.label.ifBlank { "Aksar wali jagah (naam nahi diya)" }} · ${"%.4f".format(it.lat)}, ${"%.4f".format(it.lng)} · ${it.hits}x" }
    }

    fun answer(c: Context, prompt: String): String? {
        val p = prompt.trim()
        if (Regex("""^(?:personal\s+memory|memory\s+stats|tum\s+mujhe\s+kitna\s+jaanti\s+ho|meri\s+memory)$""", RegexOption.IGNORE_CASE).matches(p)) {
            return summary(c)
        }
        if (Regex("""^(?:saved\s+places?|mere\s+places?|places\s+dekho|meri\s+locations?)$""", RegexOption.IGNORE_CASE).matches(p)) {
            return placesText(c)
        }
        return PersonalMemory.recallAnswer(snapshot(c), p)
    }
}
