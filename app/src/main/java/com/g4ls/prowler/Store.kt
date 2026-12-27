package com.g4ls.prowler

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Settings on the phone. The sensor key is encrypted with a key that never leaves the Android Keystore. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("prowler", Context.MODE_PRIVATE)

    /** "en", "id", or empty to follow the phone. */
    var lang: String
        get() = prefs.getString("lang", "").orEmpty()
        set(v) = prefs.edit().putString("lang", v).apply()
    /** How much light shows through cards, in percent. */
    var cardT: Int
        get() = prefs.getInt("card_t", 15)
        set(v) = prefs.edit().putInt("card_t", v).apply()
    /** Notifications from this phone while it is on the home Wi-Fi. Telegram is the main way, so this starts off. */
    var alerts: Boolean
        get() = prefs.getBoolean("alerts", false)
        set(v) = prefs.edit().putBoolean("alerts", v).apply()
    var id: String
        get() = prefs.getString("id", "").orEmpty()
        set(v) = prefs.edit().putString("id", v).apply()
    var host: String
        get() = prefs.getString("host", "").orEmpty()
        set(v) = prefs.edit().putString("host", v).apply()
    var bot: String
        get() = prefs.getString("bot", "").orEmpty()
        set(v) = prefs.edit().putString("bot", v).apply()
    /** Number of the last movement copied from the sensor. */
    var seq: Long
        get() = prefs.getLong("seq", 0)
        set(v) = prefs.edit().putLong("seq", v).apply()
    var armed: Boolean
        get() = prefs.getBoolean("armed", false)
        set(v) = prefs.edit().putBoolean("armed", v).apply()
    /** From this speed on, in cm/s, somebody moves fast. */
    var fastFrom: Int
        get() = prefs.getInt("fastFrom", Pace.LIMIT)
        set(v) = prefs.edit().putInt("fastFrom", v).apply()
    /** How the figure rests, a name of Rest. */
    var rest: String
        get() = prefs.getString("rest", "").orEmpty()
        set(v) = prefs.edit().putString("rest", v).apply()
    /** Size of the room and where router and sensor stand, see Room.text. */
    var room: String
        get() = prefs.getString("room", "").orEmpty()
        set(v) = prefs.edit().putString("room", v).apply()
    /** When the sensor last answered, in milliseconds. */
    var seen: Long
        get() = prefs.getLong("seen", 0)
        set(v) = prefs.edit().putLong("seen", v).apply()

    var key: String
        get() {
            val raw = prefs.getString("key", null) ?: return ""
            return try {
                val b = Base64.decode(raw, Base64.NO_WRAP)
                val c = Cipher.getInstance(CIPHER)
                c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, b, 0, 12))
                String(c.doFinal(b, 12, b.size - 12))
            } catch (e: GeneralSecurityException) {
                ""
            } catch (e: IllegalArgumentException) {
                ""
            }
        }
        set(v) {
            if (v.isEmpty()) { prefs.edit().remove("key").apply(); return }
            val c = Cipher.getInstance(CIPHER)
            c.init(Cipher.ENCRYPT_MODE, secret())
            prefs.edit().putString("key", Base64.encodeToString(c.iv + c.doFinal(v.toByteArray()), Base64.NO_WRAP)).apply()
        }

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val ALIAS = "sensor-key"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}

/** Movements copied from the sensor. The sensor keeps 200, the phone keeps them all. */
class Log(context: Context) : SQLiteOpenHelper(context, "log.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) = db.execSQL("CREATE TABLE m (start INTEGER PRIMARY KEY, secs INTEGER, peak INTEGER, armed INTEGER)")
    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {}

    fun add(list: List<Movement>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (m in list) db.execSQL("INSERT OR REPLACE INTO m VALUES (?,?,?,?)", arrayOf<Any>(m.start, m.secs, m.peak, if (m.armed) 1 else 0))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Newest first. */
    fun since(start: Long): List<Movement> {
        val out = ArrayList<Movement>()
        readableDatabase.rawQuery("SELECT start, secs, peak, armed FROM m WHERE start >= ? ORDER BY start DESC LIMIT 5000", arrayOf(start.toString())).use {
            while (it.moveToNext()) out.add(Movement(it.getLong(0), it.getInt(1), it.getInt(2), it.getInt(3) == 1))
        }
        return out
    }

    fun clear() = writableDatabase.execSQL("DELETE FROM m")
}
