package com.anpaiss.notifybridge.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini 12.A.4: the message in one notification, whatever the MTU, the title and the emoji. */
class FitTest {
    private fun msg(title: String, text: String) = JSONObject().put("app", "WhatsApp").put("title", title).put("text", text)
        .put("call", false).put("t", 1_765_000_000_000L)

    @Test fun shortMessageUntouched() {
        val j = msg("Anna", "Ciao")
        assertEquals(j.toString(), Fit.fit(j, 200)!!.toString())
    }

    @Test fun textFirstThenTitle() {
        val j = msg("A very long group name ".repeat(12), "a long text ".repeat(20))
        val room = 247 - 3 - 28
        val f = Fit.fit(j, room)!!
        assertTrue(f.toString().toByteArray().size <= room)
        // the text went first, then the title shortened too
        assertEquals("", f.getString("text"))
        assertTrue(f.getString("title").length < j.getString("title").length)
    }

    @Test fun noRoomAtTheDefaultMtu() = assertNull(Fit.fit(msg("Anna", "Ciao"), 23 - 3 - 28))

    @Test fun neverHalfAnEmoji() {
        // each 😀 is two chars: a cut between them left a lone high surrogate (malformed UTF-8)
        for (n in 0..20) {
            val cut = Fit.cut("😀".repeat(10), n)
            assertTrue(cut.isEmpty() || !Character.isHighSurrogate(cut.last()))
        }
        val f = Fit.fit(msg("Anna", "😀".repeat(80)), 150)!!
        val t = f.getString("text")
        assertTrue(t.isEmpty() || !Character.isHighSurrogate(t.last()))
        assertTrue(f.toString().toByteArray().size <= 150)
    }
}
