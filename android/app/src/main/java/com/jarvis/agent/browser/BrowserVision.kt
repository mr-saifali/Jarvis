package com.jarvis.agent.browser

import org.json.JSONArray
import org.json.JSONObject

/**
 * Visual / layout perception for the background browser. Produces a structural
 * viewport report (blank page, clipping, tiny tap targets, overlapping boxes,
 * broken images, visible text) alongside an on-device JPEG screenshot.
 * The Brain reads the structural cues honestly — it never claims to have seen
 * raw pixels it did not receive.
 */
object BrowserVision {
    data class Report(
        val url: String,
        val title: String,
        val viewport: String,
        val scrollY: Int,
        val pageHeight: Int,
        val visibleTextChars: Int,
        val visibleNodes: Int,
        val images: Int,
        val brokenImages: Int,
        val offscreenNodes: Int,
        val smallTargets: Int,
        val overlapPairs: Int,
        val snippet: String,
        val blank: Boolean
    )

    fun fromJson(raw: String): Report {
        val r = runCatching { JSONObject(raw) }.getOrNull()
            ?: return Report("", "", "?", 0, 0, 0, 0, 0, 0, 0, 0, 0, "", true)
        val arr = runCatching { r.optJSONArray("elements") ?: JSONArray() }.getOrDefault(JSONArray())
        var offscreen = 0
        var small = 0
        var overlaps = 0
        val boxes = mutableListOf<IntArray>()
        for (i in 0 until minOf(arr.length(), 60)) {
            val e = arr.optJSONObject(i) ?: continue
            if (e.optBoolean("offscreen")) offscreen++
            val w = e.optInt("w")
            val h = e.optInt("h")
            if (w < 24 || h < 24) small++
            val box = intArrayOf(e.optInt("x"), e.optInt("y"), w, h)
            for (b in boxes) {
                val ox = minOf(box[0] + box[2], b[0] + b[2]) - maxOf(box[0], b[0])
                val oy = minOf(box[1] + box[3], b[1] + b[3]) - maxOf(box[1], b[1])
                if (ox > 12 && oy > 12) overlaps++
            }
            boxes.add(box)
        }
        val textChars = r.optInt("visibleTextChars")
        val images = r.optInt("images")
        return Report(
            url = r.optString("url"),
            title = r.optString("title"),
            viewport = r.optString("viewport").ifBlank { "?" },
            scrollY = r.optInt("scrollY"),
            pageHeight = r.optInt("pageHeight"),
            visibleTextChars = textChars,
            visibleNodes = arr.length(),
            images = images,
            brokenImages = r.optInt("brokenImages"),
            offscreenNodes = offscreen,
            smallTargets = small,
            overlapPairs = overlaps,
            snippet = r.optString("snippet").take(240),
            blank = textChars < 20 && images == 0
        )
    }

    fun render(rep: Report): String = buildString {
        append("Visual check: ${rep.url} | title=${rep.title.take(80)}\n")
        append("Viewport ${rep.viewport}, scrollY=${rep.scrollY}, pageHeight=${rep.pageHeight}, " +
            "visible text=${rep.visibleTextChars} chars, visible elements=${rep.visibleNodes}, " +
            "images=${rep.images} (broken=${rep.brokenImages})\n")
        append("Layout cues: offscreen=${rep.offscreenNodes}, tiny targets(<24px)=${rep.smallTargets}, " +
            "overlapping boxes=${rep.overlapPairs}, blankPage=${rep.blank}\n")
        if (rep.snippet.isNotBlank()) append("Visible text: ${rep.snippet}\n")
        append("Note: DOM viewport/layout check plus on-device screenshot; the model reads these structural cues, not raw pixels.")
    }
}
