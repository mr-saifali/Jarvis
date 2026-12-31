package com.jarvis.agent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundWatchlistTest {
    @Test
    fun onlyHttpsUrlsAreAccepted() {
        assertTrue(BackgroundWatchlist.isHttpsUrl("https://github.com/mr-saifali/Jarvis/pull/97"))
        assertFalse(BackgroundWatchlist.isHttpsUrl("http://example.com"))
        assertFalse(BackgroundWatchlist.isHttpsUrl("file:///sdcard/notes.txt"))
        assertFalse(BackgroundWatchlist.isHttpsUrl("javascript:alert(1)"))
        assertFalse(BackgroundWatchlist.isHttpsUrl("not a url"))
    }

    @Test
    fun hashChangesWhenPageTextChanges() {
        val first = BackgroundWatchlist.sha256("Deploy ready · main")
        val same = BackgroundWatchlist.sha256("Deploy ready · main")
        val changed = BackgroundWatchlist.sha256("Deploy failed · main")
        assertEquals(first, same)
        assertNotEquals(first, changed)
        assertEquals(64, first.length)
    }

    @Test
    fun priceAndCompetitorExtractionAreLocalAndDeterministic() {
        val price = BackgroundWatchlist.extractPrice("Headphones ₹1,499 → ₹999 · 33% off")
        assertNotEquals(null, price)
        assertTrue(BackgroundWatchlist.priceNumber(price!!) < BackgroundWatchlist.priceNumber("₹1,499"))
        assertEquals("₹999", price)

        val line = BackgroundWatchlist.extractCompetitorLine(
            "Menu\nLaunch date: 12 Jan 2027\nNew pricing announced",
            "pricing"
        )
        assertEquals("New pricing announced", line)
        assertEquals(7, AutopilotLog.modules().size)
    }
}
