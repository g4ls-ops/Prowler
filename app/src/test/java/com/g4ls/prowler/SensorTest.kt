package com.g4ls.prowler

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

private const val KEY = "ABCDEFGHJKLMNPQR"

/** Follows the rules in firmware/main/api.c: signatures, request numbers, a new boot number after a restart. */
private class Board {
    var boot = "0011223344556677"
    var last = 0L
    var forge = false
    val seen = ArrayList<String>()
    val movements = (1L..130L).map { listOf(it, 1_798_000_000 + it * 60, 5, 70, (it % 2).toInt()) }

    fun answer(method: String, path: String, headers: Map<String, String>, body: String): Triple<Int, String, String> {
        seen += "$method $path"
        if (path == "/api/hello") return Triple(200, """{"app":"prowler","id":"A1B2","version":"1.0","boot":"$boot"}""", "")
        val n = headers["X-Prowler-N"].orEmpty()
        if (headers["X-Prowler-S"] != Sensor.sign(KEY, boot, method, path, n, body.toByteArray())) return Triple(401, "{}", "")
        if (n.toLong() <= last) return Triple(409, "{}", "")
        last = n.toLong()
        if (path.startsWith("/api/spectrum")) return Triple(404, "Nothing matches the given URI", "")
        val out = if (path.startsWith("/api/events")) {
            val list = movements.filter { (it[0] as Long) > path.substringAfter('=').toLong() }.take(60)
            """{"events":$list,"more":${list.size == 60}}"""
        } else STATUS
        return Triple(200, out, if (forge) "00" else Sensor.sign(KEY, boot, "answer", path, n, out.toByteArray()))
    }

    fun open(url: URL) = object : HttpURLConnection(url) {
        val sent = HashMap<String, String>()
        val body = ByteArrayOutputStream()
        val result by lazy { answer(requestMethod, url.file, sent, body.toString()) }
        override fun setRequestProperty(k: String, v: String) { sent[k] = v }
        override fun getOutputStream() = body
        override fun getResponseCode() = result.first
        override fun getInputStream(): InputStream = ByteArrayInputStream(result.second.toByteArray())
        override fun getErrorStream(): InputStream = getInputStream()
        override fun getHeaderField(name: String) = if (name == "X-Prowler-S") result.third else null
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
    }

    companion object {
        const val STATUS = """{"id":"A1B2","version":"1.0","ip":"192.168.1.20","ssid":"Home","now":1798000000,"up":90,"online":true,"sensing":true,"motion":false,
            "motion_s":0,"armed":true,"arm_in":12,"snooze":0,"calibrating":false,"cal_pct":100,"cal_noisy":false,"level":7,"sensitivity":5,"pps":48,"rssi":-55,"channel":6,
            "buzzer":true,"sound":true,"summary":true,"telegram":"on","bot":"x_bot","seq":130,"ticks":360,"trace":[1,2,3],"activity":3,"breaths":0,"echo":120,"speed":45}"""
    }
}

class SensorTest {
    private val board = Board()
    private val sensor = Sensor("192.168.1.20", KEY) { board.open(it) }

    /** The same numbers come out of any HMAC-SHA256; these were made with Python. */
    @Test fun signatures() {
        val boot = "0011223344556677"
        assertEquals("ba8761587d3cbc27278e351aa140a5934749c86fd3da1f770a949dd20decdfa1", Sensor.sign(KEY, boot, "GET", "/api/events?since=12", "1798000000000", ByteArray(0)))
        assertEquals("31d0e2cccd846d1016ae3cd639295670af74f058d4406cd1810a9e86e1926d76", Sensor.sign(KEY, boot, "POST", "/api/command", "1798000000001", """{"cmd":"arm","delay":60}""".toByteArray()))
    }

    @Test fun readsStatus() {
        val s = sensor.status()
        assertTrue(s.armed); assertFalse(s.guarding); assertEquals(listOf(1, 2, 3), s.trace)
        assertEquals(Activity.WALK, s.activity); assertEquals(45, s.speed); assertFalse(s.old)
    }

    @Test fun readsTheStatusOfOlderFirmware() {
        val j = JSONObject(Board.STATUS).apply { listOf("activity", "breaths", "echo", "speed").forEach { remove(it) } }
        val s = Status.of(j)
        assertTrue(s.old); assertEquals(Activity.NOBODY, s.activity)
    }

    @Test fun copiesAllPagesOfMovements() {
        val (list, last) = sensor.movements(5)
        assertEquals(125, list.size); assertEquals(130L, last); assertTrue(list.last().start > list.first().start)
    }

    @Test fun surfacesARestartWithoutTheUserNoticing() {
        sensor.status()
        board.boot = "ffeeddccbbaa9988"; board.last = 0
        assertEquals("A1B2", sensor.command("arm", "delay" to 60).id)
    }

    @Test fun neverRepeatsANumber() { repeat(50) { sensor.status() }; assertEquals(1, board.seen.count { it == "GET /api/hello" }) }

    @Test fun refusesAWrongKey() {
        val other = Sensor("192.168.1.20", "RQPNMLKJHGFEDCBA") { board.open(it) }
        assertThrows(WrongKey::class.java) { other.status() }
    }

    @Test fun refusesAForgedAnswer() { board.forge = true; assertThrows(WrongKey::class.java) { sensor.status() } }

    @Test fun noticesOldFirmware() { assertThrows(TooOld::class.java) { sensor.spectrum(0) } }

    @Test fun staysOnTheHomeNetwork() { assertThrows(java.io.IOException::class.java) { Sensor("8.8.8.8", KEY) { board.open(it) } } }

    @Test fun cleansKeys() { assertEquals(KEY, Sensor.cleanKey(" abcd-efgh jklm-npqr ")) }
}
