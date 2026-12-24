package com.jarvis.agent.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisBrowserResolverTest {

    @Test
    fun detectsBrowserCommands() {
        assertEquals("", JarvisBrowserResolver.browserCommand("Jarvis browser kholo"))
        assertEquals("YouTube", JarvisBrowserResolver.browserCommand("browser me YouTube kholo"))
        assertEquals("youtube pe cricket", JarvisBrowserResolver.browserCommand("browser me youtube pe cricket dikhao"))
        assertEquals("wikipedia pe Einstein", JarvisBrowserResolver.browserCommand("Jarvis browser me wikipedia pe Einstein dhundo"))
        assertNull(JarvisBrowserResolver.browserCommand("what is a browser"))
        assertNull(JarvisBrowserResolver.browserCommand("open WhatsApp"))
    }

    @Test
    fun resolvesUrlsAndSearches() {
        assertEquals("https://example.com/path", JarvisBrowserResolver.resolve("example.com/path"))
        assertEquals("https://example.com", JarvisBrowserResolver.resolve("http://example.com"))
        assertEquals("https://www.youtube.com", JarvisBrowserResolver.resolve("browser me YouTube kholo"))
        assertTrue(
            JarvisBrowserResolver.resolve("youtube pe cricket").startsWith("https://www.youtube.com/results?search_query=cricket")
        )
        assertTrue(
            JarvisBrowserResolver.resolve("wikipedia pe Einstein").contains("Einstein")
        )
        assertTrue(
            JarvisBrowserResolver.resolve("browser me cricket").startsWith("https://www.google.com/search?q=")
        )
        assertTrue(
            JarvisBrowserResolver.resolve("ncert class 10 science").contains("google.com/search")
        )
    }

    @Test
    fun blocksUnsafeSchemesAndCleartext() {
        assertTrue(JarvisBrowserResolver.resolve("javascript:alert(1)").startsWith("https://www.google.com/search?q="))
        assertTrue(JarvisBrowserResolver.resolve("file:///etc/passwd").startsWith("https://www.google.com/search?q="))
        assertEquals("https://example.com", JarvisBrowserResolver.resolve("http://example.com"))
    }

    @Test
    fun recognizesExplicitUrls() {
        assertTrue(JarvisBrowserResolver.isUrlLike("https://example.com"))
        assertTrue(JarvisBrowserResolver.isUrlLike("open example.com"))
        assertTrue(!JarvisBrowserResolver.isUrlLike("youtube pe cricket"))
    }
}
