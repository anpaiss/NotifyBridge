package com.anpaiss.notifybridge.karoo

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.DataPoint
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.ViewConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The Messages field (21/11/2026): how many messages came in this ride and who
 * sent the last one, at what time. A tap opens the last [MessageLog.MAX]
 * ([MessagePopup.showList]); not in the profile editor preview.
 */
class MessagesDataType(extension: String) : DataTypeImpl(extension, TYPE_ID) {

    companion object {
        const val TYPE_ID = "messages"
        /** The field's look, the same choice as in every extension of ours; Classic = the look before. */
        const val FIELD_STYLE = "field_style"
        private val HHMM = SimpleDateFormat("HH:mm", Locale.ROOT)
        fun hhmm(t: Long): String = HHMM.format(Date(t))
    }

    private val main = Handler(Looper.getMainLooper())

    override fun startStream(emitter: Emitter<StreamState>) {
        val send = { emitter.onNext(StreamState.Streaming(DataPoint(dataTypeId, mapOf(DataType.Field.SINGLE to MessageLog.count.toDouble())))) }
        main.post { MessageLog.listen(send); send() }
        emitter.setCancellable { main.post { MessageLog.unlisten(send) } }
    }

    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        val density = context.resources.displayMetrics.density
        val heightDp = config.viewSize.second / density
        val tap = if (config.preview) null else PendingIntent.getBroadcast(context, 0,
            Intent(context, MessagesTapReceiver::class.java).setAction(MessagesTapReceiver.ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        emitter.onNext(UpdateGraphicConfig(showHeader = false))
        // the panels' look (Andrea 17/12/2026, "stili COERENTI"): the style and the night redraw at once
        val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        var style = com.anpaiss.karoopanels.PanelStyle.of(prefs.getString(FIELD_STYLE, null))
        var night = com.anpaiss.karoopanels.PanelTheme.isNight(context.resources.configuration)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.SupervisorJob())
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        val draw: () -> Unit = draw@{
            if (closed.get()) return@draw   // a message after the field was removed (Antigravity, Stili 05)
            val last = MessageLog.all().firstOrNull()
            val count = if (config.preview) 3 else MessageLog.count
            val sub = when {
                config.preview -> "Emma · 14:05"
                last == null -> "none yet"
                else -> "${last.title.ifEmpty { last.app }} · ${hhmm(last.at)}"
            }
            if (style.isPanel) {
                val (w, h) = config.viewSize
                val side = w >= com.anpaiss.karoopanels.PanelLayout.SIDE_MIN_W
                val m = com.anpaiss.karoopanels.PanelModel(w = w, h = h,
                    wants = com.anpaiss.karoopanels.PanelLayout.Wants(side = side, bar = false, graph = false),
                    title = if (side) "MESSAGES" else "MESSAGES · $sub", text = count.toString(), template = "00",
                    align = com.anpaiss.karoopanels.Align.CENTER, font = com.anpaiss.karoopanels.NumberFont.CONDENSED,
                    digitH = 0f, textZone = null, missing = false, side = if (side) listOf("" to sub) else emptyList(),
                    bar = null, graph = null, edge = null, split = null, night = night)
                emitter.updateView(com.anpaiss.karoopanels.PanelView.field(context,
                    m.copy(digitH = com.anpaiss.karoopanels.PanelView.digitHeight(context, m)), band = false, tap = tap))
                return@draw
            }
            val valueSp = (heightDp * 0.40f).coerceIn(16f, 60f)
            val small = heightDp < 60f
            val views = RemoteViews(context.packageName, R.layout.view_messages)
            views.setTextViewText(R.id.tv_value, count.toString())
            views.setTextViewText(R.id.tv_sub, sub)
            views.setTextViewTextSize(R.id.tv_caption, TypedValue.COMPLEX_UNIT_SP, (valueSp * 0.32f).coerceIn(10f, 16f))
            views.setTextViewTextSize(R.id.tv_value, TypedValue.COMPLEX_UNIT_SP, valueSp)
            views.setTextViewTextSize(R.id.tv_sub, TypedValue.COMPLEX_UNIT_SP, (valueSp * 0.40f).coerceIn(10f, 20f))
            views.setViewVisibility(R.id.tv_caption, if (small) View.GONE else View.VISIBLE)
            tap?.let { views.setOnClickPendingIntent(R.id.field_root, it) }
            emitter.updateView(views)
        }
        val styleListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == FIELD_STYLE) { style = com.anpaiss.karoopanels.PanelStyle.of(p.getString(FIELD_STYLE, null)); draw() }
        }
        main.post { MessageLog.listen(draw); prefs.registerOnSharedPreferenceChangeListener(styleListener); draw() }
        scope.launch {
            com.anpaiss.karoopanels.PanelNight.of(context, config.preview).collect { if (it != night) { night = it; draw() } }
        }
        emitter.setCancellable {
            closed.set(true)
            scope.cancel()
            main.post { MessageLog.unlisten(draw); prefs.unregisterOnSharedPreferenceChangeListener(styleListener) }
        }
    }

}

/** Target of the tap on the Messages field: a broadcast into our own process, as in boschRange. */
class MessagesTapReceiver : BroadcastReceiver() {
    companion object { const val ACTION = "com.anpaiss.notifybridge.karoo.MESSAGES_TAP" }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        BridgeExtension.instance?.showMessages()
    }
}
