package com.g4ls.prowler

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val VIEW_PITCH = 0.52f

/** "4,2 m" on an Indonesian screen, "4.2 m" on an English one. */
private fun metres(v: Float) = String.format(if (I18n.isId()) Locale.forLanguageTag("id-ID") else Locale.ENGLISH, "%.1f m", v)
private fun mhz(): Int = if (Link.spectrumMhz > 0) Link.spectrumMhz else Link.status?.channel?.takeIf { it in 1..13 }?.let { 2407 + 5 * it } ?: 2437

/* ---------- the card on Home ---------- */

@Composable
fun SpaceCard(onOpen: () -> Unit) {
    val room = Link.room
    val seen = remember(room) { Waves.floor(room).seen }
    Panel(padding = 0.dp, onClick = onOpen) {
        RoomView(room, Modifier.fillMaxWidth().height(176.dp), Camera.across(room))
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(t("Router to sensor") + " " + metres(room.distance), color = Text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(t("sees") + " ${(seen * 100).roundToInt()}%", color = AccentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/* ---------- the room in 3D ---------- */

/** The room, the first Fresnel zone between router and sensor, and on the floor how well a person is seen. Glows with the live level. */
@Composable
private fun RoomView(room: Room, modifier: Modifier, yaw: Float, spot: P3? = null, waves: Boolean = false) {
    val floor = remember(room) { Waves.floor(room) }
    val mhz = mhz()
    val level = (Link.status?.level ?: 0) / 100f
    val hot = Link.status?.motion == true
    val phase = if (waves && LocalAnimations.current && Link.status != null) {
        val tr = rememberInfiniteTransition(label = "wave")
        tr.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "phase")
    } else remember { mutableFloatStateOf(0.5f) }
    val measure = rememberTextMeasurer()
    val names = t("Router") to t("Sensor")
    val words = t("Router to sensor") + " " + metres(room.distance) + ", " + t("sees") + " ${(floor.seen * 100).roundToInt()}%"
    Box(modifier.semantics { contentDescription = words }) {
        // The floor changes once a second at most; only the waves above it are drawn on every frame
        Canvas(Modifier.fillMaxSize()) {
            val cam = Camera(room, yaw, VIEW_PITCH, size.width, size.height)
            fun at(p: P3) = at(cam, p)
            fun loop(points: List<P3>) = loop(cam, points)
            // Floor: red where a person is seen well, amber where they may be missed
            for (r in 0 until floor.rows) for (c in 0 until floor.cols) {
                val e = floor.echo[r * floor.cols + c]
                val x = c * floor.cellW
                val y = r * floor.cellL
                val col = when {
                    e >= Waves.SEES -> Accent.copy(alpha = ((0.10f + 0.9f * (e - Waves.SEES)).coerceAtMost(0.42f) * (0.8f + 0.9f * level)).coerceAtMost(0.8f))
                    e >= Waves.FAINT -> Amber.copy(alpha = 0.20f)
                    else -> continue
                }
                drawPath(loop(listOf(P3(x, y, 0f), P3(x + floor.cellW, y, 0f), P3(x + floor.cellW, y + floor.cellL, 0f), P3(x, y + floor.cellL, 0f))), col)
            }
            val thin = 0.6.dp.toPx()
            var m = 1f
            while (m < room.w) { drawLine(Line, at(P3(m, 0f, 0f)), at(P3(m, room.l, 0f)), thin); m += 1f }
            m = 1f
            while (m < room.l) { drawLine(Line, at(P3(0f, m, 0f)), at(P3(room.w, m, 0f)), thin); m += 1f }
            // Walls as edges
            val corner = listOf(P3(0f, 0f, 0f), P3(room.w, 0f, 0f), P3(room.w, room.l, 0f), P3(0f, room.l, 0f))
            val up = P3(0f, 0f, room.h)
            val edge = Color.White.copy(alpha = 0.22f)
            for (i in 0..3) {
                val a = corner[i]
                val b = corner[(i + 1) % 4]
                drawLine(edge, at(a), at(b), 1.dp.toPx())
                drawLine(edge.copy(alpha = 0.10f), at(a + up), at(b + up), thin)
                drawLine(edge.copy(alpha = 0.10f), at(a), at(a + up), thin)
            }

        }
        Canvas(Modifier.fillMaxSize()) {
            val cam = Camera(room, yaw, VIEW_PITCH, size.width, size.height)
            fun at(p: P3) = at(cam, p)
            fun loop(points: List<P3>) = loop(cam, points)
            val thin = 0.6.dp.toPx()
            val d = room.distance
            if (d > 0.3f) {
                val u = (room.sensor - room.router) * (1f / d)
                val v = u.cross(P3(0f, 0f, 1f)).let { if (it.length() < 0.01f) P3(1f, 0f, 0f) else it * (1f / it.length()) }
                val w = u.cross(v)
                val mid = (room.router + room.sensor) * 0.5f
                fun ring(k: Float, a: Float, b: Float): List<P3> { // k from -1 to 1 along the link
                    val r = b * kotlin.math.sqrt((1f - k * k).coerceAtLeast(0f))
                    val o = mid + u * (a * k)
                    return List(20) { i -> val g = (2 * PI * i / 20).toFloat(); o + v * (r * cos(g)) + w * (r * sin(g)) }
                }
                // Wider zones fade out: the farther, the weaker
                for ((n, alpha) in listOf(12 to 0.06f, 6 to 0.09f, 3 to 0.13f)) {
                    val (a, b) = Waves.zone(n, d, mhz)
                    drawPath(loop(List(40) { i -> val g = (2 * PI * i / 40).toFloat(); mid + u * (a * cos(g)) + v * (b * sin(g)) }), AccentText.copy(alpha = alpha), style = Stroke(thin))
                }
                val (a, b) = Waves.zone(1, d, mhz)
                val glow = 0.16f + 0.5f * level
                for (i in -6..6) drawPath(loop(ring(i / 6.5f, a, b)), AccentText.copy(alpha = glow * 0.8f), style = Stroke(thin))
                for (g in 0 until 6) {
                    val turn = (PI * g / 6).toFloat()
                    val s = v * cos(turn) + w * sin(turn)
                    drawPath(loop(List(36) { i -> val q = (2 * PI * i / 36).toFloat(); mid + u * (a * cos(q)) + s * (b * sin(q)) }), Accent.copy(alpha = glow), style = Stroke(thin))
                }
                for (i in 0..2) {
                    val k = -1f + 2f * ((phase.value + i / 3f) % 1f)
                    drawPath(loop(ring(k, a, b)), (if (hot) Color.White else AccentText).copy(alpha = 0.75f * (1f - k * k)), style = Stroke(1.4.dp.toPx()))
                }
                drawLine(AccentText.copy(alpha = 0.7f), at(room.router), at(room.sensor), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
            }
            if (spot != null) {
                drawLine(Danger.copy(alpha = 0.6f), at(spot.copy(z = 0f)), at(spot), 1.dp.toPx())
                drawCircle(Danger, 5.dp.toPx(), at(spot), style = Stroke(1.5.dp.toPx()))
            }
            marker(at(room.router), at(room.router.copy(z = 0f)), Color.White, names.first, measure)
            marker(at(room.sensor), at(room.sensor.copy(z = 0f)), Accent, names.second, measure)
        }
    }
}

private fun at(cam: Camera, p: P3) = cam.see(p).let { Offset(it.first, it.second) }
private fun loop(cam: Camera, points: List<P3>) = Path().apply {
    points.forEachIndexed { i, p -> at(cam, p).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
    close()
}

private fun DrawScope.marker(p: Offset, foot: Offset, color: Color, name: String, measure: TextMeasurer) {
    drawLine(color.copy(alpha = 0.45f), foot, p, 1.dp.toPx())
    drawCircle(color.copy(alpha = 0.25f), 8.dp.toPx(), p)
    drawCircle(color, 4.dp.toPx(), p)
    val label = measure.measure(name, TextStyle(fontFamily = Sans, fontSize = 11.sp, color = Text1))
    val x = (p.x - label.size.width / 2f).coerceIn(2f, (size.width - label.size.width - 2f).coerceAtLeast(2f))
    drawText(label, topLeft = Offset(x, (p.y - label.size.height - 9.dp.toPx()).coerceAtLeast(0f)))
}

/* ---------- the plan: drag router and sensor ---------- */

@Composable
private fun Plan(room: Room, spot: P3?, onChange: (Room) -> Unit, onDone: () -> Unit) {
    val floor = remember(room) { Waves.floor(room) }
    val measure = rememberTextMeasurer()
    val names = t("Router") to t("Sensor")
    val words = t("Floor plan. Drag the router and the sensor.")
    val now by rememberUpdatedState(room)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val out = Room.OUTSIDE
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val ratio = (room.w + 2 * out) / (room.l + 2 * out)
        val high = minOf(maxWidth / ratio, 340.dp)
        Canvas(Modifier.size(high * ratio, high).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.025f)).semantics { contentDescription = words }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                fun scale() = size.width / (now.w + 2 * out)
                fun px(p: P3) = Offset((p.x + out) * scale(), size.height - (p.y + out) * scale())
                val toRouter = (down.position - px(now.router)).getDistance()
                val toSensor = (down.position - px(now.sensor)).getDistance()
                // Only a touch on a marker drags; anywhere else the page scrolls
                if (minOf(toRouter, toSensor) > 32.dp.toPx()) return@awaitEachGesture
                val router = toRouter < toSensor
                down.consume()
                drag(down.id) { c ->
                    c.consume()
                    val x = c.position.x / scale() - out
                    val y = (size.height - c.position.y) / scale() - out
                    val r = now
                    change((if (router) r.copy(router = P3(x, y, r.router.z)) else r.copy(sensor = P3(x, y, r.sensor.z))).fitted())
                }
                done()
            }
        }) {
            val k = size.width / (room.w + 2 * out)
            fun px(p: P3) = Offset((p.x + out) * k, size.height - (p.y + out) * k)
            for (r in 0 until floor.rows) for (c in 0 until floor.cols) {
                val e = floor.echo[r * floor.cols + c]
                val col = if (e >= Waves.SEES) Accent.copy(alpha = (0.12f + 0.9f * (e - Waves.SEES)).coerceAtMost(0.5f)) else if (e >= Waves.FAINT) Amber.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.03f)
                val p = px(P3(c * floor.cellW, (r + 1) * floor.cellL, 0f))
                drawRect(col, p, Size(floor.cellW * k + 0.5f, floor.cellL * k + 0.5f))
            }
            drawRoundRect(Color.White.copy(alpha = 0.35f), px(P3(0f, room.l, 0f)), Size(room.w * k, room.l * k), CornerRadius(3.dp.toPx()), style = Stroke(1.dp.toPx()))
            drawLine(AccentText.copy(alpha = 0.6f), px(room.router), px(room.sensor), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
            if (spot != null) drawCircle(Danger, 8.dp.toPx(), px(spot), style = Stroke(2.dp.toPx()))
            for ((p, c, n) in listOf(Triple(room.router, Color.White, names.first), Triple(room.sensor, Accent, names.second))) {
                val o = px(p)
                drawCircle(c.copy(alpha = 0.22f), 15.dp.toPx(), o)
                drawCircle(c, 7.dp.toPx(), o)
                val label = measure.measure(n, TextStyle(fontFamily = Sans, fontSize = 11.sp, color = Text1))
                val x = (o.x - label.size.width / 2f).coerceIn(0f, (size.width - label.size.width).coerceAtLeast(0f))
                val above = o.y - 17.dp.toPx() - label.size.height
                drawText(label, topLeft = Offset(x, if (above > 0) above else o.y + 17.dp.toPx()))
            }
        }
    }
}

/* ---------- frequencies over time ---------- */

/** Ten seconds of the channel, newest in front. Height is strength, brightness is change. */
@Composable
private fun FrequencyView(rows: List<Tones>, center: Int, modifier: Modifier) {
    val measure = rememberTextMeasurer()
    val words = t("Signal strength by frequency over the last ten seconds")
    Canvas(modifier.semantics { contentDescription = words }) {
        val foot = 20.dp.toPx()
        val high = size.height - foot
        val n = rows.size
        val still = Color(0xFF6A2530)
        for ((i, row) in rows.withIndex()) {
            val near = if (n < 2) 1f else 1f - (n - 1 - i) / 39f // newest row always in front, older ones stand behind it
            val wide = size.width * (0.70f + 0.30f * near)
            val left = (size.width - wide) / 2f
            val base = high * (0.34f + 0.66f * near)
            val tall = high * 0.17f * (0.75f + 0.25f * near)
            fun x(k: Int) = left + wide * k / (Tones.COUNT - 1)
            fun y(k: Int) = base - tall * (row.amp[k] / 80f).coerceAtMost(2f)
            val body = Path().apply {
                moveTo(x(0), base); for (k in 0 until Tones.COUNT) lineTo(x(k), y(k)); lineTo(x(Tones.COUNT - 1), base); close()
            }
            drawPath(body, Color(0xFF0B0708).copy(alpha = 0.92f))
            for (k in 1 until Tones.COUNT) {
                val c = ((row.dev[k] - 25) / 190f).coerceIn(0f, 1f)
                val col = if (c < 0.6f) lerp(still, Accent, c / 0.6f) else lerp(Accent, Color.White, (c - 0.6f) / 0.4f)
                drawLine(col.copy(alpha = 0.35f + 0.65f * near), Offset(x(k - 1), y(k - 1)), Offset(x(k), y(k)), (1f + near * 0.8f).dp.toPx())
            }
        }
        for ((k, s) in listOf(0 to "${center - 8}", 26 to "$center MHz", 52 to "${center + 8}")) {
            val label = measure.measure(s, Num.copy(fontSize = 11.sp, color = Text3))
            val x = (size.width * k / 52f - label.size.width / 2f).coerceIn(0f, size.width - label.size.width)
            drawText(label, topLeft = Offset(x, size.height - label.size.height))
        }
    }
}

/* ---------- the page ---------- */

@Composable
fun SpaceScreen(s: UiState) {
    val room = Link.room
    val floor = remember(room) { Waves.floor(room) }
    var yaw by remember { mutableFloatStateOf(Camera.across(room)) }
    var spot by remember { mutableStateOf<P3?>(null) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { Link.pollSpectrum(); delay(700) } }
    }
    fun set(r: Room) { Link.room = r; spot = null }
    fun save() { Link.store.room = Link.room.text() }

    SubPage("Space", onBack = { s.space = false }, sub = "Where the sensor can see") {
        item {
            Panel(padding = 0.dp) {
                RoomView(room, Modifier.fillMaxWidth().height(290.dp).pointerInput(Unit) { detectHorizontalDragGestures { c, dx -> c.consume(); yaw += dx / 260f } }, yaw, spot, waves = true)
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Key(Accent, "Seen well")
                    Key(Amber, "May be missed")
                    Spacer(Modifier.weight(1f))
                    Text(t("Swipe to turn"), color = Text3, fontSize = 11.sp)
                }
            }
        }
        item {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(t("Distance"), metres(room.distance), Modifier.weight(1f))
                Tile(t("Seen well"), "${(floor.seen * 100).roundToInt()}%", Modifier.weight(1f))
                Tile(t("Wavelength"), "${(Waves.wavelength(mhz()) * 1000).roundToInt() / 10f} cm".let { if (I18n.isId()) it.replace('.', ',') else it }, Modifier.weight(1f))
            }
        }
        item { Section("Position") }
        item {
            Panel {
                val (word, good) = advice(room.distance, floor.seen)
                Text(t(word), color = if (good) Text1 else Danger, fontSize = 15.sp, lineHeight = 20.sp)
                Spacer(Modifier.height(12.dp))
                Plan(room, spot, onChange = { set(it) }, onDone = { save() })
                Spacer(Modifier.height(4.dp))
                Text(t("Drag the router and the sensor to where they are. The router may be in another room."), color = Text3, fontSize = 12.sp, lineHeight = 16.sp)
                Spacer(Modifier.height(14.dp))
                val found = spot
                if (found == null) PrimaryButton("Find the best spot", Modifier.fillMaxWidth(), icon = Icons.Rounded.AutoFixHigh) {
                    s.scope.launch {
                        val here = Link.room
                        val best = withContext(Dispatchers.Default) { Waves.best(here).takeIf { Waves.floor(here.copy(sensor = it)).seen > Waves.floor(here).seen + 0.03f } }
                        if (best != null) spot = best else s.toast = "The sensor is already in one of the best spots"
                    }
                } else {
                    val then = remember(found, room) { (Waves.floor(room.copy(sensor = found)).seen * 100).roundToInt() }
                    Text(t("The yellow ring sees") + " $then% " + t("of the room."), color = Text1, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton("Put the sensor there", Modifier.fillMaxWidth()) { set(room.copy(sensor = found)); save(); s.toast = "Now move the real sensor too, then calibrate" }
                }
            }
        }
        item { Section("Room size") }
        item {
            Panel(padding = 0.dp) {
                Measure("Width", room.w, 2f..12f, onDone = { save() }) { set(room.copy(w = it).fitted()) }
                Hairline(16.dp)
                Measure("Length", room.l, 2f..12f, onDone = { save() }) { set(room.copy(l = it).fitted()) }
                Hairline(16.dp)
                Measure("Router height", room.router.z, 0f..2.5f, onDone = { save() }) { set(room.copy(router = room.router.copy(z = it))) }
                Hairline(16.dp)
                Measure("Sensor height", room.sensor.z, 0f..2.5f, onDone = { save() }) { set(room.copy(sensor = room.sensor.copy(z = it))) }
            }
            Caption("Calculated from distance and frequency. Walls and furniture change it, so walk through the room and watch the level.")
        }
        item { Section("Frequencies", if (Link.spectrum.isEmpty()) null else t("live")) }
        item {
            Panel {
                val rows = Link.spectrum
                if (rows.isEmpty()) Text(t(when {
                    Link.status == null -> "Connect to the sensor's Wi-Fi to see this."
                    Link.oldFirmware -> "This needs firmware 1.1.0. Flash the sensor again with the new flasher page. Its settings stay."
                    else -> "Waiting for readings"
                }), color = Text2, fontSize = 14.sp, lineHeight = 19.sp)
                else {
                    FrequencyView(rows, mhz(), Modifier.fillMaxWidth().height(250.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(if (Link.status?.motion == true) t("Changing most at") + " " + loudest(rows) + " MHz" else t("All frequencies are steady"), color = Text1, fontSize = 14.sp)
                    Spacer(Modifier.height(3.dp))
                    Text(t("Newest in front. Height is strength, bright means changing."), color = Text3, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            Caption("One sensor sees that something moves in the zone, not where in it.")
        }
    }
}

/** What to say about a position, and whether it is fine. */
private fun advice(d: Float, seen: Float): Pair<String, Boolean> = when {
    d < 2f -> "Too close to the router. Keep 3 to 8 metres between them." to false
    d > 9f -> "Far from the router. The signal may get too weak." to false
    seen >= 0.8f -> "Good position. The sensor sees most of the room." to true
    seen >= 0.5f -> "Part of the room is hard to see from here." to false
    else -> "The sensor sees little of the room from here." to false
}

private fun loudest(rows: List<Tones>): String {
    val sum = IntArray(Tones.COUNT)
    for (r in rows.takeLast(8)) for (i in sum.indices) sum[i] += r.dev[i]
    val i = sum.indices.maxByOrNull { sum[it] } ?: 0
    return Tones.mhz(mhz(), i).roundToInt().toString()
}

@Composable
private fun Key(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(t(label), color = Text2, fontSize = 11.sp)
    }
}

@Composable
private fun Measure(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onDone: () -> Unit, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t(label), color = Text1, fontSize = 15.sp, modifier = Modifier.width(112.dp))
        Slider(value = value.coerceIn(range), onValueChange = { onChange((it * 10).roundToInt() / 10f) }, onValueChangeFinished = onDone, valueRange = range, modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Surface2))
        Text(metres(value), color = AccentText, fontSize = 13.sp, style = Num, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(56.dp))
    }
}
