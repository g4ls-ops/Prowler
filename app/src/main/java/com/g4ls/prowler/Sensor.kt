package com.g4ls.prowler

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** What the sensor says about itself, a few times a minute or every second while the app is open. */
data class Status(
    val id: String, val version: String, val ssid: String, val now: Long, val up: Long,
    val sensing: Boolean, val motion: Boolean, val motionS: Int, val armed: Boolean, val armIn: Int, val snooze: Int,
    val calibrating: Boolean, val calPct: Int, val calNoisy: Boolean, val level: Int, val sensitivity: Int,
    val pps: Int, val rssi: Int, val channel: Int, val buzzer: Boolean, val tracking: Int, val sound: Boolean, val summary: Boolean,
    val telegram: String, val bot: String, val seq: Long, val ticks: Long, val trace: List<Int>,
    val activity: Activity, val breaths: Int, val echo: Int, val speed: Int, val old: Boolean
) {
    val guarding get() = armed && armIn == 0

    companion object {
        fun of(j: JSONObject): Status {
            val t = j.getJSONArray("trace")
            return Status(
                j.getString("id"), j.getString("version"), j.getString("ssid"), j.getLong("now"), j.getLong("up"),
                j.getBoolean("sensing"), j.getBoolean("motion"), j.getInt("motion_s"), j.getBoolean("armed"), j.getInt("arm_in"), j.getInt("snooze"),
                j.getBoolean("calibrating"), j.getInt("cal_pct"), j.getBoolean("cal_noisy"), j.getInt("level"), j.getInt("sensitivity"),
                j.getInt("pps"), j.getInt("rssi"), j.getInt("channel"), j.getBoolean("buzzer"), j.optInt("tracking"), j.getBoolean("sound"), j.getBoolean("summary"),
                j.getString("telegram"), j.getString("bot"), j.getLong("seq"), j.getLong("ticks"), List(t.length()) { t.getInt(it) },
                Activity.of(j.optInt("activity")), j.optInt("breaths"), j.optInt("echo"), j.optInt("speed"), !j.has("activity")
            )
        }
    }
}

/** One movement. Times in seconds since 1970. */
data class Movement(val start: Long, val secs: Int, val peak: Int, val armed: Boolean)

/** The sensor runs a firmware from before this request existed. */
class TooOld : IOException("The sensor needs newer firmware")

class WrongKey : IOException("The key does not match this sensor")

/** Talks to one sensor over the home network. Every request and every answer is signed with the key; see docs/API.md. */
class Sensor(host: String, private val key: String, private val open: (URL) -> HttpURLConnection) {
    private val base: String
    private var boot = ""
    private var number = 0L
    /** The numbers behind the last spectrum, for the debug log. */
    var debug = ""
        private set

    init {
        // Plain HTTP never leaves the home network, whatever address was typed or announced
        val a = InetAddress.getByName(host)
        if (!a.isSiteLocalAddress && !a.isLinkLocalAddress) throw IOException("Not an address on your network")
        base = if (a is Inet6Address) "http://[${a.hostAddress}]" else "http://${a.hostAddress}"
    }

    fun hello(): JSONObject = JSONObject(String(send("GET", "/api/hello", null, emptyMap()).body)).also {
        if (it.optString("app") != "prowler") throw IOException("Not a Prowler sensor")
        boot = it.getString("boot")
    }

    fun status(): Status = Status.of(signed("GET", "/api/status", null))

    /** Movements after number `since`, oldest first, and the number of the last one. */
    fun movements(since: Long): Pair<List<Movement>, Long> {
        val out = ArrayList<Movement>()
        var last = since
        while (true) {
            val j = signed("GET", "/api/events?since=$last", null)
            val a = j.getJSONArray("events")
            for (i in 0 until a.length()) {
                val e = a.getJSONArray(i)
                last = e.getLong(0)
                out.add(Movement(e.getLong(1), e.getInt(2), e.getInt(3), e.getInt(4) and 1 != 0))
            }
            if (!j.getBoolean("more")) return out to last
        }
    }

    /** Rows of the spectrum after tick `since`, and the middle of the channel in MHz. */
    fun spectrum(since: Long): Pair<List<Tones>, Int> {
        val j = signed("GET", "/api/spectrum?since=$since", null)
        val a = j.getJSONArray("rows")
        debug = j.optJSONArray("debug")?.join(",").orEmpty()
        return List(a.length()) { a.getJSONObject(it).run { Tones(getLong("tick"), Tones.bytes(getString("amp")), Tones.bytes(getString("dev")), if (has("fast")) Tones.bytes(getString("fast"), Tones.BINS) else IntArray(Tones.BINS)) } } to j.getInt("mhz")
    }

    fun command(cmd: String, vararg args: Pair<String, Int>): Status {
        val j = JSONObject().put("cmd", cmd)
        for ((k, v) in args) j.put(k, v)
        return Status.of(signed("POST", "/api/command", j.toString()))
    }

    private class Reply(val code: Int, val body: ByteArray, val signature: String)

    @Synchronized
    private fun signed(method: String, path: String, body: String?): JSONObject {
        if (boot.isEmpty()) hello()
        for (attempt in 0..1) {
            number = maxOf(number + 1, System.currentTimeMillis())
            val n = number.toString()
            val r = send(method, path, body, mapOf("X-Prowler-N" to n, "X-Prowler-S" to sign(key, boot, method, path, n, (body ?: "").toByteArray())))
            if (r.code == 200) {
                if (!r.signature.equals(sign(key, boot, "answer", path, n, r.body), ignoreCase = true)) throw WrongKey()
                try { return JSONObject(String(r.body)) } catch (e: JSONException) { throw IOException("Unexpected answer") }
            }
            if (attempt == 0 && (r.code == 401 || r.code == 409)) {
                // The sensor restarted since the last request, or the phone's clock went back
                val before = boot
                hello()
                if (r.code == 401 && boot == before) throw WrongKey()
                continue
            }
            if (r.code == 401) throw WrongKey()
            if (r.code == 404) throw TooOld()
            throw IOException("The sensor answered ${r.code}")
        }
        throw IOException("The sensor did not accept the request")
    }

    private fun send(method: String, path: String, body: String?, headers: Map<String, String>): Reply {
        val c = open(URL(base + path))
        try {
            c.connectTimeout = 2500
            c.readTimeout = 5000
            c.requestMethod = method
            c.instanceFollowRedirects = false
            c.useCaches = false
            for ((k, v) in headers) c.setRequestProperty(k, v)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                val b = body.toByteArray()
                c.setFixedLengthStreamingMode(b.size)
                c.outputStream.use { it.write(b) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val data = stream?.use { it.readNBytes(MAX) } ?: ByteArray(0)
            return Reply(code, data, c.getHeaderField("X-Prowler-S").orEmpty())
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private const val MAX = 64 * 1024

        fun sign(key: String, boot: String, method: String, path: String, number: String, body: ByteArray): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
            mac.update("$boot\n$method\n$path\n$number\n".toByteArray())
            return mac.doFinal(body).joinToString("") { "%02x".format(it) }
        }

        /** The key as printed by the flasher: letters and digits that cannot be confused, dashes and spaces ignored. */
        fun cleanKey(s: String) = s.uppercase().filter { it in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" }
    }
}
