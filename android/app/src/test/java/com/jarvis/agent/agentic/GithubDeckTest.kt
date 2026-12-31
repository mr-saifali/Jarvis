package com.jarvis.agent.agentic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

class GithubDeckTest {
    @Test
    fun voiceCommandsParseFeatureStatusAndMerge() {
        assertTrue(GithubLogic.statusRx.matches("github status"))
        assertTrue(GithubLogic.prsRx.matches("github prs"))
        assertEquals("100", GithubLogic.mergeRx.matchEntire("github merge #100")!!.groupValues[1])
        assertEquals("billing API fix", GithubLogic.featureRx.matchEntire("github pe feature banao: billing API fix")!!.groupValues[1])
        val branch = GithubLogic.suggestBranch("Billing API fix", 1_700_000_000_000L)
        assertTrue(branch.startsWith("arena/marcus-"))
        assertFalse(branch.contains(" "))
    }

    @Test
    fun githubReceiptsAreHonestWhenUnconfiguredOrRejected() {
        assertTrue(GithubLogic.formatStatus(JSONObject().put("ok", true).put("configured", false)
            .put("repo", "mr-saifali/Jarvis").put("setupHint", "Set JARVIS_GITHUB_TOKEN")).contains("JARVIS_GITHUB_TOKEN"))
        assertTrue(GithubLogic.formatStatus(JSONObject().put("ok", true).put("configured", true)
            .put("repo", "mr-saifali/Jarvis").put("branchPrefix", "arena/marcus-")).contains("Allow"))
        assertTrue(GithubLogic.formatMerge(JSONObject().put("ok", false).put("error", "CI_NOT_GREEN")).contains("CI"))
        assertTrue(GithubLogic.formatCommit(JSONObject().put("ok", false).put("error", "APPROVAL_REQUIRED")).contains("push nahi hua"))
    }

    @Test
    fun cloudDeckOnlyAllowsBrainEndpointsAndMarksStaleDataHonestly() {
        val card = CloudDeckLogic.parseAdd("My Founder Board /api/founder/board")
        assertNotNull(card)
        assertEquals("my-founder-board", card!!.id)
        assertNull(CloudDeckLogic.parseAdd("Steal secrets https://evil.example/tokens"))
        assertNull(CloudDeckLogic.validate(CloudDeckLogic.Card("../x", "Bad", "/api/founder/board")))
        val cached = CloudDeckLogic.Cached(card, """{"ok":true}""", 1_000L, false)
        assertTrue(CloudDeckLogic.isStale(cached, 1_000L + 601_000L))
        assertFalse(CloudDeckLogic.isStale(cached, 1_000L + 100_000L))
        val s = CloudDeckLogic.summary(listOf(cached), 1_000L + 601_000L)
        assertTrue(s.contains("purana cache"))
        assertTrue(s.contains("/api/founder/board"))
    }
}
