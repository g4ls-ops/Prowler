package com.g4ls.prowler

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A sensor seen on the network. */
data class Found(val id: String, val host: String)

enum class Reach { SEARCHING, ON, AWAY, WRONG_KEY }

/** The one connection to the sensor, shared by the screens, the watch service, the tile and the widget. */
@SuppressLint("StaticFieldLeak") // holds the application context only
object Link {
    var status by mutableStateOf<Status?>(null)
        private set
    var reach by mutableStateOf(Reach.SEARCHING)
        private set
    /** Levels of the last minute, four a second, oldest first. */
    var trace by mutableStateOf<List<Int>>(emptyList())
        private set
    var movements by mutableStateOf<List<Movement>>(emptyList())
        private set

    /** The room as drawn on the Space page. */
    var room by mutableStateOf(Room())
    /** Half a minute of the spectrum, oldest first; empty unless the Space page is open. */
    var spectrum by mutableStateOf<List<Tones>>(emptyList())
        private set
    var spectrumMhz by mutableStateOf(0)
        private set
    var oldFirmware by mutableStateOf(false)
        private set

    lateinit var store: Store
        private set
    private lateinit var app: Context
    private lateinit var log: Log
    private val mutex = Mutex()
    private var sensor: Sensor? = null
    private var ticks = 0L
    private var fails = 0
    private var searchedAt = 0L

    val paired get() = store.id.isNotEmpty()

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        store = Store(app)
        log = Log(app)
        Look.load(store)
        room = Room.of(store.room)
        movements = log.since(cutoff())
    }

    private fun cutoff() = System.currentTimeMillis() / 1000 - 31L * 86400

    /** The Wi-Fi network, even when mobile data or a VPN is the phone's default. */
    @Suppress("DEPRECATION")
    private fun wifi(): Network? {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.firstOrNull {
            val c = cm.getNetworkCapabilities(it)
            c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    private fun connect(host: String, key: String): Sensor {
        // Without Wi-Fi this phone may be the hotspot that the sensor is on; the system finds the way then
        val net = wifi() ?: return Sensor(host, key) { it.openConnection() as HttpURLConnection }
        return Sensor(host, key) { net.openConnection(it) as HttpURLConnection }
    }

    /** Sensors that announce themselves on this Wi-Fi. */
    fun find(): Flow<Found> = callbackFlow {
        val nsd = app.getSystemService(NsdManager::class.java)
        val waiting = ArrayDeque<NsdServiceInfo>()
        var busy = false
        fun next() {
            val s = synchronized(waiting) { if (busy) null else waiting.removeFirstOrNull()?.also { busy = true } } ?: return
            @Suppress("DEPRECATION") // the replacement needs Android 14
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) = done()
                override fun onServiceResolved(i: NsdServiceInfo) {
                    // The plain IPv4 address when there is one: easier to recognise, and it works everywhere
                    @Suppress("DEPRECATION")
                    val all = if (Build.VERSION.SDK_INT >= 34) i.hostAddresses else listOfNotNull(i.host)
                    val host = (all.firstOrNull { it is Inet4Address } ?: all.firstOrNull())?.hostAddress
                    if (host != null) trySend(Found(i.serviceName.substringAfterLast('-'), host))
                    done()
                }
                private fun done() { synchronized(waiting) { busy = false }; next() }
            })
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(i: NsdServiceInfo) { synchronized(waiting) { waiting.addLast(i) }; next() }
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { close() }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }
        nsd.discoverServices("_prowler._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    /** What stands between this phone and the sensor, in the user's language. */
    private fun whyNot(host: String): String {
        val to = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return t("This is not an address")
        val net = wifi() ?: return t("This phone is not on Wi-Fi. Join the same Wi-Fi as the sensor.")
        val mine = app.getSystemService(ConnectivityManager::class.java).getLinkProperties(net)?.linkAddresses?.firstOrNull { it.address is Inet4Address }
        if (mine != null && to is Inet4Address && !sameNetwork(mine.address.address, to.address, mine.prefixLength))
            return t("This phone is on another network") + ": ${mine.address.hostAddress}. " + t("The sensor is at") + " $host."
        return t("The phone is on the right network, but the sensor does not answer. The router may keep devices apart: check Guest Network, AP Isolation and its list of blocked devices, and turn off VPN on this phone.")
    }

    internal fun sameNetwork(a: ByteArray, b: ByteArray, prefix: Int): Boolean =
        a.size == b.size && (0 until prefix.coerceIn(0, a.size * 8)).all { (a[it / 8].toInt() xor b[it / 8].toInt()) and (0x80 shr it % 8) == 0 }

    /** Checks address and key against the sensor and remembers them. Returns what is wrong, or null. */
    suspend fun pair(host: String, key: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val s = connect(host.trim(), Sensor.cleanKey(key))
                val id = s.hello().getString("id")
                val st = s.status() // fails when the key is wrong
                if (store.id != id) { store.seq = 0; log.clear() }
                store.key = Sensor.cleanKey(key)
                store.host = host.trim()
                store.id = id
                sensor = s
                took(st)
                null
            } catch (e: WrongKey) {
                "The key does not match this sensor"
            } catch (e: IOException) {
                sensor = null
                whyNot(host.trim())
            } catch (e: org.json.JSONException) {
                "Not a Prowler sensor"
            } catch (e: java.security.GeneralSecurityException) {
                "This phone could not encrypt the key"
            }
        }
    }

    fun forget() {
        store.id = ""; store.host = ""; store.key = ""; store.seq = 0; store.bot = ""
        sensor = null; status = null; trace = emptyList(); movements = emptyList()
        log.clear()
        reach = Reach.SEARCHING
    }

    /** Asks the sensor how things are. Returns null when it can't be reached. */
    suspend fun poll(): Status? = talk { it.status() }

    suspend fun pollSpectrum() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = sensor
            if (status == null || s == null) { spectrum = emptyList(); return@withLock }
            // After a restart the sensor counts from zero again
            val old = spectrum.takeIf { it.isEmpty() || it.last().tick <= ticks + 8 } ?: emptyList()
            try {
                val (rows, mhz) = s.spectrum(old.lastOrNull()?.tick ?: 0)
                spectrum = (old + rows).takeLast(120)
                Trail.rows(rows, s.debug)
                if (mhz > 0) spectrumMhz = mhz
                oldFirmware = false
            } catch (e: TooOld) {
                oldFirmware = true
            } catch (e: IOException) { // the status loop notices and says so
            } catch (e: org.json.JSONException) {
            } catch (e: RuntimeException) { // a damaged row
            }
        }
    }

    /** Sends a command; the answer is the new status. */
    suspend fun command(cmd: String, vararg args: Pair<String, Int>): Boolean = talk { it.command(cmd, *args) } != null

    suspend fun clearHistory(): Boolean {
        if (!command("clear")) return false
        withContext(Dispatchers.IO) { mutex.withLock { log.clear() } }
        movements = emptyList()
        return true
    }

    private suspend fun talk(ask: (Sensor) -> Status): Status? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!paired) return@withLock null
            try {
                val s = sensor ?: connect(store.host, store.key).also { sensor = it }
                took(ask(s))
            } catch (e: WrongKey) {
                reach = Reach.WRONG_KEY
                Trail.note("the key does not match")
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { // no Wi-Fi, no answer, or an answer that makes no sense
                Trail.note("no answer: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
                sensor = null
                if (++fails >= 2) { reach = Reach.AWAY; status = null; trace = emptyList() }
                search()
                null
            }
        }
    }

    /** The router may have given the sensor another address. Looks at most every 20 seconds. */
    private suspend fun search() {
        val now = SystemClock.elapsedRealtime()
        if ((searchedAt != 0L && now - searchedAt < 20_000)) return
        searchedAt = now
        val hit = withTimeoutOrNull(4000) { find().firstOrNull { it.id == store.id } }
        if (hit != null) store.host = hit.host
    }

    /** Takes in a status and copies new movements. */
    private val pace = Pace()

    /** When something last moved and last breathed, in milliseconds since 1970; 0 = not since the app started. */
    var movedAt by mutableLongStateOf(0L)
        private set
    var breathedAt by mutableLongStateOf(0L)
        private set

    private fun took(said: Status): Status {
        val st = said.copy(activity = pace.judge(said.activity, said.speed, store.fastFrom, said.ticks))
        Trail.status(said, st)
        val time = System.currentTimeMillis()
        if (st.motion) movedAt = time
        if (st.breaths > 0) breathedAt = time
        if (status == null) Trail.note("connected, firmware ${st.version}, up ${st.up} s")
        val fresh = (st.ticks - ticks).coerceIn(0, st.trace.size.toLong()).toInt()
        trace = if (st.ticks < ticks || fresh == st.trace.size) st.trace else (trace + st.trace.takeLast(fresh)).takeLast(240)
        ticks = st.ticks
        fails = 0
        store.seen = System.currentTimeMillis()
        if (st.bot.isNotEmpty() && st.bot != store.bot) store.bot = st.bot
        store.armed = st.armed
        if (st.seq < store.seq) store.seq = 0 // the sensor was reset
        if (st.seq > store.seq) {
            val (list, last) = sensor?.movements(store.seq) ?: (emptyList<Movement>() to store.seq)
            log.add(list)
            store.seq = last
            movements = log.since(cutoff())
        }
        val changed = status?.let { it.armed != st.armed || it.motion != st.motion || it.seq != st.seq } ?: true
        status = st
        reach = Reach.ON
        if (changed) { ProwlerWidget.refresh(app); GuardTile.refresh(app) }
        return st
    }

    /* ---------- numbers for the screens ---------- */

    fun day(back: Long): List<Movement> {
        val zone = ZoneId.systemDefault()
        val d = LocalDate.now(zone).minusDays(back)
        val from = d.atStartOfDay(zone).toEpochSecond()
        val to = d.plusDays(1).atStartOfDay(zone).toEpochSecond()
        return movements.filter { it.start in from until to }
    }

    /** Seconds of movement in each hour of a day. */
    fun hours(list: List<Movement>): IntArray {
        val out = IntArray(24)
        for (m in list) {
            var t = m.start
            val end = m.start + m.secs
            while (t < end) {
                val z = Instant.ofEpochSecond(t).atZone(ZoneId.systemDefault())
                val stop = minOf(end, z.withMinute(0).withSecond(0).plusHours(1).toEpochSecond())
                out[z.hour] += (stop - t).toInt()
                if (stop <= t) break
                t = stop
            }
        }
        return out
    }
}
