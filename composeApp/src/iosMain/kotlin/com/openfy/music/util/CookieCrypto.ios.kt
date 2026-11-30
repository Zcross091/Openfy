package com.openfy.music.util

import com.openfy.music.data.remote.PureSha1
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.random.Random
import platform.Foundation.NSUserDefaults

@OptIn(ExperimentalEncodingApi::class)
actual object CookieCrypto {
    private const val PREFIX = "ENC:ios1:"
    private const val KEY_DEVICE_SEED = "openfy_ios_cookie_seed_v1"

    private fun getOrCreateMasterKey(): ByteArray {
        val defaults = NSUserDefaults.standardUserDefaults
        val existing = defaults.stringForKey(KEY_DEVICE_SEED)
        if (!existing.isNullOrEmpty()) {
            try {
                val decoded = Base64.decode(existing)
                if (decoded.size == 32) return decoded
            } catch (_: Throwable) {}
        }
        val seed = Random.Default.nextBytes(32)
        defaults.setObject(Base64.encode(seed), forKey = KEY_DEVICE_SEED)
        return seed
    }

    private fun keystream(masterKey: ByteArray, nonce: ByteArray, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        var counter = 0
        while (offset < length) {
            val blockInput = nonce + byteArrayOf(
                (counter ushr 24).toByte(),
                (counter ushr 16).toByte(),
                (counter ushr 8).toByte(),
                counter.toByte()
            )
            val block = PureSha1.hmacSha1(masterKey, blockInput)
            val copyLen = minOf(block.size, length - offset)
            block.copyInto(out, offset, 0, copyLen)
            offset += copyLen
            counter++
        }
        return out
    }

    actual fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            val key = getOrCreateMasterKey()
            val nonce = Random.Default.nextBytes(16)
            val plainBytes = plaintext.encodeToByteArray()
            val stream = keystream(key, nonce, plainBytes.size)
            val cipherBytes = ByteArray(plainBytes.size) { i ->
                (plainBytes[i].toInt() xor stream[i].toInt()).toByte()
            }
            val mac = PureSha1.hmacSha1(key, nonce + cipherBytes)
            val combined = nonce + cipherBytes + mac
            PREFIX + Base64.encode(combined)
        } catch (_: Throwable) {
            plaintext
        }
    }

    actual fun decrypt(ciphertext: String): String? {
        if (!ciphertext.startsWith(PREFIX)) return ciphertext
        return try {
            val key = getOrCreateMasterKey()
            val combined = Base64.decode(ciphertext.removePrefix(PREFIX))
            if (combined.size <= 36) return null
            val nonce = combined.copyOfRange(0, 16)
            val mac = combined.copyOfRange(combined.size - 20, combined.size)
            val cipherBytes = combined.copyOfRange(16, combined.size - 20)
            val expectedMac = PureSha1.hmacSha1(key, nonce + cipherBytes)
            if (!mac.contentEquals(expectedMac)) return null
            val stream = keystream(key, nonce, cipherBytes.size)
            val plainBytes = ByteArray(cipherBytes.size) { i ->
                (cipherBytes[i].toInt() xor stream[i].toInt()).toByte()
            }
            plainBytes.decodeToString()
        } catch (_: Throwable) {
            null
        }
    }
}
