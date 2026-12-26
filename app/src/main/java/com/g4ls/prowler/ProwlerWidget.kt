package com.g4ls.prowler

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Guard, last movement and today's numbers. The button turns the guard on or off; refresh asks the sensor again. */
class ProwlerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Link.init(context)
        ids.forEach { manager.updateAppWidget(it, views(context)) }
        ask(context) { Link.poll() }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            REFRESH -> { Link.init(context); ask(context) { Link.poll() } }
            TOGGLE -> {
                Link.init(context)
                ask(context) {
                    val s = Link.poll()
                    if (s != null) if (s.armed) Link.command("disarm") else Link.command("arm", "delay" to 60)
                }
            }
        }
    }

    private fun ask(context: Context, block: suspend () -> Unit) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try { withTimeoutOrNull(9000) { block() } } finally { refresh(context); pending.finish() }
        }
    }

    companion object {
        private const val REFRESH = "com.g4ls.prowler.REFRESH"
        private const val TOGGLE = "com.g4ls.prowler.TOGGLE"
        private const val SOFT_RED = 0xFFFF7A86.toInt()
        private const val GREY = 0xFFA7989B.toInt()

        fun refresh(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            val ids = m.getAppWidgetIds(ComponentName(c, ProwlerWidget::class.java))
            if (ids.isNotEmpty()) views(c).let { v -> ids.forEach { m.updateAppWidget(it, v) } }
        }

        private fun views(c: Context) = RemoteViews(mapOf(
            SizeF(180f, 60f) to build(c, false),
            SizeF(180f, 120f) to build(c, true)
        ))

        private fun build(c: Context, tiles: Boolean): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.widget)
            val s = Link.status
            val armed = s?.armed ?: Link.store.armed
            v.setImageViewResource(R.id.w_eye, if (armed) R.drawable.widget_eye else R.drawable.widget_eye_off)
            v.setTextViewText(R.id.w_status, t(when {
                !Link.paired -> "Not set up"
                s?.motion == true -> "Movement"
                armed -> "Guard on"
                else -> "Guard off"
            }))
            v.setTextColor(R.id.w_status, if (armed || s?.motion == true) SOFT_RED else GREY)
            val seen = Link.store.seen
            v.setTextViewText(R.id.w_sub, if (seen == 0L) t("Tap to set up") else if (s != null) t("Updated") + " " + clock(seen / 1000) else t("Last seen") + " " + clock(seen / 1000))
            v.setTextViewText(R.id.w_button, t(if (armed) "Turn off" else "Turn on"))
            v.setInt(R.id.w_button, "setBackgroundResource", if (armed) R.drawable.widget_button_off else R.drawable.widget_button)
            v.setViewVisibility(R.id.w_button, if (Link.paired) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.w_tiles, if (tiles) View.VISIBLE else View.GONE)
            val today = Link.day(0)
            v.setTextViewText(R.id.w_last_v, Link.movements.firstOrNull()?.let { clock(it.start) } ?: "–")
            v.setTextViewText(R.id.w_last_l, t("last movement"))
            v.setTextViewText(R.id.w_today_v, today.size.toString())
            v.setTextViewText(R.id.w_today_l, t("today"))
            v.setTextViewText(R.id.w_time_v, span(today.sumOf { it.secs }))
            v.setTextViewText(R.id.w_time_l, t("in motion"))
            v.setInt(R.id.w_last, "setBackgroundResource", if (s?.motion == true) R.drawable.widget_tile_alert else R.drawable.widget_tile)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), flags))
            v.setOnClickPendingIntent(R.id.w_refresh, PendingIntent.getBroadcast(c, 2, Intent(c, ProwlerWidget::class.java).setAction(REFRESH), flags))
            v.setOnClickPendingIntent(R.id.w_button, PendingIntent.getBroadcast(c, 3, Intent(c, ProwlerWidget::class.java).setAction(TOGGLE), flags))
            return v
        }
    }
}

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
fun clock(epoch: Long): String = Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()).format(CLOCK)

/** 40 s, 12 min, 1 h 5 min. */
fun span(secs: Int): String = when {
    secs < 60 -> "$secs ${t("s")}"
    secs < 3600 -> "${secs / 60} ${t("min")}"
    else -> "${secs / 3600} ${t("h")} ${secs / 60 % 60} ${t("min")}"
}
