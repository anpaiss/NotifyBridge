package com.anpaiss.notifybridge.phone

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Every new notification of the apps chosen in [Filter] goes to the Karoo through [BridgeService]. */
class Listener : NotificationListenerService() {

    // Incoming calls are ongoing and repost while ringing: each one goes out once
    private val callsSent = mutableSetOf<String>()
    // The notifications on the phone now, by key: an update of one of them that does not alert is not a new message
    private val showing = mutableSetOf<String>()
    private val filter by lazy { Filter(this) }
    private val replies by lazy { Replies(this) }
    // Quick replies: each message sent with a reply button gets a number; the Karoo answers with it. Only the
    // notification's key is kept: at the time of the reply its current action is used. The last 20, each used once
    private val replyKeys = object : LinkedHashMap<Int, String>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, String>) = size > 20
    }
    // Silence from the Karoo: the chat ("pkg|chat id") of each message sent from a chat of Filter.CHAT_APPS, by the
    // same number. It does not depend on the notification: a chat can be silenced after its message was read
    private val muteKeys = object : LinkedHashMap<Int, Filter.Chat>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Filter.Chat>) = size > 20
    }
    // A random start: a frame recorded before the phone restarted does not match a new message
    private var nextReplyId = java.security.SecureRandom().nextInt(1_000_000)

    override fun onCreate() { super.onCreate(); instance = this }

    override fun onDestroy() {
        if (debugReplyOn) { runCatching { unregisterReceiver(debugReply) }; debugReplyOn = false }
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onListenerConnected() {
        FileLog.init(this)
        FileLog.i("notification access active")
        if (BridgeService.instance == null) runCatching { BridgeService.start(this) }
        // Debug builds: a reply sent by hand from the PC, for the quick replies study. Only the adb shell may send it
        // (it holds DUMP, no app does):
        // adb shell am broadcast -a com.anpaiss.notifybridge.phone.DEBUG_REPLY --es k <hash from "actions shape"> --es text test
        if (debuggable && !debugReplyOn) {
            registerReceiver(debugReply, android.content.IntentFilter(DEBUG_REPLY), android.Manifest.permission.DUMP, null,
                RECEIVER_EXPORTED)
            debugReplyOn = true
        }
    }

    override fun onListenerDisconnected() {
        if (debugReplyOn) { runCatching { unregisterReceiver(debugReply) }; debugReplyOn = false }
    }

    private var debugReplyOn = false
    private val debugReply = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            val k = i.getStringExtra("k").orEmpty()
            val text = i.getStringExtra("text").orEmpty()
            val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { Integer.toHexString(it.key.hashCode()) == k }
                ?: run { FileLog.i("debug reply k=$k: no such notification showing"); return }
            val a = replyAction(sbn.notification) ?: run { FileLog.i("debug reply k=$k ${sbn.packageName}: no reply action"); return }
            FileLog.i("debug reply k=$k ${sbn.packageName} sem=${a.semanticAction}: ${if (send(a, text)) "sent" else "FAILED"}")
        }
    }

    // The app's own reply action when it says so (WhatsApp, Telegram, SMS); otherwise the last one with a text field:
    // Slack has "Reply in thread" then "Reply", neither marked (27/11/2026)
    private fun replyAction(n: Notification): Notification.Action? {
        val acts = n.actions.orEmpty().filter { !it.remoteInputs.isNullOrEmpty() }
        return acts.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY } ?: acts.lastOrNull()
    }

    // As a reply typed in the notification shade: the app sends it itself
    private fun send(a: Notification.Action, text: String): Boolean {
        val results = android.os.Bundle().apply { a.remoteInputs.forEach { putCharSequence(it.resultKey, text) } }
        val fill = android.content.Intent()
        android.app.RemoteInput.addResultsToIntent(a.remoteInputs, fill, results)
        return runCatching { a.actionIntent.send(this, 0, fill) }.onFailure { FileLog.w("reply failed: ${it.javaClass.simpleName}") }.isSuccess
    }

    /**
     * The Karoo's quick reply [r] (an index in [Replies.texts]) to message [id]. Answers 0 sent, 1 the notification
     * is gone (read on the phone or elsewhere) or the number is unknown or used, 2 replies are off here, 3 failed.
     * Called on a Bluetooth thread.
     */
    @Synchronized fun reply(id: Int, r: Int): Int {
        if (!replies.on) { FileLog.i("quick reply: off on the phone"); return 2 }
        val key = replyKeys.remove(id) ?: run { FileLog.i("quick reply: unknown or used number"); return 1 }
        val text = replies.texts().getOrNull(r) ?: return 3
        val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key }
            ?: run { FileLog.i("quick reply: the notification is gone"); return 1 }
        val a = replyAction(sbn.notification) ?: run { FileLog.i("quick reply: no reply button now"); return 1 }
        val ok = send(a, text)
        // Never the words or the chat in the log: which text and which app
        FileLog.i("quick reply #${r + 1} to ${sbn.packageName}: ${if (ok) "sent" else "FAILED"}")
        return if (ok) 0 else 3
    }

    /** The Karoo silences the chat of message [id] for the ride: 0 done, 1 unknown or used number. */
    @Synchronized fun mute(id: Int): Int {
        if (!replies.muteOn) { FileLog.i("silence: off on the phone"); return 2 }
        val chat = muteKeys.remove(id) ?: run { FileLog.i("silence: unknown or used number"); return 1 }
        filter.muteForRide(chat)
        // Never which chat in the log
        FileLog.i("chat silenced for the ride in ${chat.key.substringBefore('|')}")
        return 0
    }

    /** The Karoo's ride is over: the silenced chats back on. */
    fun rideEnded() { if (filter.endRideMutes()) FileLog.i("ride ended: silenced chats back on") }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification
        if (sbn.packageName == SLACK && debuggable) slackShape(sbn)
        if (debuggable) actionsShape(sbn)
        val call =n.category == Notification.CATEGORY_CALL && sbn.isOngoing
        if (sbn.packageName == packageName || (sbn.isOngoing && !call)) return
        if (call && !callsSent.add(sbn.key)) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (!call) {
            // WhatsApp posts each message again a few seconds later, silent: it went to the Karoo twice (27/11/2026)
            val again = !showing.add(sbn.key) && n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
            if (again) { FileLog.i("silent update from ${sbn.packageName}: not sent"); return }
            // A reply from the phone (notification shade, the app) comes back as the conversation with the user's own
            // message last: WhatsApp, SMS, Slack (27/11/2026). It is not a message for the Karoo
            if (lastFromMe(n) == true) { FileLog.i("own reply in ${sbn.packageName}: not sent"); return }
        }
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        if (!call) filter.saw(sbn.packageName)
        // WhatsApp, Slack: the person, group or channel, by the fixed id of the chat; a group's name is the conversation title.
        // Only the chosen chats pass: a notification with no chat id is not one of them
        val chatApp = !call && sbn.packageName in Filter.CHAT_APPS
        // The chat of any app that gives one (a conversation's shortcut): it can be silenced from the Karoo
        val chat = if (!call) n.shortcutId?.let { "${sbn.packageName}|$it" } else null
        val group = n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        val chatName = chatName(sbn.packageName, n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString() ?: title)
        if (chatApp && chat != null) filter.sawChat(chat, chatName, group)
        if (filter.expireMutes()) FileLog.i("silences older than 12 h: chats back on")
        val blocked = if (call) !filter.calls else !filter.allowed(sbn.packageName) ||
            (chatApp && chat == null) || (chat != null && !filter.chatOn(chat))
        // The other apps' chat ids (an SMS: a phone number) stay out of the log
        // Only the app in the log: a WhatsApp chat id holds the contact's phone number, the title their name (Gemini 12.A.1)
        if (blocked) { FileLog.i("blocked: ${sbn.packageName}" + when {
            call -> " (calls off)"
            !filter.allowed(sbn.packageName) -> ""
            chatApp && chat == null -> " (no chat id)"
            else -> " (chat off)"
        }); return }
        val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }
            .getOrDefault(sbn.packageName)
        // A number for a quick reply (replies on and a reply button) and for silencing the chat (a chat of CHAT_APPS)
        val canReply = !call && replies.on && replyAction(n) != null
        val canMute = chat != null && replies.muteOn
        val id = if (canReply || canMute) synchronized(this) {
            (++nextReplyId).also { if (canReply) replyKeys[it] = sbn.key; if (canMute) muteKeys[it] = Filter.Chat(chat!!, chatName, group) }
        } else null
        FileLog.i("notification from ${sbn.packageName}${if (call) " (call)" else ""}${if (canReply) " (can reply)" else ""}")
        BridgeService.send(app, title, text, call, id, group, canReply = canReply, canMute = canMute)
    }

    // Slack: a channel's thread has the channel's id but a title of its own, "Thread in #name" in the phone's
    // language: keep "#name", so the chat's name does not change with each message (a channel name has no '#')
    private fun chatName(pkg: String, name: String) = cleanName(
        if (pkg == SLACK && '#' in name) name.substring(name.lastIndexOf('#')) else name)

    private val debuggable by lazy { applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 }

    // Diagnostics, debug builds and Slack only: the shape of each notification, never its words. Whether a chat id
    // (shortcutId) comes and stays the same per channel/DM decides if Slack can join Filter.CHAT_APPS;
    // key, postTime and the alert-once flag show whether Slack reposts the same conversation
    private fun slackShape(sbn: StatusBarNotification) {
        val n = sbn.notification
        val x = n.extras
        fun has(k: String) = if (x.getCharSequence(k).isNullOrEmpty()) "-" else "y"
        // The typed getters need API 33, minSdk is 31
        @Suppress("DEPRECATION") val msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES)
        val last = msgs?.lastOrNull() as? android.os.Bundle
        @Suppress("DEPRECATION") val person = last?.getParcelable<android.app.Person>("sender_person")
        val sender = when {
            last == null -> "none"
            person != null -> "person"
            !last.getCharSequence("sender").isNullOrEmpty() -> "name"
            else -> "empty"
        }
        FileLog.i("slack shape: key=${sbn.key} id=${sbn.id} tag=${sbn.tag != null} post=${sbn.postTime}" +
            " ongoing=${sbn.isOngoing} summary=${n.flags and Notification.FLAG_GROUP_SUMMARY != 0}" +
            " alertOnce=${n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0}" +
            " category=${n.category} channel=${n.channelId} group=${n.group} shortcut=${n.shortcutId}" +
            " style=${x.getString(Notification.EXTRA_TEMPLATE)?.substringAfterLast('$')}" +
            " title=${has(Notification.EXTRA_TITLE)} text=${has(Notification.EXTRA_TEXT)}" +
            " convTitle=${has(Notification.EXTRA_CONVERSATION_TITLE)} isGroup=${x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)}" +
            " messages=${msgs?.size ?: 0} lastSender=$sender")
    }

    // Diagnostics for quick replies, debug builds only: the buttons of each notification and the signs of a repost
    // after a reply, never the words of a message or who sent it. The key and the chat id carry phone numbers on
    // WhatsApp: only a short hash of the key, to follow the same notification across reposts
    private val shapeKeys = mutableSetOf<String>()

    private fun actionsShape(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.isOngoing) return
        val n = sbn.notification
        val x = n.extras
        // The wearable actions' titles carry the contact's name on WhatsApp ("Reply to <name>", 27/11/2026): no titles there
        fun act(a: Notification.Action, title: Boolean = true) = "${if (title) a.title?.toString()?.take(24) else "-"}(ri=${a.remoteInputs?.size ?: 0}" +
            (a.remoteInputs?.firstOrNull()?.let { r -> " free=${r.allowFreeFormInput} choices=${r.choices?.size ?: 0}" } ?: "") +
            " sem=${a.semanticAction} ctx=${a.isContextual})"
        val acts = n.actions.orEmpty()
        val wear = Notification.WearableExtender(n).actions
        val reply = acts.any { !it.remoteInputs.isNullOrEmpty() } || wear.any { !it.remoteInputs.isNullOrEmpty() }
        val k = Integer.toHexString(sbn.key.hashCode())
        if (reply) shapeKeys += sbn.key
        @Suppress("DEPRECATION") val msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES)
        FileLog.i("actions shape: pkg=${sbn.packageName} k=$k post=${sbn.postTime}" +
            " alertOnce=${n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0} summary=${n.flags and Notification.FLAG_GROUP_SUMMARY != 0}" +
            " category=${n.category} style=${x.getString(Notification.EXTRA_TEMPLATE)?.substringAfterLast('$')}" +
            // Whether the app gives a chat id (it can be silenced from the Karoo); never the id: it holds phone numbers
            " chatId=${if (n.shortcutId.isNullOrEmpty()) "-" else "y"} isGroup=${x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)}" +
            " messages=${msgs?.size ?: 0} lastFromMe=${lastFromMe(n)}" +
            " inputHistory=${x.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY)?.size ?: 0}" +
            " actions=[${acts.joinToString { act(it) }}] wear=[${wear.joinToString { act(it, title = false) }}]")
    }

    /** A conversation whose last message is the user's own; null: not a conversation (no MessagingStyle messages). */
    private fun lastFromMe(n: Notification): Boolean? {
        val x = n.extras
        // The typed getters need API 33, minSdk is 31
        @Suppress("DEPRECATION") val last = x.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? android.os.Bundle
            ?: return null
        @Suppress("DEPRECATION") val person = last.getParcelable<android.app.Person>("sender_person")
        @Suppress("DEPRECATION") val me = x.getParcelable<android.app.Person>(Notification.EXTRA_MESSAGING_PERSON)
        // MessagingStyle: a message with no sender is the user's; or the sender is the user's own Person
        return (person == null && last.getCharSequence("sender").isNullOrEmpty()) ||
            (person != null && me != null && (person.key?.let { it == me.key } ?: (person.name == me.name)))
    }

    companion object {
        /** For [BridgeService]: the quick replies go through the listener, which holds the notifications. */
        @Volatile var instance: Listener? = null
        private const val SLACK = "com.Slack"
        private const val DEBUG_REPLY = "com.anpaiss.notifybridge.phone.DEBUG_REPLY"

        /** A chat's name for the list: WhatsApp adds an invisible direction mark (it sorted the group last) and,
         *  with several unread, a count in the phone's language, "Group (2 messaggi)", that changed at every message. */
        internal fun cleanName(name: String) = name
            .replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]"), "")
            .replace(Regex("\\s*\\(\\d+\\s+\\p{L}+\\)$"), "")
            .trim()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        callsSent.remove(sbn.key)
        showing.remove(sbn.key)
        synchronized(this) { replyKeys.values.removeAll { it == sbn.key } }
    }

    // Debug: when a notification with a reply button goes away, and why (a reply, read elsewhere, swiped)
    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        onNotificationRemoved(sbn)
        if (debuggable && shapeKeys.remove(sbn.key))
            FileLog.i("actions removed: pkg=${sbn.packageName} k=${Integer.toHexString(sbn.key.hashCode())} reason=$reason")
    }
}
