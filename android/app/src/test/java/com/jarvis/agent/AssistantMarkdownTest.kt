package com.jarvis.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantMarkdownTest {

    private fun render(raw: String) = buildAssistantMarkdown(raw, Color.Black)

    @Test
    fun boldMarkersBecomeBoldSpan() {
        val result = render("Hello **world**!")
        assertEquals("Hello world!", result.text)
        assertTrue(result.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
    }

    @Test
    fun inlineCodeBecomesMonospaceSpan() {
        val result = render("Run `pwd` now")
        assertEquals("Run pwd now", result.text)
        assertTrue(result.spanStyles.any { it.item.fontFamily == FontFamily.Monospace })
    }

    @Test
    fun fencedBlockStripsFencesAndStylesCode() {
        val result = render("```\nval x = 1\nval y = 2\n```\ndone")
        assertEquals("val x = 1\nval y = 2\ndone", result.text)
        assertTrue(result.spanStyles.any { it.item.fontFamily == FontFamily.Monospace })
    }

    @Test
    fun dashBulletsBecomeBulletGlyph() {
        val result = render("- one\n- two")
        assertEquals("•  one\n•  two", result.text)
    }

    @Test
    fun headingBecomesSemibold() {
        val result = render("# Title\nbody")
        assertEquals("Title\nbody", result.text)
        assertTrue(result.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold })
    }

    @Test
    fun plainTextPassesThroughUnchanged() {
        val result = render("Just a plain sentence.")
        assertEquals("Just a plain sentence.", result.text)
        assertTrue(result.spanStyles.isEmpty())
    }

    @Test
    fun unclosedMarkersStayLiteral() {
        val result = render("This is **broken")
        assertEquals("This is **broken", result.text)
    }

    @Test
    fun segmentsSplitTextAndCodeBlocks() {
        val segments = markdownSegments("before\n```\nval x = 1\n```\nafter")
        assertEquals(3, segments.size)
        assertEquals(MarkdownSegment("before", false), segments[0])
        assertEquals(MarkdownSegment("val x = 1", true), segments[1])
        assertEquals(MarkdownSegment("after", false), segments[2])
    }

    @Test
    fun unclosedFenceKeepsRestAsCode() {
        val segments = markdownSegments("intro\n```\ncode line")
        assertEquals(2, segments.size)
        assertEquals(MarkdownSegment("intro", false), segments[0])
        assertEquals(MarkdownSegment("code line", true), segments[1])
    }

    @Test
    fun linksKeepVisibleTextUnchanged() {
        val result = buildAssistantMarkdown("See https://example.com/docs today", Color.Black)
        assertEquals("See https://example.com/docs today", result.text)
    }
}
