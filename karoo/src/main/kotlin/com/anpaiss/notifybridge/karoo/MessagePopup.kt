package com.anpaiss.notifybridge.karoo

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.anpaiss.notifybridge.karoo.popupturn.PopupTurn

/**
 * The message as an overlay at the bottom of the ride screen, in large text and
 * in the colour of the app it comes from. The Karoo's own InRideAlert cannot be
 * moved or resized, and other overlays (AxsRatio) can cover it at the top.
 * Same overlay technique as PoiAhead and BetterETA. A tap closes it, or 10 s.
 *
 * One popup at a time with the other extensions ([PopupTurn]): a message waits
 * while another popup is on screen, 30 s at most, then it is left to the
 * notification log; the alarm waits as long as needed. A message on screen makes
 * way for an urgent popup (MTA, ice, alarm: it closes at once, the message stays
 * in the notification log and the Messages field); the alarm never does.
 */
class MessagePopup(private val context: Context) {

    companion object {
        private const val AUTO_DISMISS_MS = 10_000L
        private const val MESSAGE_MAX_WAIT_MS = 30_000L
        private const val MESSAGE_LINES = 8
        private const val LIST_DISMISS_MS = 30_000L
        // The alarm keeps the screen to itself for 1 min, then the other popups may show over it (it stays
        // under them until a tap, siren included): its siren cannot go unheard, the MTA must not wait 10 min (14/11)
        private const val ALARM_HOLD_MS = 60_000L

        // Text size of the message popup, chosen in the app: message and app name in sp (20/11/2026)
        const val TEXT_SIZE = "text_size"
        val TEXT_SIZES = linkedMapOf("Small" to (20f to 14f), "Medium" to (24f to 16f), "Large" to (30f to 18f))
        const val DEFAULT_TEXT_SIZE = "Medium"

        // Quick replies (27/11/2026): a message that can be answered stays longer; holding it opens the texts,
        // and a text is sent only by holding its button: a bump on the trail must not send anything
        private const val REPLY_DISMISS_MS = 20_000L
        private const val HOLD_MS = 1_000L
        private const val PANEL_MS = 20_000L
        private const val CONFIRM_MS = 15_000L

        // The Karoo's radar bar on the left edge, or the right one where riders keep left (cars behind), stays visible: the side set on the Karoo cannot be read, both edges are kept free (Andrea, 8/12/2026)
        private const val RADAR_STRIP = 0.12f
    }

    /** A message that can be answered: to whom (as the Karoo shows it), the phone's texts, and how to send text [i]. */
    class Reply(val to: String, val texts: List<String>, val send: (Int) -> Unit, val mute: (() -> Unit)? = null)

    private fun sizes(): Pair<Float, Float> =
        TEXT_SIZES[context.getSharedPreferences("bridge", Context.MODE_PRIVATE).getString(TEXT_SIZE, DEFAULT_TEXT_SIZE)]
            ?: TEXT_SIZES.getValue(DEFAULT_TEXT_SIZE)

    private val main = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(WindowManager::class.java)
    private var current: View? = null
    // An ice warning must not wait behind a stream of messages (ride of 8/12/2026): the message closes for it
    private val messageTurn = PopupTurn(context, "notifybridge.message", onYield = { remove() }) { FileLog.i(it) }
    private val alarmTurn = PopupTurn(context, "notifybridge.alarm") { FileLog.i(it) }

    fun canShow(): Boolean = Settings.canDrawOverlays(context)

    /** Callable from any thread. */
    fun show(message: String, app: String, color: Int, reply: Reply? = null, onShown: () -> Unit = {}) {
        val dismissMs = if (reply != null) REPLY_DISMISS_MS else AUTO_DISMISS_MS
        messageTurn.request(PopupTurn.PRIORITY_MESSAGE, dismissMs, maxWaitMs = MESSAGE_MAX_WAIT_MS) {
        removeView()
        val (bigSp, smallSp) = sizes()
        val big = TextView(context).apply {
            text = message
            textSize = bigSp
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            // 4 lines cut a 240-byte WhatsApp at "…" (Andrea, 10/12/2026): up to 8, the popup grows upwards from the bottom
            maxLines = MESSAGE_LINES
            ellipsize = android.text.TextUtils.TruncateAt.END   // a longer message ends in "…" instead of mid-sentence
            setShadowLayer(dp(2f), 0f, dp(1f), 0xB3000000.toInt())
        }
        val small = TextView(context).apply {
            text = when {
                reply == null -> app
                reply.texts.isNotEmpty() -> "$app  ·  hold to reply"
                else -> "$app  ·  hold to silence"
            }
            textSize = smallSp
            setTextColor(0xFFFFFFFF.toInt())
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(12f).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply { cornerRadius = dp(10f); setColor(context.getColor(color)) }
            addView(big)
            addView(small)
            if (reply != null) onHold(HOLD_MS, onTap = { remove() }) { panel(reply) } else setOnClickListener { remove() }
        }
        val params = WindowManager.LayoutParams(
            besideRadar(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Touches outside the popup go on to the ride screen
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(16f).toInt()
        }
        runCatching { wm.addView(root, params) }.onSuccess {
            current = root
            // on screen for real: the log said "message #n" only, not whether it was seen (Andrea, 8/12/2026)
            FileLog.i("popup on screen: $app, ${dismissMs / 1000} s")
            main.postDelayed({ if (current === root) remove() }, dismissMs)
            onShown()
        }.onFailure { e -> FileLog.w("popup not shown: ${e.javaClass.simpleName}"); messageTurn.done() }
        }
    }

    // A tap does [onTap]; held [ms] it does [onHeld] instead, and lifting the finger then does nothing
    private fun View.onHold(ms: Long, onTap: () -> Unit, onHeld: () -> Unit) {
        var held = false
        // a new popup took this one's place under the finger: nothing to open (check 19/12/2026)
        val fire = Runnable { if (isAttachedToWindow) { held = true; onHeld() } }
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { held = false; main.postDelayed(fire, ms) }
                MotionEvent.ACTION_UP -> { main.removeCallbacks(fire); if (!held) onTap() }
                MotionEvent.ACTION_CANCEL -> main.removeCallbacks(fire)
            }
            true
        }
    }

    private fun overlay(root: View, ms: Long) {
        val params = WindowManager.LayoutParams(
            besideRadar(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER; verticalMargin = 0.03f }
        runCatching { wm.addView(root, params) }.onSuccess {
            current = root
            main.postDelayed({ if (current === root) remove() }, ms)
        }.onFailure { messageTurn.done() }
    }

    private fun box(color: Int, radius: Float = 10f) = GradientDrawable().apply { cornerRadius = dp(radius); setColor(color) }

    private fun label(s: String, sp: Float, bold: Boolean = false) = TextView(context).apply {
        text = s; textSize = sp; setTextColor(0xFFFFFFFF.toInt())
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun rowParams() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(8f).toInt() }

    // A big button, one per row: easy to hit with gloves
    private fun button(s: String, sp: Float, color: Int, onClick: () -> Unit) = label(s, sp, bold = true).apply {
        // 56 dp (9 mm): with four texts, one on two lines, and the Silence row the panel still fits the 800 px
        // screen; at 64 dp its last row was cut (29/11/2026)
        setPadding(dp(14f).toInt(), dp(8f).toInt(), dp(14f).toInt(), dp(8f).toInt())
        minHeight = dp(56f).toInt(); gravity = Gravity.CENTER_VERTICAL
        background = box(color, 8f)
        setOnClickListener { onClick() }
    }

    /** The phone's texts, one per button, and Cancel. Choosing one asks for the confirmation. */
    private fun panel(reply: Reply) = messageTurn.request(PopupTurn.PRIORITY_MESSAGE, PANEL_MS) {
        removeView()
        val (bigSp, smallSp) = sizes()
        val pad = dp(12f).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = box(context.getColor(R.color.reply_panel))
            addView(label(if (reply.texts.isNotEmpty()) "REPLY TO ${reply.to}" else reply.to.uppercase(), smallSp, bold = true)
                .apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            reply.texts.forEachIndexed { i, t ->
                addView(button(t, bigSp * 0.8f, context.getColor(R.color.reply_button)) {
                    confirm("SEND", "\u201C$t\u201D", "to ${reply.to}", "HOLD TO SEND", R.color.reply_ok) { reply.send(i) }
                }, rowParams())
            }
            // Silence and Cancel share the last row: with four texts a sixth row would leave the screen
            addView(LinearLayout(context).apply {
                isBaselineAligned = false
                val half = { LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
                reply.mute?.let { mute ->
                    addView(button("Silence", smallSp, context.getColor(R.color.mute_button)) {
                        confirm("SILENCE", reply.to, "until the end of the ride", "HOLD TO SILENCE", R.color.mute_fill, mute)
                    }, half().apply { marginEnd = dp(8f).toInt() })
                }
                addView(button("Cancel", smallSp, 0xFF000000.toInt()) { remove() }, half())
            }, rowParams())
        }
        // Should it still not fit (Large text, long texts), it scrolls rather than losing its last row
        overlay(ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(root) }, PANEL_MS)
    }

    /** "[verb] [what] [detail]" and a bar to hold for 1 s: lifting the finger before the end does nothing. */
    private fun confirm(verb: String, what: String, detail: String, hold: String, fillColor: Int, action: () -> Unit) =
        messageTurn.request(PopupTurn.PRIORITY_MESSAGE, CONFIRM_MS) {
        removeView()
        val (bigSp, smallSp) = sizes()
        val pad = dp(12f).toInt()
        val barH = dp(72f).toInt()
        val fill = View(context).apply { background = box(context.getColor(fillColor), 8f) }
        val bar = FrameLayout(context).apply {
            background = box(context.getColor(R.color.reply_button), 8f)
            addView(fill, FrameLayout.LayoutParams(0, barH))
            addView(label(hold, bigSp * 0.8f, bold = true).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, barH))
        }
        var anim: ValueAnimator? = null
        bar.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    anim?.cancel()
                    anim = ValueAnimator.ofInt(0, bar.width).setDuration(HOLD_MS).apply {
                        addUpdateListener { fill.layoutParams = fill.layoutParams.apply { width = it.animatedValue as Int } }
                        addListener(object : AnimatorListenerAdapter() {
                            private var cancelled = false
                            override fun onAnimationCancel(a: Animator) { cancelled = true }
                            override fun onAnimationEnd(a: Animator) {
                                // the bar must still be on screen: a new popup in its place is not a "send" (check 19/12/2026)
                                if (cancelled || !bar.isAttachedToWindow) return
                                remove()
                                action()
                            }
                        })
                        start()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    anim?.cancel(); anim = null
                    fill.layoutParams = fill.layoutParams.apply { width = 0 }
                }
            }
            true
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = box(context.getColor(R.color.reply_panel))
            addView(label(verb, smallSp, bold = true))
            addView(label(what, bigSp, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(label(detail, smallSp).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(bar, rowParams())
            addView(button("Cancel", smallSp, 0xFF000000.toInt()) { remove() }, rowParams())
        }
        overlay(root, CONFIRM_MS)
    }

    /** How a quick reply (or a silence: [what]) went, in a short popup at the bottom. Callable from any thread. */
    fun result(ok: Boolean, text: String, what: String = "Quick reply") = show(text, what, if (ok) R.color.reply_ok else R.color.reply_fail)

    /**
     * The last messages, newest first, from a tap on the Messages field (21/11/2026): each in the colour
     * of its app, in the chosen text size. A tap closes it, or [LIST_DISMISS_MS]. Callable from any thread.
     */
    fun showList(entries: List<MessageLog.Entry>, color: (String) -> Int) = messageTurn.request(PopupTurn.PRIORITY_MESSAGE,
        LIST_DISMISS_MS, maxWaitMs = MESSAGE_MAX_WAIT_MS) {
        removeView()
        val (bigSp, smallSp) = sizes()
        val pad = dp(12f).toInt()
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply { cornerRadius = dp(10f); setColor(0xF0202020.toInt()) }
            addView(TextView(context).apply {
                text = if (entries.isEmpty()) "No messages in this ride" else "MESSAGES (last ${entries.size})"
                textSize = smallSp; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFFFFFFFF.toInt())
            })
            entries.forEach { e ->
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    val p = dp(8f).toInt()
                    setPadding(p, p, p, p)
                    background = GradientDrawable().apply { cornerRadius = dp(8f); setColor(context.getColor(color(e.app))) }
                    addView(TextView(context).apply {
                        text = "${MessagesDataType.hhmm(e.at)}  ${e.app}" + if (e.title.isNotEmpty()) "  ·  ${e.title}" else ""
                        textSize = smallSp; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFFFFFFFF.toInt())
                        // Two lines: a group name does not fit after the time and the app ("Ride gro…", 21/11)
                        maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    if (e.text.isNotEmpty()) addView(TextView(context).apply {
                        text = e.text
                        textSize = bigSp * 0.8f; setTextColor(0xFFFFFFFF.toInt())
                        maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    setOnClickListener { remove() }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(6f).toInt() })
            }
            setOnClickListener { remove() }
        }
        val root = android.widget.ScrollView(context).apply { addView(list) }
        val params = WindowManager.LayoutParams(
            besideRadar(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            verticalMargin = 0.03f
        }
        runCatching { wm.addView(root, params) }.onSuccess {
            current = root
            main.postDelayed({ if (current === root) remove() }, LIST_DISMISS_MS)
        }.onFailure { messageTurn.done() }
    }

    // The alarm is a view of its own: a message arriving meanwhile must not close it
    private var alarm: View? = null

    /** The screen red until a tap (all but the radar bar); then [onClose]. Callable from any thread. */
    fun alarm(title: String, detail: String, onClose: () -> Unit) = alarmTurn.request(PopupTurn.PRIORITY_INREACH_ALARM, ALARM_HOLD_MS) {
        alarm?.let { runCatching { wm.removeView(it) } }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val pad = dp(16f).toInt()
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(0xFFD50000.toInt())
            addView(TextView(context).apply {
                text = title; textSize = 34f; gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD); setTextColor(0xFFFFFFFF.toInt())
            })
            addView(TextView(context).apply {
                text = detail + "\n\nTap to close"; textSize = 20f; gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt()); setPadding(0, pad, 0, 0)
            })
            setOnClickListener {
                if (alarm === this) { runCatching { wm.removeView(this) }; alarm = null; alarmTurn.done(); onClose() }
            }
        }
        val params = WindowManager.LayoutParams(
            besideRadar(),
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE,
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        runCatching { wm.addView(root, params) }.onSuccess { alarm = root }.onFailure { alarmTurn.done() }
    }

    fun remove() {
        removeView()
        messageTurn.done()
    }

    /** The service or the app is gone: both popups off the screen, the turns given back, their receivers off (Gemini 12.A.6). */
    fun close() = main.post {
        removeView()
        alarm?.let { runCatching { wm.removeView(it) } }; alarm = null
        main.removeCallbacksAndMessages(null)
        messageTurn.close(); alarmTurn.close()
    }

    private fun removeView() {
        current?.let { runCatching { wm.removeView(it) } }
        current = null
    }

    private fun dp(v: Float) = v * context.resources.displayMetrics.density

    // Popup width between the radar strips on both edges (the radar bar is on the left, or on the right where riders keep left)
    private fun besideRadar(): Int {
        val width = context.resources.displayMetrics.widthPixels
        return width - 2 * (width * RADAR_STRIP).toInt()
    }
}
