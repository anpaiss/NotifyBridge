package com.anpaiss.notifybridge.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyTextsTest {

    @Test fun defaultsFit() {
        Replies.DEFAULTS.forEach { assertEquals(it, Replies.clean(it)) }
    }

    @Test fun cutToCharacters() {
        assertEquals(Replies.MAX_LEN, Replies.clean("x".repeat(50)).length)
        assertEquals("In bici, ti chiamo dopo", Replies.clean("  In bici, ti chiamo dopo  "))
    }

    @Test fun cutToBytesNeverHalfALetter() {
        val greek = Replies.clean("Ποδηλατώ, θα σε πάρω αργότερα τηλέφωνο")
        assertTrue(greek.toByteArray().size <= Replies.MAX_BYTES)
        val emoji = Replies.clean("🚴".repeat(30))
        assertTrue(emoji.toByteArray().size <= Replies.MAX_BYTES)
        assertTrue(emoji.isEmpty() || !emoji.last().isHighSurrogate())
        assertEquals(emoji, String(emoji.toByteArray()))
    }

    /** Four texts at the limit, with the inReach and the seal, still fit one 512-byte read. */
    @Test fun worstCheckFitsOneRead() {
        val t = "é".repeat(Replies.MAX_BYTES / 2)   // 64 bytes of 2-byte letters
        // As BridgeService.check writes it (org.json is not there in unit tests)
        val json = "{\"subscribed\":true,\"paired\":true,\"ir\":\"AA:BB:CC:DD:EE:FF\",\"irUp\":true,\"rp\":[" +
            List(4) { "\"$t\"" }.joinToString(",") + "]}"
        val size = json.toByteArray().size + PairCrypto.OVERHEAD
        assertTrue("$size bytes", size <= 512)
    }
}
