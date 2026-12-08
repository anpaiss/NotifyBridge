// Copy of KarooSwitches 0.5.0 (popupturn), same broadcast contract: keep the two in
// step. NotifyBridge does not take the library because its manifest brings the
// signature permission com.anpaiss.karooswitches.CONTROL, and a NotifyBridge signed
// with another key than the extensions already installed would not install
// (INSTALL_FAILED_DUPLICATE_PERMISSION).

package com.anpaiss.notifybridge.karoo.popupturn

/**
 * One popup at a time across our extensions, the decision part: pure Kotlin, no
 * Android, the clock injected. [PopupTurn] wires it to the broadcasts.
 *
 * Each popup (a [self] name, e.g. "bettereta.mta") tells the others three things:
 * CLAIM (it wants the screen, for a short window), SHOWN (it is on screen, until
 * an expiry) and GONE. Every entry carries an expiry, so an app that crashed with
 * its popup up never blocks the others for longer than that.
 *
 * A request shows at once when nothing else is on screen and no claim of a higher
 * priority arrives during the claim window; otherwise it waits for the GONE (or the
 * expiry) and claims again. While waiting it is looked at again every second, so a
 * request whose reason is gone ([request]'s stillWanted) or that waited too long
 * is dropped instead of appearing late.
 *
 * A request from [PREEMPTS_FROM] up (MTA, ice, alarm) does not wait for a popup of
 * [YIELDS_UP_TO] or less (a phone message): it claims at once, and that popup makes
 * way ([onYield]: it closes, its GONE gives the turn). A stream of messages must
 * never keep an ice warning off the screen.
 *
 * All calls on one thread (the main one in [PopupTurn]).
 */
class PopupTurnLogic(
    private val self: String,
    private val clock: () -> Long,
    private val port: Port,
    /** Our popup is asked to make way for a more urgent one: close it (which ends in [done]). */
    private val onYield: () -> Unit = {},
) {
    interface Port {
        /** Tell the others: [state] CLAIM, SHOWN or GONE, valid until [expiresAt] (clock time). */
        fun announce(state: String, priority: Int, expiresAt: Long)
        /** Call [tick] at [time] (clock time); a later call replaces an earlier one. */
        fun wakeAt(time: Long)
        fun log(message: String)
    }

    companion object {
        const val CLAIM = "CLAIM"
        const val SHOWN = "SHOWN"
        const val GONE = "GONE"
        const val CLAIM_WINDOW_MS = 300L
        /** Added to a popup's own timeout in its SHOWN expiry. */
        const val MARGIN_MS = 5_000L
        /** A waiting request looks again at least this often (stillWanted, max wait). */
        const val RECHECK_MS = 1_000L
        const val NO_LIMIT = Long.MAX_VALUE
        /** A request of this priority or more does not wait for a popup of [YIELDS_UP_TO] or less on screen. */
        const val PREEMPTS_FROM = 50
        const val YIELDS_UP_TO = 10
        /** [Outcome.result]: on screen, given up (no longer wanted or waited too long), cancelled by [done]. */
        const val RESULT_SHOWN = "SHOWN"
        const val RESULT_DROPPED = "DROPPED"
        const val RESULT_CANCELLED = "CANCELLED"
    }

    /** How a request ended: [result] after [waitedMs]; [preempted] the popup it asked to make way, if any. */
    class Outcome(val result: String, val waitedMs: Long, val preempted: String?)

    private class Entry(val state: String, val priority: Int, val expiresAt: Long)
    private val others = HashMap<String, Entry>()

    private class Request(
        val priority: Int, val holdMs: Long, val requestedAt: Long, val deadline: Long,
        val stillWanted: () -> Boolean, val outcome: (Outcome) -> Unit, val show: () -> Unit,
    )
    private var pending: Request? = null
    private var claimEndsAt = 0L          // 0 = not claiming
    private var waitingFor: String? = null   // last blocker logged, one line per blocker
    private var holdPriority = 0
    private var holdExpiresAt = 0L
    private var preempting: String? = null   // the popup on screen asked to make way for the pending request

    /** True while our popup has the screen (between the turn and [done]). */
    var holding = false
        private set

    /**
     * Our popup wants the screen for [holdMs] (its own auto-dismiss); [show] runs when
     * it gets the turn. A request while we already hold the screen shows at once (the
     * popup replaces its content, as before); one while waiting replaces the waiting one.
     * [outcome] tells how it ended (for a log).
     */
    fun request(priority: Int, holdMs: Long, maxWaitMs: Long = NO_LIMIT,
                stillWanted: () -> Boolean = { true }, outcome: (Outcome) -> Unit = {}, show: () -> Unit) {
        val now = clock()
        if (holding) {
            holdPriority = priority
            holdExpiresAt = now + holdMs + MARGIN_MS
            port.announce(SHOWN, priority, holdExpiresAt)
            outcome(Outcome(RESULT_SHOWN, 0L, null))
            show()
            return
        }
        val deadline = if (maxWaitMs == NO_LIMIT) NO_LIMIT else now + maxWaitMs
        pending = Request(priority, holdMs, pending?.requestedAt ?: now, deadline, stillWanted, outcome, show)
        evaluate()
    }

    /** Our popup is gone (closed, timed out, failed to show), or the request is no longer wanted. */
    fun done() {
        if (holding) {
            holding = false
            port.announce(GONE, holdPriority, clock())
        } else if (pending != null) {
            val r = pending!!
            port.log("Popup $self: request cancelled while waiting")
            if (claimEndsAt != 0L) port.announce(GONE, r.priority, clock())
            pending = null
            claimEndsAt = 0L
            waitingFor = null
            r.outcome(Outcome(RESULT_CANCELLED, clock() - r.requestedAt, preempting))
            preempting = null
        }
    }

    /** A CLAIM / SHOWN / GONE of another popup (ours are ignored). */
    fun onRemote(name: String, state: String, priority: Int, expiresAt: Long) {
        if (name == self) return
        if (state == GONE) others.remove(name) else others[name] = Entry(state, priority, expiresAt)
        // A newcomer claiming (or an app just restarted) learns that we are on screen
        if (state == CLAIM && holding) {
            port.announce(SHOWN, holdPriority, holdExpiresAt)
            if (holdPriority <= YIELDS_UP_TO && priority >= PREEMPTS_FROM) {
                port.log("Popup $self makes way for $name ($priority)")
                onYield()
            }
        }
        if (pending != null) evaluate()
    }

    fun tick() {
        if (pending != null) evaluate()
    }

    private fun evaluate() {
        val r = pending ?: return
        val now = clock()
        if (!r.stillWanted()) return drop(r, now, "no longer needed")
        if (now >= r.deadline) return drop(r, now, "waited longer than ${(r.deadline - r.requestedAt) / 1000} s")
        others.entries.removeAll { it.value.expiresAt <= now }

        val shown = others.entries.filter { it.value.state == SHOWN }.minByOrNull { it.value.expiresAt }
        if (shown != null) {
            if (preempting == null && r.priority >= PREEMPTS_FROM && shown.value.priority <= YIELDS_UP_TO) {
                // Not behind a message: claim now, the message makes way (its GONE comes within the claim window)
                preempting = shown.key
                claimEndsAt = now + CLAIM_WINDOW_MS
                port.log("Popup $self asks ${shown.key} to make way")
                port.announce(CLAIM, r.priority, claimEndsAt + CLAIM_WINDOW_MS)
            } else if (now >= claimEndsAt) claimEndsAt = 0L
            return wait(r, now, "${shown.key} on screen", shown.value.expiresAt)
        }
        // our claim no longer valid for the others (a make-way claim that went unanswered): claim again
        if (claimEndsAt == 0L || now >= claimEndsAt + CLAIM_WINDOW_MS) {
            val end = now + CLAIM_WINDOW_MS
            claimEndsAt = end
            port.announce(CLAIM, r.priority, end + CLAIM_WINDOW_MS)
            port.wakeAt(end)
            return
        }
        if (now < claimEndsAt) { port.wakeAt(claimEndsAt); return }

        val outranking = others.entries
            .filter { it.value.state == CLAIM && outranks(it.key, it.value.priority, r.priority) }
            .minByOrNull { it.value.expiresAt }
        if (outranking != null) {
            claimEndsAt = 0L
            return wait(r, now, "${outranking.key} claimed the turn", outranking.value.expiresAt)
        }

        pending = null
        claimEndsAt = 0L
        holding = true
        holdPriority = r.priority
        holdExpiresAt = now + r.holdMs + MARGIN_MS
        port.announce(SHOWN, r.priority, holdExpiresAt)
        if (waitingFor != null) port.log("Popup $self gets its turn after %.1f s".format(java.util.Locale.ROOT, (now - r.requestedAt) / 1000.0))
        waitingFor = null
        r.outcome(Outcome(RESULT_SHOWN, now - r.requestedAt, preempting))
        preempting = null
        r.show()
    }

    /** Higher priority first; same priority: the smaller name, so both sides agree. */
    private fun outranks(name: String, priority: Int, ours: Int): Boolean =
        priority > ours || (priority == ours && name < self)

    private fun wait(r: Request, now: Long, why: String, until: Long) {
        val blocker = why.substringBefore(' ')
        if (waitingFor != blocker) {
            waitingFor = blocker
            port.log("Popup $self waits: $why")
        }
        port.wakeAt(minOf(until, r.deadline, now + RECHECK_MS))
    }

    private fun drop(r: Request, now: Long, why: String) {
        port.log("Popup $self dropped after %.1f s: $why".format(java.util.Locale.ROOT, (now - r.requestedAt) / 1000.0))
        if (claimEndsAt != 0L) port.announce(GONE, r.priority, now)
        pending = null
        claimEndsAt = 0L
        waitingFor = null
        r.outcome(Outcome(RESULT_DROPPED, now - r.requestedAt, preempting))
        preempting = null
    }
}
