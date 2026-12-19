package com.jarvis.agent.service

import org.json.JSONArray

internal data class AndroidReceiptCounts(
    val accepted: Int = 0,
    val failed: Int = 0,
    val blocked: Int = 0,
    val skipped: Int = 0,
    val unreported: Int = 0,
    val brainCompleted: Int = 0,
    val brainIncomplete: Int = 0
) {
    val androidTotal: Int
        get() = accepted + failed + blocked + skipped + unreported
}

internal fun androidReceiptCounts(actions: JSONArray): AndroidReceiptCounts {
    var accepted = 0
    var failed = 0
    var blocked = 0
    var skipped = 0
    var unreported = 0
    var brainCompleted = 0
    var brainIncomplete = 0
    for (index in 0 until actions.length()) {
        val action = actions.optJSONObject(index) ?: continue
        val status = action.optString("status", "not reported")
        if (action.optString("receiptSource", "android") == "brain") {
            if (status in setOf("done", "completed")) brainCompleted++ else brainIncomplete++
            continue
        }
        when (status) {
            "done", "completed" -> accepted++
            "failed" -> failed++
            "blocked" -> blocked++
            "skipped" -> skipped++
            else -> unreported++
        }
    }
    return AndroidReceiptCounts(accepted, failed, blocked, skipped, unreported, brainCompleted, brainIncomplete)
}

internal fun androidReceiptMessage(status: String, actions: JSONArray): String =
    formatAndroidReceipt(status, androidReceiptCounts(actions))

internal fun formatAndroidReceipt(status: String, counts: AndroidReceiptCounts): String {
    val incomplete = counts.failed + counts.blocked + counts.skipped + counts.unreported
    val headline = when {
        counts.androidTotal == 0 && status == "completed" && counts.brainCompleted > 0 && counts.brainIncomplete == 0 ->
            "Brain had already reported ${counts.brainCompleted} step(s) done; Android executed no additional step"
        counts.androidTotal == 0 ->
            "Android receipt $status; no Android action result was returned"
        status == "completed" && incomplete == 0 ->
            "Android accepted ${counts.accepted}/${counts.androidTotal} action step(s)"
        else ->
            "Android receipt $status; accepted ${counts.accepted}/${counts.androidTotal} action step(s)"
    }
    val details = mutableListOf(headline)
    if (counts.brainCompleted > 0 && (counts.androidTotal > 0 || counts.brainIncomplete > 0)) {
        details.add("Brain had already reported ${counts.brainCompleted} separate step(s) done")
    }
    if (counts.brainIncomplete > 0) {
        details.add("Brain had already marked ${counts.brainIncomplete} separate step(s) blocked, failed, skipped or cancelled")
    }
    if (counts.failed > 0) details.add("${counts.failed} failed")
    if (counts.blocked > 0) details.add("${counts.blocked} blocked")
    if (counts.skipped > 0) details.add("${counts.skipped} skipped")
    if (counts.unreported > 0) details.add("${counts.unreported} without a reported result")
    details.add(
        if (counts.androidTotal == 0) {
            "No additional Android execution or independent verification was performed."
        } else {
            "Android acceptance is not independent verification of real-world or external effects."
        }
    )
    return details.joinToString(" · ")
}
