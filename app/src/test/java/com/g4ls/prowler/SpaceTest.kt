package com.g4ls.prowler

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class SpaceTest {
    @Test fun zoneFollowsItsDefinition() {
        for (n in listOf(1, 3, 12)) for (d in listOf(1f, 4f, 9f)) {
            val (a, b) = Waves.zone(n, d, 2437)
            // The widest point is b away from the middle: its detour is n half waves
            val detour = 2 * sqrt(d * d / 4 + b * b) - d
            assertEquals(n * Waves.wavelength(2437) / 2, detour, 0.003f)
            assertTrue(a > d / 2)
        }
        assertEquals(0.123f, Waves.wavelength(2437), 0.001f)
    }

    @Test fun peopleNearTheLinkAreSeenBest() {
        val r = Room()
        val mid = (r.router + r.sensor) * 0.5f
        assertTrue(Waves.echo(mid, r.router, r.sensor) > Waves.echo(P3(3.8f, 0.2f, 1.1f), r.router, r.sensor))
        val f = Waves.floor(r)
        assertEquals(f.cols * f.rows, f.echo.size)
        assertTrue(f.seen in 0.3f..1f)
    }

    @Test fun bestSpotIsInTheRoomAndNotWorse() {
        for (r in listOf(Room(), Room(3f, 3f), Room(8f, 6f, P3(-1.5f, 2f, 1f), P3(1f, 1f, 1f)), Room(2f, 2f, P3(1f, 1f, 2f), P3(1f, 2f, 1f)))) {
            val p = Waves.best(r)
            assertTrue("$p", p.x in 0f..r.w && p.y in 0f..r.l)
        }
        val poor = Room(sensor = P3(0.9f, 0.4f, 1f))
        assertTrue(Waves.floor(poor.copy(sensor = Waves.best(poor))).seen > Waves.floor(poor).seen)
    }

    @Test fun roomSurvivesStorage() {
        val r = Room(6.5f, 3.2f, P3(-1f, 1f, 2f), P3(6f, 3f, 0.8f))
        assertEquals(r, Room.of(r.text()))
        for (bad in listOf("", "1 2 3", "NaN 1 1 1 1 1 1 1", "0 0 0 0 0 0 0 0", "x y z")) assertEquals(Room(), Room.of(bad))
    }

    @Test fun everythingStaysInThePicture() {
        for (r in listOf(Room(), Room(12f, 2f), Room(2f, 12f, P3(-2f, 14f, 2.5f), P3(2f, 0f, 0f)))) for (i in 0..40) {
            val cam = Camera(r, i * 0.16f, 0.52f, 1000f, 700f)
            for (x in listOf(0f, r.w)) for (y in listOf(0f, r.l)) for (z in listOf(0f, r.h)) {
                val (sx, sy) = cam.see(P3(x, y, z))
                assertTrue("$r turn $i: $sx $sy", sx in -60f..1060f && sy in -60f..760f)
            }
        }
    }

    @Test fun theLinkRunsAcrossThePicture() {
        for (r in listOf(Room(), Room(sensor = P3(0.4f, 4.8f, 1f)), Room(8f, 3f, P3(7f, 1f, 2f), P3(0f, 2f, 1f)))) {
            val cam = Camera(r, Camera.across(r), 0.52f, 1000f, 700f)
            assertTrue(cam.see(r.sensor).first - cam.see(r.router).first > 200f)
        }
    }

    @Test fun theFigureStandsInTheZoneAndItsRingHoldsMostOfIt() {
        for (r in listOf(Room(), Room(8f, 6f, P3(-1.5f, 2f, 1f), P3(1f, 1f, 1f)), Room(2f, 2f, P3(1f, 1f, 2f), P3(1f, 2f, 1f)), Room(12f, 12f, P3(-2f, -2f, 1f), P3(0f, 0f, 1f)))) {
            val (p, ring) = Waves.stand(r)
            assertTrue("$p", p.x in 0f..r.w && p.y in 0f..r.l)
            val f = Waves.floor(r)
            val seen = f.echo.indices.filter { f.echo[it] >= Waves.SEES }.map { P3((it % f.cols + 0.5f) * f.cellW, (it / f.cols + 0.5f) * f.cellL, 0f) }
            assertTrue(ring.isFinite() && ring >= 0.5f)
            if (seen.isNotEmpty()) assertTrue(seen.count { it.to(p) <= ring + 0.01f } >= seen.size * 0.88f)
        }
    }

    @Test fun theFigureHasTheSizeOfAPerson() {
        for (a in Activity.entries) for (rest in Rest.entries) for (i in 0..20) {
            val f = Figure.pose(a, i / 20f, i / 20f, rest)
            for (p in f.bars.flatten() + f.head + f.seat.flatten() + f.trail.flatten()) assertTrue("$a $rest $i $p", p.x in -0.5f..0.5f && p.y in -1.05f..1.05f && p.z in -0.1f..1.8f)
        }
        fun still(r: Rest) = Figure.pose(Activity.STILL, 0f, 0f, r)
        assertEquals(1.72f, still(Rest.STANDING).head.z + Figure.HEAD, 0.05f)
        assertTrue(still(Rest.LYING).bars.flatten().all { it.z < 0.6f }) // flat on the bed
        assertTrue(still(Rest.SITTING).head.z in 1.0f..1.4f)
        assertEquals(Rest.LYING, Rest.of("")); assertEquals(Rest.SITTING, Rest.of("SITTING"))
        assertEquals(P3(1f, 2f + Figure.SIZE, 0f).y, Figure.place(P3(0f, 1f, 0f), 1f, 2f, (Math.PI / 2).toFloat()).y, 1e-4f)
    }

    @Test fun aNormalWalkIsNotFast() {
        fun run(vararg v: Int, limit: Int = Pace.LIMIT) = Pace().let { p -> v.mapIndexed { i, s -> p.judge(Activity.FAST, s, limit, 100L + i * 4) }.last() }
        assertEquals(Activity.WALK, run(60, 90, 65, 58, 70)) // one fast second
        assertEquals(Activity.FAST, run(60, 90, 85, 88))
        assertEquals(Activity.WALK, run(90, 88)) // not long enough yet
        assertEquals(Activity.WALK, run(84, 84, 84, 84, limit = 92))
        val p = Pace()
        for (i in 0 until 3) assertEquals(Activity.WALK, p.judge(Activity.FAST, 95, 75, 50L)) // the same second asked three times
        assertEquals(Activity.NOBODY, p.judge(Activity.NOBODY, 0, 75, 54L))
        assertEquals(null, Pace.learn(listOf(50, 60)))
        assertEquals(78, Pace.learn(listOf(50, 55, 60, 62, 65, 58, 70, 49, 61, 66)))
        assertEquals(96, Pace.learn(List(12) { 98 }))
    }

    @Test fun readsSpectrumRows() {
        assertEquals(listOf(0, 16, 255), Tones.bytes("0010ff", 3).toList())
        val b = Tones.bytes((0 until 53).joinToString("") { "%02x".format(it * 4) })
        assertEquals(53, b.size); assertEquals(208, b[52])
        assertEquals(2437f, Tones.mhz(2437, 26), 0f); assertEquals(2428.875f, Tones.mhz(2437, 0), 0.001f)
    }
}

class NetworkTest {
    private fun ip(s: String) = java.net.InetAddress.getByName(s).address
    @Test fun knowsTheSameNetwork() {
        assertTrue(Link.sameNetwork(ip("192.168.0.7"), ip("192.168.0.19"), 24))
        assertFalse(Link.sameNetwork(ip("192.168.1.7"), ip("192.168.0.19"), 24))
        assertTrue(Link.sameNetwork(ip("192.168.1.7"), ip("192.168.0.19"), 23))
        assertFalse(Link.sameNetwork(ip("10.0.0.1"), ip("192.168.0.19"), 8))
    }
}
