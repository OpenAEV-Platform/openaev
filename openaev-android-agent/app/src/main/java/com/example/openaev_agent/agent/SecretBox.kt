package com.example.openaev_agent.agent

import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals short secrets with AES-GCM: a fresh random IV per value, and a tag that makes any change
 * to the stored value fail to open instead of yielding another URL or token.
 *
 * The key comes from [keyProvider]: the Android Keystore in the app ([KeystoreKey]), a plain key in
 * unit tests. The sealed form is `v1:` + Base64(iv ‖ ciphertext ‖ tag). [context] is bound as
 * associated data, so a value sealed for one preference does not open under another (swapping the
 * stored URL and token fails).
 */
class SecretBox(private val keyProvider: () -> SecretKey) {

    fun seal(plain: String, context: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // No IV passed: the provider draws a random one (the Keystore refuses a caller-chosen IV).
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        cipher.updateAAD(context.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        if (iv == null || iv.size != IV_BYTES) throw GeneralSecurityException("Unexpected GCM IV length")
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return VERSION + Base64.getEncoder().encodeToString(iv + sealed)
    }

    /**
     * @throws GeneralSecurityException when the value was altered, was sealed for another
     * [context], or the key that sealed it is gone.
     */
    fun open(sealed: String, context: String): String {
        if (!sealed.startsWith(VERSION)) throw GeneralSecurityException("Unknown sealed value format")
        val bytes = try {
            Base64.getDecoder().decode(sealed.substring(VERSION.length))
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("Sealed value is not valid Base64", e)
        }
        if (bytes.size < IV_BYTES + TAG_BITS / 8) throw GeneralSecurityException("Sealed value is too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        cipher.updateAAD(context.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }

    companion object {
        private const val VERSION = "v1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
