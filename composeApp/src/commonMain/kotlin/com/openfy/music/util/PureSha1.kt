package com.openfy.music.util

/**
 * Pure Kotlin SHA-1 and HMAC-SHA1 implementation for Kotlin Multiplatform (Android & iOS).
 */
object PureSha1 {
    fun sha1(data: ByteArray): ByteArray {
        var h0 = 0x67452301
        var h1 = -0x10325477 // 0xEFCDAB89
        var h2 = -0x67452302 // 0x98BADCFE
        var h3 = 0x10325476
        var h4 = -0x3c2d1e10 // 0xC3D2E1F0

        val bitLen = data.size.toLong() * 8L
        val padLen = ((56 - (data.size + 1) % 64) + 64) % 64
        val padded = ByteArray(data.size + 1 + padLen + 8)
        data.copyInto(padded)
        padded[data.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[padded.size - 1 - i] = ((bitLen ushr (i * 8)) and 0xFFL).toByte()
        }

        val w = IntArray(80)
        for (chunkStart in padded.indices step 64) {
            for (i in 0 until 16) {
                val base = chunkStart + i * 4
                w[i] = ((padded[base].toInt() and 0xFF) shl 24) or
                       ((padded[base + 1].toInt() and 0xFF) shl 16) or
                       ((padded[base + 2].toInt() and 0xFF) shl 8) or
                       (padded[base + 3].toInt() and 0xFF)
            }
            for (i in 16 until 80) {
                val v = w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]
                w[i] = (v shl 1) or (v ushr 31)
            }

            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4

            for (i in 0 until 80) {
                val f: Int
                val k: Int
                when (i) {
                    in 0..19 -> {
                        f = (b and c) or (b.inv() and d)
                        k = 0x5A827999
                    }
                    in 20..39 -> {
                        f = b xor c xor d
                        k = 0x6ED9EBA1
                    }
                    in 40..59 -> {
                        f = (b and c) or (b and d) or (c and d)
                        k = -0x70e44324 // 0x8F1BBCDC
                    }
                    else -> {
                        f = b xor c xor d
                        k = -0x359d3e2a // 0xCA62C1D6
                    }
                }
                val temp = ((a shl 5) or (a ushr 27)) + f + e + k + w[i]
                e = d
                d = c
                c = (b shl 30) or (b ushr 2)
                b = a
                a = temp
            }

            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
        }

        val out = ByteArray(20)
        val hs = intArrayOf(h0, h1, h2, h3, h4)
        for (i in hs.indices) {
            out[i * 4] = ((hs[i] ushr 24) and 0xFF).toByte()
            out[i * 4 + 1] = ((hs[i] ushr 16) and 0xFF).toByte()
            out[i * 4 + 2] = ((hs[i] ushr 8) and 0xFF).toByte()
            out[i * 4 + 3] = (hs[i] and 0xFF).toByte()
        }
        return out
    }

    fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray {
        val blockSize = 64
        val normalizedKey = if (key.size > blockSize) sha1(key) else key
        val oKeyPad = ByteArray(blockSize) { 0x5c.toByte() }
        val iKeyPad = ByteArray(blockSize) { 0x36.toByte() }
        for (i in normalizedKey.indices) {
            oKeyPad[i] = (oKeyPad[i].toInt() xor (normalizedKey[i].toInt() and 0xFF)).toByte()
            iKeyPad[i] = (iKeyPad[i].toInt() xor (normalizedKey[i].toInt() and 0xFF)).toByte()
        }
        val innerHash = sha1(iKeyPad + data)
        return sha1(oKeyPad + innerHash)
    }
}
