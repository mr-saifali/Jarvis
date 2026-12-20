package com.jarvis.agent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTextSummaryTest {
    @Test
    fun summaryDeduplicatesAndNormalizesVisibleText() {
        val summary = summarizeScreenTexts(listOf("  Hello\nworld ", "Hello world", "", "Settings"))
        assertEquals("Hello world · Settings", summary.text)
        assertFalse(summary.truncated)
    }

    @Test
    fun summaryIsBoundedAndReportsTruncation() {
        val summary = summarizeScreenTexts(List(20) { "item-$it" }, maxItems = 3, maxChars = 24)
        assertTrue(summary.text.length <= 24)
        assertTrue(summary.truncated)
    }

    @Test
    fun passwordAndEditableNodesAreExcludedBeforeCapture() {
        assertTrue(shouldExcludeScreenTextNode(isPassword = true, isEditable = false, viewIdResourceName = null))
        assertTrue(shouldExcludeScreenTextNode(isPassword = false, isEditable = true, viewIdResourceName = null))
        assertTrue(shouldExcludeScreenTextNode(false, false, "com.example:id/password_field"))
        assertFalse(shouldExcludeScreenTextNode(false, false, "com.example:id/title"))
    }

    @Test
    fun emptyAccessibilityTreeHasAnHonestEmptySummary() {
        val summary = summarizeScreenTexts(listOf("", "  "))
        assertEquals("", summary.text)
        assertFalse(summary.truncated)
    }
}
