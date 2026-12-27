package com.g4ls.prowler

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The debug log: what the sensor measured, what it concluded and what the app showed, with marks for what the owner really did.
 * It never holds the key, the bot, the name of the Wi-Fi or an address. It leaves the phone only when the owner shares it.
 */
object Trail {
    var recording by mutableStateOf(false)
        private set
    private val lines = ArrayList<String>()
    private val notes = ArrayDeque<String>() // the last things that went wrong, kept without recording
    private var began = 0L
    private var debug = ""
    private const val MOST = 9000 // half an hour

    private fun since() = String.format(Locale.ROOT, "%.1f", (System.currentTimeMillis() - began) / 1000f)
    private fun clock() = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))

    /** Addresses are cut out: messages of the network library like to name them. */
    fun clean(s: String) = s.replace(Regex("""\d{1,3}(\.\d{1,3}){3}(:\d+)?|\[[0-9a-fA-F:%a-z]+]"""), "<address>").replace(Regex("[\r\n]+"), " ").take(200)

    @Synchronized fun note(what: String) {
        val s = clean(what)
        if (notes.lastOrNull()?.substringAfter("  ") == s) return
        notes.addLast(clock() + "  " + s)
        while (notes.size > 150) notes.removeFirst()
        if (recording) lines += "N ${since()} $s"
    }

    @Synchronized fun start() { lines.clear(); debug = ""; began = System.currentTimeMillis(); recording = true }

    /** What the owner does from now on. */
    @Synchronized fun mark(what: String) { if (recording) lines += "M ${since()} $what" }

    /** said: the sensor's answer; shown: what the app made of it. */
    @Synchronized fun status(said: Status, shown: Status) {
        if (!recording || lines.size > MOST) return
        lines += "S ${since()} tick=${said.ticks} said=${said.activity} shown=${shown.activity} speed=${said.speed} echo=${said.echo} level=${said.level} motion=${said.motion} " +
            "breaths=${said.breaths} pps=${said.pps} rssi=${said.rssi} sensing=${said.sensing} calibrating=${said.calibrating} sensitivity=${said.sensitivity}"
    }

    @Synchronized fun rows(rows: List<Tones>, numbers: String) {
        if (!recording || lines.size > MOST) return
        fun hex(a: IntArray) = a.joinToString("") { "%02x".format(it) }
        for (r in rows) lines += "R ${r.tick} ${hex(r.fast)} ${hex(r.dev)} ${hex(r.amp)}"
        if (numbers.isNotEmpty() && numbers != debug) { debug = numbers; lines += "D ${since()} $numbers" }
    }

    /** Stops and writes the file. It replaces the one before. */
    @Synchronized fun finish(context: Context, store: Store): File {
        recording = false
        val head = JSONObject()
            .put("app", BuildConfig.VERSION_NAME).put("code", BuildConfig.VERSION_CODE).put("firmware", Link.status?.version ?: "?")
            .put("phone", Build.MODEL).put("android", Build.VERSION.SDK_INT)
            .put("room", store.room).put("fastFrom", store.fastFrom).put("calNoisy", Link.status?.calNoisy ?: false).put("up", Link.status?.up ?: 0)
        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, "prowler-log-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".txt")
        val crash = File(context.filesDir, "crash.txt")
        f.bufferedWriter().use { o ->
            o.appendLine("PROWLER LOG 1").appendLine(head.toString())
            o.appendLine("# M mark, S status, R spectrum (tick fast dev amp), D numbers behind it, N note")
            for (l in lines) o.appendLine(l)
            o.appendLine("== notes")
            for (n in notes) o.appendLine(n)
            if (crash.exists()) { o.appendLine("== last crash"); o.appendLine(crash.readText().lines().joinToString("\n") { it.replace(Regex("""\d{1,3}(\.\d{1,3}){3}"""), "<address>") }) }
        }
        return f
    }

    val size: Int @Synchronized get() = lines.size

    /** Keeps the reason of a crash for the next log. */
    fun catchCrashes(context: Context) {
        val file = File(context.filesDir, "crash.txt")
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            try { file.writeText(clock() + " " + BuildConfig.VERSION_NAME + " " + th.name + "\n" + e.stackTraceToString().take(12000)) } catch (_: Throwable) {}
            before?.uncaughtException(th, e)
        }
    }
}
