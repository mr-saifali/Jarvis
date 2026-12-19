package com.jarvis.agent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingQrTest {
    private val token = "07".repeat(32)
    private val validPayload =
        "marcus://pair/v1?brain=https%3A%2F%2Fmarcuss.vercel.app&device=android-1234abcd&token=$token"

    @Test
    fun parsesTheOfflineGeneratorPayload() {
        val credentials = PairingQr.parse(validPayload)

        assertEquals("https://marcuss.vercel.app", credentials.brainUrl)
        assertEquals("android-1234abcd", credentials.deviceId)
        assertEquals(token, credentials.token)
        assertFalse(credentials.toString().contains(token))
        assertFalse(credentials.toString().contains("07".repeat(8)))
    }

    @Test
    fun acceptsASelfHostedHttpsPathAndNormalizesTrailingSlashes() {
        val payload =
            "marcus://pair/v1?brain=https%3A%2F%2Fbrain.example.com%2Fmarcus%2F&device=android-1234abcd&token=$token"

        assertEquals(
            "https://brain.example.com/marcus",
            PairingQr.parse(payload).brainUrl
        )
    }

    @Test
    fun rejectsInsecureOrAmbiguousBrainUrls() {
        val urls = listOf(
            "http://marcuss.vercel.app",
            "https://user:password@marcuss.vercel.app",
            "https://marcuss.vercel.app/?next=https://evil.example",
            "https://marcuss.vercel.app/#fragment",
            "https:///missing-host"
        )

        for (url in urls) {
            val encoded = java.net.URLEncoder.encode(url, "UTF-8")
            val payload = "marcus://pair/v1?brain=$encoded&device=android-1234abcd&token=$token"
            assertThrows(IllegalArgumentException::class.java) { PairingQr.parse(payload) }
        }
    }

    @Test
    fun rejectsMalformedFieldsAndDuplicateParameters() {
        val invalidPayloads = listOf(
            null,
            "",
            "https://marcuss.vercel.app",
            validPayload.replace("marcus://pair/v1", "marcus://pair/v2"),
            validPayload.replace("device=android-1234abcd", "device=sim-pixel-9"),
            validPayload.replace("device=android-1234abcd", "device=__proto__"),
            validPayload.replace(token, "A".repeat(64)),
            validPayload.replace(token, "1234"),
            validPayload + "&token=" + token,
            validPayload + "&extra=value",
            validPayload.replace("&token=$token", ""),
            "x".repeat(2_049)
        )

        for (payload in invalidPayloads) {
            assertThrows(IllegalArgumentException::class.java) { PairingQr.parse(payload) }
        }
    }
}
