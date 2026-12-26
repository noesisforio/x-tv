package com.xlinetv.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XClientTransactionTest {

    @Test
    fun generatesDeterministicNonEmptyTransactionId() {
        val rawKey = ByteArray(48) { (it * 7 + 13).toByte() }
        val encodedKey = XClientTransaction.base64EncodeNoPadding(rawKey)
        val fakePath = "M 10 20 C 12 34 56 78 90 12 45 67 89 101 120 140 160 C 20 40 60 80 100 120 140 160 180 200 220 240"
        val seed = PrefsStore.TxSeed(
            siteVerification = encodedKey,
            animPaths = listOf(fakePath, fakePath, fakePath, fakePath),
            rowIndex = 2,
            keyByteIndices = listOf(3, 4, 6)
        )

        val gen = XClientTransaction(seed)
        val id1 = gen.generate("POST", "/i/api/graphql/abc/HomeTimeline", timeNowOverride = 12345678, randomByteOverride = 42)
        val id2 = gen.generate("POST", "/i/api/graphql/abc/HomeTimeline", timeNowOverride = 12345678, randomByteOverride = 42)

        assertTrue(id1.length > 60)
        assertEquals(id1, id2)
        assertFalse(id1.contains("="))
    }

    @Test
    fun base64RoundTrip() {
        val sample = byteArrayOf(0, 1, 2, 127, -128, -1, 42, 99)
        val enc = XClientTransaction.base64EncodeNoPadding(sample)
        val dec = XClientTransaction.base64Decode(enc)
        assertEquals(sample.toList(), dec.toList())
    }
}
