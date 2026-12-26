package com.g4ls.prowler

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/*
 * The person in the picture of the room. The figure shows what somebody does, never where: in the simulated rooms of tests/host the
 * strength of the echo at one sensor says no more about the place than always guessing the middle. Plain maths, tested in SpaceTest.
 */

/** What the sensor makes of the movement. The numbers are the ones it sends. */
enum class Activity(val label: String) {
    NOBODY("Nobody noticed"), STILL("Someone is still"), SMALL("Small movements"), WALK("Walking"), FAST("Moving fast");
    companion object { fun of(n: Int) = entries.getOrElse(n) { NOBODY } }
}

/** A body of rings with bones inside. x to its right, y ahead, z up. */
object Figure {
    /** Drawn a little larger than life (1.7 metres), to be seen in a small picture. */
    const val SIZE = 1.3f
    class Lines(val skin: List<List<P3>>, val bones: List<List<P3>>)

    private fun mix(a: P3, b: P3, k: Float) = a + (b - a) * k

    /** Rings around the way from a to b, getting thicker or thinner. */
    private fun limb(a: P3, b: P3, ra: Float, rb: Float, rings: Int): List<List<P3>> {
        val u = (b - a) * (1f / max(0.01f, (b - a).length()))
        val v = u.cross(P3(0f, 1f, 0.02f)).let { it * (1f / max(0.01f, it.length())) }
        val w = u.cross(v)
        return List(rings) { i ->
            val k = (i + 0.5f) / rings
            val r = ra + (rb - ra) * k + 0.012f * sin((PI * k).toFloat())
            val o = mix(a, b, k)
            List(9) { j -> val g = (2 * PI * j / 9).toFloat(); o + v * (r * cos(g)) + w * (r * sin(g)) }
        }
    }

    /** activity and step (0 to 1, one full stride or gesture) make the pose; breath (0 to 1) fills the chest. */
    fun pose(activity: Activity, step: Float, breath: Float): Lines {
        val turn = (2 * PI * step).toFloat()
        val swing = when (activity) { Activity.WALK -> 0.42f; Activity.FAST -> 0.80f; else -> 0f }
        val lean = when (activity) { Activity.WALK -> 0.04f; Activity.FAST -> 0.16f; else -> 0f }
        val bob = if (swing > 0f) 0.02f * cos(2 * turn) * (swing / 0.42f) else 0f
        val skin = ArrayList<List<P3>>()
        val bones = ArrayList<List<P3>>()
        fun up(z: Float, y: Float = 0f) = P3(0f, y + lean * (z - 0.92f), z + bob)
        for (side in listOf(-1f, 1f)) {
            val hip = P3(side * 0.09f, 0f, 0.92f + bob)
            val a = swing * side * sin(turn)
            val bend = if (swing > 0f) swing * 1.5f * max(0f, cos(turn) * side) + 0.08f else 0.03f
            val knee = hip + P3(side * 0.01f, 0.43f * sin(a), -0.43f * cos(a))
            val foot = knee + P3(0f, 0.42f * sin(a - bend), -0.42f * cos(a - bend))
            val toe = foot + P3(side * 0.02f, 0.17f * cos(a - bend), 0.17f * sin(a - bend) - 0.03f)
            skin += limb(hip, knee, 0.082f, 0.056f, 6)
            skin += limb(knee, foot, 0.056f, 0.038f, 6)
            skin += limb(foot, toe, 0.036f, 0.028f, 2)
            bones += listOf(hip, knee, foot, toe)
            // The arm on this side swings with the other leg
            val shoulder = up(1.42f) + P3(side * 0.19f, 0f, 0f)
            val wave = if (activity == Activity.SMALL && side < 0) 0.9f + 0.35f * sin(turn) else -a * 0.9f
            val fold = when (activity) { Activity.FAST -> 1.4f; Activity.WALK -> 0.35f; Activity.SMALL -> if (side < 0) 1.2f + 0.5f * cos(turn) else 0.15f; else -> 0.12f }
            val elbow = shoulder + P3(side * 0.05f, 0.29f * sin(wave), -0.29f * cos(wave))
            val hand = elbow + P3(0f, 0.27f * sin(wave + fold), -0.27f * cos(wave + fold))
            skin += limb(shoulder, elbow, 0.048f, 0.038f, 5)
            skin += limb(elbow, hand, 0.038f, 0.026f, 5)
            bones += listOf(up(1.44f), shoulder, elbow, hand)
            bones += listOf(up(0.97f), hip)
        }
        val full = 1f + 0.10f * breath
        // Height, half width, half depth
        for ((z, wide, deep) in listOf(
            Triple(0.90f, 0.165f, 0.105f), Triple(0.97f, 0.160f, 0.105f), Triple(1.04f, 0.140f, 0.095f), Triple(1.11f, 0.135f, 0.092f * full),
            Triple(1.18f, 0.148f * full, 0.105f * full), Triple(1.25f, 0.162f * full, 0.115f * full), Triple(1.32f, 0.172f * full, 0.115f * full), Triple(1.39f, 0.178f, 0.100f), Triple(1.45f, 0.120f, 0.070f)
        )) skin += List(16) { j -> val g = (2 * PI * j / 16).toFloat(); up(z) + P3(wide * cos(g), deep * sin(g), 0f) }
        // Ribs hang from the spine and close in front
        for (z in listOf(1.17f, 1.24f, 1.31f, 1.38f)) for (side in listOf(-1f, 1f))
            bones += List(6) { j -> val g = (-PI / 2 + PI * 0.85 * j / 5).toFloat(); up(z - 0.02f * j / 5) + P3(side * 0.125f * full * cos(g), 0.085f * full * sin(g), 0f) }
        bones += listOf(up(0.93f, -0.03f), up(1.05f, -0.05f), up(1.2f, -0.075f), up(1.35f, -0.08f), up(1.47f, -0.04f), up(1.54f, -0.01f))
        val head = up(1.62f, 0.015f)
        skin += limb(up(1.46f), up(1.53f), 0.055f, 0.050f, 2)
        for (i in 1..6) { val g = (PI * i / 7).toFloat(); skin += List(12) { j -> val q = (2 * PI * j / 12).toFloat(); head + P3(0.075f * sin(g) * cos(q), 0.092f * sin(g) * sin(q), 0.115f * cos(g)) } }
        bones += List(13) { j -> val q = (2 * PI * j / 12).toFloat(); head + P3(0f, 0.080f * cos(q), 0.100f * sin(q)) }
        bones += List(13) { j -> val q = (2 * PI * j / 12).toFloat(); head + P3(0.062f * cos(q), 0f, 0.100f * sin(q)) }
        return Lines(skin, bones)
    }

    /** Puts a point of the body on the floor of the room. heading: the way it faces, 0 = along x. */
    fun place(p: P3, x: Float, y: Float, heading: Float): P3 {
        val c = cos(heading)
        val s = sin(heading)
        return P3(x + (p.y * c + p.x * s) * SIZE, y + (p.y * s - p.x * c) * SIZE, p.z * SIZE)
    }
}
