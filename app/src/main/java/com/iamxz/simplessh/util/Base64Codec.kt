package com.iamxz.simplessh.util

/** Minimal Base64 implementation that works on every supported Android version. */
object Base64Codec {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val reverse = IntArray(128) { -1 }.also { table ->
        ALPHABET.forEachIndexed { index, c -> table[c.code] = index }
    }

    fun encode(data: ByteArray, padding: Boolean = true): String {
        if (data.isEmpty()) return ""
        val builder = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else -1
            builder.append(ALPHABET[b0 shr 2])
            builder.append(ALPHABET[((b0 and 0x03) shl 4) or (if (b1 >= 0) b1 shr 4 else 0)])
            if (b1 >= 0) {
                builder.append(ALPHABET[((b1 and 0x0F) shl 2) or (if (b2 >= 0) b2 shr 6 else 0)])
            } else if (padding) {
                builder.append('=')
            }
            if (b2 >= 0) {
                builder.append(ALPHABET[b2 and 0x3F])
            } else if (padding) {
                builder.append('=')
            }
            i += 3
        }
        return builder.toString()
    }

    fun decode(text: String): ByteArray? {
        val clean = text.filter { it.code < 128 && reverse[it.code] >= 0 }
        if (clean.isEmpty()) return ByteArray(0)
        if (clean.length == 1) return null
        val output = ByteArray(clean.length * 3 / 4)
        var outIndex = 0
        var buffer = 0
        var bits = 0
        for (c in clean) {
            buffer = (buffer shl 6) or reverse[c.code]
            bits += 6
            if (bits >= 8) {
                bits -= 8
                output[outIndex++] = ((buffer shr bits) and 0xFF).toByte()
            }
        }
        return output.copyOf(outIndex)
    }
}
