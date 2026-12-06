package com.anpaiss.notifybridge.phone

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import com.anpaiss.notifybridge.phone.Ui.styled

/** Start the bridge, open the notification access settings, send a test, and choose what goes to the Karoo. */
class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var apps: LinearLayout
    private lateinit var filter: Filter
    private lateinit var why: TextView
    private var pairing: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        filter = Filter(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        status = Ui.text(this)
        fun button(label: String, primary: Boolean = false, action: () -> Unit) =
            Ui.button(this, label, primary).apply { setOnClickListener { action(); refresh() } }
        col.addView(Ui.text(this, "NotifyBridge", 28f).apply { typeface = Ui.MEDIUM })
        val bridge = Ui.section(this, "Bridge")
        col.addView(bridge)
        bridge.addView(status)
        // Why pairing: shown until a Karoo is paired
        why = Ui.panel(this, "Why pair? Bluetooth reaches anyone nearby. Pairing gives this phone and your Karoo a secret key " +
            "of their own: every message travels encrypted, and only your Karoo can read it.")
        bridge.addView(why)
        bridge.addView(button("Pair a Karoo", primary = true) {
            val s = BridgeService.instance ?: run { status.text = "Tap Start bridge first"; return@button }
            fun open() {
                s.startPairing()
                pairing = AlertDialog.Builder(this).setTitle("Pairing")
                    .setMessage("On the Karoo, open NotifyBridge and tap Pair with phone (within 2 minutes).")
                    .setNegativeButton("Cancel", null).show()
            }
            // Already paired: a tap by mistake must not start a new pairing; the old key stays until a new one succeeds
            if (PairStore(this).count == 0) open()
            else AlertDialog.Builder(this).setTitle("Already paired")
                .setMessage("A Karoo is already paired with this phone. Pair a Karoo again, or another one?")
                .setPositiveButton("Pair again") { _, _ -> open() }
                .setNegativeButton("Cancel", null).show()
        })
        // Already granted: start now; otherwise once the user answers (onRequestPermissionsResult)
        bridge.addView(button("Start bridge") {
            if (BridgeService.canStart(this)) BridgeService.start(this)
            else requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS), 1)
        })
        bridge.addView(button("Notification access") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        // Android 13+ greys out notification access for an app installed from an APK until it is allowed here
        bridge.addView(button("App info (allow restricted settings)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })
        bridge.addView(button("Send test") { BridgeService.send("NotifyBridge", "Test", "Hello Karoo, this is a test from the phone") })
        bridge.addView(button("Refresh") {})
        bridge.addView(button("Forget paired Karoos") {
            confirmDanger("The keys of every paired Karoo are deleted from this phone. No message reaches a Karoo " +
                "until you pair it again, on the phone and on the Karoo.", "FORGET") {
                // with the bridge stopped too (Gemini 12.A.5)
                BridgeService.instance?.forgetAll() ?: PairStore(this).clear(); refresh()
            }
        })
        quickReplies(col)
        val sent = Ui.section(this, "Sent to the Karoo")
        col.addView(sent)
        sent.addView(Ui.text(this, "An app, and on WhatsApp or Slack a person, group or channel, appears here after its " +
            "first message, switched off.", 15f, Ui.MUTED))
        apps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sent.addView(apps)
        setContentView(ScrollView(this).apply { addView(col) })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        // The code of a pairing started here, to compare with the Karoo's
        BridgeService.onPairCode = { address, code ->
            pairing?.dismiss()
            pairing = AlertDialog.Builder(this).setTitle("Pairing")
                .setMessage("Check that the Karoo shows the same code. The same code on both means no one in between: " +
                    "the key is shared only by these two.\n\n$code")
                .setPositiveButton("Same code: pair") { _, _ -> BridgeService.instance?.answerPairing(address, true); refresh() }
                .setNegativeButton("Cancel") { _, _ -> BridgeService.instance?.answerPairing(address, false); refresh() }
                .setCancelable(false).show()
            pairing?.findViewById<TextView>(android.R.id.message)?.textSize = 22f
        }
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) { BridgeService.start(this); refresh() }
    }

    override fun onPause() {
        BridgeService.onPairCode = null
        super.onPause()
    }

    // Quick replies from the Karoo: off by default; four texts, all written here
    private fun quickReplies(page: LinearLayout) {
        val r = Replies(this)
        val col = Ui.section(this, "Replies and silence")
        page.addView(col)
        col.addView(Ui.text(this, "Answer a message from the Karoo with one of these texts: hold the message popup, " +
            "choose a text, hold to send. The messaging app sends it from this phone, to the person or the whole group, " +
            "as if you had replied from the notification. Only while the message's notification is still on the phone. " +
            "The Karoo sends only the number of the text, never words of its own.", 15f, Ui.MUTED))
        col.addView(Switch(this).styled().apply {
            text = "Allow replies from the Karoo"; isChecked = r.on
            setOnCheckedChangeListener { _, on -> r.on = on }
        })
        // All four texts can be changed, so they can be in the rider's own language (30/11/2026, asked on Reddit).
        // They are kept only with Save, which says so: typing alone gave no sign it was kept (27/11/2026)
        col.addView(Ui.text(this, "Write them in your own language, up to ${Replies.MAX_LEN} characters each, " +
            "so each fits a Karoo button. Leave one empty to drop it.", 15f, Ui.MUTED))
        val saved = Ui.text(this, "", 15f, Ui.MUTED)
        fun unsaved(edits: List<android.widget.EditText>) =
            edits.withIndex().any { (i, e) -> Replies.clean(e.text.toString()) != r.text(i) }
        val edits = mutableListOf<android.widget.EditText>()
        repeat(4) { i ->
            edits += android.widget.EditText(this).apply {
                hint = "${i + 1}. " + (Replies.DEFAULTS[i].ifEmpty { "Your own text (optional)" })
                setText(r.text(i)); setSingleLine()
                textSize = 17f; typeface = Ui.REGULAR; setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED)
                filters = arrayOf(android.text.InputFilter.LengthFilter(Replies.MAX_LEN))
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: android.text.Editable?) {
                        saved.text = if (unsaved(edits)) "Not saved yet" else ""
                    }
                })
            }.also { col.addView(it) }
        }
        col.addView(Ui.button(this, "Save texts").apply {
            setOnClickListener {
                edits.forEachIndexed { i, e -> r.setText(i, e.text.toString()); e.setText(r.text(i)) }
                val n = r.texts().size
                saved.text = if (n == 0) "Saved: no texts, the Karoo offers no replies"
                    else "Saved \u2713 $n text${if (n > 1) "s" else ""}. The Karoo gets them within a minute"
                getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
            }
        })
        col.addView(saved)
        col.addView(Ui.text(this, "An SMS reply costs as an SMS. The Karoo learns the texts within a minute.", 15f, Ui.MUTED))
        col.addView(Switch(this).styled().apply {
            text = "Allow silencing a chat from the Karoo"; isChecked = r.muteOn
            setOnCheckedChangeListener { _, on -> r.muteOn = on }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = 32 })
        col.addView(Ui.text(this, "Hold the message popup, then Silence: that person or group stops reaching the Karoo " +
            "until the end of the ride. Afterwards this app asks whether to keep it off. It works with replies off too, " +
            "and sends nothing to anyone.", 15f, Ui.MUTED))
    }

    // An operation that deletes data: red, WARNING, what is lost, the action's name to confirm and CANCEL
    private fun confirmDanger(text: String, confirm: String, onConfirm: () -> Unit) {
        val red = 0xFFB71C1C.toInt(); val white = 0xFFFFFFFF.toInt()
        lateinit var dialog: AlertDialog
        fun btn(label: String, bg: Int, fg: Int, action: () -> Unit) = Button(this).apply {
            this.text = label; textSize = 18f; setTextColor(fg)
            backgroundTintList = android.content.res.ColorStateList.valueOf(bg)
            setOnClickListener { dialog.dismiss(); action() }
        }
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(42, 42, 42, 42); setBackgroundColor(red)
            addView(TextView(this@MainActivity).apply {
                this.text = "WARNING"; textSize = 22f; setTextColor(white); gravity = android.view.Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply { this.text = text; textSize = 16f; setTextColor(white); setPadding(0, 24, 0, 24) })
            addView(btn(confirm, white, red, onConfirm).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
            addView(btn("CANCEL", 0xFF000000.toInt(), white) {})
        }
        dialog = AlertDialog.Builder(this).setView(view).setCancelable(true).create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(red))
    }

    private fun refresh() {
        val access = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        // From the stored keys: they are there also while the bridge is stopped
        val paired = PairStore(this).count
        why.visibility = if (paired == 0) android.view.View.VISIBLE else android.view.View.GONE
        status.text = "Bridge: ${BridgeService.statusNow()}\n" +
            (if (paired > 0) "Paired with a Karoo ✓ messages encrypted\n" else "No Karoo paired yet: tap Pair a Karoo\n") +
            if (access) "Notification access: granted ✓"
        else "Notification access: MISSING. Tap Notification access and turn NotifyBridge on. If its switch is greyed " +
            "out (\"Restricted setting\"): App info, the ⋮ menu at the top right, Allow restricted settings, then try again."
        apps.removeAllViews()
        // Each app with its chats in a block of its own, every other one on a lighter stripe, as rows of a table
        var row = 0
        fun block() = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (row++ % 2 == 1) background = Ui.rounded(this@MainActivity, Ui.STRIPE, 8)
            setPadding(24, 8, 24, 8)
            apps.addView(this)
        }
        block().addView(Switch(this).styled().apply {
            text = "Calls"; isChecked = filter.calls
            setOnCheckedChangeListener { _, on -> filter.calls = on }
        })
        // Apps by name; the ones not installed (a default SMS app of another brand) are left out
        filter.seen.mapNotNull { pkg ->
            runCatching { pkg to packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
        }.sortedBy { it.second.lowercase() }.forEach { (pkg, label) ->
            val apps = block()
            apps.addView(Switch(this).styled().apply {
                text = label; isChecked = filter.allowed(pkg)
                setOnCheckedChangeListener { _, on -> filter.setAllowed(pkg, on); refresh() }
            })
            // The people and groups of WhatsApp and Slack, indented under it while the app is on
            // Other apps: only the chats silenced from the Karoo or kept off since
            val chats = if (pkg in Filter.CHAT_APPS) filter.chats(pkg) else filter.silencedChats(pkg)
            if (filter.allowed(pkg)) chats.sortedBy { it.name.lowercase() }.forEach { c ->
                apps.addView(Switch(this).styled(15f).apply {
                    text = (if (c.group) "${c.name} · group" else c.name) +
                        if (filter.mutedNow(c.key)) " · silenced for this ride" else ""
                    setTextColor(Ui.MUTED); setPadding(64, 0, 0, 0); isChecked = filter.chatOn(c.key)
                    setOnCheckedChangeListener { _, on -> filter.setChatOn(c.key, on) }
                })
                // Silenced from the Karoo on the last ride, back on now: keep it off?
                if (filter.mutedLast(c.key)) {
                    apps.addView(Ui.text(this, "Silenced from the Karoo on the last ride. Keep it off?", 15f, Ui.TEXT)
                        .apply { setPadding(64, 0, 0, 0) })
                    apps.addView(android.widget.LinearLayout(this).apply {
                        setPadding(64, 0, 0, 0)
                        fun half(label: String, keepOff: Boolean) = addView(Ui.button(this@MainActivity, label, primary = keepOff).apply {
                            setOnClickListener { filter.answerMute(c.key, keepOff); refresh() }
                        }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            .apply { marginEnd = 16 })
                        half("Keep it off", true)
                        half("Leave it on", false)
                    })
                }
            }
        }
    }
}
