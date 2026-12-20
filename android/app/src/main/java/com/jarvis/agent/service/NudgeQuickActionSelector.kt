package com.jarvis.agent.service

import com.jarvis.agent.abilities.Ability
import com.jarvis.agent.persona.MarcusPersonaEngine
import com.jarvis.agent.personal.LocalAction
import com.jarvis.agent.personal.OfflineCommandParser

/**
 * Selects real catalog examples only. Ordinary one-tap actions must also be parser-backed;
 * sensitive/approval-gated examples remain available but always require explicit review.
 */
internal fun selectCatalogQuickActions(
    abilities: List<Ability>,
    context: String,
    receiptTypes: List<String>,
    eligibleIds: Set<String>,
    limit: Int = 3
): List<NudgeQuickAction> {
    if (limit <= 0) return emptyList()
    val contextTokens = context.lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 3 }
        .distinct()
    val receipts = receiptTypes.map { it.lowercase() }.filter { it.isNotBlank() }.distinct()

    return abilities.asSequence()
        .filter {
            it.id in eligibleIds && it.status in setOf("ready", "limited")
        }
        .mapNotNull { ability ->
            val requiresReview = ability.sensitive || "approval" in ability.requirementKeys
            val parsedExamples = ability.examples.mapNotNull { candidate ->
                val prompt = candidate.trim()
                val actions = OfflineCommandParser.parse(MarcusPersonaEngine.stripWakeWord(prompt))
                    ?: return@mapNotNull null
                ParsedCatalogExample(prompt, actions)
            }
            val selected = if (requiresReview) {
                parsedExamples.firstOrNull()?.prompt
                    ?: ability.examples.firstOrNull { candidate ->
                        isCommandShapedCatalogExample(candidate)
                    }?.trim()
            } else {
                parsedExamples.firstOrNull()?.prompt
            } ?: return@mapNotNull null
            val actionTypes = parsedExamples.flatMap { it.actions }.map { it.type.lowercase() }.toSet()
            val searchable = listOf(
                ability.id, ability.name, ability.category, ability.description,
                ability.examples.joinToString(" "), actionTypes.joinToString(" ")
            ).joinToString(" ").lowercase()
            val contextScore = contextTokens.count { searchable.contains(it) }
            val receiptScore = receipts.count { receipt ->
                receipt in actionTypes || searchable.contains(receipt) || ability.id.lowercase() == receipt
            } * 3
            val statusScore = if (ability.status == "ready") 1 else 0
            ScoredAction(
                action = NudgeQuickAction(
                    id = "ability:${ability.id}",
                    label = ability.name,
                    prompt = selected,
                    requiresReview = requiresReview
                ),
                score = contextScore + receiptScore + statusScore,
                name = ability.name
            )
        }
        .sortedWith(compareByDescending<ScoredAction> { it.score }.thenBy { it.name })
        .take(limit)
        .map { it.action }
        .toList()
}

private data class ParsedCatalogExample(
    val prompt: String,
    val actions: List<LocalAction>
)

private data class ScoredAction(
    val action: NudgeQuickAction,
    val score: Int,
    val name: String
)

/** Excludes API/documentation snippets while retaining real natural-language catalog requests. */
internal fun isCommandShapedCatalogExample(raw: String): Boolean {
    val prompt = MarcusPersonaEngine.stripWakeWord(raw)
    if (prompt.isBlank() || prompt.length > 1_000 || prompt.contains("→")) return false
    val lower = prompt.lowercase()
    return !lower.startsWith("post ") &&
        !lower.startsWith("open dashboard") &&
        !lower.startsWith("open setup") &&
        !lower.startsWith("share text to")
}
