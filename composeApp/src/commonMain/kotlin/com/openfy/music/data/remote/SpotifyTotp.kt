package com.openfy.music.data.remote

import com.openfy.music.util.PureSha1

/**
 * Port of ShadeTube's TOTP generator.
 *
 * RFC 6238 time-based one-time password using HMAC-SHA1 with a base32-decoded nuance secret.
 * Counter = serverTime / 30 (30-second windows). Returns a 6-digit zero-padded string.
 */
object SpotifyTotp {

    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun generateTotp(nuanceSecret: String, serverTimeSeconds: Long): String {
        val key = base32Decode(nuanceSecret)
        val counter = serverTimeSeconds / 30
        val buffer = ByteArray(8)
        for (i in 0 until 8) {
            buffer[7 - i] = ((counter ushr (i * 8)) and 0xFF).toByte()
        }
        val hash = PureSha1.hmacSha1(key, buffer)
        val offset = (hash.last().toInt() and 0x0F)
        val code = ((hash[offset].toInt() and 0x7F) shl 24) or
                   ((hash[offset + 1].toInt() and 0xFF) shl 16) or
                   ((hash[offset + 2].toInt() and 0xFF) shl 8) or
                   (hash[offset + 3].toInt() and 0xFF)
        return (code % 1000000).toString().padStart(6, '0')
    }

    private fun base32Decode(encoded: String): ByteArray {
        val clean = encoded.uppercase().filter { it != '=' }
        val bits = mutableListOf<Int>()
        for (c in clean) {
            val idx = BASE32_ALPHABET.indexOf(c)
            if (idx >= 0) {
                for (i in 4 downTo 0) {
                    bits.add((idx ushr i) and 1)
                }
            }
        }
        val out = ByteArray(bits.size / 8)
        for (i in 0 until out.size) {
            var byte = 0
            for (j in 0 until 8) {
                byte = (byte shl 1) or bits[i * 8 + j]
            }
            out[i] = byte.toByte()
        }
        return out
    }
}
