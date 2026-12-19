package com.anpaiss.notifybridge.phone

import android.content.Context

/**
 * What goes to the Karoo. Only the apps switched on pass: an app shows up in the
 * list the first time it posts a notification, switched off. Calls have their
 * own switch, whatever app rings. First run: WhatsApp, SMS and calls on.
 * In the apps of [CHAT_APPS] each person and group is chosen too, by the chat's
 * fixed id (it survives a rename): a chat appears switched off at its first message.
 */
class Filter(ctx: Context) {

    companion object {
        private val DEFAULT_APPS = setOf(
            "com.whatsapp",
            "com.samsung.android.messaging",        // Samsung Messages
            "com.google.android.apps.messaging",    // Google Messages
        )
        /** Apps whose notifications carry a fixed chat id and a group flag, checked on the phone.
         *  Slack: the id of the DM (D…) or channel (C…), a channel's name as conversation title. */
        val CHAT_APPS = setOf("com.whatsapp", "com.Slack")
        const val MUTE_MAX_MS = 12 * 3600_000L
        // The listener, the Bluetooth thread and the app change the same sets (read, change, write): one at a time,
        // for every Filter on these preferences (Gemini 12.A.8)
        private val LOCK = Any()
    }

    private val prefs = ctx.getSharedPreferences("filter", Context.MODE_PRIVATE)

    init {
        if (!prefs.contains("allowed")) prefs.edit()
            .putStringSet("allowed", DEFAULT_APPS)
            .putStringSet("seen", DEFAULT_APPS)
            .putBoolean("calls", true)
            .apply()
    }

    var calls: Boolean
        get() = prefs.getBoolean("calls", true)
        set(v) = prefs.edit().putBoolean("calls", v).apply()

    /** Apps that posted at least one notification, plus the defaults. */
    val seen: Set<String> get() = prefs.getStringSet("seen", emptySet())!!

    fun allowed(pkg: String) = pkg in prefs.getStringSet("allowed", emptySet())!!

    fun setAllowed(pkg: String, on: Boolean) = synchronized(LOCK) {
        val s = prefs.getStringSet("allowed", emptySet())!!.toMutableSet()
        if (on) s.add(pkg) else s.remove(pkg)
        prefs.edit().putStringSet("allowed", s).apply()
    }

    /** Records an app the first time it posts, so it appears in the list. */
    fun saw(pkg: String) = synchronized(LOCK) {
        val s = seen
        if (pkg !in s) prefs.edit().putStringSet("seen", s + pkg).apply()
    }

    /** A person or group of an app in [CHAT_APPS]; [key] is "pkg|chat id". */
    data class Chat(val key: String, val name: String, val group: Boolean)

    fun chats(pkg: String): List<Chat> = prefs.getStringSet("chats_seen", emptySet())!!
        .filter { it.startsWith("$pkg|") }
        .map { Chat(it, prefs.getString("name:$it", it)!!, prefs.getBoolean("group:$it", false)) }

    fun chatAllowed(key: String) = key in prefs.getStringSet("chats_allowed", emptySet())!!

    fun setChatAllowed(key: String, on: Boolean) = synchronized(LOCK) {
        val s = prefs.getStringSet("chats_allowed", emptySet())!!.toMutableSet()
        if (on) s.add(key) else s.remove(key)
        prefs.edit().putStringSet("chats_allowed", s).apply()
    }

    // Silenced from the Karoo (29/11/2026): the chat's switch goes off for the ride and comes back on at its end,
    // or after 12 h if the Karoo cannot say so. The phone app then asks whether to keep it off.
    // Any app whose notifications carry a chat id: in CHAT_APPS it is the chat's own switch; in the others, where
    // every chat passes, a list of the chats kept off ("chats_off"), shown under the app only once one is silenced
    private fun set(name: String) = prefs.getStringSet(name, emptySet())!!

    fun mutedNow(key: String) = key in set("muted_ride")
    fun mutedLast(key: String) = key in set("muted_last")

    /** Whether a chat passes: its switch in CHAT_APPS, otherwise not kept off. */
    fun chatOn(key: String) = if (key.substringBefore('|') in CHAT_APPS) chatAllowed(key) else key !in set("chats_off")

    fun setChatOn(key: String, on: Boolean) = synchronized(LOCK) {
        // Back on by hand during the ride: no longer silenced for it, nor asked about at its end (Gemini 12.A.8)
        if (on && key in set("muted_ride")) {
            val left = set("muted_ride") - key
            // the last one back on: the next silence counts its 12 h from itself, not from this one (check 19/12/2026)
            val e = prefs.edit().putStringSet("muted_ride", left)
            if (left.isEmpty()) e.putLong("muted_since", 0L)
            e.apply()
        }
        setSwitch(key, on)
    }

    private fun setSwitch(key: String, on: Boolean) {
        if (key.substringBefore('|') in CHAT_APPS) { setChatAllowed(key, on); return }
        prefs.edit().putStringSet("chats_off", if (on) set("chats_off") - key else set("chats_off") + key).apply()
    }

    /** The chats of an app outside CHAT_APPS that were silenced or are kept off, for the list in the app. */
    fun silencedChats(pkg: String): List<Chat> = (set("muted_ride") + set("muted_last") + set("chats_off"))
        .filter { it.startsWith("$pkg|") }
        .map { Chat(it, prefs.getString("name:$it", it)!!, prefs.getBoolean("group:$it", false)) }

    fun muteForRide(chat: Chat) = synchronized(LOCK) {
        val key = chat.key
        setSwitch(key, false)
        val e = prefs.edit().putStringSet("muted_ride", set("muted_ride") + key)
            .putString("name:$key", chat.name).putBoolean("group:$key", chat.group)
        if (prefs.getLong("muted_since", 0L) == 0L) e.putLong("muted_since", System.currentTimeMillis())
        e.apply()
    }

    /** The ride is over: the silenced chats back on, and remembered for the question in the app. False: none. */
    fun endRideMutes(): Boolean = synchronized(LOCK) {
        val m = set("muted_ride")
        if (m.isEmpty()) return false
        m.forEach { setSwitch(it, true) }
        // Added to the questions not answered yet: a chat silenced on the ride before is still asked about (Gemini 12.A.8)
        prefs.edit().putStringSet("muted_last", set("muted_last") + m).putStringSet("muted_ride", emptySet()).putLong("muted_since", 0L).apply()
        return true
    }

    /** True when silences older than [MUTE_MAX_MS] were ended now. */
    fun expireMutes(): Boolean {
        val since = prefs.getLong("muted_since", 0L)
        return since != 0L && System.currentTimeMillis() - since > MUTE_MAX_MS && endRideMutes()
    }

    /** The answer to "keep it off?": off for good, or left on; either way the question goes. */
    fun answerMute(key: String, keepOff: Boolean) = synchronized(LOCK) {
        if (keepOff) setSwitch(key, false)
        prefs.edit().putStringSet("muted_last", set("muted_last") - key).apply()
    }

    /** Records a chat the first time it writes, and keeps its name up to date. */
    fun sawChat(key: String, name: String, group: Boolean) = synchronized(LOCK) {
        val s = prefs.getStringSet("chats_seen", emptySet())!!
        if (key in s && prefs.getString("name:$key", null) == name) return
        prefs.edit().putStringSet("chats_seen", s + key).putString("name:$key", name).putBoolean("group:$key", group).apply()
    }
}
