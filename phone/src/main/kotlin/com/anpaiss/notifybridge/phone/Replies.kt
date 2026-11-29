package com.anpaiss.notifybridge.phone

import android.content.Context

/**
 * Quick replies from the Karoo (27/11/2026): off by default. Three fixed texts and one of the user's own,
 * all set here on the phone: the Karoo sends only the number of the text, never words of its own.
 */
class Replies(ctx: Context) {

    companion object {
        val FIXED = listOf("Riding, I'll call you later", "All good", "On my way")
        /** The custom text fits a Karoo button and, with the others, one Bluetooth frame. */
        const val MAX_LEN = 30
    }

    private val prefs = ctx.getSharedPreferences("replies", Context.MODE_PRIVATE)

    var on: Boolean
        get() = prefs.getBoolean("on", false)
        set(v) = prefs.edit().putBoolean("on", v).apply()

    /** Silencing a chat from the Karoo until the end of the ride: on by default, it sends nothing to anyone (29/11/2026). */
    var muteOn: Boolean
        get() = prefs.getBoolean("mute_on", true)
        set(v) = prefs.edit().putBoolean("mute_on", v).apply()

    var custom: String
        get() = prefs.getString("custom", "")!!
        set(v) = prefs.edit().putString("custom", v.trim().take(MAX_LEN)).apply()

    /** The texts in the Karoo's order; the custom one only when set. */
    fun texts(): List<String> = FIXED + listOfNotNull(custom.ifEmpty { null })
}
