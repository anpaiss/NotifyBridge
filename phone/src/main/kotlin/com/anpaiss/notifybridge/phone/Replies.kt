package com.anpaiss.notifybridge.phone

import android.content.Context

/**
 * Quick replies from the Karoo (27/11/2026): off by default. Four texts, all written here on the phone: the Karoo
 * sends only the number of the text, never words of its own. Since 30/11/2026 all four can be changed, so they can be
 * in the rider's own language; the first three start as the English ones, the fourth empty.
 */
class Replies(ctx: Context) {

    companion object {
        val DEFAULTS = listOf("Riding, I'll call you later", "All good", "On my way", "")
        /** A text fits one Karoo button on at most two lines. */
        const val MAX_LEN = 30
        /** And in bytes: with four texts in accented or non-Latin letters the answer to the Karoo stays one
         *  Bluetooth read (512 bytes at most, the seal and the inReach included). */
        const val MAX_BYTES = 64

        /** [s] trimmed, cut to [MAX_LEN] characters and [MAX_BYTES] bytes of UTF-8, never in the middle of a letter. */
        fun clean(s: String): String {
            var t = s.trim().take(MAX_LEN)
            while (t.toByteArray().size > MAX_BYTES) t = t.dropLast(1)
            // dropLast can leave half of a surrogate pair (an emoji): drop it too
            if (t.isNotEmpty() && t.last().isHighSurrogate()) t = t.dropLast(1)
            return t.trim()
        }
    }

    private val prefs = ctx.getSharedPreferences("replies", Context.MODE_PRIVATE)

    var on: Boolean
        get() = prefs.getBoolean("on", false)
        set(v) = prefs.edit().putBoolean("on", v).apply()

    /** Silencing a chat from the Karoo until the end of the ride: on by default, it sends nothing to anyone (29/11/2026). */
    var muteOn: Boolean
        get() = prefs.getBoolean("mute_on", true)
        set(v) = prefs.edit().putBoolean("mute_on", v).apply()

    /** Text [i] (0..3) as written on the phone; empty: not offered. The fourth keeps the key of the old own text. */
    fun text(i: Int): String = prefs.getString(key(i), DEFAULTS[i])!!

    fun setText(i: Int, v: String) = prefs.edit().putString(key(i), clean(v)).apply()

    private fun key(i: Int) = if (i == 3) "custom" else "t$i"

    /** The texts in the Karoo's order, the empty ones left out (the Karoo leaves them out too, so the numbers match). */
    fun texts(): List<String> = (0..3).map { text(it) }.filter { it.isNotEmpty() }
}
