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

/**
 * Tells walking from hurrying. The sensor's speed says only so much: legs and arms move faster than the body, and a second alone jumps
 * about. So it takes three of the last four seconds above a limit, which can be learned from the owner's normal walk.
 */
class Pace {
    private val last = ArrayDeque<Int>()
    private var tick = 0L

    /** speed and limit in cm/s; tick: the sensor's clock, four a second. */
    fun judge(a: Activity, speed: Int, limit: Int, now: Long): Activity {
        if (a != Activity.WALK && a != Activity.FAST || now < tick || now - tick > 24) last.clear()
        if (a != Activity.WALK && a != Activity.FAST) { tick = now; return a }
        if (now - tick >= 3 || last.isEmpty()) { last.addLast(speed); tick = now } // one a second, however often it is asked
        while (last.size > 4) last.removeFirst()
        return if (last.count { it >= limit } >= 3) Activity.FAST else Activity.WALK
    }

    companion object {
        const val LIMIT = 75
        /** The limit for somebody whose normal walk gave these speeds, or null when there are too few. */
        fun learn(speeds: List<Int>): Int? = if (speeds.size < 6) null else (speeds.sorted()[speeds.size * 9 / 10] * 1.12f).toInt().coerceIn(60, 96)
    }
}

/** How to draw somebody who is still. One sensor cannot tell a posture, so the owner chooses what fits the room. */
enum class Rest(val label: String) {
    LYING("Lying"), SITTING("Sitting"), STANDING("Standing");
    companion object { fun of(name: String) = entries.firstOrNull { it.name == name } ?: LYING }
}

/** A stick figure. x to its right, y ahead, z up. */
object Figure {
    /** Drawn a little larger than life (1.7 metres), to be seen in a small picture. */
    const val SIZE = 1.3f
    const val HEAD = 0.12f

    /** bars: the body; head: centre of a ball of radius HEAD; seat: outline of the bed or stool under it; trail: streaks behind somebody fast. */
    class Sticks(val bars: List<List<P3>>, val head: P3, val seat: List<List<P3>>, val trail: List<List<P3>> = emptyList())

    private fun bed(): List<List<P3>> {
        val top = listOf(P3(-0.42f, -1f, 0.38f), P3(0.42f, -1f, 0.38f), P3(0.42f, 1f, 0.38f), P3(-0.42f, 1f, 0.38f))
        return listOf(top + top[0]) + top.map { listOf(it, it.copy(z = 0f)) } + listOf(listOf(P3(-0.36f, 0.62f, 0.38f), P3(0.36f, 0.62f, 0.38f)))
    }

    private fun stool(): List<List<P3>> {
        val top = listOf(P3(-0.22f, -0.22f, 0.45f), P3(0.22f, -0.22f, 0.45f), P3(0.22f, 0.22f, 0.45f), P3(-0.22f, 0.22f, 0.45f))
        return listOf(top + top[0]) + top.map { listOf(it, it.copy(z = 0f)) }
    }

    /** activity and step (0 to 1, one full stride or gesture) make the pose; breath (0 to 1) lifts the chest. */
    fun pose(activity: Activity, step: Float, breath: Float, rest: Rest): Sticks {
        if (activity == Activity.STILL && rest == Rest.LYING) {
            // On its back, the chest going up and down
            val hip = P3(0f, -0.10f, 0.46f)
            val chest = P3(0f, 0.22f, 0.48f + 0.07f * breath)
            val neck = P3(0f, 0.48f, 0.48f)
            val bars = arrayListOf(listOf(hip, chest, neck, P3(0f, 0.55f, 0.49f)))
            for (side in listOf(-1f, 1f)) {
                bars += listOf(hip, P3(side * 0.10f, -0.50f, 0.49f), P3(side * 0.13f, -0.93f, 0.43f))
                bars += listOf(neck, P3(side * 0.24f, 0.22f, 0.44f), P3(side * 0.27f, -0.06f, 0.43f))
            }
            return Sticks(bars, P3(0f, 0.55f + HEAD, 0.51f), bed())
        }
        if (activity == Activity.STILL && rest == Rest.SITTING) {
            val hip = P3(0f, -0.05f, 0.50f)
            val neck = P3(0f, -0.02f, 1.04f + 0.015f * breath)
            val bars = arrayListOf(listOf(hip, P3(0f, -0.07f + 0.05f * breath, 0.80f), neck, neck + P3(0f, 0.01f, 0.07f)))
            for (side in listOf(-1f, 1f)) {
                bars += listOf(hip, P3(side * 0.12f, 0.40f, 0.50f), P3(side * 0.13f, 0.42f, 0.04f), P3(side * 0.14f, 0.56f, 0.02f))
                bars += listOf(neck, P3(side * 0.20f, 0.04f, 0.76f), P3(side * 0.13f, 0.30f, 0.56f))
            }
            return Sticks(bars, neck + P3(0f, 0.01f, 0.07f + HEAD), stool())
        }
        val turn = (2 * PI * step).toFloat()
        val swing = when (activity) { Activity.WALK -> 0.34f; Activity.FAST -> 0.95f; else -> 0f }
        val lean = when (activity) { Activity.WALK -> 0.02f; Activity.FAST -> 0.38f; else -> 0f }
        val bob = when (activity) { Activity.WALK -> 0.015f * cos(2 * turn); Activity.FAST -> 0.05f + 0.05f * cos(2 * turn); else -> 0f }
        fun up(z: Float, y: Float = 0f) = P3(0f, y + lean * (z - 0.88f), z + bob)
        val hip = up(0.88f)
        val neck = up(1.40f + if (activity == Activity.STILL) 0.012f * breath else 0f)
        val top = neck + P3(0f, lean * 0.08f, 0.08f)
        val bars = arrayListOf(listOf(hip, up(1.16f, if (activity == Activity.STILL) 0.04f * breath else 0f), neck, top))
        for (side in listOf(-1f, 1f)) {
            val a = swing * side * sin(turn)
            val bend = if (swing > 0f) swing * 1.5f * max(0f, cos(turn) * side) + 0.08f else 0.02f
            val knee = hip + P3(side * 0.07f, 0.43f * sin(a), -0.43f * cos(a))
            val foot = knee + P3(side * 0.05f, 0.43f * sin(a - bend), -0.43f * cos(a - bend))
            bars += listOf(hip, knee, foot, foot + P3(side * 0.02f, 0.13f * cos(a - bend), 0.13f * sin(a - bend)))
            // The arm on this side swings with the other leg
            val waving = activity == Activity.SMALL && side < 0
            val wave = if (waving) 1.1f + 0.35f * sin(turn) else -a * 0.9f
            val fold = when (activity) { Activity.FAST -> 1.6f; Activity.WALK -> 0.2f; Activity.SMALL -> if (waving) 1.0f + 0.5f * cos(turn) else 0.1f; else -> 0.1f }
            val elbow = neck + P3(side * 0.17f, 0.27f * sin(wave), -0.27f * cos(wave))
            bars += listOf(neck, elbow, elbow + P3(side * 0.05f, 0.27f * sin(wave + fold), -0.27f * cos(wave + fold)))
        }
        val trail = if (activity != Activity.FAST) emptyList() else listOf(1.45f to 0.10f, 1.15f to 0f, 0.80f to 0.06f).mapIndexed { i, (z, back) ->
            val flicker = 0.10f * sin(turn * 2 + i * 2f)
            listOf(P3(0f, -0.38f - back, z), P3(0f, -0.82f - back + flicker, z))
        }
        return Sticks(bars, top + P3(0f, lean * HEAD, HEAD), emptyList(), trail)
    }

    /** Puts a point of the body on the floor of the room. heading: the way it faces, 0 = along x. */
    fun place(p: P3, x: Float, y: Float, heading: Float): P3 {
        val c = cos(heading)
        val s = sin(heading)
        return P3(x + (p.y * c + p.x * s) * SIZE, y + (p.y * s - p.x * c) * SIZE, p.z * SIZE)
    }
}
