package com.g4ls.prowler

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/* The room and what the signal can see in it. Plain maths, tested in SpaceTest. Metres everywhere. */

/** x along the width, y along the length, z up from the floor. */
data class P3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: P3) = P3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: P3) = P3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Float) = P3(x * k, y * k, z * k)
    fun length() = sqrt(x * x + y * y + z * z)
    fun to(o: P3) = (o - this).length()
    fun cross(o: P3) = P3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
}

/** The router may stand outside the room, behind a wall. */
data class Room(
    val w: Float = 4f, val l: Float = 5f,
    val router: P3 = P3(0.4f, 0.4f, 1f), val sensor: P3 = P3(3.6f, 4.6f, 1f)
) {
    val h get() = 2.8f
    val distance get() = router.to(sensor)

    /** Keeps the sensor inside and the router at most OUTSIDE metres away after a change of size. */
    fun fitted() = copy(
        router = P3(router.x.coerceIn(-OUTSIDE, w + OUTSIDE), router.y.coerceIn(-OUTSIDE, l + OUTSIDE), router.z.coerceIn(0f, h)),
        sensor = P3(sensor.x.coerceIn(0f, w), sensor.y.coerceIn(0f, l), sensor.z.coerceIn(0f, h))
    )

    fun text() = listOf(w, l, router.x, router.y, router.z, sensor.x, sensor.y, sensor.z).joinToString(" ")

    companion object {
        const val OUTSIDE = 2f
        fun of(text: String): Room {
            val v = text.split(' ').mapNotNull { it.toFloatOrNull() }.filter { it.isFinite() }
            if (v.size != 8 || v[0] !in 1f..30f || v[1] !in 1f..30f) return Room()
            return Room(v[0], v[1], P3(v[2], v[3], v[4]), P3(v[5], v[6], v[7])).fitted()
        }
    }
}

object Waves {
    /** Speed of light in metres times megahertz. */
    private const val C = 299.792458f
    /** How much signal a person reflects, as a share of the amplitude that arrives: root of 0.5 m² over 4 pi, on the careful side. */
    private const val BODY = 0.20f
    const val SEES = 0.10f  // the simulated rooms in tests/host find people from this strength on
    const val FAINT = 0.05f
    private const val CHEST = 1.1f

    fun wavelength(mhz: Int) = C / mhz

    /** Half length and half width of Fresnel zone n: all points whose detour over the point is n half waves. */
    fun zone(n: Int, distance: Float, mhz: Int): Pair<Float, Float> {
        val a = (distance + n * wavelength(mhz) / 2f) / 2f
        return a to sqrt(max(0f, a * a - distance * distance / 4f))
    }

    /** Strength of the echo from a person at p, compared with the direct signal. Walls and furniture are not known. */
    fun echo(p: P3, router: P3, sensor: P3): Float {
        val d1 = max(0.4f, p.to(router))
        val d2 = max(0.4f, p.to(sensor))
        return BODY * max(0.3f, router.to(sensor)) / (d1 * d2)
    }

    class Floor(val cols: Int, val rows: Int, val cellW: Float, val cellL: Float, val echo: FloatArray) {
        val seen get() = echo.count { it >= SEES }.toFloat() / echo.size
    }

    fun floor(r: Room, step: Float = 0.25f): Floor {
        val cols = ceil(r.w / step).toInt().coerceIn(1, 60)
        val rows = ceil(r.l / step).toInt().coerceIn(1, 60)
        val cw = r.w / cols
        val cl = r.l / rows
        return Floor(cols, rows, cw, cl, FloatArray(cols * rows) { i -> echo(P3((i % cols + 0.5f) * cw, (i / cols + 0.5f) * cl, CHEST), r.router, r.sensor) })
    }

    /** Where the figure stands, in the middle of the zone, and how far around it lie nine tenths of the floor that is seen well. */
    fun stand(r: Room): Pair<P3, Float> {
        val m = (r.router + r.sensor) * 0.5f
        val p = P3(m.x.coerceIn(0.3f, r.w - 0.3f), m.y.coerceIn(0.3f, r.l - 0.3f), 0f)
        val f = floor(r)
        val far = f.echo.indices.filter { f.echo[it] >= SEES }.map { P3((it % f.cols + 0.5f) * f.cellW, (it / f.cols + 0.5f) * f.cellL, 0f).to(p) }.sorted()
        return p to (far.getOrNull(far.size * 9 / 10) ?: 0.5f).coerceAtLeast(0.5f)
    }

    /** The place along the walls that sees most of the floor, 3 to 8 metres from the router where the room allows it. */
    fun best(r: Room): P3 {
        val edge = 0.15f
        val spots = ArrayList<P3>()
        var x = edge
        while (x <= r.w - edge + 0.01f) { spots += P3(x, edge, 1f); spots += P3(x, r.l - edge, 1f); x += 0.25f }
        var y = edge
        while (y <= r.l - edge + 0.01f) { spots += P3(edge, y, 1f); spots += P3(r.w - edge, y, 1f); y += 0.25f }
        fun off(p: P3) = p.to(r.router).let { if (it < 3f) 3f - it else if (it > 8f) it - 8f else 0f }
        val nearest = spots.minOf { off(it) }
        return spots.filter { off(it) <= nearest + 0.05f }
            .maxByOrNull { floor(r.copy(sensor = it), 0.5f).seen - 0.002f * abs(it.to(r.router) - 5f) } ?: r.sensor
    }
}

/** Looks at the room from outside, turned by yaw and tilted from above. */
class Camera(room: Room, private val yaw: Float, private val pitch: Float, private val width: Float, private val height: Float) {
    private val lo = P3(min(0f, min(room.router.x, room.sensor.x)), min(0f, min(room.router.y, room.sensor.y)), 0f)
    private val hi = P3(max(room.w, max(room.router.x, room.sensor.x)), max(room.l, max(room.router.y, room.sensor.y)), room.h)
    private val mid = (lo + hi) * 0.5f
    private val flat = sqrt((hi.x - lo.x) * (hi.x - lo.x) + (hi.y - lo.y) * (hi.y - lo.y)) / 2f
    private val far = flat * 5f
    private val scale = 0.92f * min(width / (2f * flat), height / (2.36f * (flat * sin(pitch) + room.h / 2f * cos(pitch))))

    companion object {
        /** The turn from which the link between router and sensor runs across the picture instead of into it. */
        fun across(room: Room) = 0.5f - atan2(room.sensor.y - room.router.y, room.sensor.x - room.router.x)
    }

    /** Screen x and y of a point. */
    fun see(p: P3): Pair<Float, Float> {
        val q = p - mid
        val side = q.x * cos(yaw) - q.y * sin(yaw)
        val back = q.x * sin(yaw) + q.y * cos(yaw)
        val up = q.z * cos(pitch) + back * sin(pitch)
        val k = scale * far / (far + back * cos(pitch) - q.z * sin(pitch))
        return width / 2f + side * k to height / 2f - up * k
    }
}

/**
 * One moment of the spectrum: strength (80 = average) and wobble (thousandths) of 53 subcarriers, lowest frequency first, and how fast
 * the echo changes: 32 steps of half a hertz, in sixths of a decibel over the quiet room.
 */
class Tones(val tick: Long, val amp: IntArray, val dev: IntArray, val fast: IntArray = IntArray(BINS)) {
    companion object {
        const val COUNT = 53
        const val BINS = 32
        fun mhz(center: Int, i: Int) = center + (i - COUNT / 2) * 0.3125f
        fun bytes(hex: String, n: Int = COUNT) = IntArray(n) { hex.substring(2 * it, 2 * it + 2).toInt(16) }
    }
}
