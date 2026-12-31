package com.jarvis.agent.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserMultiTaskTest {
    private fun task(id: String, status: String) = BrowserTaskLogic.Task(
        id = id, kind = "research", label = "Task $id", goal = "Research $id",
        urls = listOf("https://example.com/$id"), tabId = "task-$id", status = status,
        result = "", createdAt = 100L, updatedAt = 100L
    )

    @Test
    fun handoffDetectsWallsAndNeverBypassesThem() {
        assertEquals(BrowserHandoff.Kind.CAPTCHA, BrowserHandoff.detect("Please complete the captcha to continue")!!.kind)
        assertEquals(BrowserHandoff.Kind.FILE_UPLOAD, BrowserHandoff.detect("""{"type":"file","label":"Upload CV"}""")!!.kind)
        assertEquals(BrowserHandoff.Kind.PAYMENT, BrowserHandoff.detect("Enter card number and CVV")!!.kind)
        assertEquals(BrowserHandoff.Kind.LOGIN, BrowserHandoff.detect("Sign in with your OTP")!!.kind)
        assertEquals(BrowserHandoff.Kind.BOT_BLOCK, BrowserHandoff.detect("Access denied: unusual traffic")!!.kind)
        assertNull(BrowserHandoff.detect("URL: https://example.com\nTitle: Menu\nToday's specials and prices"))
        val hit = BrowserHandoff.detect("verify you are human")
        assertEquals("waiting_user", BrowserHandoff.nextState("running", hit))
        assertEquals("running", BrowserHandoff.nextState("waiting_user", null))
        assertTrue(hit!!.render().contains("Saif"))
    }

    @Test
    fun researchBuildsStructuredBriefWithHonestSourceCount() {
        val pages = listOf(
            BrowserResearch.Page("https://a.example", "A", "Restaurant billing software price starts at 999 rupees per month\nSecond line about billing"),
            BrowserResearch.Page("https://b.example", "B", "Billing comparison shows 1499 rupees for table booking plus billing\nAnother line about table booking")
        )
        val b = BrowserResearch.brief("compare restaurant billing price", pages, 500L)
        assertEquals(2, b.sources.size)
        assertTrue(b.findings.any { it.contains("a.example") && it.contains("999") })
        assertTrue(BrowserResearch.render(b.goal, b.sources, b.findings, b.openQuestions).contains("Research brief"))
        val single = BrowserResearch.brief("billing", pages.take(1), 500L)
        assertTrue(single.openQuestions.any { it.contains("2 sites") })
    }

    @Test
    fun visualReportFlagsBlankPageAndTinyOverlappingTargets() {
        val blank = BrowserVision.fromJson("""{"url":"https://e.com","title":"Blank","visibleTextChars":0,"images":0,"elements":[]}""")
        assertTrue(blank.blank)
        val rich = BrowserVision.fromJson("""
            {"url":"https://e.com","title":"Menu","viewport":"360x740","visibleTextChars":420,"images":3,
             "elements":[{"x":10,"y":10,"w":20,"h":20,"offscreen":false},{"x":12,"y":12,"w":20,"h":20,"offscreen":false},
                         {"x":0,"y":900,"w":100,"h":40,"offscreen":true}]}
        """.trimIndent())
        assertFalse(rich.blank)
        assertEquals(1, rich.offscreenNodes)
        assertEquals(2, rich.smallTargets)
        assertEquals(1, rich.overlapPairs)
        assertTrue(BrowserVision.render(rich).contains("blankPage=false"))
        assertTrue(BrowserVision.render(rich).contains("structural cues"))
    }

    @Test
    fun taskParserInfersKindAndUrlsFromChatLine() {
        val spec = BrowserTaskLogic.parseSpec("research best restaurant billing @https://a.example | https://b.example")
        assertNotNull(spec)
        assertEquals("research", spec!!.kind)
        assertEquals(2, spec.urls.size)
        assertTrue(spec.goal.contains("restaurant billing"))
        assertEquals("monitor", BrowserTaskLogic.parseSpec("monitor price changes @https://shop.example", "")!!.kind)
        assertEquals("navigate", BrowserTaskLogic.parseSpec("open https://news.example", "")!!.kind)
    }

    @Test
    fun queueRespectsThreeParallelLimitAndTransitionsCleanly() {
        val base = listOf(task("a", "running"), task("b", "running"), task("c", "running"),
            task("d", "queued"), task("e", "queued"))
        assertEquals(0, BrowserTaskLogic.launchable(base).size)
        val oneFree = listOf(task("a", "running"), task("b", "done"), task("c", "queued"), task("d", "queued"))
        assertEquals(listOf("c", "d"), BrowserTaskLogic.launchable(oneFree).map { it.id })
        val (next, msg) = BrowserTaskLogic.transition(base, "d", "paused", 200L)
        assertEquals("paused", next.first { it.id == "d" }.status)
        assertTrue(msg.contains("paused"))
        assertTrue(BrowserTaskLogic.summary(base).contains("max 3 parallel"))
        assertEquals(3, BrowserTaskLogic.MAX_CONCURRENT)
    }
}
