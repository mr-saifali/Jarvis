package com.jarvis.agent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingIdentityTest {
    @Test
    fun newDeviceIdsUseAFullRandomUuid() {
        val id = PairingIdentity.newDeviceId()

        assertTrue(
            id.matches(
                Regex(
                    "android-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
                )
            )
        )
    }

    @Test
    fun newTokensContain32SecureRandomBytesAs64LowercaseHexCharacters() {
        val token = PairingIdentity.newToken()

        assertEquals(64, token.length)
        assertTrue(token.matches(Regex("[0-9a-f]{64}")))
        assertEquals("07".repeat(32), PairingIdentity.encodeTokenBytes(ByteArray(32) { 7 }))
        assertEquals("ff".repeat(32), PairingIdentity.encodeTokenBytes(ByteArray(32) { -1 }))
        assertThrows(IllegalArgumentException::class.java) {
            PairingIdentity.encodeTokenBytes(ByteArray(31))
        }
    }

    @Test
    fun identityResolutionPreservesExistingValuesAndGeneratesOnlyMissingOnes() {
        var idCalls = 0
        var tokenCalls = 0
        val idGenerator = {
            idCalls += 1
            "android-generated"
        }
        val tokenGenerator = {
            tokenCalls += 1
            "generated-token"
        }

        val existing = PairingIdentity.resolveIdentity(
            " android-existing ",
            " existing-token ",
            idGenerator,
            tokenGenerator
        )
        assertEquals("android-existing", existing.deviceId)
        assertEquals("existing-token", existing.token)
        assertEquals(false, existing.generated)
        assertEquals(0, idCalls)
        assertEquals(0, tokenCalls)

        val missingToken = PairingIdentity.resolveIdentity(
            "android-existing",
            " ",
            idGenerator,
            tokenGenerator
        )
        assertEquals("android-existing", missingToken.deviceId)
        assertEquals("generated-token", missingToken.token)
        assertEquals(true, missingToken.generated)
        assertEquals(0, idCalls)
        assertEquals(1, tokenCalls)

        val fresh = PairingIdentity.resolveIdentity(null, null, idGenerator, tokenGenerator)
        assertEquals("android-generated", fresh.deviceId)
        assertEquals("generated-token", fresh.token)
        assertEquals(true, fresh.generated)
        assertEquals(1, idCalls)
        assertEquals(2, tokenCalls)
    }

    @Test
    fun exportIsTheExactVercelDeviceMap() {
        val token = "07".repeat(32)

        assertEquals(
            "{\"android-1234abcd\":\"$token\"}",
            PairingIdentity.deviceTokensJson("android-1234abcd", token)
        )
    }

    @Test
    fun exportEscapesLegacyValuesWithoutChangingTheirContents() {
        assertEquals(
            "{\"android-\\\"one\\\\\":\"line\\n\\u0001\"}",
            PairingIdentity.deviceTokensJson("android-\"one\\", "line\n\u0001")
        )
    }

    @Test
    fun exportRejectsMissingOrReservedCredentials() {
        for (id in listOf("", " ", "auto", "sim-pixel-9")) {
            assertThrows(IllegalArgumentException::class.java) {
                PairingIdentity.deviceTokensJson(id, "token")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PairingIdentity.deviceTokensJson("android-1234abcd", " ")
        }
    }

    @Test
    fun downloadNamesAreSafeAndBounded() {
        assertEquals(
            "marcus-android-1234-pairing.json",
            PairingIdentity.downloadName("android-1234")
        )
        assertEquals(
            "marcus-android___one-pairing.json",
            PairingIdentity.downloadName("android / one")
        )
        assertTrue(PairingIdentity.downloadName("x".repeat(200)).length <= 84)
    }
}
