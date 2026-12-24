package com.jarvis.agent.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArenaCommandParserTest {

    @Test
    fun parsesHinglishPromptCommands() {
        assertEquals(
            "Explain quantum tunneling simply",
            ArenaCommandParser.submitPrompt("Arena ko ye prompt do: Explain quantum tunneling simply")
        )
        assertEquals(
            "Write a Python sort",
            ArenaCommandParser.submitPrompt("Jarvis arena ko bhejo Write a Python sort")
        )
        assertEquals(
            "What is Bihar's capital",
            ArenaCommandParser.submitPrompt("ye prompt arena ko do: What is Bihar's capital")
        )
        assertEquals(
            "Summarize this",
            ArenaCommandParser.submitPrompt("Arena se poochho: Summarize this")
        )
        assertNull(ArenaCommandParser.submitPrompt("arena ka status btao"))
        assertNull(ArenaCommandParser.submitPrompt("browser me arena.ai kholo"))
    }

    @Test
    fun parsesStatusQueries() {
        assertTrue(ArenaCommandParser.isStatusQuery("abhi btao arena kaisa kaam kar raha hai"))
        assertTrue(ArenaCommandParser.isStatusQuery("Arena ka status btao"))
        assertTrue(ArenaCommandParser.isStatusQuery("Arena ka jawab kya hai"))
        assertTrue(!ArenaCommandParser.isStatusQuery("Arena ko ye prompt do: status likho"))
    }

    @Test
    fun reportsStatusHonestly() {
        assertTrue(ArenaStatus(state = ArenaState.WAITING, prompt = "hi").chatSummary().contains("jawab aa raha hai"))
        assertTrue(ArenaStatus(state = ArenaState.NEEDS_LOGIN).chatSummary().contains("login"))
        assertTrue(ArenaStatus(state = ArenaState.DONE, reply = "Hello from Arena").chatSummary().contains("Hello from Arena"))
        assertTrue(!ArenaStatus(state = ArenaState.SENDING, prompt = "hi").chatSummary().contains("Done"))
    }
}
