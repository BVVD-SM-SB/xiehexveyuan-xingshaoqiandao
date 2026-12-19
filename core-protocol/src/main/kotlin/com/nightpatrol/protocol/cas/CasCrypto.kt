package com.nightpatrol.protocol.cas

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * IDS CAS password encryption:
 * AES-128-CBC/PKCS5Padding with key = pwdEncryptSalt, random 16-char IV,
 * and plaintext = 64 random alphanumeric chars + raw password, Base64-encoded.
 */
object CasCrypto {
    private const val CHARS = "ABCDEFGHJKMNPQRSTWXYZabcdefhijkmnprstwxyz2345678"
    private val random = SecureRandom()

    fun encryptPassword(password: String, salt: String): String {
        val saltBytes = salt.trim().toByteArray(StandardCharsets.UTF_8)
        require(saltBytes.size == 16) { "pwdEncryptSalt length must be 16 bytes, got ${saltBytes.size}" }

        val ivString = randomString(16)
        val prefix = randomString(64)
        val payloadBytes = (prefix + password).toByteArray(StandardCharsets.UTF_8)

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(saltBytes, "AES"),
            IvParameterSpec(ivString.toByteArray(StandardCharsets.UTF_8)),
        )
        val encrypted = cipher.doFinal(payloadBytes)
        return Base64.getEncoder().encodeToString(encrypted)
    }

    private fun randomString(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(CHARS[random.nextInt(CHARS.length)])
        }
        return sb.toString()
    }
}
