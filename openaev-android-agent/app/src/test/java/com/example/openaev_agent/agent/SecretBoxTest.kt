package com.example.openaev_agent.agent

import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

// The Android Keystore is not available on the JVM: these tests seal with a plain AES key, the
// same algorithm and format the app uses with its Keystore key.
class SecretBoxTest {

    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val box = SecretBox { key }

    @Test
    fun given_sealedValue_should_openToTheSameValue() {
        // Arrange
        val token = "8f3c2a1e-token"

        // Act
        val opened = box.open(box.seal(token, "token_sealed"), "token_sealed")

        // Assert
        assertEquals(token, opened)
    }

    @Test
    fun given_sealedValue_should_notContainTheValueInClear() {
        // Act
        val sealed = box.seal("https://openaev.example.com", "server_url_sealed")

        // Assert
        assertTrue(sealed.startsWith("v1:"))
        assertFalse(sealed.contains("openaev.example.com"))
    }

    @Test
    fun given_sameValueSealedTwice_should_giveDifferentOutputs() {
        // Act
        val first = box.seal("token", "token_sealed")
        val second = box.seal("token", "token_sealed")

        // Assert: a fresh IV per value
        assertNotEquals(first, second)
    }

    @Test
    fun given_alteredValue_should_failToOpen() {
        // Arrange
        val sealed = box.seal("https://openaev.example.com", "server_url_sealed")
        val bytes = Base64.getDecoder().decode(sealed.removePrefix("v1:"))
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
        val altered = "v1:" + Base64.getEncoder().encodeToString(bytes)

        // Act & Assert
        assertThrows(GeneralSecurityException::class.java) { box.open(altered, "server_url_sealed") }
    }

    @Test
    fun given_valueSealedForAnotherPreference_should_failToOpen() {
        // Arrange: the stored token copied over the stored URL
        val sealedToken = box.seal("token", "token_sealed")

        // Act & Assert
        assertThrows(GeneralSecurityException::class.java) { box.open(sealedToken, "server_url_sealed") }
    }

    @Test
    fun given_valueSealedWithAnotherKey_should_failToOpen() {
        // Arrange: the Keystore key was lost, e.g. after a device reset
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val sealed = SecretBox { otherKey }.seal("token", "token_sealed")

        // Act & Assert
        assertThrows(GeneralSecurityException::class.java) { box.open(sealed, "token_sealed") }
    }

    @Test
    fun given_valueInClearOrMalformed_should_failToOpen() {
        // Act & Assert
        assertThrows(GeneralSecurityException::class.java) { box.open("plain-token", "token_sealed") }
        assertThrows(GeneralSecurityException::class.java) { box.open("v1:not base64!", "token_sealed") }
        assertThrows(GeneralSecurityException::class.java) { box.open("v1:AAAA", "token_sealed") }
    }
}
