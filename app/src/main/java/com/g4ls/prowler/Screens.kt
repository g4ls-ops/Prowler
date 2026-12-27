package com.g4ls.prowler

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private fun locale(): Locale = if (I18n.isId()) Locale.forLanguageTag("id-ID") else Locale.ENGLISH
private fun openBot(s: UiState) = s.host.openLink("https://t.me/${Link.store.bot}")

/* ---------- Home ---------- */

@Composable
fun HomeScreen(s: UiState) {
    val st = Link.status
    TabPage(null) {
        item {
            Row(Modifier.fillMaxWidth().heightIn(min = 42.dp).padding(top = 6.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                FineEye(Modifier.size(width = 42.dp, height = 31.dp), open = 1f, ambient = 0.6f)
                Spacer(Modifier.width(10.dp))
                Text("Prowler", color = Text1, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Spacer(Modifier.weight(1f))
                val on = st?.armed ?: Link.store.armed
                Text(t("Guard"), color = Text1, fontSize = 15.sp)
                Spacer(Modifier.width(6.dp))
                Text(t(if (on) "on" else "off"), color = if (on) AccentText else Text2, fontSize = 15.sp, style = Num)
            }
        }
        item { if (st != null) LiveCard(s, st) else AwayCard(s) }
        item { Section("Space", t("Open")) { s.space = true } }
        item { SpaceCard { s.space = true } }
        item { Section("Quick actions") }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val quiet = (st?.snooze ?: 0) > 0
                    QuickTile(Icons.Rounded.NotificationsPaused, if (quiet) "Alerts back on" else "Quiet for 1 h", Modifier.weight(1f), st != null) {
                        if (quiet) s.send("Alerts are back on", "snooze", "seconds" to 0) else s.send("Alerts quiet for 1 hour", "snooze", "seconds" to 3600)
                    }
                    QuickTile(Icons.Rounded.CenterFocusStrong, "Calibrate", Modifier.weight(1f), st != null) { calibrate(s) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickTile(Icons.Rounded.SmartToy, "Telegram bot", Modifier.weight(1f), Link.store.bot.isNotEmpty()) { openBot(s) }
                    QuickTile(Icons.Rounded.NotificationsActive, "Find sensor", Modifier.weight(1f), st?.buzzer == true) { s.send("The sensor is beeping", "find") }
                }
            }
        }
        item { Section("Today") }
        item { TodayCard() }
    }
}

@Composable
private fun QuickTile(icon: ImageVector, name: String, modifier: Modifier, on: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.clip(shape).background(Surface1.copy(alpha = LocalCardAlpha.current * if (on) 1f else 0.5f)).border(0.5.dp, Line, shape)
            .clickable(enabled = on, onClick = onClick).padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconChip(icon, 32.dp, if (on) AccentText else Text3)
        Spacer(Modifier.width(10.dp))
        Text(t(name), color = if (on) Text1 else Text2, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Small label, big coloured status, one line of detail, the eye on the right: the card that opens Tracer and Watcher. */
@Composable
private fun StatusTop(label: String, status: String, color: Color, detail: String, mood: Mood) {
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(t(label), color = Text2, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Text(t(status), color = color, fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp, lineHeight = 34.sp)
            Spacer(Modifier.height(4.dp))
            Text(detail, color = Text1, fontSize = 16.sp, lineHeight = 21.sp)
        }
        LiveEye(mood, Modifier.size(width = 92.dp, height = 69.dp).offset(x = 8.dp, y = (-4).dp), ambient = 0.9f, animate = LocalAnimations.current)
    }
}

@Composable
private fun LiveCard(s: UiState, st: Status) {
    val (status, color, mood) = when {
        st.calibrating -> Triple("Learning the room", Text1, Mood.SCAN)
        !st.sensing && !st.motion -> Triple("No readings", Danger, Mood.SCAN)
        st.motion -> Triple("Movement", AccentText, Mood.ALERT)
        else -> Triple("Quiet", Text1, Mood.CALM)
    }
    val detail = when {
        st.calibrating -> if (st.calPct == 0) t("Starting. Leave the room now.") else "${st.calPct}%, " + t("keep the room empty")
        !st.sensing && !st.motion -> t("The router is not answering the sensor")
        st.motion && st.activity != Activity.NOBODY -> t(st.activity.label) + ", " + span(st.motionS)
        st.motion -> t("For") + " " + span(st.motionS)
        st.activity == Activity.STILL -> t("Someone seems to be there, still")
        else -> Link.movements.firstOrNull()?.let { t("Last movement") + " " + moment(it.start) } ?: t("Nothing has moved yet")
    }
    Panel(glow = if (st.motion) Accent else null, borderColor = if (st.motion) Accent.copy(alpha = 0.5f) else Line) {
        StatusTop("Room", status, color, detail, mood)
        Spacer(Modifier.height(14.dp))
        Trace(Link.trace, st.motion, Modifier.fillMaxWidth().height(84.dp))
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(t("last minute"), color = Text3, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(t("dashed line = movement"), color = Text3, fontSize = 11.sp)
        }
        Spacer(Modifier.height(16.dp))
        if (st.armed) {
            if (st.armIn > 0) Text(t("Guard on in") + " ${st.armIn} ${t("s")}", color = AccentText, fontSize = 14.sp, modifier = Modifier.padding(bottom = 10.dp))
            else if (st.snooze > 0) Text(t("Alerts quiet for") + " " + span(st.snooze), color = Danger, fontSize = 14.sp, modifier = Modifier.padding(bottom = 10.dp))
            GhostButton("Turn guard off", Icons.Rounded.LockOpen) { s.send("Guard off", "disarm") }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Turn guard on", Modifier.weight(1f), icon = Icons.Rounded.Shield) { s.send("Guard on in 60 seconds", "arm", "delay" to 60) }
            GhostButton("Now", null, Modifier) { s.send("Guard on", "arm", "delay" to 0) }
        }
    }
}

@Composable
private fun GhostButton(label: String, icon: ImageVector?, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) {
    val pill = RoundedCornerShape(50)
    Row(modifier.clip(pill).background(Color.White.copy(alpha = 0.05f)).border(1.dp, Line2, pill).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, contentDescription = null, tint = Text1, modifier = Modifier.size(17.dp)); Spacer(Modifier.width(6.dp)) }
        Text(t(label), color = Text1, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Movement level of the last minute, with the trigger line across the middle. */
@Composable
private fun Trace(levels: List<Int>, hot: Boolean, modifier: Modifier) {
    val now = levels.lastOrNull() ?: 0
    val words = t("Movement level") + " $now / 100"
    Canvas(modifier.clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.03f)).semantics { contentDescription = words }) {
        val mid = size.height / 2f
        drawLine(Accent.copy(alpha = 0.55f), Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())))
        if (levels.size < 2) return@Canvas
        val step = size.width / 239f
        val x0 = size.width - (levels.size - 1) * step
        val pad = 3.dp.toPx()
        fun y(v: Int) = size.height - pad - (size.height - 2 * pad) * v / 100f
        val line = Path().apply { levels.forEachIndexed { i, v -> if (i == 0) moveTo(x0, y(v)) else lineTo(x0 + i * step, y(v)) } }
        val area = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(x0, size.height); close() }
        val c = if (hot) Accent else AccentText
        drawPath(area, Brush.verticalGradient(listOf(c.copy(alpha = 0.35f), Color.Transparent)))
        drawPath(line, c, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun AwayCard(s: UiState) {
    val reach = Link.reach
    Panel(glow = if (reach == Reach.WRONG_KEY) Amber else null) {
        when (reach) {
            Reach.WRONG_KEY -> StatusTop("Sensor", "Key refused", Danger, t("The sensor has another key now. Pair it again."), Mood.SCAN)
            Reach.AWAY -> StatusTop("Sensor", "Out of reach", Text1, t("Live view works on the same Wi-Fi as the sensor."), Mood.CALM)
            else -> StatusTop("Sensor", "Connecting", Text1, t("Looking for the sensor on this Wi-Fi"), Mood.SCAN)
        }
        if (reach == Reach.WRONG_KEY) {
            Spacer(Modifier.height(14.dp))
            PrimaryButton("Pair again", Modifier.fillMaxWidth()) { s.setup = true }
        } else if (reach == Reach.AWAY) {
            if (Link.store.seen > 0) { Spacer(Modifier.height(10.dp)); Text(t("Last seen") + " " + moment(Link.store.seen / 1000), color = Text2, fontSize = 13.sp) }
            if (Link.store.bot.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                PrimaryButton("Open in Telegram", Modifier.fillMaxWidth(), icon = Icons.Rounded.SmartToy) { openBot(s) }
                Caption("Alerts and commands work from anywhere in Telegram.")
            }
        }
    }
}

/** "14:32", "yesterday 14:32", "Mon 14:32" or "3 Dec 14:32". */
private fun moment(epoch: Long): String {
    val z = Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault())
    val days = LocalDate.now().toEpochDay() - z.toLocalDate().toEpochDay()
    val at = clock(epoch)
    return when {
        days <= 0L -> at
        days == 1L -> t("yesterday") + " " + at
        days < 7L -> z.format(DateTimeFormatter.ofPattern("EEE", locale())) + " " + at
        else -> z.format(DateTimeFormatter.ofPattern("d MMM", locale())) + " " + at
    }
}

@Composable
private fun TodayCard() {
    val list = Link.day(0)
    val hours = remember(list) { Link.hours(list) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Tile(t("Movements"), list.size.toString(), Modifier.weight(1f))
        Tile(t("In motion"), span(list.sumOf { it.secs }), Modifier.weight(1f))
        Tile(t("Last"), list.firstOrNull()?.let { clock(it.start) } ?: "–", Modifier.weight(1f))
    }
    Spacer(Modifier.height(8.dp))
    Panel {
        Bars(hours.map { it / 60f }, Modifier.fillMaxWidth().height(72.dp), highlight = LocalTime.now().hour, words = t("Minutes of movement per hour"))
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            for (h in listOf("00", "06", "12", "18")) Text(h, color = Text3, fontSize = 11.sp, style = Num, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun Bars(values: List<Float>, modifier: Modifier, highlight: Int = -1, words: String) {
    val top = maxOf(1f, values.maxOrNull() ?: 0f)
    Canvas(modifier.semantics { contentDescription = words }) {
        val slot = size.width / values.size
        val w = slot * 0.68f
        values.forEachIndexed { i, v ->
            val h = if (v > 0f) maxOf(3.dp.toPx(), size.height * v / top) else 2.dp.toPx()
            val c = if (v <= 0f) Color.White.copy(alpha = 0.10f) else if (i == highlight) Accent else Accent.copy(alpha = 0.55f)
            drawRoundRect(c, Offset(i * slot + (slot - w) / 2, size.height - h), Size(w, h), CornerRadius(minOf(w / 2, 4.dp.toPx())))
        }
    }
}

/* ---------- History ---------- */

@Composable
fun HistoryScreen() {
    val all = Link.movements
    val week = remember(all) { (6L downTo 0L).map { Link.day(it) } }
    var guardOnly by remember { mutableStateOf(false) }
    val shown = remember(all, guardOnly) {
        all.filter { it.armed || !guardOnly }.take(300).groupBy { Instant.ofEpochSecond(it.start).atZone(ZoneId.systemDefault()).toLocalDate() }.toList()
    }
    TabPage(t("History")) {
        item { Section("Last 7 days", span(week.sumOf { d -> d.sumOf { it.secs } })) }
        item {
            Panel {
                Bars(week.map { d -> d.sumOf { it.secs } / 60f }, Modifier.fillMaxWidth().height(84.dp), highlight = 6, words = t("Minutes of movement per day"))
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    for (back in 6L downTo 0L) Text(LocalDate.now().minusDays(back).format(DateTimeFormatter.ofPattern("EEE", locale())), color = if (back == 0L) Text1 else Text3, fontSize = 11.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
                }
            }
        }
        item { Section("Hour by hour") }
        item { Panel { HeatMap(week) } }
        item {
            Row(Modifier.padding(start = 4.dp, top = 22.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ToggleChip("All", !guardOnly) { guardOnly = false }
                ToggleChip("While the guard was on", guardOnly) { guardOnly = true }
            }
        }
        if (shown.isEmpty()) item { Empty(Icons.Rounded.Sensors, "Nothing here yet", "Movements appear here as the sensor sees them.") }
        for ((day, list) in shown) {
            item(key = day.toEpochDay()) {
                val title = when (day) {
                    LocalDate.now() -> t("Today")
                    LocalDate.now().minusDays(1) -> t("Yesterday")
                    else -> day.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", locale()))
                }
                Section(title, list.size.toString())
                Panel(padding = 0.dp) {
                    list.forEachIndexed { i, m ->
                        if (i > 0) Hairline(16.dp)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(clock(m.start), color = Text1, fontSize = 15.sp, style = Num, modifier = Modifier.width(58.dp))
                            Text(span(m.secs), color = Text2, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            if (m.armed) { Icon(Icons.Rounded.Shield, contentDescription = t("While the guard was on"), tint = AccentText, modifier = Modifier.size(15.dp)); Spacer(Modifier.width(10.dp)) }
                            Box(Modifier.width(56.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.07f))) {
                                Box(Modifier.fillMaxWidth(m.peak.coerceIn(0, 100) / 100f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(Accent))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Seven days by 24 hours: the darker the red, the longer something moved. */
@Composable
private fun HeatMap(week: List<List<Movement>>) {
    val grid = remember(week) { week.map { Link.hours(it) } }
    val words = t("Movement by day and hour")
    Row {
        Column(Modifier.width(30.dp)) {
            for (back in 6L downTo 0L) Box(Modifier.height(17.dp), contentAlignment = Alignment.CenterStart) {
                Text(LocalDate.now().minusDays(back).format(DateTimeFormatter.ofPattern("EEE", locale())).take(3), color = Text3, fontSize = 10.sp)
            }
        }
        Canvas(Modifier.weight(1f).height(119.dp).semantics { contentDescription = words }) {
            val cw = size.width / 24f
            val ch = size.height / 7f
            val g = 2.dp.toPx()
            grid.forEachIndexed { r, row ->
                row.forEachIndexed { c, secs ->
                    val k = (secs / 1200f).coerceAtMost(1f) // 20 minutes an hour is full colour
                    val col = if (secs == 0) Color.White.copy(alpha = 0.05f) else Accent.copy(alpha = 0.22f + 0.78f * k)
                    drawRoundRect(col, Offset(c * cw + g / 2, r * ch + g / 2), Size(cw - g, ch - g), CornerRadius(3.dp.toPx()))
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 30.dp, top = 6.dp)) {
        for (h in listOf("00", "06", "12", "18")) Text(h, color = Text3, fontSize = 11.sp, style = Num, modifier = Modifier.weight(1f))
    }
}

/* ---------- Sensor ---------- */

private fun calibrate(s: UiState) {
    s.sheet = SheetModel("Learn the empty room", "Leave the room within 10 seconds and stay out for half a minute. Leave fans and air conditioning as they usually are.", "Start") {
        s.send("Leave the room now", "calibrate", "delay" to 10)
    }
}

@Composable
fun SensorScreen(s: UiState) {
    val st = Link.status
    TabPage(t("Sensor")) {
        if (st == null) {
            item { Empty(Icons.Rounded.WifiOff, "Out of reach", "These settings need the same Wi-Fi as the sensor.") }
            return@TabPage
        }
        item { Section("Detection") }
        item {
            Panel(padding = 0.dp) {
                var v by remember(st.sensitivity) { mutableFloatStateOf(st.sensitivity.toFloat()) }
                OptionRow(Icons.Rounded.Tune, "Sensitivity", "Lower it if pets or curtains set it off", "${v.roundToInt()} / 10") {
                    Slider(value = v, onValueChange = { v = it }, onValueChangeFinished = { s.send("Saved", "sensitivity", "value" to v.roundToInt()) }, valueRange = 1f..10f, steps = 8,
                        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Surface2, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent))
                }
                Hairline()
                RowItem(Icons.Rounded.CenterFocusStrong, "Calibrate",
                    if (st.calibrating) "Learning the room" else if (st.calNoisy) "Something moved last time. Do it again." else "Learn the empty room again",
                    tint = if (st.calNoisy) Danger else IconTint, chevron = true) { calibrate(s) }
            }
        }
        item { Section("Signal") }
        item {
            Panel(padding = 0.dp) {
                RowItem(Icons.Rounded.Speed, "Readings", if (st.pps >= 20) "Good" else if (st.pps >= 8) "Few, detection is slower" else "Too few to see movement", tint = if (st.pps >= 8) IconTint else Danger,
                    trailing = { Text("${st.pps} / ${t("s")}", color = Text1, fontSize = 14.sp, style = Num) })
                Hairline()
                RowItem(Icons.Rounded.Wifi, st.ssid.ifEmpty { "Wi-Fi" },
                    if (st.rssi < -72) "Weak. Move the sensor closer to the router." else if (st.rssi > -35) "Very close to the router. 3 to 8 metres works better." else "Good",
                    tint = if (st.rssi < -72 || st.rssi > -35) Danger else IconTint, trailing = { Text("${st.rssi} dBm", color = Text1, fontSize = 14.sp, style = Num) })
                if (st.buzzer) {
                    Hairline()
                    SettingSwitch(Icons.Rounded.SpatialAudioOff, "Signal beeps", if (st.tracking > 0) "Faster means closer to the router" else "Carry the sensor and listen: faster means closer to the router", st.tracking > 0) {
                        s.send(if (it) "Beeping for 2 minutes" else "Signal beeps off", "track", "seconds" to if (it) 120 else 0)
                    }
                }
            }
        }
        item { Section("Options") }
        item {
            Panel(padding = 0.dp) {
                if (st.buzzer) {
                    SettingSwitch(Icons.Rounded.VolumeUp, "Sounds", "Beeps on movement while the guard is on, faster when it is stronger", st.sound) { s.send("Saved", "sound", "on" to if (it) 1 else 0) }
                    Hairline()
                }
                SettingSwitch(Icons.Rounded.Summarize, "Daily summary", "In Telegram at 21:00", st.summary) { s.send("Saved", "summary", "on" to if (it) 1 else 0) }
            }
        }
        item { Section("Device") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(t("Name"), "Prowler ${st.id}", Modifier.weight(1f))
                Tile(t("Firmware"), st.version, Modifier.weight(1f))
                Tile(t("Running for"), span(st.up.toInt()), Modifier.weight(1f))
            }
        }
    }
}

/** A setting with its control under the text, lined up with the rows around it. */
@Composable
internal fun OptionRow(icon: ImageVector, title: String, sub: String? = null, value: String = "", control: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 4.dp), verticalAlignment = Alignment.Top) {
        IconChip(icon, 36.dp, AccentText)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t(title), color = Text1, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (value.isNotEmpty()) Text(value, color = AccentText, fontSize = 12.sp, style = Num)
            }
            if (sub != null) Text(t(sub), color = Text2, fontSize = 13.sp, lineHeight = 17.sp)
            control()
        }
    }
}

/* ---------- Settings ---------- */

@Composable
fun SettingsScreen(s: UiState) {
    val store = Link.store
    TabPage(t("Settings")) {
        item { Section("Alerts") }
        item {
            Panel(padding = 0.dp) {
                val tg = Link.status?.telegram
                RowItem(Icons.Rounded.SmartToy, "Telegram", when {
                    store.bot.isEmpty() -> "Add a bot with the flasher page"
                    tg == "pairing" -> "Waiting for the code from the flasher page"
                    tg == "refused" -> "Telegram refused the bot token"
                    else -> "@${store.bot}"
                }, tint = if (store.bot.isEmpty()) IconTint else AccentText, chevron = store.bot.isNotEmpty(),
                    trailing = { if (tg == "on") Pill("On", Tone.GOOD) else if (tg == "pairing" || tg == "refused") Pill("Set up", Tone.REVIEW) },
                    onClick = if (store.bot.isNotEmpty()) ({ openBot(s) }) else null)
                Hairline()
                var on by remember { mutableStateOf(store.alerts) }
                SettingSwitch(Icons.Rounded.NotificationsActive, "Alerts from this phone", "Also notifies here, on the sensor's Wi-Fi only", on) { want -> s.host.phoneAlerts(want) { on = it } }
            }
            Caption("Telegram works everywhere. Alerts from this phone use more battery while the guard is on.")
        }
        item { Section("Appearance") }
        item {
            Panel(padding = 0.dp) {
                OptionRow(Icons.Rounded.Translate, "Language") {
                    fun pick(l: String) { Look.lang = l; store.lang = l }
                    Row(Modifier.padding(top = 8.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ToggleChip("English", !I18n.isId()) { pick("en") }
                        ToggleChip("Indonesia", I18n.isId()) { pick("id") }
                    }
                }
                Hairline()
                OptionRow(Icons.Rounded.Layers, "Card transparency", "Let the ambient light show through cards", "${Look.cardT}%") {
                    Slider(value = Look.cardT.toFloat(), onValueChange = { Look.cardT = ((it / 5f).roundToInt() * 5).coerceIn(0, 60) },
                        onValueChangeFinished = { store.cardT = Look.cardT }, valueRange = 0f..60f,
                        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Surface2))
                }
            }
        }
        item { Section("Sensor") }
        item {
            Panel(padding = 0.dp) {
                RowItem(Icons.Rounded.Sensors, "Prowler ${store.id}", "Pair again or choose another sensor", tint = AccentText, chevron = true) { s.setup = true }
                Hairline()
                RowItem(Icons.Rounded.DeleteOutline, "Clear history", "On the sensor and on this phone") {
                    if (Link.status == null) s.toast = "Connect to the sensor's Wi-Fi first"
                    else s.sheet = SheetModel("Clear history?", "All movements are removed from the sensor and this phone. This cannot be undone.", "Clear history") {
                        s.scope.launch { s.toast = if (Link.clearHistory()) "History cleared" else "The sensor did not answer" }
                    }
                }
                Hairline()
                RowItem(Icons.Rounded.BugReport, "Debug log", "Record a test and share it when something is wrong", chevron = true) { s.log = true }
                Hairline()
                RowItem(Icons.Rounded.LinkOff, "Forget this sensor", "Removes its key and history from this phone") {
                    s.sheet = SheetModel("Forget this sensor?", "To use it again you need its key from the flasher page.", "Forget") { Link.forget(); s.tab = Tab.HOME }
                }
            }
        }
        item { BrandSignature() }
    }
}

/* ---------- Setup ---------- */

@Composable
fun SetupScreen(s: UiState) {
    val scope = rememberCoroutineScope()
    val found = remember { mutableStateListOf<Found>() }
    var host by rememberSaveable { mutableStateOf(Link.store.host) }
    var manual by rememberSaveable { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        Link.find().collect { f ->
            found.removeAll { it.id == f.id }
            found.add(f)
            if (host.isEmpty()) host = f.host
        }
    }
    DisposableEffect(Unit) { s.host.secure(true); onDispose { s.host.secure(false) } }
    fun pair() {
        if (busy) return
        busy = true; problem = null
        scope.launch {
            problem = Link.pair(host, key)
            busy = false
            if (problem == null) { s.setup = false; s.tab = Tab.HOME; s.toast = "Paired" }
        }
    }
    TabPage(null) {
        item {
            Column(Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                LiveEye(if (found.isEmpty()) Mood.SCAN else Mood.CALM, Modifier.size(width = 150.dp, height = 112.dp), animate = LocalAnimations.current)
                Spacer(Modifier.height(6.dp))
                Text(t("Pair the sensor"), color = Text1, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Text(t("Use the same Wi-Fi as the sensor"), color = Text2, fontSize = 14.sp)
            }
        }
        item { Section("1. Sensor", t(if (manual) "Search" else "Type an address")) { manual = !manual } }
        item {
            if (manual) Field(host, { host = it.trim() }, "192.168.1.20", onAction = { })
            else Panel(padding = 0.dp) {
                if (found.isEmpty()) RowItem(Icons.Rounded.Radar, "Looking for sensors", "Set the sensor up with the flasher page first", tint = AccentText)
                found.forEachIndexed { i, f ->
                    if (i > 0) Hairline()
                    RowItem(Icons.Rounded.Sensors, "Prowler ${f.id}", f.host, tint = if (f.host == host) AccentText else IconTint,
                        trailing = { if (f.host == host) Pill("Chosen", Tone.GOOD) }) { host = f.host }
                }
            }
        }
        item { Section("2. Key") }
        item {
            Field(key, { key = it.take(24) }, "ABCD-EFGH-JKLM-NPQR", keyboard = KeyboardType.Ascii, onAction = { pair() })
            Caption("16 letters and numbers, shown on the flasher page while the sensor is plugged into the computer.")
        }
        item {
            Spacer(Modifier.height(18.dp))
            PrimaryButton("Pair", Modifier.fillMaxWidth(), loading = busy, enabled = host.isNotEmpty() && Sensor.cleanKey(key).length == 16) { pair() }
            problem?.let { Text(t(it), color = Danger, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(start = 4.dp, top = 12.dp)) }
        }
    }
}
