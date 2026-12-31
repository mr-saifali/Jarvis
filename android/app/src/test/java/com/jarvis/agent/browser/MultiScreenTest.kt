package com.jarvis.agent.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiScreenTest {
    private fun web(id: String, title: String = "Screen $id", url: String = "https://example.com/$id") =
        MultiWindowLogic.Pane(id, MultiWindowLogic.Kind.WEB, title, url)

    @Test
    fun voiceParsesWindowCommands() {
        assertTrue(MultiWindowLogic.parseVoice("multi screen kholo") is MultiWindowLogic.Command.OpenGrid)
        assertTrue(MultiWindowLogic.parseVoice("naya screen https://diemenu.in") is MultiWindowLogic.Command.AddWeb)
        assertTrue(MultiWindowLogic.parseVoice("app screen WhatsApp") is MultiWindowLogic.Command.AddApp)
        assertTrue(MultiWindowLogic.parseVoice("screen expand w2") is MultiWindowLogic.Command.Expand)
        assertTrue(MultiWindowLogic.parseVoice("sab screen chhote karo") is MultiWindowLogic.Command.Shrink)
        assertTrue(MultiWindowLogic.parseVoice("screen band karo w3") is MultiWindowLogic.Command.Close)
        assertTrue(MultiWindowLogic.parseVoice("screen switch w4") is MultiWindowLogic.Command.Switch)
        assertNull(MultiWindowLogic.parseVoice("screen pe kya likha hai samjhao"))
    }

    @Test
    fun sixPanesMaxWithExpandShrinkAndSwitch() {
        var panes = emptyList<MultiWindowLogic.Pane>()
        for (i in 1..6) {
            val (next, msg) = MultiWindowLogic.open(panes, web("new", "Page $i", "https://example.com/$i"))
            panes = next
            assertTrue(msg.contains("${i}/6"))
        }
        assertEquals(6, panes.size)
        val (same, limit) = MultiWindowLogic.open(panes, web("new", "7th", "https://example.com/7"))
        assertEquals(6, same.size)
        assertTrue(limit.contains("Max 6 screens"))
        val (exp, expMsg) = MultiWindowLogic.expand(panes, "w3")
        assertTrue(expMsg.contains("FULL") || exp.first { it.id == "w3" }.expanded)
        assertEquals(1, exp.count { it.expanded })
        val (tiled, _) = MultiWindowLogic.shrink(exp)
        assertEquals(0, tiled.count { it.expanded })
        val (closed, closeMsg) = MultiWindowLogic.close(tiled, "w2")
        assertEquals(5, closed.size)
        assertTrue(closeMsg.contains("5/6"))
    }

    @Test
    fun layoutTilesOneToSixAndShowsExpandedStrip() {
        val six = (1..6).map { web("w$it") }
        assertEquals(1, MultiWindowLogic.layout(six.take(1), 1080, 2200, 100).size)
        val two = MultiWindowLogic.layout(six.take(2), 1080, 2200, 100)
        assertEquals(540, two["w1"]!!.w)
        assertEquals(540, two["w2"]!!.w)
        assertEquals(6, MultiWindowLogic.layout(six, 1080, 2200, 100).size)
        val expanded = MultiWindowLogic.apply(six, MultiWindowLogic.Command.Expand("w2")).first
        val rects = MultiWindowLogic.layout(expanded, 1080, 2200, 100)
        assertEquals(6, rects.size)
        assertTrue(rects["w2"]!!.h > rects["w1"]!!.h * 5)
        assertEquals(2200 - rects["w2"]!!.h, rects["w1"]!!.h)
    }

    @Test
    fun multiStepWorkflowBuilderAndProgress() {
        val steps = BrowserWorkflowLogic.fromGoal("compare billing", listOf("https://a.example", "https://b.example"))
        assertEquals(9, steps.size) // 4 steps per site + done
        assertEquals("open", steps[0].action)
        assertEquals("https://a.example", steps[0].value)
        assertEquals("verify", steps[3].action)
        assertEquals("done", steps.last().action)
        val wf = BrowserWorkflowLogic.Workflow("wf_1", "compare billing", "wf-wf_1", steps, 0, "running", emptyList(), "", 1L, 1L)
        val next = BrowserWorkflowLogic.next(wf, "Loaded https://a.example", 2L)
        assertEquals(1, next.index)
        assertEquals(1, next.log.size)
        assertTrue(BrowserWorkflowLogic.summary(next).contains("1/9 steps"))
        var finished = next
        while (finished.index < steps.size) finished = BrowserWorkflowLogic.next(finished, "ok", 3L)
        assertEquals("done", finished.status)
    }
}
