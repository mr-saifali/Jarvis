package com.jarvis.agent.service

import com.jarvis.agent.abilities.Ability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NudgeQuickActionSelectorTest {
    private fun ability(
        id: String,
        name: String,
        example: String,
        sensitive: Boolean = false,
        requirements: List<String> = emptyList(),
        status: String = "ready"
    ) = Ability(
        id = id,
        name = name,
        category = "Device control",
        description = name,
        details = name,
        examples = listOf(example),
        status = status,
        execution = "On-phone",
        voice = true,
        sensitive = sensitive,
        requirements = emptyList(),
        requirementKeys = requirements
    )

    @Test
    fun selectsOnlyRealParserBackedExamplesForOneTapActions() {
        val actions = selectCatalogQuickActions(
            abilities = listOf(
                ability("volume", "Media volume", "Marcus, volume 45 percent"),
                ability("vision", "Screen understanding", "POST /api/perception/describe")
            ),
            context = "volume",
            receiptTypes = emptyList(),
            eligibleIds = setOf("volume", "vision")
        )

        assertEquals(listOf("ability:volume"), actions.map { it.id })
        assertEquals("Marcus, volume 45 percent", actions.single().prompt)
        assertFalse(actions.single().requiresReview)
    }

    @Test
    fun sensitiveAndApprovalGatedAbilitiesRequireReviewInsteadOfDisappearing() {
        val actions = selectCatalogQuickActions(
            abilities = listOf(
                ability("message", "Message", "Message Mom that I am home", sensitive = true, status = "limited"),
                ability("ui", "UI tap", "Marcus, tap Settings", requirements = listOf("approval"), status = "limited"),
                ability("volume", "Media volume", "Marcus, volume 45 percent")
            ),
            context = "",
            receiptTypes = emptyList(),
            eligibleIds = setOf("message", "ui", "volume")
        )

        assertEquals(setOf("ability:message", "ability:ui", "ability:volume"), actions.map { it.id }.toSet())
        assertTrue(actions.first { it.id == "ability:message" }.requiresReview)
        assertTrue(actions.first { it.id == "ability:ui" }.requiresReview)
        assertFalse(actions.first { it.id == "ability:volume" }.requiresReview)
    }

    @Test
    fun parserActionTypesBoostRelatedReceipts() {
        val actions = selectCatalogQuickActions(
            abilities = listOf(
                ability("volume", "Media volume", "Marcus, volume 45 percent"),
                ability("clipboard", "Clipboard", "Copy hello to clipboard")
            ),
            context = "",
            receiptTypes = listOf("set_volume"),
            eligibleIds = setOf("volume", "clipboard")
        )

        assertEquals("ability:volume", actions.first().id)
    }

    @Test
    fun missingEligibilityAndSetupEntriesAreNotOffered() {
        val actions = selectCatalogQuickActions(
            abilities = listOf(
                ability("volume", "Media volume", "Marcus, volume 45 percent"),
                ability("screen", "Screen understanding", "Describe this screen", sensitive = true, status = "setup")
            ),
            context = "",
            receiptTypes = emptyList(),
            eligibleIds = setOf("screen")
        )

        assertTrue(actions.isEmpty())
    }
}
