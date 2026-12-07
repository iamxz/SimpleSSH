package com.iamxz.simplessh.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class Base64CodecTest {

    @Test
    fun roundTripsRandomData() {
        val random = Random(42)
        repeat(50) { size ->
            val data = ByteArray(size).also { random.nextBytes(it) }
            val encoded = Base64Codec.encode(data)
            val decoded = Base64Codec.decode(encoded)
            assertArrayEquals(data, decoded)
        }
    }

    @Test
    fun encodesWithoutPadding() {
        assertEquals("TWFu", Base64Codec.encode("Man".toByteArray()))
        assertEquals("TWE", Base64Codec.encode("Ma".toByteArray(), padding = false))
        assertEquals("TQ", Base64Codec.encode("M".toByteArray(), padding = false))
    }

    @Test
    fun decodesStandardVectors() {
        assertArrayEquals("Man".toByteArray(), Base64Codec.decode("TWFu"))
        assertArrayEquals("Ma".toByteArray(), Base64Codec.decode("TWE="))
        assertArrayEquals("M".toByteArray(), Base64Codec.decode("TQ=="))
    }
}
