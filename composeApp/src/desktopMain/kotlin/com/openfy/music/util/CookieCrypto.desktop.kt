package com.openfy.music.util

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

actual object CookieCrypto {
    private const val PREFIX = "ENC:v1:"
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    private val lock = Any()
    private var cachedKey: SecretKey? = null

    private fun getOrCreateKey(): SecretKey = synchronized(lock) {
        cachedKey?.let { return@synchronized it }

        val keyDir = File(System.getProperty("user.home", "."), ".openfy")
        val keyFile = File(keyDir, ".cookie.key")
        if (keyFile.exists() && keyFile.length() == 32L) {
            try {
                val spec = SecretKeySpec(keyFile.readBytes(), "AES")
                cachedKey = spec
                return@synchronized spec
            } catch (_: Throwable) {}
        }

        val gen = KeyGenerator.getInstance("AES")
        gen.init(256, SecureRandom())
        val generated = gen.generateKey()
        try {
            if (!keyDir.exists()) keyDir.mkdirs()
            keyFile.writeBytes(generated.encoded)
            keyFile.setReadable(false, false)
            keyFile.setReadable(true, true)
            keyFile.setWritable(false, false)
            keyFile.setWritable(true, true)
            try {
                Files.setPosixFilePermissions(
                    keyFile.toPath(),
                    PosixFilePermissions.fromString("rw-------")
                )
            } catch (_: UnsupportedOperationException) {
                // Windows filesystem does not use POSIX bits; standard File ACL setReadable/setWritable applies
            }
        } catch (_: Throwable) {}

        cachedKey = generated
        generated
    }

    actual fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            val key = getOrCreateKey()
            val iv = ByteArray(GCM_IV_LEN)
            SecureRandom().nextBytes(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            iv.copyInto(combined, 0)
            encrypted.copyInto(combined, iv.size)
            PREFIX + Base64.getEncoder().encodeToString(combined)
        } catch (_: Throwable) {
            plaintext
        }
    }

    actual fun decrypt(ciphertext: String): String? {
        if (!ciphertext.startsWith(PREFIX)) return ciphertext
        return try {
            val raw = Base64.getDecoder().decode(ciphertext.removePrefix(PREFIX))
            if (raw.size <= GCM_IV_LEN) return null
            val iv = raw.copyOfRange(0, GCM_IV_LEN)
            val payload = raw.copyOfRange(GCM_IV_LEN, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(payload), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }
}
