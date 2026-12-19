package com.anpaiss.notifybridge.karoo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.models.InRideAlert
import io.hammerhead.karooext.models.PlayBeepPattern
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.SystemNotification
import org.json.JSONObject
import android.util.Base64
import java.security.KeyPair
import java.util.UUID

/**
 * The Karoo side: finds the phone by the service it advertises (the phone's
 * address changes, the service does not), subscribes to its message
 * characteristic and shows each message, opened with the key of the pairing
 * ([PairCrypto]), as our popup or a Karoo alert. After each connection it tells
 * the phone which key it holds (hello). GATT operations go one at a time
 * through a queue: Android drops a second one sent before the first is answered.
 */
@SuppressLint("MissingPermission")
class BridgeExtension : KarooExtension("notifybridge", BuildConfig.VERSION_NAME) {

    companion object {
        val SERVICE: UUID = UUID.fromString("00000101-6b61-726f-6f00-616e70616973")
        val MESSAGE: UUID = UUID.fromString("00000102-6b61-726f-6f00-616e70616973")
        val CCCD: UUID    = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val PAIR: UUID    = UUID.fromString("00000103-6b61-726f-6f00-616e70616973")
        private const val PAIR_TIMEOUT_MS = 120_000L
        private const val PAIR_WAIT_S = 20
        // A message older than this is dropped: one recorded on the air cannot be shown again later
        private const val MAX_AGE_MS = 5 * 60_000L

        @Volatile var instance: BridgeExtension? = null
        /** The link and the pairing in a few words, for the app's first line. */
        @Volatile var linkState: String = "looking for the phone"

        /** The app's side of a pairing; called on the main thread. */
        interface PairUi {
            fun code(code: String)
            fun waiting()
            fun done(ok: Boolean, message: String)
        }
        @Volatile var pairUi: PairUi? = null

        // A message: two short high beeps. A call: three rings of two alternating tones, unlike any Karoo sound
        private fun tone(hz: Int?, ms: Int) = PlayBeepPattern.Tone(frequency = hz, durationMs = ms)
        val MESSAGE_BEEP = listOf(tone(2000, 80), tone(null, 60), tone(2000, 80))
        // A siren of two high tones, every 10 s until the alarm is closed: not to be missed
        val INREACH_BEEP = List(6) { listOf(tone(2600, 120), tone(1800, 120)) }.flatten()
        private const val INREACH_REPEAT_MS = 10_000L
        private const val INREACH_REPEAT_MAX = 60            // 10 min, then quiet: the Karoo may be left alone
        private const val INREACH_DELAY_MS = 90_000L     // the phone's link and its first check come within a minute
        private const val INREACH_SCAN_MS = 20_000L
        val CALL_BEEP = List(3) { listOf(tone(1300, 150), tone(1000, 150), tone(1300, 150), tone(null, 350)) }.flatten()
    }

    override val types by lazy { listOf(MessagesDataType(extension)) }

    private lateinit var karoo: KarooSystemService
    private lateinit var manager: BluetoothManager
    private lateinit var popup: MessagePopup
    private val main = Handler(Looper.getMainLooper())
    // Read on the Bluetooth threads too (Gemini 12.A.7)
    @Volatile private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var scanFast = false
    private var lostAt = 0L
    @Volatile private var count = 0
    @Volatile private var destroyed = false
    private var subscribed = false   // the ride state consumer, once (karoo-ext registers it again by itself after a reconnect)
    /** The nonces of the last messages: one recorded on the air and sent again within its 5 minutes is not shown twice. */
    private val seenNonces = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Unit>) = size > 100
    }
    /** A write of PAIR failed: the read queued after it would get the answer to an earlier one (Gemini 12.A.7). */
    @Volatile private var pairWriteFailed = false
    private var checkPending = false
    @Volatile private var riding = false
    // The inReach as the phone last told it: its address (kept across restarts) and whether it is connected there
    private var inReachAddress: String? = null
    private var inReachUp = false
    private var inReachAt = 0L
    private val prefs by lazy { getSharedPreferences("bridge", Context.MODE_PRIVATE) }
    // The key of the pairing, once the phone said it knows it (hello); null: nothing is shown
    @Volatile private var session: ByteArray? = null
    private class Pairing(val keys: KeyPair) { var result: PairCrypto.Paired? = null; var confirmed = false }
    private var pairing: Pairing? = null
    // The quick reply texts as the phone last said them (its check, every minute); empty: replies off there
    @Volatile private var replyTexts: List<String> = emptyList()

    private fun storedKey(): ByteArray? = prefs.getString("pair_key", null)?.let { Base64.decode(it, Base64.NO_WRAP) }
    private fun storedId(): ByteArray? = prefs.getString("pair_id", null)?.let { Base64.decode(it, Base64.NO_WRAP) }

    // One GATT operation at a time: each returns false when it could not be sent, and the next one goes
    // when its callback came (opDone)
    private val ops = ArrayDeque<(BluetoothGatt) -> Boolean>()
    private var opBusy = false

    private fun enqueue(op: (BluetoothGatt) -> Boolean) { main.post { ops.addLast(op); runOps() } }

    private fun runOps() {
        if (opBusy) return
        val g = gatt ?: run { ops.clear(); return }
        while (ops.isNotEmpty()) if (ops.removeFirst()(g)) { opBusy = true; return }
    }

    private fun opDone() { main.post { opBusy = false; runOps() } }

    @Suppress("DEPRECATION")   // the Karoo runs Android 12: the Android 13 writeCharacteristic(ch, value, type) does not exist there
    private fun write(uuid: UUID, value: ByteArray) = enqueue { g ->
        val ch = g.getService(SERVICE)?.getCharacteristic(uuid) ?: return@enqueue false
        ch.value = value
        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        g.writeCharacteristic(ch)
    }

    private fun read(uuid: UUID) = enqueue { g ->
        if (uuid == PAIR && pairWriteFailed) { pairWriteFailed = false; FileLog.w("read of PAIR skipped: its write failed"); return@enqueue false }
        val ch = g.getService(SERVICE)?.getCharacteristic(uuid) ?: return@enqueue false
        g.readCharacteristic(ch)
    }

    /** "PAIR WITH PHONE" in the app: the phone must have "Pair a Karoo" open. */
    fun startPairing() = main.post { main.removeCallbacks(pairWaitTick); pairWait = PAIR_WAIT_S; pairAttempt() }

    // No link yet (a fresh install: the phone is found only once the Bluetooth permission is there, user report
    // 19/12/2026): look now and wait for it up to PAIR_WAIT_S seconds, instead of "No phone found" at once
    private var pairWait = 0
    private val pairWaitTick = Runnable { pairAttempt() }

    private fun pairAttempt() {
        if (destroyed) return
        if (gatt?.getService(SERVICE) == null) {
            if (pairWait == PAIR_WAIT_S) { FileLog.i("pairing: no link yet, looking for the phone"); lookNow() }
            if (pairWait-- > 0) main.postDelayed(pairWaitTick, 1_000L)
            else pairUi?.done(false, "No phone found: on the phone open NotifyBridge, tap Start bridge, then try again.")
            return
        }
        val p = Pairing(PairCrypto.newKeyPair())
        pairing = p
        FileLog.i("pairing started")
        write(PAIR, byteArrayOf(1) + PairCrypto.commit(p.keys.public.encoded))
        read(PAIR)
        main.removeCallbacks(pairTimeout)
        main.postDelayed(pairTimeout, PAIR_TIMEOUT_MS)
    }

    /** The user's answer to the code on the Karoo; then the phone's is awaited. */
    fun answerPairing(same: Boolean) = main.post {
        main.removeCallbacks(pairWaitTick)   // Cancel while still looking for the phone
        val p = pairing ?: return@post
        if (!same) { endPairing(false, "Pairing cancelled."); return@post }
        p.confirmed = true
        pairUi?.waiting()
        read(PAIR)
    }

    private val pairTimeout = Runnable { if (pairing != null) endPairing(false, "No answer from the phone: try again.") }

    private fun endPairing(ok: Boolean, message: String) {
        pairing = null
        main.removeCallbacks(pairTimeout)
        FileLog.i("pairing ${if (ok) "done" else "ended: $message"}")
        pairUi?.done(ok, message)
    }

    /** Quick reply: text [r] of the phone's list to message [id]; the phone answers on PAIR (8). */
    private fun sendReply(id: Int, r: Int) = main.post {
        val key = session
        if (gatt == null || key == null) { popup.result(false, "Not sent: no link to the phone"); return@post }
        FileLog.i("quick reply #${r + 1}: asking the phone")
        val body = JSONObject().put("id", id).put("r", r).put("t", System.currentTimeMillis()).toString().toByteArray()
        write(PAIR, byteArrayOf(7) + PairCrypto.seal(key, body))
        read(PAIR)
        main.removeCallbacks(replyTimeout)
        main.postDelayed(replyTimeout, 10_000L)
    }

    private val replyTimeout = Runnable { FileLog.i("quick reply: no answer"); popup.result(false, "Not sent: no answer from the phone") }

    // Silence a chat for the ride (29/11/2026): the phone turns its switch off and back on when we say the ride is over
    private var muteTo = ""
    // A chat was silenced on this ride: tell the phone at its end, again at the next link if it was down then
    // Kept in the prefs: the extension restarted mid-ride (a reinstall, the Karoo closing it) forgot it (29/11/2026)
    private var unmutePending: Boolean
        get() = prefs.getBoolean("unmute_pending", false)
        set(v) = prefs.edit().putBoolean("unmute_pending", v).apply()

    /** Silence the chat of message [id] until the end of the ride; the phone answers on PAIR (10). */
    private fun sendMute(id: Int, to: String) = main.post {
        val key = session
        if (gatt == null || key == null) { popup.result(false, "Not silenced: no link to the phone", "Silence"); return@post }
        FileLog.i("silence: asking the phone")
        muteTo = to
        val body = JSONObject().put("id", id).put("t", System.currentTimeMillis()).toString().toByteArray()
        write(PAIR, byteArrayOf(9) + PairCrypto.seal(key, body))
        read(PAIR)
        main.removeCallbacks(muteTimeout)
        main.postDelayed(muteTimeout, 10_000L)
    }

    private val muteTimeout = Runnable { FileLog.i("silence: no answer"); popup.result(false, "Not silenced: no answer from the phone", "Silence") }

    /** The ride is over: the phone switches the silenced chats back on. */
    private fun sendRideEnd() = main.post {
        val key = session ?: return@post
        if (gatt == null || !unmutePending) return@post
        FileLog.i("ride end: telling the phone")
        write(PAIR, byteArrayOf(11) + PairCrypto.seal(key, JSONObject().put("t", System.currentTimeMillis()).toString().toByteArray()))
        read(PAIR)
    }

    // The answers to our writes of PAIR, by their first byte (see BridgeService on the phone)
    private fun onPairReply(v: ByteArray) {
        if (v.isEmpty()) return
        when (v[0].toInt()) {
            2 -> { val p = pairing ?: return
                if (v.size == 1) { endPairing(false, "The phone is not waiting: tap Pair a Karoo on the phone first, then here."); return }
                val phonePub = v.copyOfRange(1, v.size)
                val mine = p.keys.public.encoded
                p.result = runCatching { PairCrypto.derive(p.keys, mine, phonePub) }.getOrNull()
                    ?: run { endPairing(false, "The phone's key is not valid."); return }
                write(PAIR, byteArrayOf(3) + mine)
                pairUi?.code(p.result!!.code) }
            4 -> { val p = pairing ?: return
                when (v.getOrNull(1)?.toInt()) {
                    1 -> { val r = p.result ?: return
                        prefs.edit().putString("pair_key", Base64.encodeToString(r.key, Base64.NO_WRAP))
                            .putString("pair_id", Base64.encodeToString(r.id, Base64.NO_WRAP)).apply()
                        session = r.key
                        linkState = "paired, connected"
                        endPairing(true, "Paired: messages now travel encrypted.") }
                    2 -> endPairing(false, "The phone refused the pairing, or the codes did not match.")
                    else -> if (p.confirmed) main.postDelayed({ if (pairing === p) read(PAIR) }, 1_000L)
                } }
            8 -> { main.removeCallbacks(replyTimeout)
                val code = v.getOrNull(1)?.toInt()
                FileLog.i("quick reply: answer $code")
                popup.result(code == 0, when (code) {
                    0 -> "Reply sent \u2713"
                    1 -> "Not sent: the message is no longer on the phone"
                    2 -> "Not sent: replies are off on the phone"
                    else -> "Not sent: the phone could not send it"
                }) }
            10 -> { main.removeCallbacks(muteTimeout)
                val code = v.getOrNull(1)?.toInt()
                FileLog.i("silence: answer $code")
                if (code == 0) unmutePending = true
                popup.result(code == 0, when (code) {
                    0 -> "Silenced: $muteTo, until the end of the ride"
                    1 -> "Not silenced: the phone no longer knows this message"
                    2 -> "Not silenced: silencing is off on the phone"
                    else -> "Not silenced: the phone could not do it"
                }, "Silence") }
            12 -> { FileLog.i("ride end: answer ${v.getOrNull(1)?.toInt()}")
                if (v.getOrNull(1)?.toInt() == 0 && !riding) unmutePending = false }
            6 -> { session = if (v.getOrNull(1)?.toInt() == 1) storedKey() else null
                linkState = if (session != null) "paired, connected" else "connected, but the phone does not know this Karoo: pair again"
                FileLog.i("hello: ${if (session != null) "paired" else "unknown to the phone"}")
                // The link was down at the end of the ride
                if (session != null && unmutePending && !riding) sendRideEnd() }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        com.anpaiss.karoopanels.PanelNight.set(newConfig)
    }

    override fun onCreate() {
        super.onCreate()
        com.anpaiss.karoopanels.PanelNight.set(resources.configuration)   // the panels follow the Karoo's day and night
        instance = this
        karoo = KarooSystemService(applicationContext)
        FileLog.init(this)
        FileLog.i("extension started")
        karoo.connect { ok ->
            // karoo-ext calls this again after a reconnect and keeps the consumer itself: once (Gemini 12.A.7)
            if (ok && synchronized(this) { !subscribed.also { subscribed = true } }) karoo.addConsumer(RideState.Params, { _ -> }, {}) { s: RideState ->
                val now = s !is RideState.Idle
                if (now != riding) FileLog.i(if (now) "ride started" else "ride ended")
                if (now && !riding) main.postDelayed(inReachCheck, INREACH_DELAY_MS)
                if (!now) main.removeCallbacks(inReachCheck)
                // The list of the Messages field lives only for the ride
                if (!now && riding) main.post { MessageLog.clear() }
                if (!now && riding && unmutePending) sendRideEnd()
                riding = now
            }
        }
        main.postDelayed(heartbeat, 15 * 60_000L)
        manager = getSystemService(BluetoothManager::class.java)
        popup = MessagePopup(this)
        inReachAddress = getSharedPreferences("bridge", Context.MODE_PRIVATE).getString("inreach", null)
        main.postDelayed({ startScan() }, 5_000)
    }

    // Every 15 min a line with the battery: the log shows the cost even when no message comes
    private val heartbeat = object : Runnable {
        override fun run() {
            FileLog.i("alive: link ${if (gatt != null) "up" else "down"}, $count received, ${if (riding) "riding" else "idle"}")
            main.postDelayed(this, 15 * 60_000L)
        }
    }

    /** Tap on the Messages field: the last messages over the ride screen. */
    fun showMessages() = main.post {
        if (popup.canShow()) popup.showList(MessageLog.all(), ::appColor)
    }

    // The popup takes the colour of the app it comes from, orange for the others
    private fun appColor(app: String) = when {
        app.contains("whatsapp", true) -> R.color.alert_whatsapp
        app.contains("telegram", true) -> R.color.alert_telegram
        else -> R.color.alert_bg
    }

    override fun onDestroy() {
        instance = null
        destroyed = true
        // Every runnable of ours: the timeouts, the slow-down, and a scan posted for later that would start an orphan one
        main.removeCallbacksAndMessages(null)
        stopInReachScan()
        FileLog.i("extension stopped")
        stopScan()
        runCatching { gatt?.close() }
        popup.close()
        karoo.disconnect()
        super.onDestroy()
    }

    // The first 2 min without the phone a full scan, to get it back at once; then the low power one,
    // less than half the radio time: a phone left at home or out of range costs little, and is found in seconds
    private fun startScan() {
        if (destroyed || scanning || gatt != null) return
        val s = manager.adapter?.bluetoothLeScanner ?: run { FileLog.w("no scanner"); main.postDelayed({ startScan() }, 30_000); return }
        if (lostAt == 0L) lostAt = System.currentTimeMillis()
        scanFast = System.currentTimeMillis() - lostAt < 2 * 60_000L
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(if (scanFast) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_POWER).build()
        runCatching { s.startScan(listOf(filter), settings, scanCallback) }
            .onFailure { FileLog.w("scan failed: ${it.message}"); main.postDelayed({ startScan() }, 30_000); return }
        scanning = true
        FileLog.i("looking for the phone${if (scanFast) "" else " (low power)"}")
        main.removeCallbacks(slowDown)
        if (scanFast) main.postDelayed(slowDown, lostAt + 2 * 60_000L - System.currentTimeMillis())
    }

    private val slowDown = Runnable { if (scanning && scanFast) { stopScan(); startScan() } }

    /** Look for the phone now, with the full scan: the Bluetooth permission was just given, or a pairing waits. */
    fun lookNow() = main.post {
        if (destroyed || gatt != null) return@post
        lostAt = 0L
        stopScan(); startScan()
    }

    private fun stopScan() {
        main.removeCallbacks(slowDown)
        if (scanning) runCatching { manager.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        scanning = false
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            main.post {
                if (gatt != null) return@post
                FileLog.i("phone found: ${result.device.address} rssi ${result.rssi}")
                stopScan()
                gatt = result.device.connectGatt(this@BridgeExtension, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            }
        }
        override fun onScanFailed(errorCode: Int) { FileLog.w("scan failed $errorCode"); scanning = false; main.postDelayed({ startScan() }, 30_000) }
    }

    // Every minute a read of the message characteristic: the phone answers whether we are still
    // subscribed. A link can look up while the phone's service restarted and forgot us
    private val check = object : Runnable {
        override fun run() {
            if (gatt == null) return
            if (checkPending) { retry("no answer to the check"); return }
            read(MESSAGE)
            checkPending = true
            main.postDelayed(this, 60_000)
        }
    }

    private fun retry(why: String) {
        FileLog.i("link lost ($why): looking again in 10 s")
        main.removeCallbacks(check)
        checkPending = false
        runCatching { gatt?.close() }
        gatt = null
        ops.clear(); opBusy = false
        session = null
        linkState = if (storedKey() != null) "paired, looking for the phone" else "not paired, looking for the phone"
        if (pairing != null) endPairing(false, "The link to the phone dropped: try again.")
        main.postDelayed({ startScan() }, 10_000)
    }

    // At the start of a ride: is the inReach on? Connected to the phone (the phone says so in its check)
    // or advertising (seen by a short scan for its address). Neither: a notice. No inReach paired: nothing
    private var inReachScanning = false

    private val inReachCheck = Runnable {
        if (!getSharedPreferences("bridge", Context.MODE_PRIVATE).getBoolean(MainActivity.INREACH_CHECK, false)) return@Runnable
        val address = inReachAddress ?: run { FileLog.i("inReach check on, but no inReach paired with the phone"); return@Runnable }
        // The phone's last answer, at most a couple of minutes old: an older "connected" says nothing about now
        if (inReachUp && System.currentTimeMillis() - inReachAt < 2 * 60_000L) { FileLog.i("inReach connected to the phone"); return@Runnable }
        val s = manager.adapter?.bluetoothLeScanner ?: return@Runnable
        val filter = ScanFilter.Builder().setDeviceAddress(address).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        if (runCatching { s.startScan(listOf(filter), settings, inReachScanCallback) }.isFailure) return@Runnable
        inReachScanning = true
        FileLog.i("inReach not connected to the phone: looking for it")
        main.postDelayed(inReachMissing, INREACH_SCAN_MS)
    }

    private val inReachMissing = Runnable {
        stopInReachScan()
        if (!riding) return@Runnable
        FileLog.i("inReach not found")
        val title = "inReach not found"; val detail = "Off, or its Bluetooth is off"
        if (popup.canShow()) popup.alarm(title, detail) { FileLog.i("inReach alarm closed"); main.removeCallbacks(siren) }
        else karoo.dispatch(InRideAlert(id = "notifybridge-inreach", icon = R.drawable.ic_bridge, title = title, detail = detail,
            autoDismissMs = null, backgroundColor = R.color.alert_inreach, textColor = R.color.alert_text))
        sirens = 0
        main.post(siren)
    }

    private var sirens = 0
    private val siren = object : Runnable {
        override fun run() {
            karoo.dispatch(PlayBeepPattern(INREACH_BEEP))
            if (++sirens < INREACH_REPEAT_MAX && popup.canShow()) main.postDelayed(this, INREACH_REPEAT_MS)
        }
    }

    private fun stopInReachScan() {
        main.removeCallbacks(inReachMissing)
        if (inReachScanning) runCatching { manager.adapter?.bluetoothLeScanner?.stopScan(inReachScanCallback) }
        inReachScanning = false
    }

    private val inReachScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            main.post { if (inReachScanning) { FileLog.i("inReach found: rssi ${result.rssi}"); stopInReachScan() } }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        // Each callback of a BluetoothGatt that retry() closed is dropped: a late "disconnected" of the old one
        // brought down the new link (Gemini 12.A.7)
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (g !== gatt) { FileLog.i("old link: state $newState ignored"); return@post }
                if (newState == BluetoothProfile.STATE_CONNECTED) { FileLog.i("connected"); g.requestMtu(247) }
                else retry("state $newState, status $status")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { if (g !== gatt) return; FileLog.i("mtu $mtu"); g.discoverServices() }

        // The phone's GATT server was reopened (Start bridge again): the characteristics we hold are stale and
        // the notifications on the new ones are dropped by Android without a word. Discover, subscribe, hello again
        override fun onServiceChanged(g: BluetoothGatt) {
            if (g !== gatt) return
            FileLog.i("phone's services changed: subscribing again")
            main.post { ops.clear(); opBusy = false; g.discoverServices() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            val ch = g.getService(SERVICE)?.getCharacteristic(MESSAGE)
            if (ch == null) { main.post { retry("service missing") }; return }
            g.setCharacteristicNotification(ch, true)
            enqueue { gg ->
                val d = gg.getService(SERVICE)?.getCharacteristic(MESSAGE)?.getDescriptor(CCCD) ?: return@enqueue false
                // The Karoo runs Android 12: the Android 13 writeDescriptor(d, value) does not exist there
                @Suppress("DEPRECATION")
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                gg.writeDescriptor(d)
            }
            FileLog.i("subscribed")
            // Hello: the id of our key, so the phone seals the messages with it; no pairing yet, none
            val id = storedId()
            if (id != null) { write(PAIR, byteArrayOf(5) + id); read(PAIR) }
            else { session = null; linkState = "connected, not paired: tap PAIR WITH PHONE" }
            // the first check soon, queued after the hello: a phone linked late in a ride tells about the inReach before
            // the start-of-ride check looks (a false alarm with the siren, check 19/12/2026); then every minute
            main.post { lostAt = 0L; main.removeCallbacks(check); checkPending = false; main.postDelayed(check, 5_000) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { if (g === gatt) opDone() }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (g !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) FileLog.w("write of ${ch.uuid} failed, status $status")
            if (ch.uuid == PAIR) pairWriteFailed = status != BluetoothGatt.GATT_SUCCESS
            opDone()
        }

        // Android 12 calls this form; the (g, ch, value, status) one only exists from Android 13
        @Deprecated("Android 12 callback")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) = onRead(g, ch, ch.value, status)

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) = onRead(g, ch, value, status)

        private fun onRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray?, status: Int) {
            if (g !== gatt) return
            opDone()
            if (ch.uuid == PAIR) { val v = value ?: return; main.post { onPairReply(v) }; return }
            onCheck(g, value, status)
        }

        private fun onCheck(g: BluetoothGatt, value: ByteArray?, status: Int) { main.post {
            checkPending = false
            // Sealed once paired; in clear it says only "subscribed" and "paired"
            val key = session
            val plain = value?.let { v -> key?.let { PairCrypto.open(it, v) } ?: v }
            val answer = runCatching { JSONObject(plain!!.decodeToString()) }.getOrNull()
            val subscribed = answer?.optBoolean("subscribed") ?: false
            // The phone restarted and lost our hello: say it again (a new subscription comes with it)
            // (only while we had a session: a phone that forgot this Karoo would otherwise be asked every minute)
            val lostHello = answer != null && key != null && !answer.optBoolean("paired", true)
            // The quick reply texts come only sealed, from the paired phone
            if (answer != null && key != null) replyTexts = answer.optJSONArray("rp")
                ?.let { a -> List(a.length()) { a.optString(it) }.filter { it.isNotEmpty() } }.orEmpty()
            answer?.optString("ir")?.takeIf { it.isNotEmpty() }?.let { ir ->
                if (ir != inReachAddress) {
                    inReachAddress = ir
                    getSharedPreferences("bridge", Context.MODE_PRIVATE).edit().putString("inreach", ir).apply()
                    FileLog.i("inReach paired with the phone: $ir")
                }
                inReachUp = answer.optBoolean("irUp")
                inReachAt = System.currentTimeMillis()
            }
            when {
                status != BluetoothGatt.GATT_SUCCESS -> retry("check failed, status $status")
                !subscribed || lostHello -> { FileLog.i("phone forgot the subscription: subscribing again"); g.discoverServices() }
            }
        } }

        // Android 12 calls this form; the (g, ch, value) one only exists from Android 13
        @Deprecated("Android 12 callback")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) { if (g === gatt) ch.value?.let { onMessage(it) } }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) { if (g === gatt) onMessage(value) }

        private fun onMessage(value: ByteArray) {
            val key = session ?: run { FileLog.i("message while not paired: dropped"); return }
            val plain = PairCrypto.open(key, value) ?: run { FileLog.w("message not sealed with our key: dropped"); return }
            val j = runCatching { JSONObject(plain.decodeToString()) }.getOrNull() ?: return
            val age = System.currentTimeMillis() - j.optLong("t", 0L)
            if (age !in -MAX_AGE_MS..MAX_AGE_MS) { FileLog.w("message ${age / 1000} s old: dropped"); return }
            // Within its 5 minutes, the same sealed packet again (its nonce): recorded and sent again (Gemini 12.B.3)
            val nonce = Base64.encodeToString(value.copyOf(minOf(value.size, 12)), Base64.NO_WRAP)
            if (synchronized(seenNonces) { seenNonces.put(nonce, Unit) != null }) { FileLog.w("message seen already: dropped"); return }
            count++
            val app = j.optString("app"); val title = j.optString("title"); val text = j.optString("text")
            FileLog.i("message #$count from $app (${value.size} B)")
            // The message is the large line, the app below
            val message = listOf(title, text).filter { it.isNotEmpty() }.joinToString(": ").ifEmpty { app }
            val at = System.currentTimeMillis()
            main.post { MessageLog.add(MessageLog.Entry(at, app, title, text)) }
            // Always in the Karoo's notification centre: the popup goes after a tap or 10 s, and one that
            // waited too long behind another popup is not shown at all; there they can be read again (21/11)
            karoo.dispatch(SystemNotification(
                id = "notifybridge-$count",
                header = app,
                message = if (title.isNotEmpty()) title else app,
                subText = text,
            ))
            // Riding: our popup at the bottom, or the Karoo's alert at the top without the overlay permission
            if (riding && popup.canShow()) {
                // A number from the phone: this message has a reply button there and replies are on ("r", missing from
                // phones before 29/11), and/or its chat can be silenced ("m")
                val id = j.optInt("id", 0)
                val texts = if (id != 0 && j.optInt("r", 1) == 1) replyTexts else emptyList()
                val canMute = id != 0 && j.optInt("m", 0) == 1
                val to = title.ifEmpty { app } + if (j.optInt("g", 0) == 1) " (group)" else ""
                val reply = if (texts.isNotEmpty() || canMute) MessagePopup.Reply(
                    to = to, texts = texts, send = { r -> sendReply(id, r) },
                    mute = if (canMute) { { sendMute(id, to) } } else null,
                ) else null
                // The sound with the popup: not while it waits for its turn behind another, nor if it never shows (Gemini 12.B.1)
                val beep = if (j.optBoolean("call")) CALL_BEEP else MESSAGE_BEEP
                popup.show(message, app, appColor(app), reply) { karoo.dispatch(PlayBeepPattern(beep)) }
            }
            else if (riding) karoo.dispatch(InRideAlert(
                id = "notifybridge-$count",
                icon = R.drawable.ic_bridge,
                title = message,
                detail = app,
                autoDismissMs = 10_000,
                backgroundColor = appColor(app),
                textColor = R.color.alert_text,
            ))
        }
    }
}
